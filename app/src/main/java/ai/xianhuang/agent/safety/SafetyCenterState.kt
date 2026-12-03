package ai.xianhuang.agent.safety

import ai.xianhuang.agent.HuangerApp
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 安全中心的状态容器(ViewModel 级独立状态类):
 * - 首帧不阻塞:同账号再次进入直接同步摆上上次的内存快照([peekCached]),首次进入先为空由界面画骨架占位;
 * - 两段式后台加载(都在 [io] 调度器,绝不占主线程):
 *   1. 先读本机状态与证据([loadLocal]),几十毫秒内把完整页面画出来;
 *   2. 若端到端加密状态还是 Unknown,再单独限时探测([probeE2e],[e2eTimeoutMs]),超时或断网都不卡页面,状态变了再局部刷新。
 */
class SafetyCenterState(
    private val scope: CoroutineScope,
    private val accountId: () -> String?,
    private val loadLocal: () -> SafetyCenter.Facts,
    /** 返回探测后的端到端加密开关状态;无需探测或探测失败返回 null。 */
    private val probeE2e: (timeoutMs: Long) -> Boolean? = { null },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val e2eTimeoutMs: Long = SafetyFacts.E2E_TIMEOUT_MS,
    private val clockMs: () -> Long = { runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L } },
    private val log: (String) -> Unit = { msg -> runCatching { Log.i(TAG, msg) } },
) {
    private val _facts = MutableStateFlow(peekCached(accountId()))
    /** 当前可展示的事实;首次进入且本机取数尚未返回时为 null(界面先展示骨架占位)。 */
    val facts: StateFlow<SafetyCenter.Facts?> = _facts.asStateFlow()

    private var job: Job? = null

    /** 进入安全中心或状态变化后刷新一次;全部 IO 放到 [io] 线程异步执行。 */
    fun refresh() {
        val owner = accountId()
        val cached = peekCached(owner)
        if (_facts.value == null && cached != null) {
            _facts.value = cached
        }
        val t0 = clockMs()
        log("enter cached=${_facts.value != null}")
        job?.cancel()
        job = scope.launch {
            val local = withContext(io) { loadLocal() }
            val localMs = clockMs() - t0
            if (accountId() == owner) {
                _facts.value = local
                putCached(owner, local)
            }
            log("local ready in ${localMs}ms runs=${local.runCount} pay=${local.payments30d} block=${local.irreversible30d} e2e=${local.e2eReady}")

            val e2eStart = clockMs()
            val probed = withTimeoutOrNull(e2eTimeoutMs) {
                withContext(io) { probeE2e(e2eTimeoutMs) }
            }
            if (probed != null && accountId() == owner) {
                val e2eMs = clockMs() - e2eStart
                val current = _facts.value ?: local
                if (current.e2eReady != probed) {
                    val updated = current.copy(e2eReady = probed)
                    _facts.value = updated
                    putCached(owner, updated)
                }
                log("e2e probe done in ${e2eMs}ms ready=$probed total=${clockMs() - t0}ms")
            }
        }
    }

    companion object {
        const val TAG = "SafetyCenter"
        private const val ANON_KEY = "__signed_out__"

        @Volatile
        private var memo: Pair<String, SafetyCenter.Facts>? = null

        fun of(app: HuangerApp, scope: CoroutineScope): SafetyCenterState = SafetyCenterState(
            scope = scope,
            accountId = { app.account.user.value?.accountId },
            loadLocal = { SafetyFacts.loadLocal(app) },
            probeE2e = { timeoutMs -> SafetyFacts.probeE2e(app, timeoutMs) },
        )

        internal fun peekCached(account: String?): SafetyCenter.Facts? {
            val key = account ?: ANON_KEY
            return memo?.takeIf { it.first == key }?.second
        }

        internal fun putCached(account: String?, facts: SafetyCenter.Facts) {
            val key = account ?: ANON_KEY
            memo = key to facts
        }

        internal fun clearCacheForTest() {
            memo = null
        }
    }
}
