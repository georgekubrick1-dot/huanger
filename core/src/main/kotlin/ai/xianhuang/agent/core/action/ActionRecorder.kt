package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.record.StepTiming
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ai.xianhuang.agent.core.tool.Verb

/**
 * 动作的运行记录:工具结果、确认关卡、画面。截图编号在这里统一发(循环自己存的画面也从这里取号)。
 * 记录失败不影响任务。[saveScreen] 为 null 时子步画面不存(编号也不发)。
 */
class ActionRecorder(
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val saveScreen: ((Int, ByteArray) -> Unit)? = null,
) {
    private var shots = 0

    val savesScreens: Boolean get() = saveScreen != null

    fun now(): Long = clock()

    fun nextShot(): Int = ++shots

    fun event(e: RunEvent) {
        try {
            sink.event(e)
        } catch (x: CancellationException) {
            throw x
        } catch (x: Throwable) {
            // 记录失败不影响任务
        }
    }

    fun confirmation(hit: Irreversible, decision: String) =
        event(RunEvent.Confirmation(clock(), hit.action.name, RunEvent.clip(Redactor.text(hit.matched)), null, null, decision))

    /**
     * 最近一次改了状态的动作(界面上改东西、对外、不可逆,或沙箱里的写操作;报了失败、也没说界面变了的不算)执行之前证据账本的位置;
     * 之后没有重新读过,回答交出前要另请核查(见 AnswerReview)。还没有这样的动作为 null。
     */
    var lastChangeMark: Int? = null
        private set

    fun noteChange(ledgerMark: Int) { lastChangeMark = ledgerMark }

    /** 本任务里放行了几个对外或不可逆的动作(发送、提交、下单、删除……);回答交出前据此决定要不要请核查模型。 */
    var outwardActs = 0
        private set

    private val allowedActs = mutableListOf<RunEvent.Approval>()

    /** 本任务里放行了的对外、不可逆动作的审批记录(按先后);回答交出前据此核对有没有瞒下提交、取消(见 SubmitTruth)。 */
    val allowed: List<RunEvent.Approval> get() = synchronized(allowedActs) { allowedActs.toList() }

    fun approval(origin: Origin, tool: String, hit: Irreversible, risk: Risk, decision: String) {
        if (decision == "allowed" && risk.level.outward) outwardActs++
        val e = RunEvent.Approval(clock(), origin.step, origin.policy.source, tool, hit.action.name, RunEvent.clip(Redactor.text(hit.matched)),
            risk.level.name, risk.payment, decision)
        if (decision == "allowed") synchronized(allowedActs) { allowedActs += e }
        event(e)
    }

    /** 一次调用的结果;[content] 是交给模型(或调用方)的那份,[extra] 是只进运行记录的字段。 */
    fun result(
        step: Int, tool: String, verb: Verb?, content: JsonObject, extra: JsonObject, changed: Boolean?, shotId: Int?, durationMs: Long,
        source: String, callId: String, waitMs: Long = 0, timing: StepTiming? = null,
    ) {
        // 用户的回答照记(0721:用户原话、点了什么都要在开发者记录里),只把形如验证码的数字遮掉([Redactor.evidence])
        val answer = (content["answer"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val shown = if (verb == Verb.AskUser && answer != null) JsonObject(content + ("answer" to JsonPrimitive(Redactor.evidence(answer)))) else content
        val recorded = Redactor.recorded(verb, shown).let { if (extra.isEmpty()) it else JsonObject(it + extra) }
        event(RunEvent.ToolResult(clock(), step, tool, RunEvent.clipResult(Redactor.text(recorded.toString())), changed, shotId, durationMs,
            waitMs = waitMs, source = source, callId = callId, timing = timing?.takeIf { it.any }))
    }

    /** 当场存一张子步画面,返回截图编号;不存画面时为 null。 */
    fun saveFrame(png: ByteArray): Int? {
        val save = saveScreen ?: return null
        val id = nextShot()
        try {
            save(id, png)
        } catch (x: CancellationException) {
            throw x
        } catch (x: Throwable) {
            // 同上
        }
        return id
    }

    private companion object {
        const val HIDDEN_ANSWER = "(用户的回答,不记录)"
    }
}
