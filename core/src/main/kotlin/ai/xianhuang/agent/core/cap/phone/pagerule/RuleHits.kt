package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.record.EngineStats
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 一次任务里的规则命中,聚合成上报用的条目(0.7.2.2,`POST /v1/huanger/page-rules/hits`):
 * 清障规则点了几下、每条页面流以什么原因结束、路书回放断在第几步。
 * 只取编号和原因码:运行事件里跟在后面的按钮字、原因细节(冒号后面)一概不读进条目。
 */
data class RuleHit(val packageName: String, val versionCode: Long, val kind: String, val id: String, val reason: String, val count: Int) {
    fun toJson(): JsonObject = JsonObject(mapOf(
        "package" to JsonPrimitive(packageName), "versionCode" to JsonPrimitive(versionCode), "kind" to JsonPrimitive(kind),
        "id" to JsonPrimitive(id), "reason" to JsonPrimitive(reason), "count" to JsonPrimitive(count),
    ))

    companion object {
        const val MAX_ITEMS = 64
        const val REPLAY_MAX_STEP = 30
        /** 服务端认的页面流原因码(契约-下发与上报 4.4);别的一律报成 other。 */
        val FLOW_REASONS = setOf("stop", "need_slot", "page_unknown", "left_app", "no_step_for_page", "max_steps", "timeout",
            "read_failed", "target_not_unique", "guard", "action_error", "refused", "action_failed", "no_effect", "unexpected_page", "cancelled")
        /**
         * 引擎新增、服务端白名单还没加的原因码先报成哪个已有的码(比 other 多留一点信息);服务端加了就挪进 [FLOW_REASONS]。
         * `unexpected_page_after_link`(引擎开的直达链接落错页,0.7.2.2)在加白名单前按 `unexpected_page` 报。
         */
        val FLOW_FALLBACK = mapOf(RuleFlowRunner.BAD_LINK to "unexpected_page")
        private val id = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
        private val pkg = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        private val reason = Regex("""reason=([a-z_]+)""")

        /**
         * [flowPackage] / [rulePackage]:编号 → 所在 App 的包名(查不到、全局规则返回 null,这样的不报);
         * [routePackage]:回放的路线 → 它的主 App(只用来取包名,路线编号不上报);[versionOf]:包的已装版本号,读不到报 0。
         * [cancelled]:任务是用户停的——回放没走完又没有对不上的记录时不算断。最多 [MAX_ITEMS] 条,次数多的优先。
         */
        fun of(
            events: List<RunEvent>,
            flowPackage: (String) -> String?,
            rulePackage: (String) -> String?,
            routePackage: (String) -> String?,
            versionOf: (String) -> Long?,
            cancelled: Boolean = false,
        ): List<RuleHit> {
            val counts = LinkedHashMap<List<String>, Int>()
            fun add(p: String?, kind: String, ref: String, why: String) {
                if (p == null || !pkg.matches(p) || p.length > 120 || !id.matches(ref)) return
                val k = listOf(p, kind, ref, why)
                counts[k] = (counts[k] ?: 0) + 1
            }
            val replays = LinkedHashMap<String, MutableList<RunEvent.Replay>>()
            for (e in events) when (e) {
                is RunEvent.State -> {
                    val ref = e.detail.substringBefore(' ').trim()
                    when (e.name) {
                        EngineStats.CLEAR -> add(rulePackage(ref), "rule", ref, "hit")
                        EngineStats.FLOW_END -> add(flowPackage(ref), "flow", ref,
                            reason.find(e.detail)?.groupValues?.get(1)?.let { r -> r.takeIf { it in FLOW_REASONS } ?: FLOW_FALLBACK[r] } ?: "other")
                    }
                }
                is RunEvent.Replay -> replays.getOrPut(e.routeId) { mutableListOf() } += e
                else -> Unit
            }
            for ((route, steps) in replays) {
                val miss = steps.firstOrNull { !it.matched }
                val last = steps.filter { it.matched }.maxOfOrNull { it.step } ?: 0
                val total = steps.maxOf { it.total }
                val why = when {
                    miss != null -> "step_${miss.step.coerceIn(1, REPLAY_MAX_STEP)}"
                    last >= total -> "done"
                    cancelled -> continue
                    else -> "step_${(last + 1).coerceIn(1, REPLAY_MAX_STEP)}"
                }
                add(routePackage(route), "replay", "replay", why)
            }
            return counts.entries.sortedByDescending { it.value }.take(MAX_ITEMS).map { (k, n) ->
                RuleHit(k[0], versionOf(k[0])?.coerceAtLeast(0) ?: 0, k[1], k[2], k[3], n.coerceAtMost(1000))
            }
        }

        /** 上报请求体;只有格式版本、品牌和条目。 */
        fun body(brand: String, items: List<RuleHit>): JsonObject = JsonObject(mapOf(
            "v" to JsonPrimitive(1), "brand" to JsonPrimitive(brand.take(64)), "items" to JsonArray(items.map { it.toJson() }),
        ))
    }
}
