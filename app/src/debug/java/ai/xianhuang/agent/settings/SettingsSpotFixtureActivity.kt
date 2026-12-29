package ai.xianhuang.agent.settings

import ai.xianhuang.agent.task.TaskService
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * 只在 debug 包里有:不走说明卡、不等权限被永久拒,直接按各入口同样的 Intent 和 [SettingsSpot] 跳系统设置并亮起框,
 * 给真机验证「跳设置时高亮要点的那一项」用(dev 包不弹日程说明卡)。没有界面,跳完就关。
 *   adb shell am start -n xianhuang.mobile.dev/ai.xianhuang.agent.settings.SettingsSpotFixtureActivity --es page channel
 * page:exact_alarm(日程页卡片、RN 日程页同一路)、exact_alarm_notif(系统通知经中转页那一路)、app_notifications、
 * channel(说明卡「去开启」频道那一步,级别现读)、brand(只差品牌开关那一步)、mic、calendar、photos、unknown_sources、about。
 */
class SettingsSpotFixtureActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appName = applicationInfo.loadLabel(packageManager).toString()
        val appNotifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        when (intent?.getStringExtra("page")) {
            "exact_alarm" -> SettingsJumpActivity.openExactAlarm(this)
            "exact_alarm_notif" -> startActivity(SettingsJumpActivity.exactAlarm(this))
            "app_notifications" -> SettingsJumper.open(this, listOf(appNotifications), SettingsSpots.appNotifications(appName))
            "channel" -> {
                TaskService.ensureChannels(this)
                val importance = runCatching { getSystemService(NotificationManager::class.java)?.getNotificationChannel(TaskService.CHANNEL_AGENDA)?.importance }.getOrNull()
                val channel = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, TaskService.CHANNEL_AGENDA)
                SettingsJumper.open(this, listOf(channel), SettingsSpots.headsUp(HeadsUpStep.OpenChannel, AgendaHeadsUp.switch, importance, appName))
            }
            "brand" -> SettingsJumper.open(this, listOf(appNotifications, appDetails),
                SettingsSpots.headsUp(HeadsUpStep.OpenBrandSwitch, AgendaHeadsUp.switch, null, appName))
            "mic" -> SettingsJumper.open(this, listOf(appDetails), SettingsSpots.microphone)
            "calendar" -> SettingsJumper.open(this, listOf(appDetails), SettingsSpots.calendar)
            "photos" -> SettingsJumper.open(this, listOf(appDetails), SettingsSpots.photos)
            "unknown_sources" -> SettingsJumper.open(this,
                listOf(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))), SettingsSpots.unknownSources)
            "about" -> SettingsJumper.open(this, ai.xianhuang.agent.cap.phone.setup.DeveloperSettings.aboutPhone(), SettingsSpots.aboutPhone)
        }
        finish()
    }
}
