package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.R
import ai.xianhuang.agent.about.ReleaseSheet
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.MainActivity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * 「闲晃有新版本 x.y.z」(WebSocket `app.release`,后端 docs/release-push.md)。弹不弹由 [ReleasePushPolicy] 定。
 *
 * 0.6.17:
 * - 频道换成高重要程度的 [ReleaseChannel.ID](`app_release_alert`,IMPORTANCE_HIGH):有通知权限、频道没被关时,
 *   在后台以横幅(悬浮、吊顶)弹出;旧的 `app_release`(默认重要程度,只进通知栏、App 改不高)删掉。
 *   用户把旧频道关了的,沿用旧频道(关着),不擅自打开,见 [ReleaseChannel.plan];
 * - 点通知打开 [MainActivity] 并直接拉起版本更新浮层([ReleaseSheet]),不再只是进「关于」页;
 * - 没有通知权限或频道关着:[show] 返回 false,由调用方退回 App 内提示(和以前一样的一句轻提示,等回到前台时给)。
 *
 * 限制:没接厂商推送(后端 ADR 0019),提醒靠登录期间常驻的 WebSocket([RealtimeService]);App 被杀、进程不在时收不到,
 * 下次打开 App 连上后由后端连接钩子补发(每个账号每个版本只一次)。
 */
class ReleaseNotifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    /** 能不能弹系统通知:有通知权限、App 通知没被整体关掉、版本频道没被关。 */
    fun canNotify(): Boolean {
        if (!ImNotifier(context).allowed() || !nm.areNotificationsEnabled()) return false
        return ensureChannel().health != ReleaseChannel.Health.Off
    }

    /**
     * 版本浮层底部「去开启」要先做的那一步,和安排悬浮通知同一套规则([ai.xianhuang.agent.settings.AgendaHeadsUpRule.step]);
     * 能弹横幅时为空。品牌 ROM 读不到的悬浮开关不算,版本提醒不为它追着问。
     */
    fun headsUpStep(): ai.xianhuang.agent.settings.HeadsUpStep? {
        val permission = ImNotifier(context).allowed()
        val appAllowed = nm.areNotificationsEnabled()
        val importance = if (permission && appAllowed) nm.getNotificationChannel(ensureChannel().id)?.importance else null
        return ai.xianhuang.agent.settings.AgendaHeadsUpRule.step(
            android.os.Build.VERSION.SDK_INT, permission, appAllowed, importance, brandHasHiddenSwitch = false,
        )
    }

    /** 现在用的版本频道 id(去系统的频道设置页用)。 */
    fun channelId(): String = ensureChannel().id

    /** 弹系统通知;弹不了(没权限、频道关着)返回 false。 */
    fun show(e: RealtimeEvent.AppRelease): Boolean {
        if (!ImNotifier(context).allowed() || !nm.areNotificationsEnabled()) return false
        val plan = ensureChannel()
        if (plan.health == ReleaseChannel.Health.Off) return false
        val title = tr(R.string.release_notify_title, e.versionName)
        val text = if (e.force) tr(R.string.release_notify_force) else tr(R.string.release_notify_body)
        val body = buildString {
            append(text)
            ai.xianhuang.agent.about.ReleaseNotes.parse(e.notes, maxItems = 4).flatMap { it.items }.forEach { append("\n• ").append(it) }
        }
        val n = Notification.Builder(context, plan.id)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(open(context, offerOf(e)))
            .build()
        return runCatching { nm.notify(TAG, NOTIFICATION_ID, n) }.isSuccess
    }

    /** App 内的一句轻提示(前台、或没通知权限时回到前台)。 */
    fun hint(e: RealtimeEvent.AppRelease) {
        runCatching { Toast.makeText(context, tr(R.string.release_notify_title, e.versionName), Toast.LENGTH_LONG).show() }
    }

    /** 收起已弹的新版本通知(浮层打开、装好新版后)。 */
    fun cancel() { runCatching { nm.cancel(TAG, NOTIFICATION_ID) } }

    private fun ensureChannel(): ReleaseChannel.Plan {
        val existing = (ReleaseChannel.IDS).mapNotNull { id ->
            nm.getNotificationChannel(id)?.let { ReleaseChannel.Snapshot(id, it.importance) }
        }
        val plan = ReleaseChannel.plan(existing)
        if (plan.create) {
            nm.createNotificationChannel(
                NotificationChannel(plan.id, tr(R.string.release_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = tr(R.string.release_channel_desc)
                    enableVibration(true)
                    setShowBadge(true)
                },
            )
        }
        plan.delete.forEach { id -> runCatching { nm.deleteNotificationChannel(id) } }
        return plan
    }

    companion object {
        /** 0.6.16.1 的旧频道 id;仍对外留着,设置页等地方识别用。 */
        const val CHANNEL = ReleaseChannel.LEGACY
        /** 0.6.16.1 的通知带的标记(进「关于 › 检查更新」);升级前弹出、升级后才点的旧通知仍认。 */
        const val EXTRA_OPEN_ABOUT = "open_about_check_update"
        private const val TAG = "app_release"
        private const val NOTIFICATION_ID = 1

        fun offerOf(e: RealtimeEvent.AppRelease) = ReleaseSheet.Offer(e.versionName, e.versionCode, e.notes, e.force, ReleaseSheet.Source.Notification)

        fun open(context: Context, offer: ReleaseSheet.Offer): PendingIntent = PendingIntent.getActivity(
            context, ReleaseChannel.ID.hashCode(),
            offer.toIntent(Intent(context, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * 新版本提醒频道的选择(纯函数,单测见 ReleaseChannelTest)。频道建好后重要程度 App 改不了,所以:
 * - 新频道 [ID] 已在:就用它;用户调低了按调低的(不弹横幅但进通知栏),关掉了就是 [Health.Off];
 * - 只有旧频道 [LEGACY](0.6.16.1 建的,默认重要程度):用户把它关了(IMPORTANCE_NONE)就沿用旧的、不打开;
 *   否则新建高重要程度的 [ID],删掉旧的(免得设置里两项);
 * - 都没有:新建 [ID]。
 */
object ReleaseChannel {
    const val LEGACY = "app_release"
    const val ID = "app_release_alert"
    val IDS = listOf(LEGACY, ID)

    data class Snapshot(val id: String, val importance: Int)

    enum class Health { HeadsUp, Quiet, Off }

    data class Plan(val id: String, val create: Boolean, val delete: List<String>, val health: Health)

    fun plan(existing: List<Snapshot>): Plan {
        val current = existing.firstOrNull { it.id == ID }
        val legacy = existing.firstOrNull { it.id == LEGACY }
        val cleanup = listOfNotNull(legacy?.id)
        return when {
            current != null -> Plan(ID, create = false, delete = cleanup, health = healthOf(current.importance))
            legacy != null && legacy.importance == NotificationManager.IMPORTANCE_NONE ->
                Plan(LEGACY, create = false, delete = emptyList(), health = Health.Off)
            else -> Plan(ID, create = true, delete = cleanup, health = Health.HeadsUp)
        }
    }

    fun healthOf(importance: Int): Health = when {
        importance == NotificationManager.IMPORTANCE_NONE -> Health.Off
        importance >= NotificationManager.IMPORTANCE_HIGH -> Health.HeadsUp
        else -> Health.Quiet
    }
}
