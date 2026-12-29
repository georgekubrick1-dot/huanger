package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.StatusRead
import ai.xianhuang.agent.core.tool.ToolStatus
import ai.xianhuang.agent.core.tool.ToolStatusKind
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 从真实执行结果生成活动,避免由模型的进度文字猜测做了什么。 */
internal object ActivityRecord {
    /** 活动记录的效果:派发了、还没核实(回看写「已执行,待确认」);部分做成(「部分完成」)。只在 f3.status_text=on 时出现。 */
    const val EFFECT_DISPATCHED = "dispatched"
    const val EFFECT_PARTIAL = "partial"
    private val controls = setOf(
        Verb.Wait, Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser,
        Verb.HandleObstacle, Verb.EndNotDone,
    )
    // 元素编号(ref)只对模型有意义,不当作给人看的对象
    private val targetKeys = listOf("package", "url", "path", "query")

    fun of(
        tools: ToolDispatcher, tool: String, args: JsonObject, exec: ToolExecution,
        step: Int, source: String, callId: String, atMs: Long, outward: Boolean = false, subject: String? = null,
        input: String? = null,
    ): RunEvent.Activity? {
        val verb = tools.verb(tool)
        if (verb in controls) return null
        // 读通知时筛的那段字(人名、会话名)不当作对象记下来
        val target = if (verb == Verb.NoticesRead) null else RunEvent.placeLabel(exec.place)
            ?: targetKeys.firstNotNullOfOrNull { (args[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        val content = exec.content
        // 入口工具只是被空参数调来展开一组:什么也没做,不给人看成一次失败的「查业务数据」
        if (content["error"] == JsonPrimitive(ToolDispatcher.ARGUMENTS_NEEDED)) return null
        val failed = StatusRead.isError(content)
        // on 档:派发了没核实写 dispatched(回看显示「已执行,待确认」)、部分写 partial,不写成失败也不写成生效
        val pending = if (failed || !StatusRead.on()) null else ToolStatus.of(content, tools.declaredRisk(tool) == Risk.Read).kind.let {
            when (it) { ToolStatusKind.Dispatched -> EFFECT_DISPATCHED; ToolStatusKind.Partial -> EFFECT_PARTIAL; else -> null }
        }
        val effect = if (failed) {
            (content["error"] as? JsonPrimitive)?.contentOrNull ?: "failed"
        } else if (pending != null && exec.changed != false) pending else {
            ((content["effect"] as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull
                ?: when (exec.changed) { true -> "changed"; false -> "unchanged"; null -> "completed" }
        }
        return RunEvent.Activity(
            atMs, step, if (tools.declaredRisk(tool) == Risk.Read) "observe" else "act",
            tool, target?.let { RunEvent.clip(Redactor.text(it)) }, effect,
            exec.observations.map { it.id }.filter { it > 0 }.distinct(), source, callId,
            exec.observations.lastOrNull { !it.title.isNullOrBlank() }?.title?.let { RunEvent.clip(Redactor.text(it)) },
            failed, outward, subject?.let { RunEvent.clip(Redactor.text(it)) },
            // 输入的字:端口明确说不是密码框、而且输进去了才记(密码框读不回、也不该写)
            input?.takeIf { !failed && content["secret"] == JsonPrimitive(false) }?.let { ai.xianhuang.agent.core.uistate.tools.ShownInput.clip(Redactor.text(it)) },
        )
    }
}
