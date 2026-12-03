package ai.xianhuang.agent.cap.phone.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import ai.xianhuang.agent.core.shell.A11yLossRecord
import ai.xianhuang.agent.core.shell.A11yObservation
import ai.xianhuang.agent.core.shell.A11yStartCheck
import ai.xianhuang.agent.core.shell.AccessibilityList
import ai.xianhuang.agent.core.shell.AccessibilityRepair
import ai.xianhuang.agent.core.shell.BootRestore
import ai.xianhuang.agent.core.shell.BuiltinShellControl
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.PermissionCommands
import ai.xianhuang.agent.core.shell.PermissionResult
import ai.xianhuang.agent.core.shell.RecoveryCapability
import ai.xianhuang.agent.core.shell.RecoveryInputs
import ai.xianhuang.agent.core.shell.RecoveryPermissions
import ai.xianhuang.agent.core.shell.RecoveryPolicy
import ai.xianhuang.agent.core.shell.RestoreOutcome
import ai.xianhuang.agent.core.shell.ShellCommandRunner
import ai.xianhuang.agent.settings.RecoverySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 内置助手的自动恢复和那几项能力。跑 shell 命令用 [runner](经助手或已配对的连接;两样都没有时不给);
 * 能力与开机结果记在 [settings];[control] 是内置助手本身。由 [ai.xianhuang.agent.cap.phone.PhoneServices] 建一份,
 * App 启动时由 [start] 开始看着连接。
 */
class BuiltinShellRecovery(
    context: Context,
    private val runner: ShellCommandRunner,
    private val settings: RecoverySettings,
    private val control: BuiltinShellControl,
) {
    private val app = context.applicationContext

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    val permissions: RecoveryPermissions by lazy {
        // 助手在运行(不论怎么起的)或配对过,命令就有路可走
        RecoveryPermissions({ runner.takeIf { control.status.value == BuiltinShellStatus.Running || control.paired } }, settings, app.packageName)
    }

    /**
     * 无障碍服务没在运行时自动打开它;结果([AccessibilityRepair.last])给设置页说一句。
     * App 自己有修改系统设置的授权(「重启后自动恢复」给的)就直接写,不必等助手;没有才经助手。
     */
    val accessibilityRepair = AccessibilityRepair(
        restart = { gap -> if (canWriteSecure()) restartDirectly(gap) else permissions.restartAccessibility(gap) },
        consent = { settings.consent.value },
        direct = ::canWriteSecure,
    )

    /** 自动打开无障碍此刻的情形([ai.xianhuang.agent.core.shell.A11yFix]),放进发给网关的设备状态。 */
    fun a11yFix(): String = accessibilityRepair.diagnosis(accessibility.value, control.status.value, userUnlocked.value)

    private fun canWriteSecure() =
        app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /**
     * 假连接自愈第二步:服务实例在却读不到任何窗口时,经系统设置把闲晃的服务去掉再加回,让系统重新绑定一条新连接。
     * 和自动修复([accessibilityRepair])同一套写法、同一个开关:用户关了「替我打开无障碍」、或没有写系统设置的路
     * (App 自己没授权、内置助手也不在)时返回 null,不做。去掉的那一下不算用户关了无障碍(见 [ScreenAccessibility.expectSelfRestart])。
     * 不要 adb 线:用的是 App 已有的授权或已在运行的内置助手。
     */
    suspend fun rebindAccessibility(): PermissionResult? {
        if (!settings.consent.value.wants(RecoveryCapability.Accessibility)) return null
        val direct = canWriteSecure()
        if (!direct && control.status.value != BuiltinShellStatus.Running) return null
        ScreenAccessibility.expectSelfRestart(REBIND_WINDOW_MS)
        return if (direct) restartDirectly(AccessibilityRepair.GAP_MS) else permissions.restartAccessibility(AccessibilityRepair.GAP_MS)
    }

    /** 和 [RecoveryPermissions.restartAccessibility] 同样的步骤,只是由 App 自己写系统设置:没有就加上,有却没绑定就去掉再加回。 */
    private suspend fun restartDirectly(gapMs: Long): PermissionResult = withContext(Dispatchers.IO) {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun read() = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        fun write(list: String) {
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.ifEmpty { null })
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, if (list.isEmpty()) 0 else 1)
        }
        try {
            val current = read()
            if (AccessibilityList.contains(current, me)) {
                write(AccessibilityList.without(current, me))
                withContext(NonCancellable) {
                    delay(gapMs)
                    // 加回失败时把原来的列表(连同总开关)写回,不让 Huanger 从列表里消失;这次仍按加回失败报
                    try {
                        write(AccessibilityList.with(read(), me))
                    } catch (e: Exception) {
                        runCatching { write(current.orEmpty()) }
                        throw e
                    }
                }
            } else {
                write(AccessibilityList.with(current, me))
            }
            PermissionResult.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * 助手每次变成运行中(刚配对完、掉线后重起、App 启动时本来就配过对、开机自动恢复连上),就把默认打开、
     * 用户没关掉、还没生效的几项补上。这几条路最后都落到同一个状态,所以只在这里看,不在各处分别调。
     * 同时看着无障碍服务:没在运行、又有办法写系统设置(App 自己有授权或助手在运行)时,自动打开它。
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch { permissions.applyWhenRunning(control.status) }
        val service = accessibility
        // 启动时看一眼:被强行停止后系统会把服务从列表里拿掉,或者在列表里却迟迟不绑定;记下来给诊断信息
        val initial = service.value
        val seen = settings.accessibilitySeen
        scope.launch {
            val connected = withTimeoutOrNull(A11yStartCheck.CONNECT_WAIT_MS) { service.first { it.connected } } != null
            A11yStartCheck.loss(initial, connected, seen)?.let {
                settings.recordA11yLoss(A11yLossRecord(it, System.currentTimeMillis()))
            }
        }
        scope.launch { service.collect { if (it.connected) settings.accessibilitySeen = true } }
        scope.launch { accessibilityRepair.watch(service, control.status, userUnlocked) }
    }

    /**
     * 开机后用户解锁过没有([UserManager.isUserUnlocked]):没解锁时无障碍服务本来就绑不上,自动修复先不动;
     * 收到 [Intent.ACTION_USER_UNLOCKED] 时重读一次,让自动修复再判断。整个进程一份。
     */
    private val userUnlocked: StateFlow<Boolean> by lazy {
        fun read() = runCatching { app.getSystemService(UserManager::class.java)?.isUserUnlocked }.getOrNull() != false
        callbackFlow {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { trySend(read()) }
            }
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(receiver, filter)
            trySend(read()) // 注册前后之间的变化
            awaitClose { runCatching { app.unregisterReceiver(receiver) } }
        }.stateIn(scope, SharingStarted.Eagerly, read())
    }

    /** 系统列表里有没有 Huanger(跟着系统设置的变化)和服务实例是否连着(跟着连上、断开)。整个进程一份。 */
    val accessibility: StateFlow<A11yObservation> by lazy { serviceObservations() }

    private fun serviceObservations(): StateFlow<A11yObservation> {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun enabled() = AccessibilityList.contains(Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), me)
        val listChanges = callbackFlow {
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { trySend(Unit) }
            }
            cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
            send(Unit)
            awaitClose { cr.unregisterContentObserver(observer) }
        }
        return combine(listChanges, ScreenAccessibility.instance) { _, service -> A11yObservation(enabled(), service != null) }
            .stateIn(scope, SharingStarted.Eagerly, A11yObservation(enabled(), ScreenAccessibility.instance.value != null))
    }

    /** 解除配对:先趁连接还在收回授权,再删配对。 */
    suspend fun unpair() {
        val a11yApplied = settings.consent.value.isApplied(RecoveryCapability.Accessibility)
        val result = permissions.revokeAll()
        // 连接已经不在时,无障碍服务至少能自己关掉;电池白名单和修改系统设置的授权只能靠连接收回
        if (result != PermissionResult.Done && a11yApplied) {
            runCatching { ScreenAccessibility.instance.value?.disableSelf() }
        }
        control.unpair()
    }

    /** 开机后按已生效的「重启后自动恢复」重新打开无线调试并重起助手;不需要动手时返回 null。 */
    suspend fun restoreAfterBoot(): RestoreOutcome? {
        // 没配对过(助手是电脑经 USB 起的):Huanger 自己起不来助手,不去动无线调试
        if (!control.paired) return null
        val holds = app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        when (BootRestore.gate(Build.VERSION.SDK_INT, settings.consent.value, holds)) {
            BootRestore.Gate.Skip -> return null
            BootRestore.Gate.PermissionMissing -> return RestoreOutcome.PermissionMissing.also(settings::recordRestore)
            BootRestore.Gate.Act -> Unit
        }
        val cr = app.contentResolver
        // 能力检测:写入被拒(抛异常/返回 false)或写了读回来不是 1,都当这台手机不支持
        val written = DeveloperSettings.turnOnWirelessDebugging(cr) && DeveloperSettings.wirelessDebugging(cr)
        if (!written) return RestoreOutcome.SettingUnavailable.also(settings::recordRestore)
        return reconnect().also(settings::recordRestore)
    }

    /**
     * 闲晃被覆盖安装(更新)后:系统杀掉了旧进程,经 adb 起的助手也跟着没了,旧助手又因为 APK 路径变了不会被收下。
     * 收到 MY_PACKAGE_REPLACED 时就重起助手,不等用户打开闲晃。无线调试还开着就直接连(用已配对的钥匙,不需要额外授权);
     * 关着时只在「重启后自动恢复」或「自动打开无线调试」开着、且拿着授权时替用户打开。结果记下来给诊断信息和上报用;没配对过或用不着时返回 null。
     */
    suspend fun restoreAfterUpdate(): RestoreOutcome? {
        if (!control.paired) return null
        if (control.status.value == BuiltinShellStatus.Running) return RestoreOutcome.Restored.also(settings::recordUpdateRestore)
        val cr = app.contentResolver
        if (!DeveloperSettings.wirelessDebugging(cr)) {
            val holds = app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            val consent = settings.consent.value
            // 「重启后自动恢复」或「自动打开无线调试」任一项开着,都算用户同意在这种时候替他打开
            val gate = BootRestore.gate(Build.VERSION.SDK_INT, consent, holds).let {
                if (it == BootRestore.Gate.Skip && holds && consent.wants(RecoveryCapability.AutoWirelessDebugging)) BootRestore.Gate.Act else it
            }
            when (gate) {
                BootRestore.Gate.Skip -> return RestoreOutcome.SettingUnavailable.also(settings::recordUpdateRestore)
                BootRestore.Gate.PermissionMissing -> return RestoreOutcome.PermissionMissing.also(settings::recordUpdateRestore)
                BootRestore.Gate.Act -> Unit
            }
            val written = DeveloperSettings.turnOnWirelessDebugging(cr) && DeveloperSettings.wirelessDebugging(cr)
            if (!written) return RestoreOutcome.SettingUnavailable.also(settings::recordUpdateRestore)
        }
        return reconnect().also(settings::recordUpdateRestore)
    }

    /** 按 [RecoveryPolicy] 重连到恢复或该停为止,限时 [BOOT_BUDGET_MS](广播 goAsync 之后约一分钟)。 */
    private suspend fun reconnect(): RestoreOutcome {
        val cr = app.contentResolver
        val outcome = withTimeoutOrNull(BOOT_BUDGET_MS) {
            RecoveryPolicy.recover(
                inputs = {
                    RecoveryInputs(
                        paired = control.paired,
                        // 不在信任的 Wi-Fi 上时系统会把开关拨回去:每轮重读,拨回去就停
                        wirelessDebugging = DeveloperSettings.wirelessDebugging(cr),
                        status = control.status.value,
                    )
                },
                attempt = { control.retry() },
            )
        }
        return if (outcome?.recovered == true) RestoreOutcome.Restored else RestoreOutcome.NotRecovered
    }

    private companion object {
        /** 开机广播 goAsync 之后约有一分钟;留余量。 */
        const val BOOT_BUDGET_MS = 50_000L
        /** 自愈去掉再加回服务时,这么久之内的解绑都算闲晃自己重启的。 */
        const val REBIND_WINDOW_MS = 15_000L
    }
}
