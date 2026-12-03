package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.MainActivity
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * 私聊的系统通知(决定 7:系统通知暂时只弹私聊)。独立频道「私聊」([CHANNEL]),每个会话一条、叠最近几句;
 * 弹不弹由 [NotifyPolicy] 定;点开进 [MainActivity],带 [EXTRA_CONVERSATION_ID],由页面层导航到私聊页。
 */
class ImNotifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)
    /** 会话 → 已弹的最近几句(发送者, 文字);App 进程内记着,用户点开或看了这个会话就清掉。 */
    private val lines = HashMap<String, ArrayDeque<Pair<String, String>>>()

    fun ensureChannel() {
        val ch = NotificationChannel(CHANNEL, tr(R.string.im_channel), NotificationManager.IMPORTANCE_HIGH)
        ch.description = tr(R.string.im_channel_desc)
        nm.createNotificationChannel(ch)
    }

    /** 安卓 13 起要通知权限;没给就不弹。 */
    fun allowed(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @Synchronized
    fun show(e: RealtimeEvent.ImMessage) {
        if (!allowed()) return
        ensureChannel()
        val q = lines.getOrPut(e.conversationId) { ArrayDeque() }
        q.addLast(e.title to e.preview)
        while (q.size > MAX_LINES) q.removeFirst()
        val me = Person.Builder().setName(tr(R.string.im_channel)).build()
        val style = Notification.MessagingStyle(me)
        q.forEach { (who, text) -> style.addMessage(text, System.currentTimeMillis(), Person.Builder().setName(who.ifBlank { " " }).build()) }
        // 一对一私聊:不设会话标题,否则部分系统(华为)显示成「名字：名字」
        style.isGroupConversation = false
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setStyle(style)
            .setContentTitle(e.title)
            .setContentText(e.preview)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(open(context, e.conversationId))
            .build()
        runCatching { nm.notify(TAG, idFor(e.conversationId), n) }
    }

    /** 正在看这个会话:收起它的通知。 */
    @Synchronized
    fun clear(conversationId: String) {
        lines.remove(conversationId)
        nm.cancel(TAG, idFor(conversationId))
    }

    @Synchronized
    fun clearAll() {
        lines.keys.toList().forEach { nm.cancel(TAG, idFor(it)) }
        lines.clear()
    }

    companion object {
        const val CHANNEL = "im_private"
        /** 点私聊通知打开 [MainActivity] 时带的后端会话 id(见 F-CONTRACT「实时」§10)。 */
        const val EXTRA_CONVERSATION_ID = "im_conversation_id"
        private const val TAG = "im"
        private const val MAX_LINES = 6

        fun idFor(conversationId: String): Int = conversationId.hashCode()

        fun open(context: Context, conversationId: String): PendingIntent = PendingIntent.getActivity(
            context, idFor(conversationId),
            Intent(context, MainActivity::class.java).putExtra(EXTRA_CONVERSATION_ID, conversationId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
