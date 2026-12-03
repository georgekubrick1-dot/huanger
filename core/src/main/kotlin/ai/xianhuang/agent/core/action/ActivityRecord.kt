package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 从真实执行结果生成活动,避免由模型的进度文字猜测做了什么。 */
internal object ActivityRecord {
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
        val failed = content["ok"] == JsonPrimitive(false)
        val effect = if (failed) {
            (content["error"] as? JsonPrimitive)?.contentOrNull ?: "failed"
        } else {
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
