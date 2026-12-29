package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 结果先核对、再交付。只授权这次核对中列出的实体；新读取或用户要求变化使许可失效。 */
internal class ResultHandoff {
    var required = false
    var ready = false
        private set
    private var entities = emptySet<Pair<String, String>>()

    /** 还没有交付许可时,不带调用的回复(或 end_not_done)被退回去先核对的次数(0.7.3.7 D2);交付许可后清零。 */
    var bounces = 0
        private set
    /** 用户插话以后还没做新的动作:这时的回复是在回应那句话(叫停、问别的),不再退回去核对(0.7.3.7 D2)。 */
    var userSpoke = false
    /** 没核对就放行了的原因([WAIVED_USER] / [WAIVED_BOUNCES] / [WAIVED_DRAFT]);没放行为 null。交出的回答据此标成没核对。 */
    var waived: String? = null
        private set

    /** 每次运行开头:关着,计数清零。 */
    fun reset() { required = false; invalidate(); bounces = 0; userSpoke = false; waived = null }

    /**
     * 这次不带调用的回复(或 end_not_done)要不要退回去先调 check_results(0.7.3.7 D2,R2-02:55 次运行被退回 414 次,
     * 用户说「别查了」后 126 秒才停)。不要求核对、没动过手、已有许可时不退回;用户插话后还没做新的动作时,
     * 或已经连着退回 [MAX_BOUNCES] 次,放行并在 [waived] 记下原因。要退回时计一次。
     */
    fun holdsAnswer(acted: Boolean): Boolean {
        if (!required || !acted || ready) return false
        if (userSpoke) { waived = WAIVED_USER; return false }
        if (bounces >= MAX_BOUNCES) { waived = WAIVED_BOUNCES; return false }
        bounces++
        return true
    }

    /** 收尾时没等到核对、交了先前的草稿:记下原因,交出的回答标成没核对。 */
    fun waive(why: String) { waived = why }

    /** 模型去做新的动作了:插话已经接上,之后的回答照常要核对。[deliversResults] 为假时许可失效(新读的东西还没核对)。 */
    fun acting(deliversResults: Boolean) {
        userSpoke = false
        if (!deliversResults) invalidate()
    }

    fun invalidate() { ready = false; entities = emptySet() }
    fun accept(results: JsonArray, complete: Boolean) {
        bounces = 0
        waived = null
        ready = true
        entities = if (complete) results.mapNotNull { result ->
            val o = result as? JsonObject ?: return@mapNotNull null
            val type = (o["entityType"] as? JsonPrimitive)?.contentOrNull
            val id = (o["entityId"] as? JsonPrimitive)?.contentOrNull
            if (type.isNullOrBlank() || id.isNullOrBlank()) null else type to id
        }.toSet() else emptySet()
    }
    fun includesEntity(type: String, id: String): Boolean = !required || (ready && type to id in entities)

    companion object {
        const val NAME = "check_results"
        /** 连着退回几次以后放行(0.7.3.7 D2)。 */
        const val MAX_BOUNCES = 2
        /** 放行原因:用户插话后直接回话。 */
        const val WAIVED_USER = "user_spoke"
        /** 放行原因:连着退回到了上限。 */
        const val WAIVED_BOUNCES = "bounces"
        /** 放行原因:收尾时交了先前被退回的草稿。 */
        const val WAIVED_DRAFT = "closeout_draft"

        /**
         * 只有会向用户推荐闲晃业务实体(路线、店铺、景区、酒店、团购卡片)的任务才先核对结果再交付。
         * 打车、外卖下单、比价、设置、查信息这类任务不要求 check_results,也不给这件工具和 results_* 提醒。
         * 判定只看两样结构化信号,不按原话关键词猜:开局选中的场景技能([RECOMMEND_SKILLS]),
         * 或模型实际调用的推荐类业务工具([RECOMMEND_TOOLS],biz_batch 里的子调用也算)。
         */
        val RECOMMEND_SKILLS = setOf("local-route", "trip-plan", "blogger-food")

        /**
         * 产出可推荐实体的业务工具:地点/景区/酒店/精选/广场路线的搜索,出行信息确认和路线保存。
         * 买东西(biz_union_search)、看详情、发布、下单记账、退款不在内:那是办事或查信息,不是挑推荐。
         */
        val RECOMMEND_TOOLS = setOf(
            "biz_shops_search", "biz_scenic_search", "biz_hotels_search", "biz_shops_curation",
            "biz_routes_search", "biz_route_match", "biz_route_brief", "biz_route_save",
        )
        private const val BATCH = "biz_batch"

        fun recommendsBySkills(skills: Collection<String>): Boolean = skills.any { it in RECOMMEND_SKILLS }

        /** 这次调用会不会产出要推荐给用户的业务实体([name] 是工具名,[argsJson] 用来看 biz_batch 的子调用)。 */
        fun recommends(name: String, argsJson: String): Boolean {
            if (name in RECOMMEND_TOOLS) return true
            if (name != BATCH) return false
            val calls = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(argsJson) }.getOrNull()
                .let { (it as? JsonObject)?.get("calls") as? JsonArray }.orEmpty()
            return calls.any { c -> ((c as? JsonObject)?.get("tool") as? JsonPrimitive)?.contentOrNull in RECOMMEND_TOOLS }
        }

        fun spec() = ToolSpec(NAME, Prompts.tool(NAME), buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("results", buildJsonObject {
                    put("type", "array"); put("maxItems", 20)
                    put("description", "One entry per selected candidate or completed operation.")
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {
                            listOf(
                                "entityType" to "For a business recommendation: the entityType from the search result.",
                                "entityId" to "For a business recommendation: the entityId from the search result.",
                                "facts" to "The facts that support this entry, quoting the tool result, and any requirement it does not meet.",
                            ).forEach { (key, d) ->
                                put(key, buildJsonObject { put("type", "string"); put("description", d) })
                            }
                        })
                        put("required", JsonArray(listOf(JsonPrimitive("facts"))))
                        put("additionalProperties", false)
                    })
                })
                put("gap", buildJsonObject { put("type", "string"); put("description", "Required with status partial: what is missing and why.") })
                put("status", buildJsonObject { put("type", "string"); put("description", "ready = everything asked for is covered; partial = only part is, then gap is required."); put("enum", JsonArray(listOf("ready", "partial").map(::JsonPrimitive))) })
            })
            put("required", JsonArray(listOf("results", "status").map(::JsonPrimitive)))
            put("additionalProperties", false)
        }.toString())
    }
}
