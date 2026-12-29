package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.action.ActionRisk
import ai.xianhuang.agent.core.biz.BizCardItem
import ai.xianhuang.agent.core.biz.BizCardMarkers
import ai.xianhuang.agent.core.biz.BizCardRules
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import ai.xianhuang.agent.core.action.Risk as ApprovalRisk

/**
 * 把要推荐给用户的业务条目展示成卡片(docs/dev/chat-biz-cards.md 第四节第 2 条):业务工具的结果不再自动出卡,
 * 模型挑出回答里真正推荐的那几条,按顺序传 `{entityType, entityId}`;卡片内容只从本次运行的缓存([BizRun.cached])取,
 * 是工具原样返回的数据。没查过的、白名单外的、重复的跳过并告诉模型;全部无效时失败。本地工具,不进后端清单,不折叠。
 * 每张卡给一个这一轮里的编号,返回占位 `[card:N]`([BizCardMarkers]):模型写在回答里提到它的那句后面,界面在那里插卡。
 */
internal class BizShowCardsTool(private val tools: () -> Map<String, RemoteBizTool>) : AgentTool {
    override val def = ToolDef(NAME, Prompts.tool(NAME, "max" to BizCardRules.MAX), mapOf(
        "items" to buildJsonObject {
            put("type", "array"); put("maxItems", BizCardRules.MAX); put("minItems", 1)
            put("description", "The results you recommend, in the order of your answer.")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("entityType", buildJsonObject { put("type", "string"); put("description", "entityType from a biz_… result") })
                    put("entityId", buildJsonObject { put("type", "string"); put("description", "entityId from the same result") })
                })
                putJsonArray("required") { add(JsonPrimitive("entityType")); add(JsonPrimitive("entityId")) }
            })
        },
    ), listOf("items"))
    override val verb = Verb.Interact
    override val capability: String = BizCapabilities.BATCH_GROUP
    override val label: String = LABEL
    override val offScreen = true
    override val risk = Risk.Read
    override val deliversResults = true
    override val approvalRisk = ApprovalRisk(ActionRisk.Read)

    override fun available(ctx: ToolContext): Boolean = ctx[BIZ_RUN] != null && tools().values.any { it.available(ctx) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val run = ctx[BIZ_RUN] ?: return failure("unavailable", "Business tools are not available in this task.", false)
        val list = (a.o["items"] as? JsonArray).orEmpty()
        if (list.isEmpty() || list.size > BizCardRules.MAX) return failure("invalid_arguments", "items must have 1 to ${BizCardRules.MAX} entries.", true)
        val shown = mutableListOf<BizCardItem>()
        val invalid = mutableListOf<JsonObject>()
        val keys = mutableSetOf<String>()
        list.forEachIndexed { i, el ->
            val o = el as? JsonObject
            val type = (o?.get("entityType") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val id = (o?.get("entityId") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val hit = if (type.isNotEmpty() && id.isNotEmpty()) run.cached(type, id) else null
            val reason = when {
                type.isEmpty() || id.isEmpty() -> "entityType and entityId are required"
                type !in BizCardRules.TYPES -> "$type cannot be shown as a card; only ${BizCardRules.TYPES.joinToString(", ")}"
                !keys.add("$type:$id") -> "duplicate; shown once"
                hit == null -> "not found in this task's biz_… results; use an entityType and entityId a tool returned"
                else -> { shown += hit; null }
            }
            if (reason != null) invalid += buildJsonObject { put("index", i); put("entityType", type); put("entityId", id); put("reason", reason) }
        }
        if (shown.isEmpty()) return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "no_valid_items")
            put("message", "No card was shown: none of the items came from this task's biz_… results.")
            put("invalid", JsonArray(invalid)); put("recoverable", true)
        })
        // 团购券跟着它的店铺走:店铺核对过,它的团购就算核对过(核对只列店铺,团购是保存路线时附带的)
        fun checked(c: BizCardItem) = ctx.resultHandoff.includesEntity(c.entityType, c.entityId) ||
            c.entityType == BizCardRules.DEAL && run.shopOfDeal(c.entityId)?.let { s ->
                ctx.resultHandoff.includesEntity("shop", s) || shown.any { it.entityType == "shop" && it.entityId == s }
            } == true
        if (shown.any { !checked(it) }) {
            return failure("results_not_checked", ai.xianhuang.agent.core.prompt.Feedback["results_required"], true)
        }
        val added = withAutoCards(run, shown)
        val numbered = run.numbered(added)
        run.show(numbered)
        val auto = numbered.filter { it.extra[BizCardRules.AUTO] == "1" }
        return ToolExecution(buildJsonObject {
            put("ok", true); markShown("${numbered.size} cards"); put("shown", numbered.size)
            putJsonArray("cards") { numbered.forEach { c -> add(buildJsonObject {
                put("entityType", c.entityType); put("entityId", c.entityId); put("title", c.title)
                put("marker", BizCardMarkers.of(c.extra[BizCardRules.MARKER]!!.toInt()))
                if (c.extra[BizCardRules.AUTO] == "1") put("added", true)
            }) } }
            if (invalid.isNotEmpty()) put("invalid", JsonArray(invalid))
            put("message", "In your answer, put each card's marker on its own line right after the sentence that introduces that result; " +
                "the card is shown there. Do not mention the cards or where they are. Do not show them again this turn." +
                if (auto.isEmpty()) "" else " Cards marked added were attached for you (the route you saved, the group-buying deal of a shop stop): " +
                    "put a deal's marker right after its shop's marker, and the route's marker after your summary of the whole route.")
        })
    }

    /**
     * 模型漏掉的卡自动补上(2026-11-14 真机:存了草稿却只展示各站,团购只写在文字里):
     * - 本轮 biz_route_save 存过的路线没带上:补在最前面;
     * - 展示的店铺在路线站点团购(stopDeals)里有团购、而模型没带它的任何一张:补第一张(后端排好的)在店铺后面。
     * 补的卡 `extra[auto]=1`;回答没引用它时界面接在最后,不会丢。总数不超过 [BizCardRules.MAX] 的两倍。
     */
    private fun withAutoCards(run: BizRun, shown: List<BizCardItem>): List<BizCardItem> {
        fun BizCardItem.auto() = copy(extra = extra + (BizCardRules.AUTO to "1"))
        val out = mutableListOf<BizCardItem>()
        val has = shown.mapTo(mutableSetOf()) { it.entityType to it.entityId }
        run.savedRoute?.takeIf { ("route" to it) !in has }?.let { run.cached("route", it) }?.let { out += it.auto(); has += "route" to it.entityId }
        shown.forEach { c ->
            out += c
            if (c.entityType != "shop") return@forEach
            val deals = run.dealsOfShop(c.entityId)
            if (deals.isEmpty() || deals.any { ("deal" to it) in has }) return@forEach
            deals.firstNotNullOfOrNull { run.cached(BizCardRules.DEAL, it) }?.let { out += it.auto(); has += "deal" to it.entityId }
        }
        return out.take(BizCardRules.MAX * 2)
    }

    companion object {
        const val NAME = BizCardRules.SHOW_TOOL
        const val LABEL = "展示推荐"
    }
}
