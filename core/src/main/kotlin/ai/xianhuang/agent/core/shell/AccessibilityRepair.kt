package ai.xianhuang.agent.core.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** App 看到的 Huanger 无障碍服务:系统列表里有没有它([enabled]),服务实例是否连着([connected])。 */
data class A11yObservation(val enabled: Boolean, val connected: Boolean) {
    /**
     * 服务没在运行,就要修:不管是系统里开着却没绑定(进程被杀后系统当它崩溃了),
     * 还是被从系统列表里拿掉了(强行停止时系统会这样做)。用户要关掉就关「替我打开无障碍」。
     */
    val stuck: Boolean get() = !connected
}

/** 自动重启无障碍服务进行到哪一步:要用服务的一方据此决定多等一会儿还是马上放弃。 */
enum class RepairPhase {
    /** 没有要修的(服务连着、用户在 Huanger 里关掉了替我打开、助手不在、试过两次放弃了)。 */
    Idle,
    /** 卡住了,先等一会儿看系统自己会不会连上。 */
    Pending,
    /** 正在去掉再加回、等服务连上。 */
    Repairing,
}

/**
 * 上一次自动重启无障碍服务的结果(只记在内存里,给设置页、自检和诊断信息说一句)。
 * 没修好时 [failure] 是最后一次为什么没成([A11yFix] 里的 denied / failed / no_helper / not_connected);
 * [error] 是最后一次写系统设置失败时系统给的原因,命令都成功、只是服务没连上时为 null(移植 Mika #1152)。
 */
data class RepairOutcome(val restarted: Boolean, val atMillis: Long, val attempts: Int, val failure: String? = null,
    val error: String? = null)

/**
 * 自动打开无障碍此刻的情形,放进发给网关的设备状态(X-Huanger-Device 的 a11y_fix),
 * 网关日志里就能直接看出无障碍没开是为什么,不用推断。只是诊断代码,不含个人数据。
 */
object A11yFix {
    /** 服务连着,这个进程里没自动修过。 */
    const val NONE = "none"
    /** 服务连着,是自动修好的。 */
    const val RESTORED = "restored"
    /** 用户在闲晃里关掉了「替我打开无障碍」。 */
    const val OFF_BY_USER = "off_by_user"
    /** 开机后还没解锁过,服务本来就绑不上,等解锁。 */
    const val LOCKED = "locked"
    /** 刚卡住,先等一会儿看系统会不会自己连上。 */
    const val PENDING = "pending"
    /** 正在去掉再加回、等服务连上。 */
    const val REPAIRING = "repairing"
    /** 没有能写系统设置的路:内置助手不在运行,App 自己也没有修改系统设置的授权。 */
    const val NO_HELPER = "no_helper"
    /** 写系统设置被系统拒了(小米没开「USB 调试(安全设置)」时就是这样)。 */
    const val DENIED = "denied"
    /** 写系统设置出了别的错。 */
    const val FAILED = "failed"
    /** 写进去了,系统却一直没把服务连上。 */
    const val NOT_CONNECTED = "not_connected"
    /** 该修、能修,但还没试(刚启动、或刚变成能修)。 */
    const val NOT_TRIED = "not_tried"

    /** 命令被拒的输出里常见的几种说法。 */
    fun of(result: PermissionResult): String? = when (result) {
        PermissionResult.Done -> null
        PermissionResult.NoRunner -> NO_HELPER
        is PermissionResult.Failed -> result.detail.lowercase().let { d ->
            if ("securityexception" in d || "permission denial" in d || "not allowed" in d || "exception occurred while executing" in d) DENIED else FAILED
        }
    }
}

/**
 * Huanger 的无障碍服务没在运行时自动打开:内置助手在运行时,用它把 Huanger 的服务写回系统列表
 * ([RecoveryPermissions.restartAccessibility]:列表里有就去掉再加回让系统重新绑定,没有就直接加上)。
 * App 自己有修改系统设置的授权时([direct])直接写,不用等助手(无线调试关着也能修)。
 * 只看三路状态:服务([A11yObservation])、内置助手和用户是否已解锁;任一变化都重新判断,不轮询。
 *
 * - 只要没在运行就修;只有用户在 Huanger 里关掉了「替我打开无障碍」才不管。
 * - 开机后用户还没解锁过一次时(凭据加密的存储还没解开),不支持直接启动的服务本来就绑不上:这时不修,
 *   等用户解锁([watch] 的 unlocked 变为 true)后再判断一次,该修照样修。
 * - 刚卡住时先等 [GRACE_MS]:进程刚起来时系统通常马上会连上,不必动手。
 * - 每次卡住最多试 [MAX_ATTEMPTS] 次,间隔逐次拉长;还是没连上就停下,留给界面上手动处理的提示。
 *   服务连上了才算这一次过去,之后再断开重新计数。
 */
class AccessibilityRepair(
    private val restart: suspend (gapMs: Long) -> PermissionResult,
    private val consent: () -> RecoveryConsent,
    /** App 自己就能写系统设置(拿到了修改系统设置的授权)时为 true:这时不用等内置助手。 */
    private val direct: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _last = MutableStateFlow<RepairOutcome?>(null)
    val last: StateFlow<RepairOutcome?> = _last.asStateFlow()

    private val _phase = MutableStateFlow(RepairPhase.Idle)
    val phase: StateFlow<RepairPhase> = _phase.asStateFlow()

    private enum class Result { Restored, GaveUp, Interrupted }

    /**
     * 一直看着,直到被取消。修的过程中状态的变化(包括自己去掉又加回)按最新的一份再判断一次。
     * [unlocked] 是开机后用户解锁过没有;没解锁时不修,解锁时它的变化让这里再判断一次。
     */
    suspend fun watch(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean> = MutableStateFlow(true),
    ) {
        var exhausted = false
        combine(service, helper, unlocked, ::Triple).conflate().collect { (s, h, u) ->
            if (s.connected) {
                exhausted = false
                return@collect
            }
            if (exhausted || !eligible(s, h, u)) return@collect
            try {
                _phase.value = RepairPhase.Pending
                delay(GRACE_MS)
                if (!eligible(service.value, helper.value, unlocked.value)) return@collect
                _phase.value = RepairPhase.Repairing
                exhausted = repair(service, helper, unlocked) == Result.GaveUp
            } finally {
                _phase.value = RepairPhase.Idle
            }
        }
    }

    private fun eligible(s: A11yObservation, h: BuiltinShellStatus, unlocked: Boolean) =
        s.stuck && unlocked && (direct() || h == BuiltinShellStatus.Running) && consent().wants(RecoveryCapability.Accessibility)

    private suspend fun repair(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean>,
    ): Result {
        for (attempt in 1..MAX_ATTEMPTS) {
            if (attempt > 1) {
                delay(BACKOFF_MS * (attempt - 1))
                val s = service.value
                if (s.connected) return Result.Restored.also { record(true, attempt - 1) }
                if (!eligible(s, helper.value, unlocked.value)) return Result.Interrupted
            }
            val result = restart(GAP_MS * attempt)
            failure = A11yFix.of(result) ?: A11yFix.NOT_CONNECTED
            error = (result as? PermissionResult.Failed)?.detail
            if (result == PermissionResult.Done &&
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) { service.first { it.connected } } != null
            ) {
                return Result.Restored.also { record(true, attempt) }
            }
        }
        record(false, MAX_ATTEMPTS, failure, error)
        return Result.GaveUp
    }

    /** 这一轮修的时候最后一次没成的原因。 */
    private var failure: String? = null

    /** 这一轮修的时候最后一次写系统设置失败时系统给的原因。 */
    private var error: String? = null

    private fun record(restarted: Boolean, attempts: Int, failure: String? = null, error: String? = null) {
        _last.value = RepairOutcome(restarted, now(), attempts, failure, error)
    }

    /**
     * 此刻无障碍为什么开着 / 没开着([A11yFix] 里的代码),给发往网关的设备状态用。
     * 顺序就是判断的先后:连着的不管别的;用户关了、还没解锁、正在修优先说;
     * 再看有没有路可修(没有就是 no_helper,以前修失败的原因已经不是眼下的事);最后是上次修失败的原因或还没试。
     */
    fun diagnosis(service: A11yObservation, helper: BuiltinShellStatus, unlocked: Boolean): String = when {
        service.connected -> if (_last.value?.restarted == true) A11yFix.RESTORED else A11yFix.NONE
        !consent().wants(RecoveryCapability.Accessibility) -> A11yFix.OFF_BY_USER
        !unlocked -> A11yFix.LOCKED
        _phase.value == RepairPhase.Pending -> A11yFix.PENDING
        _phase.value == RepairPhase.Repairing -> A11yFix.REPAIRING
        !(direct() || helper == BuiltinShellStatus.Running) -> A11yFix.NO_HELPER
        _last.value?.restarted == false -> _last.value?.failure ?: A11yFix.FAILED
        else -> A11yFix.NOT_TRIED
    }

    companion object {
        const val GRACE_MS = 3_000L
        const val MAX_ATTEMPTS = 2
        /** 去掉和加回之间的停顿,逐次拉长(1 秒、2 秒):两次写入挨得太近,系统可能只看到最后的列表。 */
        const val GAP_MS = 1_000L
        const val BACKOFF_MS = 5_000L
        const val CONNECT_TIMEOUT_MS = 8_000L
        /** 从卡住到放弃最长要多久:先等一会儿,两次去掉再加回、各等连上,中间退避一次,再留些跑命令的余量。 */
        const val WORST_CASE_MS = GRACE_MS + MAX_ATTEMPTS * CONNECT_TIMEOUT_MS + GAP_MS * 3 + BACKOFF_MS + 2_000L

        /**
         * 要用无障碍服务时等它:先照常等 [baseMs];还没连上、但正要修或正在修([phase] 不是 Idle),
         * 就接着等到连上或修的那一边停下(修好了服务已经连着,放弃了返回 null),总共不超过 [capMs]。
         * 没有要修的就和以前一样,[baseMs] 到了返回 null。
         */
        suspend fun <T : Any> awaitService(
            service: StateFlow<T?>,
            phase: StateFlow<RepairPhase>,
            baseMs: Long,
            capMs: Long = WORST_CASE_MS,
        ): T? {
            withTimeoutOrNull(baseMs) { service.filterNotNull().first() }?.let { return it }
            if (phase.value == RepairPhase.Idle) return service.value
            return withTimeoutOrNull((capMs - baseMs).coerceAtLeast(0)) {
                combine(service, phase, ::Pair).first { (s, p) -> s != null || p == RepairPhase.Idle }.first
            }
        }
    }
}
