package ai.xianhuang.agent.proactive

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ai.xianhuang.agent.HuangerApp

/**
 * 主动能力的通知监听。组件默认是停用的,功能打开时才由 [ProactiveRuntime] 启用(系统「通知使用权」列表里才有 Huanger)。
 * 这里只把系统回调转给 [ProactiveRuntime],连上之前什么都不做。
 */
class NoticeListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        // 主动能力已下线:不监听通知,万一被系统绑上也立即解绑
        unbindQuietly()
    }

    override fun onListenerDisconnected() = Unit

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) = Unit

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) = Unit

    /** 请系统解绑;只在连着时有效,不在连着时调用会抛异常,这里吞掉。返回请求有没有发出去。 */
    fun unbindQuietly(): Boolean = runCatching { requestUnbind() }.isSuccess

    /**
     * 通知栏里现有的通知;读不出来为 null——系统可能给 null,也可能抛异常(还没连上、刚断开)。
     * 读不出来和「通知栏是空的」要分开:前者这次补收等于没做,还得再试。
     */
    fun activeOrNull(): Array<StatusBarNotification>? = runCatching { activeNotifications }.getOrNull()

    /** 系统给这条通知排的重要程度(NotificationManager.IMPORTANCE_*);读不出来(还没连上、系统没给)为 null。 */
    fun importanceOf(key: String): Int? = runCatching {
        val ranking = Ranking()
        if (currentRanking.getRanking(key, ranking)) ranking.importance else null
    }.getOrNull()

    companion object {
        val SEEN_REASONS = setOf(REASON_CLICK, REASON_CANCEL, REASON_CANCEL_ALL)
    }
}
