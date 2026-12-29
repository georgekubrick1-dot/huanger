package ai.xianhuang.agent.cap.phone.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * 引导页「去无障碍设置」之后,服务一连上就把闲晃拉回前台接着引导(vivo Y37 0.6.14 中间包:授权后停在系统设置页,要用户自己回来)。
 *
 * 只在闲晃自己刚把用户送去无障碍设置([arm])后的一段时间里拉回,而且只拉一次:平时服务重连(系统回收重启、
 * 升级后自动恢复)不打断用户正在用的别的 App。
 *
 * 记下的时刻存在 SharedPreferences(墙上时间 + 开机编号),不只放内存:进程被冻结、回收重建后服务连上时也读得到;
 * 重启过手机(开机编号变了)就不算。
 *
 * vivo 有「后台弹出界面」权限,默认关着时后台 startActivity 不抛异常、直接没效果(0.6.14 RC1 真机就是这样)。
 * 所以拉起后再看一眼当前窗口:还停在系统设置里,就替用户按返回(无障碍的全局返回),设置页叠在闲晃的任务上,
 * 退几层就回到闲晃;用户已经去了别的 App 就不动。
 */
object GrantReturn {
    /** 送去设置后多久之内连上算这一次授权;超过就不拉了(用户多半已经去做别的事)。 */
    const val WINDOW_MS = 10 * 60_000L
    /** 拉起后先等这么久再看是否回到了闲晃(给正常拉起留足时间,免得返回键按到刚回来的闲晃上)。 */
    const val FIRST_CHECK_MS = 1_500L
    /** 每按一次返回后多久再看一次。 */
    const val CHECK_DELAY_MS = 700L
    /** 最多替用户按几次返回(无障碍设置 → 已下载应用 → 闲晃详情,vivo 上要两次)。 */
    const val MAX_BACKS = 4

    private const val TAG = "HuangerA11y"
    private const val PREFS = "grant_return"
    private const val KEY_AT = "armed_at"
    private const val KEY_BOOT = "armed_boot"

    /** 一次授权的记号:墙上时间和当时的开机编号。 */
    data class Arm(val at: Long, val boot: Int)

    /** 记号存哪儿;正式用 SharedPreferences,单测用内存。 */
    interface Store {
        fun read(): Arm?
        fun write(arm: Arm?)
    }

    class MemoryStore : Store {
        private var arm: Arm? = null
        override fun read(): Arm? = arm
        override fun write(arm: Arm?) { this.arm = arm }
    }

    private class PrefsStore(context: Context) : Store {
        private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun read(): Arm? {
            val at = prefs.getLong(KEY_AT, 0L)
            return if (at > 0L) Arm(at, prefs.getInt(KEY_BOOT, -1)) else null
        }
        // commit:arm 之后马上去设置页,进程可能随即被冻结;服务连上时可能已是新进程
        override fun write(arm: Arm?) {
            val e = prefs.edit()
            if (arm == null) e.remove(KEY_AT).remove(KEY_BOOT) else e.putLong(KEY_AT, arm.at).putInt(KEY_BOOT, arm.boot)
            e.commit()
        }
    }

    fun store(context: Context): Store = PrefsStore(context)

    fun bootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1)

    /** 闲晃把用户送去无障碍设置时调。 */
    fun arm(context: Context) {
        val a = Arm(System.currentTimeMillis(), bootCount(context))
        arm(store(context), a)
        Log.i(TAG, "grant-return armed at=${a.at} boot=${a.boot}")
    }

    @Synchronized
    fun arm(store: Store, arm: Arm) = store.write(arm)

    /** 服务连上时调:在时限内就消耗掉这次并返回 true(该拉回前台),否则 false。 */
    fun consume(context: Context): Boolean {
        val store = store(context)
        val armed = store.read()
        val now = System.currentTimeMillis()
        val boot = bootCount(context)
        val r = consume(store, now, boot)
        Log.i(TAG, "grant-return consume armed=${armed?.at ?: 0} armedBoot=${armed?.boot} now=$now boot=$boot -> $r")
        return r
    }

    @Synchronized
    fun consume(store: Store, now: Long, boot: Int): Boolean {
        val armed = store.read() ?: return false
        store.write(null)
        return shouldReturn(armed, now, boot)
    }

    fun shouldReturn(armed: Arm?, now: Long, boot: Int): Boolean =
        armed != null && armed.at > 0L && armed.boot == boot && now >= armed.at && now - armed.at <= WINDOW_MS

    /** 拉起之后看到当前窗口属于谁,下一步怎么办。 */
    enum class Step { Done, Back, GiveUp }

    /**
     * [active] 是当前活动窗口的包名(读不到为 null),[ours] 是闲晃自己,[settings] 是系统设置一类的包。
     * 回到闲晃就结束;还在设置里且没按够次数就按返回;读不到、去了别的 App、按够了就放手。
     * [maxBacks] 是最多替用户按几次返回;0 是只看不按(配对后在荣耀上,见 PairingReturn)。
     */
    fun next(active: String?, ours: String, settings: Set<String>, backs: Int, maxBacks: Int = MAX_BACKS): Step = when {
        active == ours -> Step.Done
        active != null && active in settings && backs < maxBacks -> Step.Back
        else -> Step.GiveUp
    }

    /** 设置页所在的包:系统设置本身,加上这台机打开无障碍设置时实际落到的包(厂商改过的设置)。 */
    fun settingsPackages(context: Context): Set<String> {
        val resolved = runCatching {
            context.packageManager.resolveActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), 0)?.activityInfo?.packageName
        }.getOrNull()
        return setOfNotNull("com.android.settings", resolved)
    }

    /**
     * 把闲晃拉回前台。无障碍设置页是从闲晃里打开的、多半叠在闲晃同一个任务上面,只把任务挪到前面看到的还是设置页;
     * 启动页是 singleTask,带 CLEAR_TOP 直接回到它,压在上面的设置页一起退掉。拉不起来(厂商拦了后台启动)就替用户按返回。
     * 配对成功后也走这里(见 PairingReturn):[settings]、[maxBacks] 由它给,[label] 只是日志里的名字。
     */
    fun bringBack(
        service: AccessibilityService,
        settings: Set<String> = settingsPackages(service),
        maxBacks: Int = MAX_BACKS,
        label: String = "grant-return",
    ) {
        if (!launch(service, label)) return
        val main = Handler(Looper.getMainLooper())
        fun check(backs: Int) {
            val active = runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull()
            when (next(active, service.packageName, settings, backs, maxBacks)) {
                Step.Done -> Log.i(TAG, "$label back in front after $backs back(s)")
                Step.Back -> {
                    val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    Log.i(TAG, "$label still in $active; global back #${backs + 1} ok=$ok")
                    main.postDelayed({ check(backs + 1) }, CHECK_DELAY_MS)
                }
                Step.GiveUp -> Log.i(TAG, "$label give up: active=$active backs=$backs")
            }
        }
        main.postDelayed({ check(0) }, FIRST_CHECK_MS)
    }

    /**
     * 只发一次「回到闲晃启动页」的拉起,不看结果;没有启动入口返回 false。
     * 无障碍服务连着时系统放行这次后台拉起(被系统绑定着的无障碍服务是安卓 10 起后台启动限制的例外);
     * 没连着时,只有设置页叠在闲晃任务上面(前台任务里有闲晃的页面)系统才放行,用户去了别的 App 会被系统拦下、什么都不发生。
     */
    fun launch(context: Context, label: String): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (launch == null) {
            Log.w(TAG, "$label bring back: no launch intent")
            return false
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { context.startActivity(launch) }
            .onSuccess { Log.i(TAG, "$label bring back: startActivity sent") }
            .onFailure { Log.w(TAG, "$label bring back failed", it) }
        return true
    }
}
