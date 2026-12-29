package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.agent.StopKind
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 「用没用回放 × 办没办成」按 App 上报(0.7.3.7 K5 第 ③ 条,`POST /v1/huanger/replay/usage`
 * 「给线程 F 的上报格式」)。一个任务一份:这次任务涉及的每个 App 一行(App 内置知识条目名,没有条目的并成 [OTHER],
 * 从不报包名)、这个 App 上回放用没用上、停在第几步、花了多久,和整个任务的结局。只读运行记录,不读原话、屏幕文字。
 *
 * 服务端在 page-rules 的 `replay.report` 声明收(caps 带 `replay2`),而且 `loopRules.report` 开着才发。
 */
object ReplayStats {
    const val VERSION = 1
    const val PATH = "/replay/usage"
    const val MAX_APPS = 8
    const val MAX_MS = 600_000L
    /** 结局还没判完时最多等这么久(之后按 unknown 报)。 */
    const val SETTLE_LIMIT_MS = 120_000L
    /** 等判完时隔多久再看一次运行记录。 */
    const val SETTLE_POLL_MS = 5_000L
    const val OTHER = "other"

    /** 开始回放一条路线时记的事件(RouteReplay 记):detail 是「路线 id 包名,包名…」。只为统计按 App 归属,不进别的判定。 */
    const val ROUTE_EVENT = "replay_route"

    /** 结局取值(和 P1 的结局记法一致,见 B.md 的表);absence 只在服务端下发 `loopRules.absence` 时报(0.7.3.8)。 */
    val OUTCOMES = listOf("done", "partial", "not_done", "blocked", "dropped", "unverified", "unknown", "cancelled", LoopRuleStats.ABSENCE)

    fun routeEvent(atMs: Long, routeId: String, packages: List<String>) =
        RunEvent.State(atMs, ROUTE_EVENT, RunEvent.clip("$routeId ${packages.joinToString(",")}"))

    private val json = Json { ignoreUnknownKeys = true }

    /** 可以报了:任务结束了,而且要判的结局判完了(失败、取消的不判)。 */
    fun ready(events: List<RunEvent>): Boolean {
        val end = events.lastOrNull { it is RunEvent.TaskEnded } as RunEvent.TaskEnded? ?: return false
        if (end.outcome !in ANSWERED || StopKind.ofWire(end.stop) != null) return true
        return events.any { it is RunEvent.OutcomeJudged }
    }

    private val ANSWERED = setOf("succeeded", "unverified")

    /**
     * 这次任务的结局(见 [OUTCOMES]);还没结束为 unknown。[absence] 为 true(服务端下发了 `loopRules.absence`)时
     * 判办成、不可学原因是如实答没有的报 absence([LoopRuleStats.answeredAbsence]),否则照旧报 done。
     */
    fun outcome(events: List<RunEvent>, absence: Boolean = false): String {
        val end = events.lastOrNull { it is RunEvent.TaskEnded } as RunEvent.TaskEnded? ?: return "unknown"
        val stop = StopKind.ofWire(end.stop)
        return when {
            end.outcome == "cancelled" -> "cancelled"
            stop == StopKind.UserDropped -> "dropped"
            stop != null -> "blocked"
            end.outcome !in ANSWERED -> "not_done"
            else -> when (RunOutcome.recorded(events)) {
                RunOutcome.Done -> if (absence && LoopRuleStats.answeredAbsence(events)) LoopRuleStats.ABSENCE else "done"
                RunOutcome.Partial -> "partial"
                RunOutcome.NotPossible -> "not_done"
                RunOutcome.Unverified -> "unverified"
                RunOutcome.Unknown, null -> "unknown"
            }
        }
    }

    /** 一个 App 上的回放:[replay] 是 full / partial / miss / none(同 [ReplayUse])。 */
    data class AppRow(val key: String, val replay: String, val at: Int, val total: Int, val ms: Long)

    /** 按 App 的行(最多 [MAX_APPS] 行,按 key 去重,回放过的在前)。[appOf] 按包名给内置 App 知识条目名。 */
    fun rows(events: List<RunEvent>, appOf: (String) -> String?): List<AppRow> {
        fun key(pkg: String) = runCatching { appOf(pkg) }.getOrNull()?.takeIf(UsageStats::isKey) ?: OTHER
        val looked = events.any { it is RunEvent.State && it.name == ReplayUse.EVENT }
        val replayed = LinkedHashMap<String, AppRow>()
        val routes = events.filterIsInstance<RunEvent.State>().filter { it.name == ROUTE_EVENT }
            .mapNotNull { e -> e.detail.trim().split(' ', limit = 2).takeIf { it.size == 2 }?.let { Triple(it[0], it[1].split(',').filter(String::isNotBlank), e.atMs) } }
        val steps = events.filterIsInstance<RunEvent.Replay>().groupBy { it.routeId }
        for ((routeId, pkgs, startMs) in routes) {
            val mine = steps[routeId].orEmpty().filter { it.atMs >= startMs }
            val total = mine.maxOfOrNull { it.total } ?: 0
            val at = mine.filter { it.matched }.maxOfOrNull { it.step } ?: 0
            val full = mine.isNotEmpty() && mine.none { !it.matched } && at >= total
            val ms = ((mine.maxOfOrNull { it.atMs } ?: startMs) - startMs).coerceIn(0, MAX_MS)
            val row = AppRow("", if (full) ReplayUse.FULL else ReplayUse.PARTIAL, if (full) total else at, total, ms)
            for (k in pkgs.map(::key).distinct()) {
                // 同一个 App 回放了几条(分段):步数、时间相加,有一条没走完就是 partial
                replayed[k] = replayed[k]?.let { o ->
                    o.copy(replay = if (o.replay == ReplayUse.FULL && row.replay == ReplayUse.FULL) ReplayUse.FULL else ReplayUse.PARTIAL,
                        at = o.at + row.at, total = o.total + row.total, ms = (o.ms + row.ms).coerceAtMost(MAX_MS))
                } ?: row.copy(key = k)
            }
        }
        val acted = LinkedHashSet<String>()
        for (e in events) if (e is RunEvent.ToolResult) actedApp(e)?.let { acted += key(it) }
        val rest = (acted - replayed.keys).map { AppRow(it, if (looked) ReplayUse.MISS else ReplayUse.NONE, 0, 0, 0) }
        return (replayed.values + rest).take(MAX_APPS)
    }

    /** 这一下动作落在的 App:工具结果里的 actionApp,打开 App 的打开成功的那个包(弹了选择器的不算)。 */
    private fun actedApp(e: RunEvent.ToolResult): String? {
        if (!e.resultJson.contains("actionApp") && !e.resultJson.contains("opened")) return null
        val o = runCatching { json.parseToJsonElement(e.resultJson) as? JsonObject }.getOrNull() ?: return null
        if (!ai.xianhuang.agent.core.tool.StatusRead.recordedOk(o)) return null
        (o["actionApp"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        val opened = o["opened"] as? JsonObject ?: return null
        if (opened["picker"] == JsonPrimitive(true) || opened["needsUser"] == JsonPrimitive(true)) return null
        return (opened["package"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    /** 请求体;没有可报的(没动过 App、也没回放)为 null。结局不报 absence(服务端没下发 `loopRules.absence` 时)。 */
    fun body(events: List<RunEvent>, brand: String, appVersion: Long, appOf: (String) -> String?): JsonObject? =
        body(events, brand, appVersion, absence = false, appOf)

    /** 同上;[absence] 见 [outcome]。 */
    fun body(events: List<RunEvent>, brand: String, appVersion: Long, absence: Boolean, appOf: (String) -> String?): JsonObject? {
        if (events.none { it is RunEvent.TaskEnded }) return null
        val rows = rows(events, appOf)
        if (rows.isEmpty()) return null
        return JsonObject(mapOf(
            "v" to JsonPrimitive(VERSION),
            "brand" to JsonPrimitive(brand.take(64)),
            "appVersion" to JsonPrimitive(appVersion),
            "outcome" to JsonPrimitive(outcome(events, absence)),
            "apps" to JsonArray(rows.map { r ->
                JsonObject(mapOf("key" to JsonPrimitive(r.key), "replay" to JsonPrimitive(r.replay), "at" to JsonPrimitive(r.at),
                    "total" to JsonPrimitive(r.total), "ms" to JsonPrimitive(r.ms)))
            }),
        ))
    }
}
