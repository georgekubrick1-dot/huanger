package ai.xianhuang.agent.account

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** In-memory, best effort, no user content. UI traffic cannot exhaust the task queue. */
internal object ClientTelemetry {
    internal enum class Event(val wire: String) {
        Foreground("foreground"), Succeeded("task_succeeded"), Failed("task_failed"), Cancelled("task_cancelled"),
    }
    internal enum class Action(val wire: String) {
        ChatSend("action.chat.send"), ChatStop("action.chat.stop"), VoiceSend("action.chat.voice_send"),
        CopyMessage("action.chat.copy_message"), DrawerSettings("action.drawer.settings"),
        DrawerMemory("action.drawer.memory"), DrawerSkills("action.drawer.skills"), DrawerSafety("action.drawer.safety"),
        DrawerBrowser("action.drawer.browser"), DrawerScreens("action.drawer.screens"),
        DrawerAccount("action.drawer.account"), DrawerLushu("action.drawer.lushu"),
        SetupUseWireless("action.phone_setup.use_wireless"), SetupUseLocalTcp("action.phone_setup.use_local_tcp"),
        SetupSubmitPairing("action.phone_setup.submit_pairing"), SetupConnectLocal("action.phone_setup.connect_local"),
        SetupConnectPort("action.phone_setup.connect_port"), SetupConfirmStep("action.phone_setup.confirm_step"),
        SetupRevisitStep("action.phone_setup.revisit_step"), SetupDiagnostics("action.phone_setup.diagnostics"),
        SetupShowUsb("action.phone_setup.show_usb"), SetupClose("action.phone_setup.close"),
    }

    internal enum class RnAction(val wire: String) {
        TipResubmit("action.rn.tip_resubmit"), TipViewResubmission("action.rn.tip_view_resubmission"),
        TipRefresh("action.rn.tip_refresh"), ProfileRetry("action.rn.profile_retry"),
        TipSubmit("action.rn.tip_submit"), TipLocate("action.rn.tip_locate"),
        RouteMore("action.rn.route_more"), RouteTogglePanel("action.rn.route_toggle_panel"),
        LushuShare("action.rn.route_share"), RouteFavorite("action.rn.route_favorite"),
        RouteOpenStop("action.rn.route_open_stop"), RouteMessageOwner("action.rn.route_message_owner"),
        RouteCopy("action.rn.route_copy"), RouteOpenDelete("action.rn.route_open_delete"),
        RouteApply("action.rn.route_apply"), RouteWithdraw("action.rn.route_withdraw"),
        RoutePublish("action.rn.route_publish"), RouteManage("action.rn.route_manage"), RouteLeave("action.rn.route_leave"),
    }

    fun rnAction(context: Context, wire: String) {
        RnAction.entries.firstOrNull { it.wire == wire }?.let { recordUi(context, it.wire) }
    }

    internal enum class Setting(val wire: String) {
        UhidInput("uhid_input"), AskBeforeDelete("ask_before_delete"),
        PageRules("page_rules"), DeveloperMode("developer_mode"),
        ContinueWhenLocked("continue_when_locked"),
    }

    fun settingChanged(context: Context, setting: Setting, enabled: Boolean) =
        recordUi(context, "result.settings.${setting.wire}.${if (enabled) "on" else "off"}")

    internal enum class PermissionRequest(val wire: String) {
        Notifications("notifications"), Calendar("calendar"),
        AgendaNotifications("agenda_notifications"), ChatNotifications("chat_notifications"),
    }

    fun permissionResult(context: Context, request: PermissionRequest, granted: Boolean) =
        recordUi(context, "result.permission.${request.wire}.${if (granted) "granted" else "not_granted"}")

    private data class Report(val account: HuangerAccount, val user: HuangerUser, val event: String)
    private val queue = Channel<Report>(32)
    private val ui = Channel<Report>(128)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastForeground: Pair<HuangerUser, Long>? = null

    init {
        scope.launch {
            for (r in queue) send(r, buildJsonObject { put("event", r.event) })
        }
        scope.launch {
            for (first in ui) {
                delay(2_000)
                val batch = buildList {
                    add(first)
                    repeat(31) { add(ui.tryReceive().getOrNull() ?: return@buildList) }
                }
                batch.groupBy { it.account to it.user }.values.forEach { group ->
                    send(group.first(), buildJsonObject { put("events", JsonArray(group.map { JsonPrimitive(it.event) })) })
                }
            }
        }
    }

    private suspend fun send(r: Report, body: kotlinx.serialization.json.JsonObject) {
        for (attempt in 0..RETRY_DELAYS_MS.size) {
            val failure = try {
                if (r.account.user.value != r.user) return
                val base = HuangerAccount.base()
                // Pin to this account's cached token; never use the interceptor that refreshes/retries.
                val token = r.account.telemetryToken(r.user) ?: return
                HuangerApi({ base }, { token }, { mapOf("User-Agent" to HuangerAccount.USER_AGENT) }, HuangerAccount.telemetryHttp)
                    .post("/telemetry", body)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            // Only transient failures are retried; rejection (4xx), rate limiting and older backends drop at once.
            if (!retryable(failure) || attempt == RETRY_DELAYS_MS.size) return
            delay(RETRY_DELAYS_MS[attempt])
        }
    }

    /** Waits before each retry: at most two retries per batch, still in memory only. */
    internal val RETRY_DELAYS_MS = longArrayOf(3_000, 10_000)

    /** Network failures (timeouts, no connection) and 5xx are transient; anything else is a final answer. */
    internal fun retryable(e: Exception): Boolean = when (e) {
        is java.io.IOException -> true
        is HuangerError -> e.status >= 500
        else -> false
    }

    @Synchronized
    fun record(context: Context, event: Event) {
        val account = HuangerAccount.get(context.applicationContext)
        val user = account.user.value ?: return
        if (event == Event.Foreground) {
            val now = SystemClock.elapsedRealtime()
            if (lastForeground?.let { it.first == user && now - it.second < 60_000 } == true) return
            lastForeground = user to now
        }
        queue.trySend(Report(account, user, event.wire))
    }

    private fun recordUi(context: Context, event: String) {
        val account = HuangerAccount.get(context.applicationContext)
        val user = account.user.value ?: return
        ui.trySend(Report(account, user, event))
    }

    fun screen(context: Context, route: ai.xianhuang.agent.ui.Route) { screenWire(route)?.let { recordUi(context, it) } }

    /**
     * Pages not on the server allowlist return null: the server validates a batch as a whole, so one unknown
     * name would drop every event sent with it.
     */
    internal fun screenWire(route: ai.xianhuang.agent.ui.Route): String? =
        if (route in UNLISTED_ROUTES) null else "screen.${route.name.lowercase()}"
    private val UNLISTED_ROUTES = setOf(ai.xianhuang.agent.ui.Route.AppPermissions)
    fun settings(context: Context, page: ai.xianhuang.agent.ui.SettingsPage) = recordUi(context, "settings.${page.name.lowercase()}")
    fun fix(context: Context, fix: ai.xianhuang.agent.ui.Fix) = recordUi(context, fixWire(fix))

    /**
     * [ai.xianhuang.agent.ui.Fix.AskNotifications] is the same action started by the page itself (it was sent as
     * `allownotifications` before the two were told apart) and is not on the server allowlist: keep the old name,
     * an unknown name would drop every event sent with it.
     */
    internal fun fixWire(fix: ai.xianhuang.agent.ui.Fix): String {
        val listed = if (fix == ai.xianhuang.agent.ui.Fix.AskNotifications) ai.xianhuang.agent.ui.Fix.AllowNotifications else fix
        return "action.system.${listed.name.lowercase()}"
    }
    fun tab(context: Context, tab: ai.xianhuang.agent.ui.biz.BizTab) = recordUi(context, "action.tab.${tab.name.lowercase()}")
    fun bizScreen(context: Context, page: BizTelemetryPage) = recordUi(context, "biz.${page.wire}")
    fun action(context: Context, action: Action) = recordUi(context, action.wire)
}
