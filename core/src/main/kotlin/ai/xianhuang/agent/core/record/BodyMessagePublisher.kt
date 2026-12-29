package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.prompt.Prompts
import java.util.UUID

/** One producer per run. Re-delivery reuses the entire first event, not just its id.
 * Restored events are a ledger checkpoint, never instructions to replay side effects.
 * Callbacks are serialized with allocation so concurrent inputs cannot reorder publication.
 */
class BodyMessagePublisher(
    val conversationId: String,
    val runId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    restored: List<RunEvent.BodyMessage> = emptyList(),
) {
    private val messages = linkedMapOf<String, RunEvent.BodyMessage>()
    private var sequence = 0L
    private var sink: RunSink? = null
    /** 先不发的那一条(见 [defer]);没有为 null。 */
    private var deferred: Deferred? = null
    private class Deferred(val kind: String, val text: String, val eventKey: String)

    init {
        require(conversationId.isNotBlank() && runId.isNotBlank())
        restored.forEach {
            require(it.conversationId == conversationId && it.runId == runId)
            require(messages.put(it.eventId, it) == null)
            sequence = maxOf(sequence, it.sequence)
        }
    }

    /** Attach after the runtime event bus is wired; inputs accepted during preparation keep
     * their original publication timestamp. Reattachment intentionally redelivers immutable ids. */
    @Synchronized fun attach(to: RunSink) {
        sink = to
        messages.values.forEach(to::event)
    }

    @Synchronized fun snapshot(): List<RunEvent.BodyMessage> = messages.values.toList()

    @Synchronized fun publish(kind: String, text: String, sourceEventId: String? = null, correctionOf: String? = null, eventKey: String = requireNotNull(sourceEventId)): RunEvent.BodyMessage {
        require(kind in KINDS && eventKey.isNotBlank())
        require(text.isNotBlank())
        require((kind == "correction") == (correctionOf != null))
        // 先不发的那条排在这一条前面(见 defer):别的正文一来它就照原来的位置发出去
        flushDeferred()
        val id = UUID.nameUUIDFromBytes("$conversationId\u0000$runId\u0000$eventKey\u0000$kind".toByteArray(Charsets.UTF_8)).toString()
        messages[id]?.let { return it }
        val event = RunEvent.BodyMessage(clock(), id, ++sequence, conversationId, runId, kind,
            Redactor.text(text.trim()), sourceEventId, correctionOf)
        messages[id] = event
        sink?.event(event)
        return event
    }

    /**
     * 先不发 [text]:它该不该留成一条正文,要等下一步才知道(被退回重写的那段话,重写后的回答把它整段覆盖了就不用再留,
     * 见 ai.xianhuang.agent.core.agent.FollowUpDraft)。之后要么 [settleDeferred] 定下来,要么任何别的正文发布之前自动补发
     * ([publish] 开头、[flushDeferred]):位置和当场发出去一样,不会排到后来的正文后面,也不会丢。同时只留一条,再来一条先把上一条发掉。
     */
    @Synchronized fun defer(kind: String, text: String, eventKey: String) {
        require(kind in KINDS && kind != "correction" && eventKey.isNotBlank())
        require(text.isNotBlank())
        flushDeferred()
        deferred = Deferred(kind, text, eventKey)
    }

    /** 还有一条先不发的正文没定下来。 */
    val hasDeferred: Boolean @Synchronized get() = deferred != null

    /** 先不发的那条现在发出去;没有为 null。 */
    @Synchronized fun flushDeferred(): RunEvent.BodyMessage? {
        val d = deferred ?: return null
        deferred = null
        return publish(d.kind, d.text, eventKey = d.eventKey)
    }

    /**
     * 先不发的那条定下来:[superseded](看的是它的原文)认它已经被后面的话整段覆盖就丢掉、不再发,返回 true;
     * 否则照旧发出去,返回 false。没有先不发的也返回 false。
     */
    @Synchronized fun settleDeferred(superseded: (String) -> Boolean): Boolean {
        val d = deferred ?: return false
        if (superseded(d.text)) { deferred = null; return true }
        flushDeferred()
        return false
    }

    /**
     * 选了预设选项([option])时的回执。选的是「这次不用 / 取消 / 不允许」一类拒绝时,不说「继续核对处理、还没执行完成」,
     * 只说这一步不做了(0.7.2.10 回归 7602 1a:回执说还没执行完成,紧接着模型就收尾了,前后矛盾)。
     *
     * [declined]:这一项是不是拒绝。默认按字面认([declines]);系统自己出的卡知道哪一项是拒绝,由出卡的一方直接给
     * (0.7.3.4 真机 F-01:应用访问禁用卡的「不开，别用它」字面认不出,回执成了「我按这个接着办，办好了告诉你结果」)。
     */
    fun received(sourceEventId: String, text: String, option: Boolean = false, declined: Boolean = declines(text)) = publish("received",
        copy(when {
            !option -> "received"
            declined -> "option_declined"
            else -> "option"
        }, "text" to Redactor.text(text)), sourceEventId)

    /** 回答原话不复述;[sensitive](问的是密码、验证码一类)时回执说明不复述,否则是中性的「收到你的回答」。 */
    fun privateAnswer(sourceEventId: String, sensitive: Boolean = false) =
        publish("received", copy(if (sensitive) "sensitive_answer" else "private_answer"), sourceEventId)

    /**
     * 确认卡的回执。[taskWide]:卡上给了「本次任务内都允许」而且用户选的就是它(ADR 0062);这时回执说清本任务里同类删除不再逐条问、
     * 换对象或换 App 照常问,不再说「你同意这一次」(0.7.3.4 真机 hn-D9:选了第三项,回执仍是同意这一次)。
     */
    fun confirmation(sourceEventId: String, approved: Boolean, taskWide: Boolean = false) = publish("received",
        copy(if (!approved) "declined" else if (taskWide) "approved_task" else "approved"), sourceEventId)

    companion object {
        val KINDS = setOf("received", "plan_changed", "progress", "result", "blocked", "correction")

        /** 拒绝类选项:整个选项就是「这次不用」「取消」「不允许」「暂不」一类(带「先不…」「不用…了」也算)。 */
        private val DECLINE_OPTION = Regex("^(?:这次不用|不用|先不用?|暂不|暂时不用?|取消|不允许|不同意|拒绝|算了|跳过|以后再说|下次再说|不需要|不要)(?:了|吧|啦)?(?:[，,。.!！\\s]+(?:这次|先|暂时)?(?:不用|不做|不弄|算了|以后再说)?.*)?$")

        fun declines(option: String): Boolean = DECLINE_OPTION.matches(option.trim())
        private fun copy(name: String, vararg vars: Pair<String, Any?>) =
            Prompts.fill(Prompts.read("body/$name.md"), vars.toMap())
    }
}
