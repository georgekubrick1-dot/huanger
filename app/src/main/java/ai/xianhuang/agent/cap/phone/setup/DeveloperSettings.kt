package ai.xianhuang.agent.cap.phone.setup

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * 引导要看的系统开关,以及跳到对应设置页的 Intent。
 * 「USB 调试」「无线调试」没有公开的跳转入口:进开发者选项,并按原版设置的做法高亮那一行;不认这个参数的手机就停在开发者选项顶部。
 */
object DeveloperSettings {
    /** 原版的全局设置项;未公开常量,按名字读。 */
    const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    /** 原版开发者选项里「无线调试」一行的 key,用来高亮。 */
    private const val WIRELESS_DEBUGGING_KEY = "toggle_adb_wireless"
    /** 原版开发者选项里「USB 调试」一行的 key。 */
    private const val USB_DEBUGGING_KEY = "enable_adb"
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    val developerOptionsUri: Uri = Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
    val wirelessDebuggingUri: Uri = Settings.Global.getUriFor(ADB_WIFI_ENABLED)
    val usbDebuggingUri: Uri = Settings.Global.getUriFor(Settings.Global.ADB_ENABLED)

    fun developerOptions(cr: ContentResolver): Boolean =
        Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** 没写过这一项(从没开过)按关着算;读不准的手机由引导页的「我已经打开了」兜底。 */
    fun wirelessDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, ADB_WIFI_ENABLED, 0) == 1

    /**
     * 系统里没有无线调试这一项。原版(安卓 11 起)开机时总会把这项设置按当前状态写成 0 或 1,所以开着关着都读得到;
     * 一直没有这一项,说明系统没带无线调试。读的时候出错(系统不让读)不下结论,按有算。
     */
    fun wirelessDebuggingMissing(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.getString(cr, ADB_WIFI_ENABLED) == null }.getOrDefault(false)

    /**
     * 设置 App 里没有无线调试的组件:原版(安卓 11 起)的设置 App 总带着「无线调试」快捷开关 [WIRELESS_DEBUGGING_TILE]
     * (没启用也在),没有它多半是厂商把无线调试整个拿掉了(荣耀 Play7T 这类:设置项 adb_wifi_enabled 还在,开发者选项里没有这一行)。
     * 注意 android.settings.ADB_WIFI_SETTINGS 不能用来判断:原版设置里也没有页面接它。只是线索,引导据此先说明,不拦人;
     * 设置 App 看不见、问不到(系统不让问)不下结论,按有算。
     */
    fun wirelessDebuggingPageMissing(pm: PackageManager): Boolean = runCatching {
        pm.getPackageInfo(SETTINGS_PACKAGE, 0)
        pm.getServiceInfo(ComponentName(SETTINGS_PACKAGE, WIRELESS_DEBUGGING_TILE), PackageManager.MATCH_DISABLED_COMPONENTS)
        false
    }.getOrElse { e -> e is PackageManager.NameNotFoundException && settingsVisible(pm) }

    /** 设置 App 本身看得见(看不见时查不到组件不能说明什么)。 */
    private fun settingsVisible(pm: PackageManager): Boolean =
        runCatching { pm.getPackageInfo(SETTINGS_PACKAGE, 0); true }.getOrDefault(false)

    /** 原版设置 App 里「无线调试」快捷开关的类名。 */
    internal const val WIRELESS_DEBUGGING_TILE = "com.android.settings.development.qstile.DevelopmentTiles\$WirelessDebugging"

    /**
     * 系统里打不开「开发者选项」页:跳过去的 Intent 没有页面接(有的运行环境不带安卓的系统设置)。
     * 问不到(系统不让问)不下结论,按有算。
     */
    fun developerOptionsPageMissing(pm: PackageManager): Boolean =
        runCatching { pm.resolveActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), 0) == null }.getOrDefault(false)

    /**
     * 把无线调试开关写成打开(要有修改系统设置的授权)。写入被拒(抛异常或返回 false)返回 false;
     * 写进去之后系统还可能马上拨回去(见 [ai.xianhuang.agent.core.shell.WirelessDebuggingAutoOn]),由调用方再读。
     */
    fun turnOnWirelessDebugging(cr: ContentResolver): Boolean = runCatching { writeWirelessDebuggingOn(cr) }.getOrDefault(false)

    /** 同 [turnOnWirelessDebugging],只是写入被拒时把异常抛出来,好把系统给的原因带到界面上。 */
    fun writeWirelessDebuggingOn(cr: ContentResolver): Boolean = Settings.Global.putInt(cr, ADB_WIFI_ENABLED, 1)

    fun usbDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1

    /** 把 USB 调试写成打开(要有修改系统设置的授权)。写入被拒返回 false。 */
    fun turnOnUsbDebugging(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1) }.getOrDefault(false)

    /** 「关于手机」,版本号在这里(有的手机在它下面的「软件信息」里)。 */
    fun aboutPhone(): List<Intent> = listOf(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    /**
     * 先用公开入口;荣耀/华为等机型这个入口查得到却打不开(页面没导出,抛 SecurityException),
     * 再按设置 App 里开发者选项页的类名直接开,最后退回设置首页。由 MainActivity.openFirst 逐个试。
     */
    fun developerOptionsPage(): List<Intent> = listOf(
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
    ) + DEVELOPER_OPTIONS_CLASSES.map { Intent().setComponent(ComponentName(SETTINGS_PACKAGE, it)) } +
        Intent(Settings.ACTION_SETTINGS)

    private const val SETTINGS_PACKAGE = "com.android.settings"
    /** 设置 App 里开发者选项页的类名:新版原生(荣耀 MagicOS 沿用)、旧版原生/华为 EMUI。 */
    internal val DEVELOPER_OPTIONS_CLASSES = listOf(
        "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity",
        "com.android.settings.Settings\$DevelopmentSettingsActivity",
        "com.android.settings.DevelopmentSettings",
    )

    fun usbDebuggingPage(): List<Intent> = highlighted(USB_DEBUGGING_KEY)

    fun wirelessDebuggingPage(): List<Intent> = highlighted(WIRELESS_DEBUGGING_KEY)

    private fun highlighted(key: String): List<Intent> {
        val highlight = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(EXTRA_FRAGMENT_ARG_KEY, key)
            .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, key) })
        return listOf(highlight) + developerOptionsPage()
    }

    fun wifiPage(): List<Intent> = listOf(Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS))
}
