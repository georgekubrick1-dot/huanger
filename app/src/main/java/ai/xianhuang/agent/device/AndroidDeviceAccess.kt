package ai.xianhuang.agent.device

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import ai.xianhuang.agent.core.device.CredentialKind
import ai.xianhuang.agent.core.device.DeviceAccess
import ai.xianhuang.agent.core.device.DeviceAccessPort
import ai.xianhuang.agent.core.device.DeviceCredential
import ai.xianhuang.agent.core.device.DeviceState
import ai.xianhuang.agent.settings.DeviceAccessSettings
import ai.xianhuang.agent.settings.KeystoreKeyCipher
import ai.xianhuang.agent.shell.IHuangerShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** App 级唯一实例:设置页与经过认证的 MCP 共用,不经过模型、屏幕工具或运行记录。 */
class AndroidDeviceAccess(context: Context, helper: () -> IHuangerShell?) {
    val settings = DeviceAccessSettings(File(context.filesDir, "settings"), KeystoreKeyCipher("huanger-device-access"))
    val access = DeviceAccess(AndroidDeviceAccessPort(context, helper), settings)
}

internal class AndroidDeviceAccessPort(context: Context, private val helper: () -> IHuangerShell?) : DeviceAccessPort {
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val user = context.getSystemService(UserManager::class.java)

    override suspend fun state() = withContext(Dispatchers.IO) {
        DeviceState(power.isInteractive, keyguard.isKeyguardLocked, keyguard.isDeviceLocked,
            keyguard.isDeviceSecure, helper() != null, user.isUserUnlocked)
    }

    override suspend fun wake(): Boolean = withContext(Dispatchers.IO) { runCatching { helper()?.wakeDevice() == true }.getOrDefault(false) }
    override suspend fun dismiss(): Boolean = withContext(Dispatchers.IO) { runCatching { helper()?.dismissDeviceKeyguard() == true }.getOrDefault(false) }

    /**
     * 锁屏面板可通过无障碍动作直接显示凭据页(移植 Mika #1057):AOSP 锁屏面板(`notification_panel`)的上滚/前滚动作就是
     * showPrimaryBouncer,直接拉出密码页,不经屏下指纹的「只等指纹」页,也不经触摸注入(动态壁纸也接收触摸的系统会拒绝定向触摸)。
     * 刚亮屏时先等焦点窗口里的面板;等到点或屏本来就亮着时,在所有可读的 SystemUI 锁屏窗口里找
     * (只等指纹的页盖在上面拿走焦点时面板还在下面,移植 Mika #1215)。凭据按键仍由助手只投给 SystemUI。
     */
    override suspend fun revealCredentialFromLockscreen(afterWake: Boolean, authorized: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@withContext false
            val service = ScreenAccessibility.instance.value ?: return@withContext false
            val deadline = SystemClock.elapsedRealtime() + if (afterWake) PANEL_WAIT_MS else 0
            fun active() = power.isInteractive && keyguard.isKeyguardLocked && keyguard.isDeviceLocked && keyguard.isDeviceSecure
            var last = false
            while (!last) {
                if (!authorized() || !active()) return@withContext false
                last = SystemClock.elapsedRealtime() >= deadline
                val panel = runCatching { lockscreenPanel(service, focusedOnly = !last) }.getOrNull()
                if (panel != null) {
                    val (node, action) = panel
                    val ok = authorized() && active() && runCatching { node.performAction(action) }.getOrDefault(false)
                    Log.i(TAG, "keyguard: lockscreen panel reveal sent=$ok")
                    return@withContext ok
                }
                if (!last) delay(minOf(PANEL_POLL_MS, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)))
            }
            false
        }

    /** SystemUI 锁屏窗口里唯一可见、可用、带上滚或前滚动作的锁屏面板,以及要发的动作。 */
    private fun lockscreenPanel(service: ScreenAccessibility, focusedOnly: Boolean): Pair<AccessibilityNodeInfo, Int>? {
        val panels = keyguardRoots(service).filter { !focusedOnly || it.focused }.flatMap { keyguardRoot ->
            keyguardRoot.root.findAccessibilityNodeInfosByViewId(NOTIFICATION_PANEL).orEmpty().filter { node ->
                node.packageName?.toString() == SYSTEM_UI && node.viewIdResourceName == NOTIFICATION_PANEL &&
                    (keyguardRoot.window == null || node.windowId == keyguardRoot.window.id) &&
                    node.isVisibleToUser && node.isEnabled
            }
        }
        val node = panels.singleOrNull() ?: return null
        val action = PANEL_ACTIONS.firstOrNull { id -> node.actionList.any { it.id == id } } ?: return null
        return node to action
    }

    /** 已经显示着能认出的凭据输入区(密码框或完整数字键盘),不管类型。只读,不聚焦(移植 Mika #1215)。 */
    override suspend fun credentialShowing(): Boolean = withContext(Dispatchers.IO) {
        runCatching { credentialFields().isNotEmpty() }.getOrDefault(false)
    }

    /**
     * 只认主屏 SystemUI 中唯一、类型匹配的密码框。SIM PIN/无法识别的页面不尝试。
     * 没有密码节点时,完整且布局一致的数字键盘可作为 PIN 输入目标;普通密码和图案页不降级。
     * 凭据按键要只投给 SystemUI 的窗口,靠安卓 13 起的定向注入;更早的系统在占位之前就报不支持,不留下暂停。
     * 输入框没拿到焦点时先请它聚焦,不行再点它一下;纯数字键盘不点击容器,只接受已聚焦的 SystemUI 窗口。
     * 认不出时在日志里记一句原因,不含屏上文字。
     */
    override suspend fun credentialReady(kind: CredentialKind): Boolean = withContext(Dispatchers.IO) {
        val fields = credentialFields().filter { it.kind == kind }
        val target = fields.singleOrNull() ?: return@withContext false.also {
            Log.i(TAG, "keyguard: ${fields.size} matching field(s) for $kind")
        }
        val (field, window) = target
        val ready = if (field == null) window.focused else field.isFocused ||
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
            field.performAction(AccessibilityNodeInfo.ACTION_CLICK) || window.focused
        if (!ready) Log.i(TAG, "keyguard: target found but its SystemUI window is not focused")
        ready
    }

    /** 只读识别当前唯一的系统凭据输入目标,不聚焦、不输入,不按容器名字推测锁屏类型。 */
    override suspend fun detectedCredentialKind(): CredentialKind? = withContext(Dispatchers.IO) {
        credentialFields().singleOrNull()?.kind
    }

    /** 最近一次扫描:锁屏在显示,却哪份列表都读不到 SystemUI、活动窗口根节点也读不出(荣耀 MagicOS 16 锁屏时如此)。 */
    @Volatile private var lastScanHidden = false
    override val keyguardHidden: Boolean get() = lastScanHidden

    private data class CredentialTarget(val node: AccessibilityNodeInfo?, val window: KeyguardRoot, val kind: CredentialKind)

    /** 一份可读的 SystemUI 锁屏内容。退到活动窗口根节点时可能拿不到窗口对象,范围和焦点就按根节点算。 */
    private class KeyguardRoot(val window: AccessibilityWindowInfo?, val root: AccessibilityNodeInfo) {
        val bounds: Rect = Rect().also { if (window != null) window.getBoundsInScreen(it) else root.getBoundsInScreen(it) }
        val focused: Boolean get() = window?.isFocused ?: false
    }

    /**
     * 见 [KeyguardRoots]:主屏窗口列表里没有 SystemUI 时(荣耀 MagicOS 等系统锁屏时整份列表为空),
     * 依次试旧版窗口列表和活动窗口的根节点(移植 Mika 0a553e2bc)。没走主屏列表时在日志里记一句来源,不含屏上文字。
     */
    private fun keyguardRoots(service: ScreenAccessibility): List<KeyguardRoot> {
        var legacyCount = 0
        var activePackage: CharSequence? = null
        fun rootsOf(windows: List<AccessibilityWindowInfo>) = windows.mapNotNull { w -> w.root?.let { KeyguardRoot(w, it) } }
        val pick = KeyguardRoots.pick(
            display = rootsOf(service.windowsOn(Display.DEFAULT_DISPLAY)),
            legacy = {
                @Suppress("DEPRECATION")
                val legacy = runCatching { service.windows.orEmpty() }.getOrDefault(emptyList())
                legacyCount = legacy.size
                rootsOf(legacy)
            },
            activeRoot = {
                runCatching { service.rootInActiveWindow }.getOrNull()?.let { root ->
                    activePackage = root.packageName
                    KeyguardRoot(runCatching { root.window }.getOrNull(), root)
                }
            },
            systemUi = { it.root.packageName?.toString() == SYSTEM_UI },
        )
        // 活动窗口是别的 App(锁屏上方显示的 App、来电)不算「藏起来」,那种情况照旧报找不到输入框
        lastScanHidden = pick.source == KeyguardRoots.Source.None && activePackage == null
        if (pick.source != KeyguardRoots.Source.Display) {
            Log.i(TAG, "keyguard: source=${pick.source.tag} legacy_windows=$legacyCount active_root=${activePackage ?: "none"}")
        }
        return pick.roots
    }

    private fun credentialFields(): List<CredentialTarget> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()
        lastScanHidden = false
        if (!power.isInteractive || !keyguard.isKeyguardLocked || !keyguard.isDeviceLocked) return emptyList()
        val service = ScreenAccessibility.instance.value ?: return emptyList<CredentialTarget>().also { Log.i(TAG, "keyguard: accessibility off") }
        val fields = mutableListOf<CredentialTarget>()
        val pinPads = mutableListOf<CredentialTarget>()
        var passwordNodes = 0
        for (window in keyguardRoots(service)) {
            val root = window.root
            val digits = mutableSetOf<Char>()
            val candidates = mutableListOf<AccessibilityNodeInfo>()
            val padKeys = mutableListOf<KeyguardPinPad.DigitKey>()
            fun visit(n: AccessibilityNodeInfo, depth: Int, sim: Boolean = false) {
                if (depth > 40) return
                val id = n.viewIdResourceName.orEmpty()
                val simChallenge = sim || "sim" in id.lowercase()
                if (n.isVisibleToUser && !simChallenge) {
                    if (n.isPassword) candidates += n
                    else KeyguardFields.digitKey(n.text?.toString(), n.contentDescription?.toString())?.let { digit ->
                        digits += digit
                        if (n.isEnabled && (n.isClickable || n.isFocusable)) {
                            val bounds = Rect().also(n::getBoundsInScreen)
                            padKeys += KeyguardPinPad.DigitKey(digit,
                                KeyguardPinPad.Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom))
                        }
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1, simChallenge) }
            }
            visit(root, 0)
            passwordNodes += candidates.size
            val pad = KeyguardFields.isDigitPad(digits)
            for (n in candidates) {
                val cls = n.inputType and InputType.TYPE_MASK_CLASS
                val kind = CredentialKind.entries.singleOrNull { kind ->
                    KeyguardFields.matches(kind, n.viewIdResourceName.orEmpty(), n.className?.toString().orEmpty(), n.isPassword,
                        n.isEditable, numeric = cls == InputType.TYPE_CLASS_NUMBER, untyped = n.inputType == InputType.TYPE_NULL, digitPad = pad)
                } ?: continue
                fields += CredentialTarget(n, window, kind)
            }
            val bounds = window.bounds
            if (KeyguardPinPad.matches(padKeys,
                    KeyguardPinPad.Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom))) {
                pinPads += CredentialTarget(null, window, CredentialKind.Pin)
            }
        }
        // 有密码节点时沿用原路径,即使它无法识别也不猜测;没有时才考虑纯数字 PIN 页。
        return if (passwordNodes == 0) pinPads else fields
    }

    override suspend fun enter(credential: DeviceCredential): Boolean {
        if (!credentialReady(credential.kind)) return false
        return withContext(Dispatchers.IO) {
            val bytes = ByteArray(credential.value.size) { credential.value[it].code.toByte() }
            try { runCatching { helper()?.enterDeviceCredential(credential.kind.ordinal, bytes) == true }.getOrDefault(false) }
            finally { bytes.fill(0) }
        }
    }

    private companion object {
        const val TAG = "HuangerDeviceAccess"
        const val SYSTEM_UI = "com.android.systemui"
        const val NOTIFICATION_PANEL = "$SYSTEM_UI:id/notification_panel"
        /** AOSP 锁屏面板对这两个动作都调 showPrimaryBouncer;优先上滚。 */
        val PANEL_ACTIONS = listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id)
        const val PANEL_WAIT_MS = 750L
        const val PANEL_POLL_MS = 100L
    }
}
