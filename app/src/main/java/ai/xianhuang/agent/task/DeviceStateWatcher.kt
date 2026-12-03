package ai.xianhuang.agent.task

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.view.Display
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * 设备状态:主屏是否不可操作(熄屏或锁屏)、系统整体是否睡了,以及 Agent 的 App 任务是否被用户挪到了主屏。
 * 主屏熄了,主屏上注入的触摸会被丢弃,所以主屏熄屏也按「锁屏」处理;可信后台虚拟屏自成一组,
 * 系统没睡时不受主屏熄屏/锁屏影响(见 [TaskGate])。
 */
class DeviceStateWatcher(
    context: Context,
    private val topTaskId: (displayId: Int) -> Int,
) {
    private val appContext = context.applicationContext
    private val power = appContext.getSystemService(PowerManager::class.java)
    private val keyguard = appContext.getSystemService(KeyguardManager::class.java)
    private val displays = appContext.getSystemService(DisplayManager::class.java)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = LockState({
        val interactive = power.isInteractive
        LockState.Reading(interactive, keyguard.isKeyguardLocked, keyguard.isDeviceLocked, mainScreenOn(), backgroundAwake(interactive))
    }, scope)

    /** 每块可信后台屏的 PowerManager(取自那块屏的 Context),按屏号缓存;屏没了就丢掉。 */
    private val displayPower = java.util.concurrent.ConcurrentHashMap<Int, PowerManager>()

    /**
     * 可信后台虚拟屏那一组醒没醒。安卓 16 起(displayPowerManagerApis)PowerManager.isInteractive 只看这个 Context
     * 所在的屏:App 的 Context 在主屏上,主屏一熄就是 false,哪怕可信屏那一组还醒着(模拟器 安卓 16 实测);
     * 所以要拿那块屏自己的 Context 去问。更早的系统上这样问到的仍是全局值,和以前一样。
     * 没有可信后台屏、或读不到时用 [interactive]。
     */
    private fun backgroundAwake(interactive: Boolean): Boolean {
        val trusted = OffMainDisplay.all(displays)
        if (trusted.isEmpty()) return interactive
        return trusted.any { d ->
            runCatching {
                displayPower.getOrPut(d.displayId) { appContext.createDisplayContext(d).getSystemService(PowerManager::class.java) }.isInteractive
            }.getOrDefault(interactive)
        }
    }
    val locked: StateFlow<Boolean> = lock.locked
    /** 系统整体睡了(见 [LockState.Reading.asleep]);主屏熄了而可信虚拟屏还亮着时为 false。 */
    val asleep: StateFlow<Boolean> = lock.asleep

    /**
     * 主屏自己亮没亮。安卓 13 起 isInteractive 看的是所有显示组:可信虚拟屏亮着时,用户按电源键熄了主屏它仍是 true,
     * 也不发 SCREEN_OFF 广播(vivo X60 安卓 13 实测),所以主屏熄没熄要看主屏自己的状态。读不到时按 isInteractive。
     */
    private fun mainScreenOn(): Boolean =
        displays?.getDisplay(Display.DEFAULT_DISPLAY)?.let { it.state == Display.STATE_ON || it.state == Display.STATE_VR } ?: power.isInteractive

    /** 主屏状态一变就重读(只熄主屏时没有 SCREEN_OFF 广播)。 */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) { if (displayId == Display.DEFAULT_DISPLAY) lock.refresh() }
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) { displayPower.remove(displayId) }
    }

    // 只用广播当作「该重新看一眼」的信号,状态本身每次都从系统读,不靠广播顺序推断
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            lock.refresh()
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        runCatching { displays?.registerDisplayListener(displayListener, android.os.Handler(android.os.Looper.getMainLooper())) }
        lock.refresh() // 注册前后之间的变化
    }

    /**
     * 轮询两块屏最上面的任务:[taskId] 不在虚拟屏最上面、却在主屏最上面,就是被用户挪走了。
     * 每次「挪走」只发一次,挪回来后再被挪走会再发。查询失败(shell 断开)时跳过这一轮。
     * [displayId] 每轮重读:用户接管期间 App 在接管屏上(见 AgentDisplay.contentDisplayId)。
     */
    fun taskMovedAway(displayId: () -> Int, taskId: Int): Flow<Unit> = flow {
        var away = false
        while (true) {
            val now = runCatching {
                isMovedAway(topTaskId(displayId()), topTaskId(Display.DEFAULT_DISPLAY), taskId)
            }.getOrNull()
            if (now != null) {
                if (now && !away) emit(Unit)
                away = now
            }
            delay(POLL_MS)
        }
    }

    fun close() {
        runCatching { appContext.unregisterReceiver(receiver) }
        runCatching { displays?.unregisterDisplayListener(displayListener) }
        scope.cancel()
    }

    companion object {
        const val POLL_MS = 500L

        internal fun isMovedAway(agentTop: Int, mainTop: Int, taskId: Int) =
            taskId >= 0 && agentTop != taskId && mainTop == taskId
    }
}

/**
 * 主屏是否不可操作(熄屏或锁屏)。广播来了重读一次;但解锁时系统先发 USER_PRESENT,
 * [android.app.KeyguardManager.isKeyguardLocked] 要等锁屏界面真的退下去才变,这一刻读到的还是「锁着」,
 * 之后不会再有广播。所以只要有人在看这份状态、且上一次读到的还是「锁着」(熄屏也是锁着的一种),
 * 就每 [DeviceStateWatcher.POLL_MS] 重读一次,直到读到解锁。熄屏期间同样重读:SCREEN_ON / USER_PRESENT
 * 在部分 ROM 上会漏发,若只等广播,亮屏解锁后没有任何事件触发重读,任务就永远停在「等你解锁手机」(#638)。
 * 轮询的判据用 [Reading.locked](= 熄屏或 deviceLocked),而不是 keyguardLocked:部分 ROM 上锁屏界面
 * 先于设备解锁状态退下去(keyguardLocked 已变 false、deviceLocked 仍 true),若只看 keyguardLocked 会提前停轮询,
 * 任务就卡在「等你解锁手机」(#590 / #627)。
 */
internal class LockState(private val read: () -> Reading, scope: CoroutineScope) {
    /**
     * [mainOn]:主屏自己亮着(见 DeviceStateWatcher.mainScreenOn);老读数没有它时与 [interactive] 相同。
     * [backgroundAwake]:可信后台虚拟屏那一组醒着(见 DeviceStateWatcher.backgroundAwake);没有那块屏时与 [interactive] 相同。
     */
    data class Reading(
        val interactive: Boolean,
        val keyguardLocked: Boolean,
        val deviceLocked: Boolean,
        val mainOn: Boolean = interactive,
        val backgroundAwake: Boolean = interactive,
    ) {
        /**
         * 锁屏判定用 [android.app.KeyguardManager.isDeviceLocked](设备是否真被 PIN/图案/密码锁着),
         * 而不是 [android.app.KeyguardManager.isKeyguardLocked]。后者在部分 ROM(如 HyperOS)解锁后仍会报 true,
         * 导致任务一直停在「等你解锁手机」(#590)。滑动解锁(无凭据)不算「锁着」,任务可以自己滑开。
         * [keyguardLocked] 仍保留在读数里(记录和排查用),判定和轮询都不再看它。
         */
        val locked get() = !interactive || !mainOn || deviceLocked

        /**
         * 系统整体睡了。安卓 13 起 isInteractive 只在所有显示组都熄了时才为 false:用户按电源键熄了主屏、
         * 而 Huanger 的可信虚拟屏(自成一组、[ai.xianhuang.agent.cap.phone.shell.DisplayAwake] 替它续亮)还亮着时仍为 true。
         * 有的 ROM(HyperOS 实测)主屏一熄就整机睡,这时为 true,虚拟屏上的 App 也不再画。
         * 安卓 16 起 App 读到的 isInteractive 只代表主屏,所以看可信屏那一组([backgroundAwake])。
         */
        val asleep get() = !backgroundAwake
    }

    @Volatile private var last = read()
    private val _locked = MutableStateFlow(last.locked)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()
    private val _asleep = MutableStateFlow(last.asleep)
    val asleep: StateFlow<Boolean> = _asleep.asStateFlow()

    fun refresh() {
        last = read()
        _locked.value = last.locked
        _asleep.value = last.asleep
    }

    init {
        scope.launch {
            combine(_locked.subscriptionCount, _asleep.subscriptionCount) { l, a -> l + a > 0 }.distinctUntilChanged().collectLatest { watched ->
                if (watched) {
                    refresh() // 订阅刚开始就重读一次,别让停更的旧值(漏掉的亮屏/解锁)多活一个轮询周期
                    while (watched) {
                        delay(DeviceStateWatcher.POLL_MS)
                        if (last.locked) refresh()
                    }
                }
            }
        }
    }
}
