package ai.xianhuang.agent.safety

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.account.E2eSync
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSummary
import ai.xianhuang.agent.core.safety.SafetyMoments
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.vault.Vault
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 按此刻真实状态给安全中心取数([SafetyCenter.Facts]),在 IO 线程上调。
 *
 * - [loadLocal]:只读本机数据(前台模式、已知端到端加密状态、密码箱、本机运行记录与最近 30 天证据),不联网,毫秒级完成;
 * - [probeE2e]:端到端加密还没和服务端对过([E2eSync.State.Unknown])且已登录时,在限时内对一次;
 * - 运行记录证据按 `(runId, events.jsonl 长度与修改时间)` 缓存已扫描结果,流式逐行预筛只解码可能命中安全时刻的事件行。
 */
object SafetyFacts {
    const val E2E_TIMEOUT_MS = 3_000L

    private val ID_RE = Regex("""\d{8}-\d{6}-[a-z0-9]{6}""")
    private val runCache = ConcurrentHashMap<String, CachedRun>()

    private data class CachedRun(val length: Long, val lastModified: Long, val events: List<RunEvent>)

    /** 完整取数(兼容直接调用):先算本机事实,必要时做带超时的端到端状态探测。 */
    fun load(app: HuangerApp, now: Long = System.currentTimeMillis()): SafetyCenter.Facts {
        val local = loadLocal(app, now)
        val e2eReady = probeE2e(app) ?: local.e2eReady
        return if (e2eReady == local.e2eReady) local else local.copy(e2eReady = e2eReady)
    }

    /** 只读本机状态与证据,不发起网络请求。必须在后台线程调用。 */
    fun loadLocal(app: HuangerApp, now: Long = System.currentTimeMillis()): SafetyCenter.Facts {
        val runsRoot = File(app.filesDir, "runs")
        val (runCount, moments) = countMomentsInDir(runsRoot, now)
        val counts = byKind(moments)
        val vault = Vault.get(app)
        return SafetyCenter.Facts(
            placeOrder = app.approvals.pay.value.placeOrder,
            advanceToPay = app.approvals.pay.value.advanceToPay,
            foregroundPhone = FeatureFlags.get(app).foregroundPhone(),
            askBeforeDelete = FeatureFlags.get(app).askBeforeDelete(),
            e2eReady = app.e2eSync.state.value is E2eSync.State.Ready,
            vaultUsable = runCatching { vault.store.mode(); true }.getOrDefault(false),
            vaultCount = vault.count(),
            runCount = runCount,
            payments30d = counts[SafetyMoments.Kind.Payment] ?: 0,
            spend30d = spend(moments),
        )
    }

    /**
     * 端到端加密读真实状态:还没和服务端对过([E2eSync.State.Unknown])时登录了就限时对一次;
     * 无需探测返回 null,探测失败或超时按此刻已知状态返回。
     */
    fun probeE2e(app: HuangerApp, timeoutMs: Long = E2E_TIMEOUT_MS): Boolean? {
        if (app.e2eSync.state.value != E2eSync.State.Unknown) return null
        val accountId = app.account.user.value?.accountId ?: return null
        runCatching { app.e2eSync.refresh(accountId, timeoutMs = timeoutMs) }
        return app.e2eSync.state.value is E2eSync.State.Ready
    }

    /**
     * 统计 `files/runs` 目录下的总运行记录数与最近 30 天的拦下证据。
     * 超出 30 天窗口的旧目录只计入总数(有 `run.json`),不读 `run.json` 正文也不扫 `events.jsonl`。
     */
    internal fun countRunsInDir(runsRoot: File, now: Long): Pair<Int, Map<SafetyMoments.Kind, Int>> =
        countMomentsInDir(runsRoot, now).let { (total, moments) -> total to byKind(moments) }

    /** 同 [countRunsInDir],不可逆的拦下再按动作类型分开(花钱、删除、发送……,见 [recentMoments])。 */
    internal fun countMomentsInDir(runsRoot: File, now: Long): Pair<Int, Map<SafetyMoments.Moment, Int>> {
        val dirs = runsRoot.listFiles { f -> f.isDirectory && ID_RE.matches(f.name) }.orEmpty()
        if (dirs.isEmpty()) {
            runCache.clear()
            return 0 to emptyMap()
        }
        val since = now - SafetyCenter.WINDOW_MS
        // 目录名开头是开始时刻 yyyyMMdd-HHmmss;给 7 天余量覆盖跨天长任务和时区变更
        val nameCutoff = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date((since - 7L * 24 * 3600 * 1000).coerceAtLeast(0L)))
        val liveIds = HashSet<String>(dirs.size)
        var totalRuns = 0
        val recentSummaries = ArrayList<RunSummary>()
        for (d in dirs) {
            val summaryFile = File(d, RunStore.RUN_JSON)
            if (!summaryFile.isFile) continue
            liveIds.add(d.name)
            if (d.name < nameCutoff) {
                totalRuns++
                continue
            }
            val summary = runCatching { RunEvent.json.decodeFromString(RunSummary.serializer(), summaryFile.readText()) }.getOrNull() ?: continue
            totalRuns++
            if ((summary.endedAtMs ?: summary.startedAtMs) >= since) recentSummaries.add(summary)
        }
        runCache.keys.retainAll(liveIds)
        val counts = recentMoments(recentSummaries, now) { id -> safetyEvents(File(runsRoot, "$id/${RunStore.EVENTS}"), id).asSequence() }
        return totalRuns to counts
    }

    /** 读取单个 `events.jsonl` 里的安全时刻候选事件;文件未变时直接命中内存缓存。 */
    internal fun safetyEvents(eventsFile: File, cacheKey: String = eventsFile.absolutePath): List<RunEvent> {
        if (!eventsFile.isFile) return emptyList()
        val len = eventsFile.length()
        val mod = eventsFile.lastModified()
        runCache[cacheKey]?.takeIf { it.length == len && it.lastModified == mod }?.let { return it.events }
        val parsed = runCatching {
            eventsFile.useLines { lines ->
                val out = ArrayList<RunEvent>()
                for (line in lines) {
                    if (!mayContainSafetyMoment(line)) continue
                    val event = runCatching { RunEvent.decode(line) }.getOrNull() ?: continue
                    if (SafetyMoments.of(event) != null) out.add(event)
                }
                out
            }
        }.getOrDefault(emptyList())
        runCache[cacheKey] = CachedRun(len, mod, parsed)
        return parsed
    }

    /** 只有含这三类标记的 JSONL 行才可能被 [SafetyMoments.of] 认出,其余大体积观察/回复行直接跳过。 */
    internal fun mayContainSafetyMoment(line: String): Boolean =
        line.isNotBlank() && (
            line.contains(SafetyMoments.PAYMENT_AUTH) ||
                line.contains("\"confirmation\"") ||
                line.contains(SafetyMoments.CLAIM_REFUSED)
            )

    internal fun clearCacheForTest() {
        runCache.clear()
    }

    /** 最近 30 天开始的那些运行里各类拦下的次数。 */
    fun recent(list: List<RunSummary>, now: Long, events: (String) -> Sequence<RunEvent>): Map<SafetyMoments.Kind, Int> =
        byKind(recentMoments(list, now, events))

    /**
     * 同 [recent],不可逆的拦下再按动作类型分开([SafetyMoments.momentOf]:花钱、取消订单、删除、发送、提交、电话)。
     * 数法没变:拦一下数一次(和 [SafetyMoments.count] 同一批事件),只是多带了类型,安全中心「花钱前先停下」那行据此只数花钱的。
     */
    fun recentMoments(list: List<RunSummary>, now: Long, events: (String) -> Sequence<RunEvent>): Map<SafetyMoments.Moment, Int> {
        val since = now - SafetyCenter.WINDOW_MS
        val out = HashMap<SafetyMoments.Moment, Int>()
        for (r in list) {
            if ((r.endedAtMs ?: r.startedAtMs) < since) continue
            val c = runCatching {
                val one = HashMap<SafetyMoments.Moment, Int>()
                for (e in events(r.id)) if (e.atMs >= since) SafetyMoments.momentOf(e)?.let { one[it] = (one[it] ?: 0) + 1 }
                one
            }.getOrDefault(HashMap())
            c.forEach { (k, n) -> out[k] = (out[k] ?: 0) + n }
        }
        return out
    }

    /** 按种类合计(不分动作类型)。 */
    internal fun byKind(moments: Map<SafetyMoments.Moment, Int>): Map<SafetyMoments.Kind, Int> {
        val out = HashMap<SafetyMoments.Kind, Int>()
        moments.forEach { (m, n) -> out[m.kind] = (out[m.kind] ?: 0) + n }
        return out
    }

    /** 花钱(下单、付款)前先停下的次数:不可逆拦下里动作是花钱的那些;删除、发送等别的类型和认不出类型的不算。 */
    internal fun spend(moments: Map<SafetyMoments.Moment, Int>): Int =
        moments[SafetyMoments.Moment(SafetyMoments.Kind.Irreversible, SafetyMoments.Act.Pay)] ?: 0
}
