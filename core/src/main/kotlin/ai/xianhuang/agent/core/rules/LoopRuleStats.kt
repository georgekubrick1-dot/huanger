package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 「被判放弃后用户紧接着重发同一件事」(遥测 retryAfterAbandon):上一轮用户的话被判成放弃(回答就是 user_abandoned 那句),
 * 10 分钟内这一句又和被放弃的那件事说的是同一件事(字的二元组重合 ≥ 一半)。只算次数,不记原话。
 */
object RetryAfterAbandon {
    const val WINDOW_MS = 10 * 60_000L

    fun count(prior: List<Turn>, words: String, abandonedTexts: Set<String>, nowMs: Long): Int {
        val i = prior.indexOfLast { it.status != "note" && it.userText.isNotBlank() }
        if (i < 0) return 0
        val last = prior[i]
        if (abandonedTexts.none { it.trim() == last.outcome.trim() }) return 0
        if (last.endedAt > 0 && nowMs - last.endedAt > WINDOW_MS) return 0
        // 开局放弃时被放弃的是再前一轮;卡上、几点卡上放弃时就是这一轮自己
        val candidates = listOfNotNull(last.userText, prior.getOrNull(i - 1)?.userText)
        return if (candidates.any { similar(it, words) }) 1 else 0
    }

    internal fun similar(a: String, b: String): Boolean {
        fun grams(s: String) = s.filter { it.isLetterOrDigit() }.windowed(2).toSet()
        val x = grams(a); val y = grams(b)
        if (x.isEmpty() || y.isEmpty()) return false
        return x.intersect(y).size * 2 >= minOf(x.size, y.size)
    }
}

/**
 * 一次运行的规则级统计,拼成 `POST /v1/huanger/loop-rules/stats` 的请求体。
 * 只读运行记录里的事件名、计数和结局,不读原话、屏幕文字;没有任何可报的返回 null。
 */
object LoopRuleStats {
    /** 写操作:代码放行过的对外动作(Approval allowed)。核实与否用现有信号估计。 */
    private val WRITE_ACTIONS = setOf("order", "pay", "submit", "delete", "send")
    private val VERIFIED = Regex("\"verified\"\\s*:\\s*true|\"status\"\\s*:\\s*\"verified\"")
    private val UNVERIFIED = Regex("\"status\"\\s*:\\s*\"(?:draft_opened|dispatched|opened)\"|\"draft\"\\s*:\\s*\"opened\"|\"verified\"\\s*:\\s*false")

    /**
     * 自己就把东西写进手机的工具(闹钟、计时、短信草稿、日程、系统设置):没经审批也按它报的核实结果算。
     * 点按、滑动、返回、读屏这类普通操作每次都报 dispatched,不是写操作,不算(0.7.3.7 M2,R6-5:
     * 按旧口径 2,344 次「未核实」里只有 3 次是真写操作)。
     */
    private val SELF_WRITES = setOf(Verb.SetAlarm, Verb.SetTimer, Verb.ComposeSms, Verb.AddCalendarEvent,
        Verb.BulkAddCalendarEvents, Verb.SettingsSet)

    data class Decoded(val retry: Int, val items: List<Triple<String, Int, Int>>)

    fun decode(detail: String): Decoded? {
        val parts = detail.split('|')
        if (parts.size < 3 || parts[0] != "v1") return null
        val retry = parts[1].removePrefix("r=").toIntOrNull() ?: return null
        val items = parts.drop(2).joinToString("|").split(',').filter { it.isNotBlank() }.mapNotNull { p ->
            val f = p.split(':')
            if (f.size != 3 || !LoopRuleControls.KEY.matches(f[0])) return@mapNotNull null
            Triple(f[0], f[1].toIntOrNull() ?: return@mapNotNull null, f[2].toIntOrNull() ?: return@mapNotNull null)
        }
        return Decoded(retry, items)
    }

    /**
     * 任务结局:按运行记录的 TaskEnded(unverified 也算 succeeded,和看板的「结局」同一口径);没有记 unknown。
     * [absence] 为 true(服务端下发了 `loopRules.absence`,见 [LoopRuleControls.absence])时,办完的里面判办成、
     * 不可学原因是如实答没有的([answeredAbsence])报 `absence`;为 false 照旧报 succeeded。
     */
    fun outcome(events: List<RunEvent>, absence: Boolean = false): String = when (events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.outcome) {
        "succeeded", "unverified" -> if (absence && answeredAbsence(events)) ABSENCE else "succeeded"
        "failed" -> "failed"
        "cancelled" -> "cancelled"
        else -> "unknown"
    }

    /** 结局 `absence`:如实答没有(0.7.3.8)。 */
    const val ABSENCE = "absence"

    /**
     * 判办成,而且这次不可学的原因是「没有」本身就是答案(看屏判定的 absence,见 RunJudge.notLearnable):结局判定是 done,
     * `task_ended.unlearnable` 含 absence 或记了一条 `unlearnable_marked`(detail 为 absence)。只读事件名和原因码。
     */
    fun answeredAbsence(events: List<RunEvent>): Boolean {
        if (ai.xianhuang.agent.core.agent.RunOutcome.recorded(events) != ai.xianhuang.agent.core.agent.RunOutcome.Done) return false
        if (events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.unlearnable?.contains(ABSENCE) == true) return true
        return events.any { it is RunEvent.State && it.name == ai.xianhuang.agent.core.agent.LearnGate.EVENT && it.detail.trim() == ABSENCE }
    }

    /** 账本计数键(F3/E B6,遥测 §7 同法:普通规则键,计数写在 hits,shadow 恒 0;对账退回 on 记 hits、shadow 档「本会退回」记 shadow)。 */
    const val LEDGER_VERIFIED = "e.ledger.verified"
    const val LEDGER_DISPATCHED = "e.ledger.dispatched"
    const val LEDGER_UNCONFIRMED = "e.ledger.unconfirmed"
    const val LEDGER_FAILED = "e.ledger.failed"
    const val RECONCILE_BOUNCED = "e.reconcile.bounced"

    data class LedgerCounts(val verified: Int, val dispatched: Int, val unconfirmed: Int, val failed: Int, val bounced: Int, val shadowBounced: Int) {
        fun items(): List<Triple<String, Int, Int>> = listOf(
            Triple(LEDGER_VERIFIED, verified, 0), Triple(LEDGER_DISPATCHED, dispatched, 0),
            Triple(LEDGER_UNCONFIRMED, unconfirmed, 0), Triple(LEDGER_FAILED, failed, 0),
            Triple(RECONCILE_BOUNCED, bounced, shadowBounced),
        )
    }

    /**
     * 本任务写操作账本的计数:最后一条 [RunEvent.Effects] 里 done_verified / dispatched+partial / unconfirmed / failed 各几笔,
     * 加对账退回次数(reconcile_bounced;shadow 档 reconcile_shadow 里的 bounce)。没有账本快照、也没退回过的旧记录为 null。
     */
    fun ledgerCounts(events: List<RunEvent>): LedgerCounts? {
        val items = events.filterIsInstance<RunEvent.Effects>().lastOrNull()?.items
        val states = events.filterIsInstance<RunEvent.State>()
        val bounced = states.count { it.name == "reconcile_bounced" }
        val shadow = states.count { it.name == "reconcile_shadow" && it.detail.startsWith("bounce:") }
        if (items == null && bounced == 0 && shadow == 0) return null
        val by = items.orEmpty().groupingBy { it.status }.eachCount()
        return LedgerCounts(by["done_verified"] ?: 0, (by["dispatched"] ?: 0) + (by["partial"] ?: 0), by["unconfirmed"] ?: 0,
            by["failed"] ?: 0, bounced, shadow)
    }

    /**
     * [verbOf] 按工具名查它做的动作(宿主传全部工具的索引);
     * 没经审批的工具结果只有写类工具([SELF_WRITES])的才进 writes。查不到动作的工具不算。
     */
    fun body(events: List<RunEvent>, brand: String, appVersion: Long, verbOf: (String) -> Verb? = { null }, absence: Boolean = false): JsonObject? {
        val decoded = events.filterIsInstance<RunEvent.State>().lastOrNull { it.name == RuleTally.EVENT }?.let { decode(it.detail) }
        var verified = 0; var unverified = 0; var unknown = 0
        val results = events.filterIsInstance<RunEvent.ToolResult>()
        for (a in events.filterIsInstance<RunEvent.Approval>()) {
            if (a.decision != "allowed" || a.action !in WRITE_ACTIONS) continue
            val r = results.firstOrNull { it.step == a.step }?.resultJson
            when {
                r != null && VERIFIED.containsMatchIn(r) -> verified++
                r != null && UNVERIFIED.containsMatchIn(r) -> unverified++
                else -> unknown++
            }
        }
        // 写类工具自己报了核实结果的(闹钟 verified、短信 draft=opened,旧记录 draft_opened),没经审批的也算;普通点按不算
        val approvedSteps = events.filterIsInstance<RunEvent.Approval>().map { it.step }.toSet()
        for (r in results) if (r.step !in approvedSteps && verbOf(r.tool) in SELF_WRITES) {
            if (VERIFIED.containsMatchIn(r.resultJson)) verified++ else if (UNVERIFIED.containsMatchIn(r.resultJson)) unverified++
        }
        // F3/E B6:有写操作账本快照(RunEvent.Effects)的,writes 以账本为准;账本计数和对账退回次数作普通规则键进 items(约定 §7 同法)
        val ledger = ledgerCounts(events)
        if (ledger != null) { verified = ledger.verified; unverified = ledger.dispatched + ledger.unconfirmed; unknown = 0 }
        val items = (decoded?.items.orEmpty() + ledger?.items().orEmpty()).filter { it.second > 0 || it.third > 0 }.take(128)
        val retry = decoded?.retry ?: 0
        if (items.isEmpty() && verified + unverified + unknown == 0 && retry == 0) return null
        fun c(n: Int) = JsonPrimitive(n.coerceIn(0, RuleTally.MAX_COUNT))
        return JsonObject(mapOf(
            "v" to JsonPrimitive(1),
            "brand" to JsonPrimitive(brand.take(64)),
            "appVersion" to JsonPrimitive(appVersion.coerceAtLeast(0)),
            "items" to JsonArray(items.map { (k, h, s) -> JsonObject(mapOf("key" to JsonPrimitive(k), "hits" to c(h), "shadow" to c(s))) }),
            "writes" to JsonObject(mapOf("verified" to c(verified), "unverified" to c(unverified), "unknown" to c(unknown))),
            "retryAfterAbandon" to JsonPrimitive(retry.coerceIn(0, 20)),
            "outcome" to JsonPrimitive(outcome(events, absence)),
        ))
    }
}
