package ai.xianhuang.agent.task

import android.hardware.display.DisplayManager
import android.view.Display

/**
 * 这一步作用的屏是否不受主屏熄屏/锁屏影响:只有 Huanger 自己建的、自成显示组的可信虚拟屏
 * (安卓 13 起带 OWN_DISPLAY_GROUP + ALWAYS_UNLOCKED,见 ShellService.displayFlags)才算。
 * 主屏、非可信虚拟屏(和主屏同组,主屏睡它也睡)、读不到的一律不算。
 */
object OffMainDisplay {
    /** Display.FLAG_OWN_DISPLAY_GROUP(隐藏常量);按名字取不到用原版的值。 */
    private val OWN_GROUP: Int = runCatching { Display::class.java.getField("FLAG_OWN_DISPLAY_GROUP").getInt(null) }.getOrDefault(1 shl 8)
    /** Display.FLAG_ALWAYS_UNLOCKED(隐藏常量)。 */
    private val ALWAYS_UNLOCKED: Int = runCatching { Display::class.java.getField("FLAG_ALWAYS_UNLOCKED").getInt(null) }.getOrDefault(1 shl 9)

    fun of(displays: DisplayManager?, displayId: Int): Boolean {
        if (displayId == Display.DEFAULT_DISPLAY || displayId < 0) return false
        val display = runCatching { displays?.getDisplay(displayId) }.getOrNull() ?: return false
        if (!independent(display.flags, OWN_GROUP, ALWAYS_UNLOCKED)) return false
        val main = runCatching { displays?.getDisplay(Display.DEFAULT_DISPLAY)?.state }.getOrNull() ?: Display.STATE_UNKNOWN
        return !wentOutWithMain(main, runCatching { display.state }.getOrDefault(Display.STATE_UNKNOWN))
    }

    /** [displayId] 这块后台屏此刻是不是跟着主屏一起灭了(见 [wentOutWithMain]);主屏、读不到的不算。 */
    fun dark(displays: DisplayManager?, displayId: Int): Boolean {
        if (displayId == Display.DEFAULT_DISPLAY || displayId < 0) return false
        val state = runCatching { displays?.getDisplay(displayId)?.state }.getOrNull() ?: return false
        val main = runCatching { displays?.getDisplay(Display.DEFAULT_DISPLAY)?.state }.getOrNull() ?: return false
        return wentOutWithMain(main, state)
    }

    /**
     * 带着「自成一组」的标记、实际却跟着主屏一起灭了:主屏熄着,这块屏也是灭的或打盹的。
     * 0.7.3.13 Galaxy S23(安卓 16):后台屏带 OWN_DISPLAY_GROUP,系统仍把它放在主屏那一组(displayGroupId 0),
     * 按电源键后它和主屏同步变成 OFF/DOZE,读屏读不出、点按被系统丢弃;9 次息屏用例没有一次在后台屏上办成。
     * 这样的屏按受主屏影响算,等解锁。状态读不到(UNKNOWN)时不下这个结论。
     */
    internal fun wentOutWithMain(mainState: Int, state: Int): Boolean = dark(mainState) && dark(state)

    private fun dark(state: Int): Boolean =
        state == Display.STATE_OFF || state == Display.STATE_DOZE || state == Display.STATE_DOZE_SUSPEND

    /** 此刻所有这样的屏(主屏除外)。读不到时为空。 */
    fun all(displays: DisplayManager?): List<Display> =
        runCatching { displays?.displays?.filter { it.displayId != Display.DEFAULT_DISPLAY && independent(it.flags, OWN_GROUP, ALWAYS_UNLOCKED) } }
            .getOrNull().orEmpty()

    /**
     * 手机还没接上、后台屏还没建时,接下来要建的屏会不会不受主屏影响:不是前台模式、安卓 13 起(shell 才建得出可信屏,
     * 见 ShellService.displayFlags)。建出来不可信的,接上之后按 [of] 的实际读数走。
     */
    fun beforeFirstUse(acquired: Boolean, foreground: Boolean, sdk: Int): Boolean = !acquired && !foreground && sdk >= 33

    /** 同时带「自成一组」和「不受锁屏」两项才算。 */
    internal fun independent(flags: Int, ownGroup: Int, alwaysUnlocked: Int): Boolean =
        flags and ownGroup != 0 && flags and alwaysUnlocked != 0
}
