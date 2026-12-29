package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.OutwardLast
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.StatusRead
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.uistate.Rebound
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.interfaces
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 编号过期、什么也没做成的一步,目标还在此刻的屏上而且认得准(见 [ai.xianhuang.agent.core.uistate.RefRebind])就照它重做一次,
 * 不退给模型重新读屏。单步([AgentLoopToolStep])和一批里的步子([BatchRunner])共用;重做由调用方再走一遍完整的执行入口,
 * 确认、付款、先问用户等关卡按此刻那一屏重新判。
 */
internal class RefRetry(private val tools: ToolDispatcher, private val event: (RunEvent) -> Unit = {}, private val now: () -> Long = System::currentTimeMillis) {
    fun expired(content: JsonObject): Boolean = content["error"] == JsonPrimitive(EXPIRED) && !StatusRead.executed(content)

    /** 过期的那次调用换成此刻屏上同一个控件的参数;认不出、参数读不出为 null,照旧过期。只读屏,不做动作。 */
    suspend fun rebind(tool: String, argsJson: String, pinned: Map<String, ScreenSnapshot> = emptyMap()): Rebound? {
        val args = runCatching { Json.parseToJsonElement(argsJson.ifBlank { "{}" }) as? JsonObject }.getOrNull() ?: return null
        val r = tools.interfaces.rebind(tools.declared(tool), args, pinned) ?: return null
        // 名字换了的控件,此刻写的是下单、付款、发送、删除这类:模型要点的不是这个,不替它点
        if (r.renamed && OutwardLast.hit(tools, tool, r.args) != null) return null
        event(RunEvent.State(now(), EVENT, RunEvent.clip("$tool ${(args["ref"] as? JsonPrimitive)?.content} -> ${r.element.ref}${if (r.renamed) " renamed" else ""} ${r.element.name.take(NAME_MAX)}")))
        return r
    }

    /** 重做的结果里说明落在哪个控件上;[Rebound.renamed] 时带上它此刻的名字。没做成的不加。 */
    fun noted(content: JsonObject, r: Rebound): JsonObject =
        if (!StatusRead.executed(content)) content
        else JsonObject(content + ("relocated" to JsonPrimitive(true)) + (if (r.renamed) mapOf("relocatedTo" to JsonPrimitive(r.element.name.take(NAME_MAX))) else emptyMap()))

    companion object {
        const val EXPIRED = "ref_expired"
        const val EVENT = "ref_rebound"
        private const val NAME_MAX = 80
    }
}
