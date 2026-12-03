package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.DevReports
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.MainActivity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 「你上报的问题已修复」的系统通知(0.6.9):后端在修复版本发布后发 SYSTEM 站内消息(eventType [DevReports.RELEASED_EVENT]),
 * 经 WebSocket `inbox.message` 到这里;同一条消息也在「晃儿提醒」列表里。独立频道 [CHANNEL],用户可单独关。
 * 后端按用户的站内消息分类开关算好 [RealtimeEvent.InboxMessage.notify],这里只认它。
 */
class DevReportNotifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    fun show(e: RealtimeEvent.InboxMessage) {
        if (!DevReports.isReleased(e.eventType, e.notify) || !ImNotifier(context).allowed()) return
        val ch = NotificationChannel(CHANNEL, tr(R.string.devreport_channel), NotificationManager.IMPORTANCE_DEFAULT)
        ch.description = tr(R.string.devreport_channel_desc)
        nm.createNotificationChannel(ch)
        val open = PendingIntent.getActivity(
            context, CHANNEL.hashCode(),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(e.title)
            .setContentText(e.summary)
            .setStyle(Notification.BigTextStyle().bigText(e.summary))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { nm.notify(TAG, (e.targetId ?: e.id).hashCode(), n) }
    }

    companion object {
        const val CHANNEL = "dev_report_fixed"
        private const val TAG = "dev_report"
    }
}
