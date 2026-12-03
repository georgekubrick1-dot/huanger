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
        val flags = runCatching { displays?.getDisplay(displayId)?.flags }.getOrNull() ?: return false
        return independent(flags, OWN_GROUP, ALWAYS_UNLOCKED)
    }

    /** 此刻所有这样的屏(主屏除外)。读不到时为空。 */
    fun all(displays: DisplayManager?): List<Display> =
        runCatching { displays?.displays?.filter { it.displayId != Display.DEFAULT_DISPLAY && independent(it.flags, OWN_GROUP, ALWAYS_UNLOCKED) } }
            .getOrNull().orEmpty()

    /** 同时带「自成一组」和「不受锁屏」两项才算。 */
    internal fun independent(flags: Int, ownGroup: Int, alwaysUnlocked: Int): Boolean =
        flags and ownGroup != 0 && flags and alwaysUnlocked != 0
}
