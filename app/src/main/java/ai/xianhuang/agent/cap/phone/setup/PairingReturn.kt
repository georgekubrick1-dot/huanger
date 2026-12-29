package ai.xianhuang.agent.cap.phone.setup

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import ai.xianhuang.agent.cap.phone.a11y.GrantReturn
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility

/**
 * 配对成功后回到闲晃(0.7.3.5,0.7.3.4 红米全新安装回归 R1)。
 *
 * 配对是在系统「无线调试」页做完的:闲晃读到配对码、连上助手时,用户还停在系统设置里。以前没人把闲晃拉回前台,
 * 等开通的任务却马上接着做;这件事要是正好要用「设置」,副屏开它会被「应用正被用户占用」连着挡回来,第一件事就以没做完收尾。
 * 两层:
 * 1. [plan]:助手一连上([PairingCoordinator] 看着),用户还停在系统设置里就把闲晃拉回前台,做法同无障碍那一步的 [GrantReturn]
 *    (从无障碍服务拉起;厂商拦了后台拉起就替用户按返回)。
 * 2. [holdStep]:等开通的任务接着做之前,主屏上还开着系统设置就先等(TaskRun.awaitPhoneSetup);几秒内没被拉回(第 1 层在这台机上不灵),
 *    就在胶囊、通知上说一句「回到闲晃或离开系统设置」,用户一离开马上接着做。等有上限,到时照旧往下做。
 * 都只在引导配对、任务等开通这两处用;已经开通的人平时的任务不经过这里。
 */
object PairingReturn {
    /** 第 2 层:助手连上后先静静等这么久(拉起 + 按返回最多 [GrantReturn.FIRST_CHECK_MS] + 4 × [GrantReturn.CHECK_DELAY_MS]),还在设置里才提示。 */
    const val HOLD_GRACE_MS = 6_000L
    /** 第 2 层最多等这么久(同配对、授权拉回的时限);到了照旧往下做,不把任务一直压着。 */
    const val HOLD_MAX_MS = 10 * 60_000L

    /** 助手连上那一刻怎么回闲晃。 */
    enum class Plan {
        /** 不动:闲晃已经在前台,或用户已经去了别的 App。 */
        Stay,
        /** 只发一次拉起,不替用户按返回。 */
        Launch,
        /** 拉起;拉不起来、还停在设置页就替用户按返回(同 [GrantReturn.bringBack])。 */
        LaunchThenBack,
    }

    /**
     * [appInFront] 是闲晃的主界面此刻看得见;[serviceConnected] 是无障碍服务连着;[onMain] 是主屏上应用窗口的包名(见 [mainAppPackages]);
     * [settings] 是系统设置一类的包;[honor] 是荣耀。
     * - 无障碍连着:系统放行它的后台拉起,所以先确认用户还在系统设置里,去了别的 App 就不打扰。
     *   荣耀不按返回:从「无线调试」退回开发者选项,系统会在没插线时把 USB 调试关掉(见 [HonorSystem]),助手跟着停。
     * - 无障碍没连着(配对时被系统断开、码是在通知里填的):看不到窗口也按不了返回,只发一次普通拉起。设置页叠在闲晃任务上面时系统放行;
     *   用户已经去了别的 App 时系统自己会拦下,不会把人拽回来。
     */
    fun plan(appInFront: Boolean, serviceConnected: Boolean, onMain: Set<String>, settings: Set<String>, honor: Boolean): Plan = when {
        appInFront -> Plan.Stay
        !serviceConnected -> Plan.Launch
        !inSettings(onMain, settings) -> Plan.Stay
        honor -> Plan.Launch
        else -> Plan.LaunchThenBack
    }

    /** 等开通的任务接着做之前这一刻怎么办。 */
    enum class Hold {
        /** 接着做。 */
        Go,
        /** 先等着,什么都不说(助手正在连,或闲晃正在被拉回)。 */
        Wait,
        /** 等着,并告诉用户回到闲晃或离开系统设置。 */
        Hint,
    }

    /**
     * [inSettings] 是主屏上此刻开着系统设置(读不到窗口按不在算,不拦);[waitedMs] 是已经等了多久;
     * [connecting] 是助手正在配对、连接;[runningForMs] 是看到助手连上以来多久,没连上为 null。
     * 助手连上了才提示(这时说「已开通」才属实);正在连就先等它连上、等闲晃被拉回。
     * 既没连上也没在连(配对码不对、连不上):和以前一样往下走,由后面照实报助手没连上。
     */
    fun holdStep(inSettings: Boolean, waitedMs: Long, connecting: Boolean, runningForMs: Long?): Hold = when {
        !inSettings || waitedMs >= HOLD_MAX_MS -> Hold.Go
        runningForMs != null -> if (runningForMs >= HOLD_GRACE_MS) Hold.Hint else Hold.Wait
        connecting -> Hold.Wait
        else -> Hold.Go
    }

    /** 主屏上有系统设置的应用窗口:这时在副屏开「设置」会被「应用正被用户占用」挡住。 */
    fun inSettings(onMain: Set<String>, settings: Set<String>): Boolean = onMain.any { it in settings }

    /**
     * 用户主屏上各个应用窗口属于哪些包。只看应用窗口:闲晃画在上面的胶囊(无障碍浮层)、输入法、系统栏不算,
     * 所以用户点开胶囊看提示时不会被当成离开了设置。无障碍没连着、读不到时为空。
     */
    fun mainAppPackages(service: ScreenAccessibility?): Set<String> = runCatching {
        service?.windowsOn(Display.DEFAULT_DISPLAY).orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { it.root?.packageName?.toString() }.toSet()
    }.getOrDefault(emptySet())

    /**
     * 引导会把用户送去的系统设置页所在的包:[GrantReturn.settingsPackages] 加上这台机的设置首页、开发者选项实际落到的包。
     * 解析到系统的选择框(包名 android)不算:那不是设置页。
     */
    fun settingsPackages(context: Context): Set<String> = (GrantReturn.settingsPackages(context) +
        listOf(Settings.ACTION_SETTINGS, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).mapNotNull { action ->
            runCatching { context.packageManager.resolveActivity(Intent(action), 0)?.activityInfo?.packageName }.getOrNull()
        }) - SYSTEM_PACKAGE

    private const val SYSTEM_PACKAGE = "android"
}
