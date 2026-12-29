package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.MainActivity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 「有新手机请求同步授权」的系统通知(WebSocket `sync.handoff`):
 * 只有本机已处于端到端加密 [ai.xianhuang.agent.account.E2eSync.State.Ready] 且 `kid` 对得上时才弹出;
 * 点开通知带 [EXTRA_OPEN_SAFETY] 进入安全中心核对 6 位配对码并授权。旧机批准后收起通知。
 */
class SyncHandoffNotifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    fun show(e: RealtimeEvent.SyncHandoff) {
        if (e.action != "requested" || !ImNotifier(context).allowed()) return
        val ch = NotificationChannel(CHANNEL, tr(R.string.channel_attention), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
        }
        nm.createNotificationChannel(ch)
        val open = PendingIntent.getActivity(
            context,
            CHANNEL.hashCode(),
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_SAFETY, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val device = e.deviceName?.takeIf { it.isNotBlank() }
        val text = if (device != null) "「$device」正在请求迁移云端同步钥匙，点此前往安全中心核对配对码。"
        else "另一台登录同账号的手机正在请求迁移云端同步钥匙，点此前往安全中心核对配对码。"
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("有新手机请求授权")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { nm.notify(TAG, NOTIFICATION_ID, n) }
    }

    fun cancel() {
        runCatching { nm.cancel(TAG, NOTIFICATION_ID) }
    }

    companion object {
        const val CHANNEL = "sync_handoff"
        const val EXTRA_OPEN_SAFETY = "open_safety_handoff"
        private const val TAG = "sync_handoff"
        private const val NOTIFICATION_ID = 1
    }
}
