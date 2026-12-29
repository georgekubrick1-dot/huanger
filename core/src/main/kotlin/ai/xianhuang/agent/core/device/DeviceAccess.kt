package ai.xianhuang.agent.core.device

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 主屏状态,与 Agent 的虚拟屏无关。读不到状态时由端口报错,不推定已解锁。 */
data class DeviceState(val interactive: Boolean, val keyguardShowing: Boolean, val deviceLocked: Boolean,
    val secure: Boolean, val helperAvailable: Boolean, val userUnlocked: Boolean) {
    val ready: Boolean get() = interactive && !keyguardShowing && !deviceLocked && userUnlocked
}

enum class CredentialKind { Pin, Password }

/** 凭据只在本机确定性流程内短暂存在;不提供带原文的 toString。用完擦除。 */
class DeviceCredential(val kind: CredentialKind, val value: CharArray, val revision: String = "") : AutoCloseable {
    override fun close() { value.fill('\u0000') }
    override fun toString() = "DeviceCredential($kind, redacted)"

    companion object {
        fun valid(kind: CredentialKind, value: CharArray): Boolean = when (kind) {
            CredentialKind.Pin -> value.size in 4..16 && value.all { it in '0'..'9' }
            CredentialKind.Password -> value.size in 4..64 && value.all { it in ' '..'~' }
        }
    }
}

/** 平台适配:唤醒、显示系统凭据页、确认输入目标、输入。绝不改变系统锁屏凭据。 */
interface DeviceAccessPort {
    suspend fun state(): DeviceState
    /** 尽力发出亮屏请求。返回值只反映请求是否发出,屏幕是否亮起由调用方读 [state] 判断。 */
    suspend fun wake(): Boolean
    suspend fun dismiss(): Boolean
    /**
     * 系统锁屏面板暴露显式的凭据导航动作(无障碍动作,不是注入触摸)时,在 dismiss 改变面板之前先试一次;
     * [afterWake] 时锁屏刚亮起、面板可能还没就绪,端口可在短时间内等它出现。[authorized] 一收回就停。
     */
    suspend fun revealCredentialFromLockscreen(afterWake: Boolean, authorized: () -> Boolean): Boolean = false
    /** 只读:锁屏上已经显示着能认出的凭据输入区(用户自己调出了密码页等)。这时不做任何导航,免得把它切走(移植 Mika #1215)。 */
    suspend fun credentialShowing(): Boolean = false
    suspend fun credentialReady(kind: CredentialKind): Boolean
    /** 只读识别当前唯一的系统凭据框;未知、歧义或平台不支持时返回 null,不聚焦或输入。 */
    suspend fun detectedCredentialKind(): CredentialKind? = null
    /**
     * 最近一次找凭据框时,锁屏内容本身是否读不到(系统对无障碍隐藏了锁屏,如荣耀 MagicOS 锁屏时窗口列表为空、
     * 活动窗口根节点读不出)。读不到时再等也不会出现输入框,调用方据此提前结束并报明原因。
     */
    val keyguardHidden: Boolean get() = false
    suspend fun enter(credential: DeviceCredential): Boolean
}

/** 许可和凭据来自手机设置,电脑不能修改。输入前持久化占位,失败/取消/崩溃后不再自动重试。 */
interface DeviceAccessStore {
    val enabled: Boolean
    val credentialConfigured: Boolean
    val attemptBlocked: Boolean
    fun credential(): DeviceCredential?
    fun beginAttempt(credential: DeviceCredential): Boolean
    fun completeAttempt(credential: DeviceCredential)
}

data class DeviceAccessResult(val status: String, val state: DeviceState?, val enabled: Boolean,
    val credentialConfigured: Boolean, val attemptBlocked: Boolean,
    val storedKind: CredentialKind? = null, val detectedKind: CredentialKind? = null,
    /** 失败时给电脑一侧看的明确原因(英文短码),不含屏上文字或凭据。 */
    val reason: String? = null)

/**
 * 整个进程共用一份。并发调用串行化,成功依据系统状态,不依据按键或命令的返回码。
 * 等待按真实耗时计:端口的一次读屏在有的系统上会阻塞好几秒(荣耀锁屏时取活动窗口根节点每次约 5 秒),
 * 只按轮询间隔累加会让 5 秒的等待变成 3 分钟。已睡时长和墙钟取大者(测试里的虚拟时间只体现在前者)。解锁整体另有 [totalMs] 上限,到点返回 `timeout`。
 */
class DeviceAccess(private val port: DeviceAccessPort, private val store: DeviceAccessStore,
    private val pollMs: Long = 150, private val waitMs: Long = 5_000, private val totalMs: Long = 30_000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val mutex = Mutex()

    suspend fun state(): DeviceAccessResult {
        val s = read()
        return result(if (s == null) "device_unavailable" else "state", s)
    }

    suspend fun wake(): DeviceAccessResult = mutex.withLock {
        prepare()?.let { return@withLock it }
        val before = read() ?: return@withLock result("device_unavailable")
        if (before.interactive) return@withLock result("awake", before)
        // wake() 的返回只说明亮屏请求有没有发出去,不代表屏幕亮没亮:无论返回什么都按系统状态等它亮起再判(移植 Mika #1153)
        port.wake()
        val after = await { it.interactive }
        result(if (after?.interactive == true) "awake" else "wake_failed", after)
    }

    /**
     * 总超时只截断「等」:已经开始输入的那次不会因超时重试,占位照旧保留(见 [unlockOnce])。
     * 端口里阻塞的读屏不能被打断,所以实际返回最多比 [totalMs] 晚一次读屏的时间。
     */
    suspend fun unlock(): DeviceAccessResult = mutex.withLock {
        withTimeoutOrNull(totalMs) { unlockOnce() } ?: result("timeout", read(), reason = "unlock_timed_out_after_${totalMs / 1000}s")
    }

    private suspend fun unlockOnce(): DeviceAccessResult = run {
        prepare()?.let { return@run it }
        var now = read() ?: return@run result("device_unavailable")
        if (now.ready) return@run result("unlocked", now)
        val woke = !now.interactive
        if (woke) {
            port.wake() // 同上:返回值不当作屏幕状态,下面按 interactive 等
            now = await { it.interactive } ?: return@run result("device_unavailable")
            if (!now.interactive) return@run result("wake_failed", now)
        }
        if (!store.enabled) return@run result("disabled", now)
        // 凭据页已经显示着(用户自己调出来的):面板动作和 dismiss 在有的系统上会把它切回只等生物识别的页,一步都不动
        val alreadyShowing = now.secure && port.credentialShowing()
        // 安全锁屏先试面板自带的凭据导航:有的系统动态壁纸也收触摸,dismiss 之后定向触摸被拒,凭据页就拉不起来
        val panelRevealed = now.secure && !alreadyShowing && port.revealCredentialFromLockscreen(woke) { store.enabled }
        if (!store.enabled) return@run result("disabled", read())
        if (!alreadyShowing && !panelRevealed && !port.dismiss()) return@run result("dismiss_failed", read())
        now = await { it.ready || it.secure && it.keyguardShowing } ?: return@run result("device_unavailable")
        if (now.ready) return@run result("unlocked", now)
        if (!now.secure) return@run result("unlock_failed", now)
        if (store.attemptBlocked) return@run result("attempt_blocked", now)
        val credential = store.credential() ?: return@run result("credential_required", now)
        credential.use {
            if (!DeviceCredential.valid(it.kind, it.value)) return@run result("credential_unavailable", now)
            var targetReady = false
            var hiddenScans = 0
            val started = clock()
            var slept = 0L
            // 认不出凭据页时按顺序各试一次,每步之后给一个轮询周期再扫(移植 Mika #1215):
            // 面板动作「发出去了」不等于凭据页出来了,补上开头跳过的 dismiss → 再试一次面板动作
            // (dismiss 在屏下指纹机上换成只等指纹的页,AOSP 面板的无障碍动作直接拉出密码页,不经触摸注入)。
            // 某步没发出去就当场试下一步;开头就认出了凭据页时一步都不导航。
            val navigation = ArrayDeque<suspend () -> Boolean>()
            if (!alreadyShowing) {
                if (panelRevealed) navigation.add(port::dismiss)
                navigation.add { port.revealCredentialFromLockscreen(false) { store.enabled } }
            }
            var nextNavigationAt = pollMs
            while (!targetReady && maxOf(slept, clock() - started) < waitMs) {
                val current = read() ?: return@run result("device_unavailable")
                if (current.ready) return@run result("unlocked", current)
                if (!store.enabled) return@run result("disabled", current)
                if (!current.helperAvailable) return@run result("helper_unavailable", current)
                targetReady = port.credentialReady(it.kind)
                if (!targetReady) {
                    // 连续两次连锁屏内容都读不到:系统把锁屏对无障碍藏起来了,再等也不会出现输入框
                    hiddenScans = if (port.keyguardHidden) hiddenScans + 1 else 0
                    if (hiddenScans >= 2) break
                    if (navigation.isNotEmpty() && maxOf(slept, clock() - started) >= nextNavigationAt) {
                        while (navigation.isNotEmpty() && store.enabled) {
                            if (navigation.removeFirst().invoke()) break
                        }
                        nextNavigationAt = maxOf(slept, clock() - started) + pollMs
                    }
                    delay(pollMs); slept += pollMs
                }
            }
            if (!targetReady) {
                val current = read() ?: return@run result("device_unavailable")
                if (current.ready) return@run result("unlocked", current)
                if (!store.enabled) return@run result("disabled", current)
                if (!current.helperAvailable) return@run result("helper_unavailable", current)
                if (port.keyguardHidden) return@run result("unsupported_keyguard", current, reason = KEYGUARD_HIDDEN)
                val detected = port.detectedCredentialKind()
                if (detected != null && detected != it.kind) {
                    return@run result("credential_kind_mismatch", current, it.kind, detected)
                }
                return@run result("unsupported_keyguard", current, reason = "credential_field_not_found")
            }
            if (!store.enabled) return@run result("disabled", read())
            if (!store.beginAttempt(it)) return@run result("attempt_blocked", read())
            // 从此刻起中断也保留占位,不重复输入。只有系统已解锁才清掉。
            if (!store.enabled) return@run result("disabled", read())
            if (!port.enter(it)) {
                val after = read()
                if (after?.ready == true) { store.completeAttempt(it); return@run result("unlocked", after) }
                return@run result("input_failed", after)
            }
            now = await { s -> s.ready } ?: return@run result("device_unavailable")
            if (now.ready) { store.completeAttempt(it); result("unlocked", now) }
            else result("unlock_failed", now)
        }
    }

    private suspend fun prepare(): DeviceAccessResult? {
        if (!store.enabled) return result("disabled", read())
        val s = read() ?: return result("device_unavailable")
        if (!s.userUnlocked) return result("first_unlock_required", s)
        if (!s.helperAvailable) return result("helper_unavailable", s)
        return null
    }

    private suspend fun read(): DeviceState? = try { port.state() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
    private suspend fun await(done: (DeviceState) -> Boolean): DeviceState? {
        val started = clock()
        var slept = 0L
        var s = read()
        while (s != null && !done(s) && maxOf(slept, clock() - started) < waitMs) { delay(pollMs); slept += pollMs; s = read() }
        return s
    }
    private fun result(status: String, s: DeviceState? = null, storedKind: CredentialKind? = null, detectedKind: CredentialKind? = null,
        reason: String? = null) =
        DeviceAccessResult(status, s, store.enabled, store.credentialConfigured, store.attemptBlocked, storedKind, detectedKind, reason)

    companion object {
        /** 系统对无障碍隐藏了锁屏内容(读不到 SystemUI 锁屏窗口),无法确认输入目标,不输入。 */
        const val KEYGUARD_HIDDEN = "keyguard_hidden_from_accessibility"
    }
}
