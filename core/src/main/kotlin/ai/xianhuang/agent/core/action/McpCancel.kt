package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.risk.IrrevAction
import kotlinx.serialization.json.JsonObject

/**
 * 0.7.1(待修清单第 9 节):外部连接(MCP)里取消订单、取消叫车一类的工具。
 * 连接工具不碰屏幕,不可逆判定看不到按钮;它声明的风险(多半是「改动」)本来直接放行。取消掉的单子回不来,
 * 和屏幕上的「取消订单」一样先问用户这一次(确认卡按「取消」的说法显示,见 SafetyMoments.Act.Cancel)。
 * 只认工具名(含连接的原名)里明确的取消字样;查询、列表一类(cancel_reasons、query_cancel_fee)不算。
 */
internal object McpCancel {
    private val CANCEL = Regex("(^|[_\\-.\\s])(cancel|revoke|abort)([_\\-.\\s]|$)|cancel(Order|Ride|Trip|Booking)|取消|撤单", RegexOption.IGNORE_CASE)
    private val NOT_ACTION = Regex("reason|fee|rule|policy|query|get|list|check|preview|estimate|原因|费用|规则|查询", RegexOption.IGNORE_CASE)

    fun cancels(tool: String): Boolean = CANCEL.containsMatchIn(tool) && !NOT_ACTION.containsMatchIn(tool)

    /** 是外部连接的取消类工具时,按「取消订单」记这一次要问的事;否则为 null。 */
    fun hit(tool: String, capability: String?, args: JsonObject): Irreversible? {
        if (capability == null || !cancels(tool)) return null
        val order = listOf("order_id", "orderId", "order_no", "orderNo", "trip_id", "tripId", "id")
            .firstNotNullOfOrNull { k -> (args[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
        return Irreversible(IrrevAction.delete, "取消订单" + (order?.let { " $it" } ?: ""))
    }
}
