package ai.xianhuang.agent.device

import ai.xianhuang.agent.core.general.DeviceStatusInfo
import ai.xianhuang.agent.core.general.DeviceStatusSource
import android.app.ActivityManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings

/** 从系统接口读手机自身的状态(和「设置 › 存储」一样按 10^9 字节算 GB);每项单独读,读不到就留空。 */
class AndroidDeviceStatus(context: Context) : DeviceStatusSource {
    private val app = context.applicationContext

    override suspend fun read(): DeviceStatusInfo {
        val (total, free) = storage()
        val battery = runCatching { app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val level = battery?.let { b ->
            val l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val s = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (l >= 0 && s > 0) l * 100 / s else null
        }
        val charging = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)?.let {
            it == BatteryManager.BATTERY_STATUS_CHARGING || it == BatteryManager.BATTERY_STATUS_FULL
        }
        val mem = runCatching { ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) } }.getOrNull()
        val resolver = app.contentResolver
        val raw = runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()
        val max = runCatching { app.resources.getInteger(app.resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")) }
            .getOrNull()?.takeIf { it > 0 } ?: 255
        val auto = runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC }.getOrNull()
        return DeviceStatusInfo(
            storageTotalBytes = total, storageFreeBytes = free,
            batteryPercent = level, charging = charging,
            memoryTotalBytes = mem?.totalMem, memoryAvailableBytes = mem?.availMem,
            brightnessPercent = raw?.let { (it * 100 / max).coerceIn(0, 100) }, autoBrightness = auto,
            pluggedIn = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)?.takeIf { it >= 0 }?.let { it != 0 },
            network = network(), model = "${Build.MANUFACTURER} ${Build.MODEL}".trim(), android = Build.VERSION.RELEASE,
            defaultBrowser = defaultBrowser(),
            batteryVoltageMv = battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 },
            // 充满、插着不充时电流接近 0,报微安的机型上这么小的数和报毫安的分不开(见 batteryCurrentMa):只在真在充、真在耗时读
            batteryCurrentMa = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                ?.takeIf { it == BatteryManager.BATTERY_STATUS_CHARGING || it == BatteryManager.BATTERY_STATUS_DISCHARGING }?.let { currentMa() },
        )
    }

    /** 进出电池的瞬时电流(毫安):系统给的值一直在跳,隔 80 毫秒读 5 次取平均;这台手机不报就是 null。 */
    private suspend fun currentMa(): Int? = runCatching {
        val bm = app.getSystemService(BatteryManager::class.java) ?: return null
        val reads = ArrayList<Int>()
        repeat(5) { i ->
            if (i > 0) kotlinx.coroutines.delay(80)
            ai.xianhuang.agent.core.general.batteryCurrentMa(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW))?.let { reads += it }
        }
        reads.takeIf { it.isNotEmpty() }?.average()?.let { Math.round(it).toInt() }
    }.getOrNull()

    /** 打开 http 链接的默认 App;没设默认时系统给的是选择器(android 包),算没有。 */
    private fun defaultBrowser(): String? = runCatching {
        val pm = app.packageManager
        val info = pm.resolveActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://example.com")), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo ?: return null
        if (info.packageName == "android" || info.name.contains("ResolverActivity")) return null
        "${info.applicationInfo.loadLabel(pm)} (${info.packageName})"
    }.getOrNull()

    /** 整机存储:优先用 StorageStatsManager(和设置里一致,含系统分区),读不到退回数据分区的 StatFs。 */
    private fun storage(): Pair<Long?, Long?> = runCatching {
        val stats = app.getSystemService(StorageStatsManager::class.java)
        stats.getTotalBytes(StorageManager.UUID_DEFAULT) to stats.getFreeBytes(StorageManager.UUID_DEFAULT)
    }.getOrElse {
        runCatching { StatFs(Environment.getDataDirectory().path).let { it.totalBytes to it.availableBytes } }.getOrDefault(null to null)
    }.let { (t, f) -> t to f }

    private fun network(): String? = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }.getOrNull()
}
