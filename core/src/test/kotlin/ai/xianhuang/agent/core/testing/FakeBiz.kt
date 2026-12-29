package ai.xianhuang.agent.core.testing

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.biz.BizCallMeta
import ai.xianhuang.agent.core.cap.biz.BizManifest
import ai.xianhuang.agent.core.cap.biz.BizToolItem
import ai.xianhuang.agent.core.cap.biz.BizToolPort
import ai.xianhuang.agent.core.cap.biz.BizToolResult
import ai.xianhuang.agent.core.cap.biz.BizTools
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** 只有一个店铺搜索的假业务后端:测「推荐闲晃业务实体」这类任务(结果先核对再交付)用。 */
object FakeBiz {
    const val SHOPS_SEARCH = "biz_shops_search"
    private val manifest = BizManifest(1, listOf(BizToolItem(SHOPS_SEARCH, group = "biz_place", entry = true, entrySummary = "Find shops",
        description = "Search shops.", parameters = Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"}}}""").jsonObject)))
    private val shops = Json.parseToJsonElement(
        """{"items":[{"entityType":"shop","entityId":"S1","title":"楼外楼","pageTarget":null,"avgPrice":99}]}""").jsonObject

    private val port = object : BizToolPort {
        override suspend fun invoke(name: String, args: JsonObject, meta: BizCallMeta): BizToolResult = BizToolResult.Ok(shops, 1)
        override suspend fun batch(calls: List<Pair<String, JsonObject>>, meta: BizCallMeta) = calls.map { BizToolResult.Ok(shops, 1) as BizToolResult }
        override suspend fun confirm(confirmationId: String, meta: BizCallMeta): BizToolResult = BizToolResult.Ok(JsonObject(emptyMap()), 1)
    }

    fun dispatcher(memory: MemoryStore? = null, utterances: UserUtterances? = null): ToolDispatcher =
        toolDispatcher(FakeScreen(), memory = memory, utterances = utterances, bizTools = BizTools(port, { manifest }, { true }))
}
