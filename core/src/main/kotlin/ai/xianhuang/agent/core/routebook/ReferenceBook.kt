package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.replay.RouteStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 一本路书:自己或别人分享(或录制)的一条点击路线,经服务器下发,只作参考交给主模型,不照着机械执行。
 * [task] 是把参数换成 `{1}`、`{2}` 之后的任务说法;[slots] 是参数个数。
 * [steps] 每一项是一步:字符串,或带 tool / argsJson(或 args)/ target / before / after 的对象
 * (本地路线 [RouteStep] 的样子,也就是服务器存的 route.steps,见 [SharedStep])。
 *
 * 一本路书是一个目标,下面可以有多条路径([paths],服务器已按步数从少到多排好)。参考时用步数最少的那条([best]),
 * [steps] 就是它的步骤,[pathId] 是它的编号(回报结局要带);老服务端没有路径时 [pathId] 为 null,步骤在书上。
 * [pioneer] 是发起人的打码昵称(服务器给的,可能没有)。
 */
data class ReferenceBook(
    val id: String,
    val task: String,
    val slots: Int,
    val packages: List<String>,
    val steps: JsonArray,
    val successRate: Double? = null,
    val contributors: Int = 0,
    val pathId: String? = null,
    val paths: List<Path> = emptyList(),
    val pioneer: String? = null,
    /** 参考的那条路径的视觉路书(route.visual,游戏这类读不到按钮的 App);没有或读不出为 null。 */
    val visual: VisualRoute? = null,
) {
    /** 一条路径:编号、步骤、被用次数和成功率、视觉路书。 */
    data class Path(val id: String, val steps: JsonArray, val uses: Int = 0, val successRate: Double? = null, val visual: VisualRoute? = null)

    /** 这本里有 [ids] 中的路径(0.7.2 执行卡片时这一段的 knowledgeRefs)。 */
    fun hasAny(ids: Collection<String>): Boolean = ids.isNotEmpty() && (pathId in ids || paths.any { it.id in ids })

    /**
     * 参考换成 [ids] 里的那条路径(卡片这一段实际走过的那条),不再按步数最少挑;这本里没有就原样返回。
     * [ids] 按先后为优先顺序。
     */
    fun preferring(ids: List<String>): ReferenceBook {
        val p = ids.firstNotNullOfOrNull { id -> paths.firstOrNull { it.id == id } } ?: return this
        if (p.id == pathId) return this
        return copy(steps = p.steps, pathId = p.id, successRate = p.successRate ?: successRate, visual = p.visual)
    }

    companion object {
        /** 服务器上不该用的路书状态(下发本来只给 published/degraded;待审核 review、候选、暂停、下线的都不用)。 */
        private val RETIRED = setOf("disabled", "retired", "rejected", "hidden", "paused", "offline", "review", "candidate")

        /**
         * 服务器下载结果(`{books:[{id,task,slots,packages,appVersions,steps,contributors,successRate,status}]}`)里的一本;
         * 缺字段、格式不对、状态已停用的返回 null。[slots] 可以是个数,也可以是参数名的数组。
         */
        fun parse(o: JsonObject): ReferenceBook? {
            val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val task = o.str("task")?.takeIf { it.isNotBlank() } ?: return null
            if (o.str("status")?.lowercase() in RETIRED) return null
            val slots = when (val s = o["slots"]) {
                is JsonArray -> s.size
                is JsonPrimitive -> s.intOrNull ?: return null
                null -> 0
                else -> return null
            }
            if (slots < 0) return null
            val packages = (o["packages"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()
            val contributors = (o["contributors"] as? JsonPrimitive)?.intOrNull ?: 0
            val pioneer = o.str("pioneer")?.takeIf { it.isNotBlank() }
            val paths = (o["paths"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::path) }.orEmpty()
            // 步数最少的那条;同样短的按成功率高的。服务器已排好,这里再排一次防万一
            val best = paths.sortedWith(compareBy<Path> { it.steps.size }.thenByDescending { it.successRate ?: 0.0 }).firstOrNull()
            if (best != null) {
                return ReferenceBook(id, task, slots, packages, best.steps, best.successRate ?: (o["successRate"] as? JsonPrimitive)?.doubleOrNull,
                    contributors.coerceAtLeast(0), pathId = best.id, paths = paths, pioneer = pioneer, visual = best.visual)
            }
            val steps = o["steps"] as? JsonArray ?: return null
            if (steps.isEmpty()) return null
            val rate = (o["successRate"] as? JsonPrimitive)?.doubleOrNull
            return ReferenceBook(id, task, slots, packages, steps, rate, contributors.coerceAtLeast(0), pioneer = pioneer,
                visual = visualOf(o, steps.size))
        }

        /** 一条路径:步骤在 route.steps(服务器存的形状)或直接在 steps 数组里;steps 是数字(只给步数)时不能参考,跳过。 */
        private fun path(o: JsonObject): Path? {
            val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val steps = ((o["route"] as? JsonObject)?.get("steps") as? JsonArray) ?: (o["steps"] as? JsonArray) ?: return null
            if (steps.isEmpty()) return null
            return Path(id, steps, (o["uses"] as? JsonPrimitive)?.intOrNull ?: 0, (o["successRate"] as? JsonPrimitive)?.doubleOrNull, visualOf(o, steps.size))
        }

        /** route.visual 或 visual;读不出、不合规矩的当没有(不影响路书本身)。 */
        private fun visualOf(o: JsonObject, steps: Int): VisualRoute? =
            VisualRules.parse((o["route"] as? JsonObject)?.get("visual") ?: o["visual"])?.takeIf { VisualRules.problem(it, steps) == null }

        /** 整份下载结果里的路书;读不出的那本跳过。 */
        fun parseAll(body: JsonObject): List<ReferenceBook> =
            (body["books"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::parse) }.orEmpty()

        /** 写回缓存用,和 [parse] 互逆。 */
        fun toJson(b: ReferenceBook): JsonObject = JsonObject(buildMap<String, JsonElement> {
            put("id", JsonPrimitive(b.id))
            put("task", JsonPrimitive(b.task))
            put("slots", JsonPrimitive(b.slots))
            put("packages", JsonArray(b.packages.map(::JsonPrimitive)))
            put("steps", b.steps)
            b.successRate?.let { put("successRate", JsonPrimitive(it)) }
            put("contributors", JsonPrimitive(b.contributors))
            b.pioneer?.let { put("pioneer", JsonPrimitive(it)) }
            if (b.paths.isEmpty()) b.visual?.let { put("visual", Json.parseToJsonElement(VisualRules.encode(it))) }
            if (b.paths.isNotEmpty()) put("paths", JsonArray(b.paths.map { p ->
                JsonObject(buildMap {
                    put("id", JsonPrimitive(p.id)); put("steps", p.steps); put("uses", JsonPrimitive(p.uses))
                    p.successRate?.let { put("successRate", JsonPrimitive(it)) }
                    p.visual?.let { put("visual", Json.parseToJsonElement(VisualRules.encode(it))) }
                })
            }))
        })

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}
