package ai.xianhuang.agent.cap.phone.setup

import android.os.Build
import ai.xianhuang.agent.core.device.DeviceProfile
import ai.xianhuang.agent.core.device.VendorFamily

/**
 * 小米系(MIUI / HyperOS,含红米、POCO)的两处限制,配对和无障碍都绕不开:
 * - 系统自己的通知样式会吃掉通知里的输入框:不开无障碍时,配对码在通知里填不进去(要改成「原生样式」,或开无障碍让闲晃自己读码);
 * - 经 adb 改系统设置(`settings put`、`pm grant`)要先在开发者选项里打开「USB 调试(安全设置)」:
 *   没打开时,配对后替用户打开无障碍、无障碍被系统停掉后自动重开,都会被系统拒绝。
 */
object XiaomiSystem {
    /** 厂商族查设备档案([DeviceProfile.family]),不再自己维护品牌名单。 */
    fun matches(manufacturer: String?, brand: String?): Boolean =
        DeviceProfile.family(manufacturer, brand) == VendorFamily.Xiaomi

    val isXiaomi: Boolean by lazy { matches(Build.MANUFACTURER, Build.BRAND) }

    /** 命令被拒的输出里常见的几种说法(小米没开「USB 调试(安全设置)」时 settings put / pm grant 就是这样失败的)。 */
    fun deniedBySecurity(detail: String?): Boolean {
        val d = detail?.lowercase() ?: return false
        return "securityexception" in d || "permission denial" in d || "not allowed" in d || "exception occurred while executing" in d
    }
}
