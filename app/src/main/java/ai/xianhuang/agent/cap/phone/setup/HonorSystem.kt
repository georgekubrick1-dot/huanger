package ai.xianhuang.agent.cap.phone.setup

import android.os.Build

/**
 * 荣耀(MagicOS)上无线调试的两处不同(LSA-AN00 / MagicOS 8.0 / 安卓 14 实测):
 * - adbd 跟着「USB 调试」走:USB 调试关着时 adbd 不运行,无线调试开关显示打开也没有端口可连;
 * - 设置从「无线调试」页返回开发者选项时,会按 USB 线在不在把 USB 调试重写一遍,没插线就写成关
 *   (`DevelopmentSettings.onResume` 按 `sys.usb.state` 里有没有 adb 写 `adb_enabled`)。
 * 所以用户照着引导开完无线调试、退回开发者选项,助手就连不上了。
 */
object HonorSystem {
    fun matches(manufacturer: String?, brand: String?): Boolean =
        manufacturer.equals("honor", ignoreCase = true) || brand.equals("honor", ignoreCase = true)

    val isHonor: Boolean by lazy { matches(Build.MANUFACTURER, Build.BRAND) }
}
