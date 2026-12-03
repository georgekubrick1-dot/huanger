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
        val id = UUID.nameUUIDFromBytes("$conversationId\u0000$runId\u0000$eventKey\u0000$kind".toByteArray(Charsets.UTF_8)).toString()
        messages[id]?.let { return it }
        val event = RunEvent.BodyMessage(clock(), id, ++sequence, conversationId, runId, kind,
            Redactor.text(text.trim()), sourceEventId, correctionOf)
        messages[id] = event
        sink?.event(event)
        return event
    }

    /**
     * 选了预设选项([option])时的回执。选的是「这次不用 / 取消 / 不允许」一类拒绝时,不说「继续核对处理、还没执行完成」,
     * 只说这一步不做了(0.7.2.10 回归 7602 1a:回执说还没执行完成,紧接着模型就收尾了,前后矛盾)。
     */
    fun received(sourceEventId: String, text: String, option: Boolean = false) = publish("received",
        copy(when {
            !option -> "received"
            declines(text) -> "option_declined"
            else -> "option"
        }, "text" to Redactor.text(text)), sourceEventId)

    /** 回答原话不复述;[sensitive](问的是密码、验证码一类)时回执说明不复述,否则是中性的「收到你的回答」。 */
    fun privateAnswer(sourceEventId: String, sensitive: Boolean = false) =
        publish("received", copy(if (sensitive) "sensitive_answer" else "private_answer"), sourceEventId)

    fun confirmation(sourceEventId: String, approved: Boolean) = publish("received",
        copy(if (approved) "approved" else "declined"), sourceEventId)

    companion object {
        val KINDS = setOf("received", "plan_changed", "progress", "result", "blocked", "correction")

        /** 拒绝类选项:整个选项就是「这次不用」「取消」「不允许」「暂不」一类(带「先不…」「不用…了」也算)。 */
        private val DECLINE_OPTION = Regex("^(?:这次不用|不用|先不用?|暂不|暂时不用?|取消|不允许|不同意|拒绝|算了|跳过|以后再说|下次再说|不需要|不要)(?:了|吧|啦)?(?:[，,。.!！\\s]+(?:这次|先|暂时)?(?:不用|不做|不弄|算了|以后再说)?.*)?$")

        internal fun declines(option: String): Boolean = DECLINE_OPTION.matches(option.trim())
        private fun copy(name: String, vararg vars: Pair<String, Any?>) =
            Prompts.fill(Prompts.read("body/$name.md"), vars.toMap())
    }
}
