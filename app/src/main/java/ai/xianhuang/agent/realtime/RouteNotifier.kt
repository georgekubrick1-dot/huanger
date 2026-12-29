package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.biz.BizDestination
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.MainActivity
import ai.xianhuang.agent.ui.biz.BizPage
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 路线站内消息的系统通知:有人报名、报名有了结果、成员加入/退出/被移出、路线取消或下架。
 * 后端经 WebSocket `inbox.message` 推来(category = ROUTE),同一条也在「晃儿提醒」列表里;
 * 弹不弹只认后端按用户站内消息分类开关算好的 [RealtimeEvent.InboxMessage.notify]。
 * 点开去哪见 [page]。独立频道 [CHANNEL],用户可单独关。
 */
class RouteNotifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    fun show(e: RealtimeEvent.InboxMessage) {
        if (!isRoute(e) || !ImNotifier(context).allowed()) return
        val ch = NotificationChannel(CHANNEL, tr(R.string.route_notify_channel), NotificationManager.IMPORTANCE_DEFAULT)
        ch.description = tr(R.string.route_notify_channel_desc)
        nm.createNotificationChannel(ch)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        page(e)?.let { intent.putExtra(MainActivity.EXTRA_OPEN_BIZ, BizPage.encode(it)) }
        val key = (e.targetId ?: e.id)
        val open = PendingIntent.getActivity(
            context, (CHANNEL + e.id).hashCode(), intent,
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
        runCatching { nm.notify(TAG, (e.eventType + key).hashCode(), n) }
    }

    companion object {
        const val CHANNEL = "route_updates"
        private const val TAG = "route"

        /** 这条站内消息是不是要弹的路线消息。 */
        fun isRoute(e: RealtimeEvent.InboxMessage): Boolean =
            e.notify && (e.category == "ROUTE" || e.eventType.startsWith("route."))

        /**
         * 点开去哪:私聊(报名通过)、路线详情;报名类消息的 targetId 是报名 id 不是路线 id,进「晃儿提醒」列表;
         * 认不出就只打开 App。
         */
        fun page(e: RealtimeEvent.InboxMessage): BizPage? =
            if (e.targetType?.uppercase() == "ROUTE_APPLICATION") BizPage.Inbox
            else when (val d = BizDestination.ofInbox(e.targetType, e.targetId)) {
                is BizDestination.Route -> BizPage.Route(d.id)
                is BizDestination.Conversation -> BizPage.Conversation(d.conversationId)
                else -> null
            }
    }
}
