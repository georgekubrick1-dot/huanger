package ai.xianhuang.agent.settings

import ai.xianhuang.agent.task.TriggerRuntime
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * 中转页:系统通知、RN 页面这类拿不到「打开后再做点什么」机会的入口,经它打开系统设置并亮起要点的那一项([SettingsJumper])。
 * 没有界面,打开设置后马上关掉。
 */
class SettingsJumpActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.getStringExtra(EXTRA_PAGE)) {
            PAGE_EXACT_ALARM -> SettingsJumper.open(this, listOf(TriggerRuntime.exactAlarmSettings(this)),
                SettingsSpots.exactAlarm(applicationInfo.loadLabel(packageManager).toString()))
        }
        finish()
    }

    companion object {
        private const val EXTRA_PAGE = "page"
        private const val PAGE_EXACT_ALARM = "exact_alarm"

        /** 去「闹钟和提醒」授权页的中转(通知用 PendingIntent 包它)。 */
        fun exactAlarm(context: Context): Intent =
            Intent(context, SettingsJumpActivity::class.java).putExtra(EXTRA_PAGE, PAGE_EXACT_ALARM)

        /** 从 App 里(日程页卡片、RN 日程页)去「闹钟和提醒」授权页,并高亮开关。 */
        fun openExactAlarm(context: Context) {
            SettingsJumper.open(context, listOf(TriggerRuntime.exactAlarmSettings(context)),
                SettingsSpots.exactAlarm(context.applicationInfo.loadLabel(context.packageManager).toString()))
        }
    }
}
