package ai.xianhuang.agent.settings

import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.task.TriggerRuntime
import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 「生成安排」时申请安排提醒准时、悬浮(横幅)弹出:所有生成安排的入口都只调 [created],在这里统一计数和判断。
 *
 * 入口:对话里 `schedule_task` 建提醒 / 定时任务、`order_followup` 建外卖跟进(都经 `TriggerRuntime.schedule`,
 * 只算新建的计划,改时间、改内容不算),`plan_add` 记一条安排(经 `FileAgendaStore.add`,云同步拉下来的不算)。
 * 同一轮对话里既记安排又建提醒算一次([created] 的 runKey 相同就不重复数)。
 *
 * 账([HeadsUpLedger]:计数、待弹、去没去过品牌页)存在 SharedPreferences(`agenda_headsup`),规则见 [AgendaHeadsUpRule]。
 * 要弹说明时置 [pending],由 `MainActivity` 在界面上弹出:有任务在进行时先不弹(盖住任务界面,0.7.3.8 用户报),
 * 任务都结束了、App 在前台时再按此刻的系统状态定说哪一步;pending 也落盘,进程被收掉不丢。
 */
object AgendaHeadsUp {
    private const val PREFS = "agenda_headsup"
    private const val KEY_COUNT = "created_count"
    private const val KEY_LAST_RUN = "last_run"
    private const val KEY_PENDING = "pending"
    private const val KEY_BRAND_VISITED = "brand_visited"
    private const val KEY_GATE_SEEN = "channel_gate_seen"

    private val _pending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = _pending.asStateFlow()
    @Volatile private var loaded = false

    /** 系统里读到的情况。 */
    data class Snapshot(
        val sdkInt: Int,
        val permissionGranted: Boolean,
        val appAllowed: Boolean,
        val channelImportance: Int?,
        val switch: HeadsUpSwitch,
        /** 「闹钟和提醒」准许了没有(安卓 11 及以下没有这项,为 true)。 */
        val exactAlarm: Boolean = true,
    ) {
        val state: HeadsUpState get() = AgendaHeadsUpRule.state(appAllowed, channelImportance, switch.hiddenSwitch, exactAlarm)
        val step: HeadsUpStep? get() = AgendaHeadsUpRule.step(sdkInt, permissionGranted, appAllowed, channelImportance, switch.hiddenSwitch, exactAlarm)
    }

    val switch: HeadsUpSwitch by lazy { HeadsUpSwitch.of(Build.MANUFACTURER, Build.BRAND) }

    fun read(context: Context): Snapshot {
        val nm = context.getSystemService(NotificationManager::class.java)
        val permission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return Snapshot(Build.VERSION.SDK_INT, permission, nm.areNotificationsEnabled(),
            nm.getNotificationChannel(TaskService.CHANNEL_AGENDA)?.importance, switch,
            exactAlarm = runCatching { TriggerRuntime.canScheduleExactly(context) }.getOrDefault(true))
    }

    /**
     * Dev 包(-PdevInstall)不弹这张说明:测试机天天重装、清数据,本机计数一清零就又算第一次,回归时反复挡界面(0.7.2.3 用户定:只改 dev 包)。
     * 正式包行为不变。计数照记,方便查。
     */
    internal val suppressed: Boolean get() = ai.xianhuang.agent.BuildConfig.DEV_INSTALL

    /** 生成了一条安排。[runKey] 是建它的那一轮(同一轮只数一次);没有时传这条安排自己的 id。 */
    @Synchronized fun created(context: Context, runKey: String?) {
        update(context) { it.created(runKey, { runCatching { read(context).state }.getOrDefault(HeadsUpState.Granted) }, suppressed) }
    }

    /** 界面起来时把落盘的 pending 读回来。 */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        if (suppressed) return
        if (ledger(context).pending) _pending.value = true
    }

    /** 待弹的说明此刻怎么办:有任务在进行就等,没什么要开的(或只剩去过的品牌页)就收起。 */
    fun display(context: Context, tasksRunning: Boolean, step: HeadsUpStep?): AgendaHeadsUpRule.Display =
        ledger(context).display(tasksRunning, step)

    /** 点了「去开启 / 去看看」:收起;去的是品牌页就记下,以后不再为读不到的开关弹。 */
    @Synchronized fun went(context: Context, step: HeadsUpStep) {
        // 只认这一趟里记下的换路(从设置页别的入口去时记下的不算到说明卡头上)
        justRerouted = false
        update(context) { it.went(step) }
    }

    /** 「以后再说」,或已经授权不用再弹。 */
    @Synchronized fun dismiss(context: Context) = update(context) { it.dismissed() }

    /** 从系统页(或系统权限框)回来:换到了下一步才再弹一次说明(不增加计数);刚记下要换一条路走的也再弹一次。 */
    @Synchronized fun returned(context: Context, previous: HeadsUpStep, now: HeadsUpStep?) {
        val rerouted = justRerouted
        justRerouted = false
        update(context) { it.returned(previous, now, suppressed, rerouted) }
    }

    /**
     * 这台手机的频道页上找不到会弹出的那一项(应用级的同名总开关关着时整行不显示,见 [SpotHint.rowMissing]):
     * 以后「去开启」先去应用通知页([SettingsSpots.channelRoute])。按这台手机上实际看到的记,不按品牌猜;记下后一直有效
     * (先去应用通知页的走法在应用级开着时也会接着指到频道,走错不了)。
     */
    fun gateSeen(context: Context): Boolean = prefs(context).getBoolean(KEY_GATE_SEEN, false)

    @Synchronized fun noteGate(context: Context) {
        if (!gateSeen(context)) prefs(context).edit().putBoolean(KEY_GATE_SEEN, true).apply()
        justRerouted = true
    }

    /** 这一趟去系统页时刚记下要换路([noteGate]);回来时用一次就清。 */
    @Volatile private var justRerouted = false

    private fun update(context: Context, change: (HeadsUpLedger) -> HeadsUpLedger) {
        val before = ledger(context)
        val after = change(before)
        if (after != before) prefs(context).edit()
            .putInt(KEY_COUNT, after.count).putString(KEY_LAST_RUN, after.lastRun)
            .putBoolean(KEY_PENDING, after.pending).putBoolean(KEY_BRAND_VISITED, after.brandVisited).apply()
        _pending.value = after.pending && !suppressed
    }

    private fun ledger(context: Context): HeadsUpLedger = prefs(context).let {
        HeadsUpLedger(it.getInt(KEY_COUNT, 0), it.getString(KEY_LAST_RUN, null), it.getBoolean(KEY_PENDING, false), it.getBoolean(KEY_BRAND_VISITED, false))
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
