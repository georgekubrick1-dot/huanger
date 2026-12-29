package ai.xianhuang.agent.cap.phone.a11y

import android.view.Display

/**
 * 无障碍全局「返回」能不能发:它投到系统焦点屏,不认屏号。只有活动窗口所在的屏恰好就是 Huanger 屏
 * (且不是用户主屏)时才发;活动窗口在主屏、在别的屏、同时在几块屏上、或读不到(安卓 11 以下读不到副屏窗口)都不发,
 * 宁可这一步报没效果,也不在用户主屏上按返回。
 */
internal object GlobalBackGate {
    fun allowed(displayId: Int, activeDisplays: Set<Int>): Boolean =
        displayId != Display.DEFAULT_DISPLAY && activeDisplays == setOf(displayId)
}
