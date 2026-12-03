package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.im.ChatRepository
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 实时与私聊的装配(进程单例,`HuangerApp.realtime`):
 * - 跟着 [RealtimeAuth.accountId] 启停:登录后连 WebSocket、连 JuggleIM、起前台服务 [RealtimeService];退出登录全部停;
 * - 网络恢复时让 WebSocket 马上重连;
 * - 事件经 [events] 对 App 内广播,同时交给 [ChatRepository] 合并私聊、按 [NotifyPolicy] 弹私聊通知。
 */
class RealtimeHub(
    private val context: Context,
    private val auth: RealtimeAuth,
    private val client: RealtimeClient,
    val chat: ChatRepository,
    private val notifier: ImNotifier,
    private val appVisible: StateFlow<Boolean>,
    private val scope: CoroutineScope,
    /** 收到新版本提醒后马上让检查更新查一次(红点、关于页才有这个版本)。 */
    private val checkUpdates: () -> Unit = {},
    private val releasePolicy: ReleasePushPolicy = ReleasePushPolicy(
        ai.xianhuang.agent.BuildConfig.VERSION_NAME, ai.xianhuang.agent.BuildConfig.VERSION_CODE, PrefsReleaseStore(context),
    ),
    /** 本机已开通端到端加密且有钥匙时的 kid(否则为 null):只有这样的旧手机才弹「有新手机请求授权」通知。 */
    private val readySyncKid: () -> String? = { null },
) {
    private val policy = NotifyPolicy()
    private val devReports = DevReportNotifier(context)
    private val releases = ReleaseNotifier(context)
    private val routes = RouteNotifier(context)
    private val handoffs = SyncHandoffNotifier(context)

    val events: SharedFlow<RealtimeEvent> get() = client.events
    val state: StateFlow<RealtimeState> get() = client.state

    val signedIn: Boolean get() = auth.accountId.value != null

    private var networkRegistered = false

    fun start() {
        scope.launch {
            client.events.collect { e ->
                chat.onRealtime(e)
                if (e is RealtimeEvent.ImMessage &&
                    policy.shouldNotify(e, auth.accountId.value, chat.viewing.value, appVisible.value)) notifier.show(e)
                // 上报的问题修复并发布(0.6.9):弹系统通知;列表在「晃儿提醒」
                if (e is RealtimeEvent.InboxMessage) devReports.show(e)
                // 有新版本(0.6.16.1):本机更旧、这个版本没提醒过才提醒;前台轻提示,后台系统通知
                if (e is RealtimeEvent.AppRelease) onRelease(e)
                // 路线消息(报名、审批结果、成员变化、取消下架):弹系统通知
                if (e is RealtimeEvent.InboxMessage) routes.show(e)
                // 新手机请求迁移同步钥匙:本机已 Ready 且 kid 对上时弹系统通知;已批准时收起
                if (e is RealtimeEvent.SyncHandoff) {
                    if (e.action == "requested" && readySyncKid() == e.kid) handoffs.show(e)
                    else if (e.action == "approved" || e.action == "rejected") handoffs.cancel()
                }
            }
        }
        scope.launch {
            auth.accountId.collect { id ->
                if (id != null) {
                    chat.start(id)
                    client.start()
                    RealtimeService.start(context, signedIn = true, appVisible = appVisible.value)
                } else {
                    client.stop()
                    chat.stop()
                    notifier.clearAll()
                    handoffs.cancel()
                    RealtimeService.stop(context)
                }
            }
        }
        // 正在看的会话:收起它的通知
        scope.launch { chat.viewing.collect { id -> if (id != null) notifier.clear(id) } }
        registerNetwork()
    }

    /** 后台收到、又弹不了系统通知的那条:回到前台时补一句 App 内提示。 */
    @Volatile private var pendingHint: RealtimeEvent.AppRelease? = null

    private fun onRelease(e: RealtimeEvent.AppRelease) {
        if (releasePolicy.decide(e, appVisible.value) == ReleasePushPolicy.Decision.Skip) return
        // 0.6.17:有权限就弹系统通知(前台后台都弹,高重要程度频道横幅弹出);弹不了退回 App 内提示
        val visible = appVisible.value
        val delivered = releases.canNotify() && releases.show(e)
        when (ReleasePushPolicy.delivery(delivered, visible)) {
            ReleasePushPolicy.Delivery.System -> Unit
            ReleasePushPolicy.Delivery.InAppNow -> scope.launch(kotlinx.coroutines.Dispatchers.Main) { releases.hint(e) }
            ReleasePushPolicy.Delivery.InAppLater -> pendingHint = e
        }
        runCatching(checkUpdates).onFailure { Log.w("HuangerRealtime", "check updates failed", it) }
    }

    /** 测试替身:模拟后端发来一条 `app.release`(调试包的开发者入口 / adb 用),走和真推送一样的判断。 */
    fun simulateRelease(e: RealtimeEvent.AppRelease, ignoreOnce: Boolean = false) {
        if (ignoreOnce) {
            val delivered = releases.canNotify() && releases.show(e)
            if (!delivered) scope.launch(kotlinx.coroutines.Dispatchers.Main) { releases.hint(e) }
            return
        }
        onRelease(e)
    }

    /** 前台服务(重)建、界面回到前台时调:登录着就确保连着、服务在。 */
    fun ensureConnected() {
        if (!signedIn) return
        client.start()
    }

    /** 界面回到前台:服务被系统停过就补起来。 */
    fun onAppForeground() {
        pendingHint?.let { e ->
            pendingHint = null
            scope.launch(kotlinx.coroutines.Dispatchers.Main) { releases.hint(e) }
        }
        if (!signedIn) return
        client.start()
        // 后台登录、后台被拉起时没起的那次在这里补上(界面此刻可见,允许起前台服务)
        RealtimeService.start(context, signedIn = true, appVisible = true)
        // 后台期间连接可能没断、也就没有 Resync:回前台补刷一次未读(私聊 + 晃儿通知)
        chat.refreshAllUnread()
    }

    private fun registerNetwork() {
        if (networkRegistered) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = client.networkAvailable()
            })
            networkRegistered = true
        }.onFailure { Log.w("HuangerRealtime", "cannot watch network", it) }
    }

    /** 提醒过的最高 versionCode 存在 SharedPreferences「realtime」。 */
    private class PrefsReleaseStore(context: Context) : ReleasePushPolicy.Store {
        private val prefs = context.applicationContext.getSharedPreferences("realtime", Context.MODE_PRIVATE)
        override fun lastNotifiedCode(): Int = prefs.getInt(KEY_RELEASE, 0)
        override fun setLastNotifiedCode(code: Int) { prefs.edit().putInt(KEY_RELEASE, code).apply() }
    }

    companion object {
        private const val KEY_RELEASE = "release_notified_code"

        /** 握手时带的请求头:本机认得的事件、versionCode(后端据此判断新 App、已是新版)。 */
        fun handshakeHeaders(): Map<String, String> = mapOf(
            RealtimeProtocol.EVENTS_HEADER to RealtimeProtocol.SUPPORTED_EVENTS.joinToString(","),
            RealtimeProtocol.VERSION_CODE_HEADER to ai.xianhuang.agent.BuildConfig.VERSION_CODE.toString(),
        )

        /** 进程单例(`HuangerApp.realtime`)。 */
        fun of(context: Context): RealtimeHub = (context.applicationContext as ai.xianhuang.agent.HuangerApp).realtime
    }
}
