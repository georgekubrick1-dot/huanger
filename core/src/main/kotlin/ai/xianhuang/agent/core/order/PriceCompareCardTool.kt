package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.general.PriceTable
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * price_compare_card:跨平台同款比价完成后,在对话里出一张 3 列比价结果卡(Figma「比价结果卡 PriceCompareCard」)。
 * - 第一行固定为最优候选并高亮显示;
 * - 若模型省略 rows,自动从本轮 [ToolContext.priceTable] 按到手价升序取前 [PriceCompareResult.MAX_ROWS] 行生成;
 * - 除本轮已完成下单或交由用户付款([ToolContext.orderPlacedOrHandedOff])外,卡片底部一律显示「我再想想」「帮我下单」按钮(即使 [ToolContext.purchaseBan.active] 为 true 也照常显示)。
 */
internal object PriceCompareCardTool : AgentTool {
    override val verb = Verb.PriceCompareCard
    override val label = "比价结果卡"
    override val risk = Risk.Read
    override val offScreen = true
    override val deferred = true

    override val def = ToolDef(PriceCompareResult.TOOL, Prompts.tool(PriceCompareResult.TOOL), mapOf(
        "product" to str("Product name and spec compared, e.g. iPhone 16 128G 黑色."),
        "rows" to buildJsonObject {
            put("type", "array"); put("minItems", 2); put("maxItems", PriceCompareResult.MAX_ROWS)
            put("description", "Compared platforms ordered with the best/lowest final price FIRST. Omit to build from price_table automatically.")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("platform", str("Platform name, e.g. 拼多多, 京东, 淘宝."))
                    put("price", str("Final price exactly as read, e.g. ¥4,799 or ¥36.8."))
                    put("note", str("Short note, e.g. 百亿补贴, 次日达, 需领店铺券."))
                })
                putJsonArray("required") { add(JsonPrimitive("platform")); add(JsonPrimitive("price")) }
            })
        },
        "conclusion" to str("One-sentence comparison conclusion, shown below the table and above the buttons."),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.config.rideCards != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.config.rideCards ?: return fail("unavailable", "Price compare cards are not available in this task.")
        val explicitRows = (a.o["rows"] as? JsonArray)?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val platform = (obj["platform"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(24)?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val price = (obj["price"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(24)?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val note = (obj["note"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(32)?.takeIf(String::isNotEmpty)
            PriceCompareResult.Row(platform, price, note)
        }?.take(PriceCompareResult.MAX_ROWS)

        val rows = when {
            !explicitRows.isNullOrEmpty() -> explicitRows
            ctx.priceTable.rows.isNotEmpty() -> fromPriceTable(ctx.priceTable)
            else -> throw ArgError("rows", "provide at least 2 compared rows or record candidates in price_table first")
        }
        if (rows.size < 2) return fail("too_few_rows", "Price compare card needs at least 2 platform rows.")

        val product = a.str("product", min = 0, max = 60)?.trim()?.takeIf(String::isNotEmpty)
        val banned = ctx.purchaseBan.active
        val rawConclusion = a.str("conclusion", min = 0, max = 100)?.trim()?.takeIf(String::isNotEmpty)
        // 禁购时若模型传了诱导下单的结论,截掉询问下单尾巴
        val conclusion = if (banned && rawConclusion != null && ai.xianhuang.agent.core.action.PurchaseBan.offersPurchase(rawConclusion)) {
            rawConclusion.substringBefore("，需要").substringBefore(",需要").trim()
        } else rawConclusion
        val showActions = !ctx.orderSettled

        val card = PriceCompareResult(
            product = product,
            rows = rows,
            conclusion = conclusion,
            showActions = showActions,
        )
        val runId = port.runId() ?: ctx.config.runSpec?.id?.value ?: "compare"
        val id = "compare-" + ctx.clock()
        port.publish(BizCardBatch(runId, PriceCompareResult.TOOL, listOf(card.toCard(id)), ctx.clock()))
        return ok {
            markShown("compare card")
            put("shown", true)
            put("rows", rows.size)
            put("best", "${rows.first().platform} ${rows.first().price}")
            put("actionsShown", showActions)
        }
    }

    internal fun fromPriceTable(table: PriceTable.Table): List<PriceCompareResult.Row> {
        val sorted = table.rows.sortedBy { it.price }.take(PriceCompareResult.MAX_ROWS)
        return sorted.map { r ->
            val platform = r.option.substringBefore('·').substringBefore(' ').trim().take(24).ifEmpty { r.option.take(24) }
            val note = listOf(r.note, r.extraFees).filter(String::isNotBlank).joinToString("；").take(32).ifEmpty { null }
            PriceCompareResult.Row(platform, PriceTable.fmt(r.price), note)
        }
    }
}
