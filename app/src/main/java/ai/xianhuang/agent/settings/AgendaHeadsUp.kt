package ai.xianhuang.agent.settings

import ai.xianhuang.agent.task.TaskService
import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 「生成安排」时申请安排提醒的悬浮(横幅)通知:所有生成安排的入口都只调 [created],在这里统一计数和判断。
 *
 * 入口:对话里 `schedule_task` 建提醒 / 定时任务、`order_followup` 建外卖跟进(都经 `TriggerRuntime.schedule`,
 * 只算新建的计划,改时间、改内容不算),`plan_add` 记一条安排(经 `FileAgendaStore.add`,云同步拉下来的不算)。
 * 同一轮对话里既记安排又建提醒算一次([created] 的 runKey 相同就不重复数)。
 *
 * 计数存在 SharedPreferences(`agenda_headsup`),规则见 [AgendaHeadsUpRule.shouldAsk]。要弹说明时置 [pending],
 * 由 `MainActivity` 在界面上弹出(App 不在前台时等下次回到前台);pending 也落盘,进程被收掉不丢。
 */
object AgendaHeadsUp {
    private const val PREFS = "agenda_headsup"
    private const val KEY_COUNT = "created_count"
    private const val KEY_LAST_RUN = "last_run"
    private const val KEY_PENDING = "pending"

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
    ) {
        val state: HeadsUpState get() = AgendaHeadsUpRule.state(appAllowed, channelImportance, switch.hiddenSwitch)
        val step: HeadsUpStep? get() = AgendaHeadsUpRule.step(sdkInt, permissionGranted, appAllowed, channelImportance, switch.hiddenSwitch)
    }

    val switch: HeadsUpSwitch by lazy { HeadsUpSwitch.of(Build.MANUFACTURER, Build.BRAND) }

    fun read(context: Context): Snapshot {
        val nm = context.getSystemService(NotificationManager::class.java)
        val permission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return Snapshot(Build.VERSION.SDK_INT, permission, nm.areNotificationsEnabled(),
            nm.getNotificationChannel(TaskService.CHANNEL_AGENDA)?.importance, switch)
    }

    /**
     * Dev 包(-PdevInstall)不弹这张说明:测试机天天重装、清数据,本机计数一清零就又算第一次,回归时反复挡界面(0.7.2.3 用户定:只改 dev 包)。
     * 正式包行为不变。计数照记,方便查。
     */
    internal val suppressed: Boolean get() = ai.xianhuang.agent.BuildConfig.DEV_INSTALL

    /** 生成了一条安排。[runKey] 是建它的那一轮(同一轮只数一次);没有时传这条安排自己的 id。 */
    @Synchronized fun created(context: Context, runKey: String?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (runKey != null && runKey == prefs.getString(KEY_LAST_RUN, null)) return
        val count = prefs.getInt(KEY_COUNT, 0) + 1
        val ask = !suppressed && runCatching { AgendaHeadsUpRule.shouldAsk(count, read(context).state) }.getOrDefault(false)
        val edit = prefs.edit().putInt(KEY_COUNT, count).putString(KEY_LAST_RUN, runKey)
        if (ask) edit.putBoolean(KEY_PENDING, true)
        edit.apply()
        if (ask) _pending.value = true
    }

    /** 界面起来时把落盘的 pending 读回来。 */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        if (suppressed) return
        if (prefs(context).getBoolean(KEY_PENDING, false)) _pending.value = true
    }

    /** 说明弹过了(去开启或以后再说都算),或已经授权不用再弹。 */
    fun dismiss(context: Context) {
        prefs(context).edit().putBoolean(KEY_PENDING, false).apply()
        _pending.value = false
    }

    /** 从系统页回来、还差下一步时再弹一次说明(不增加计数)。 */
    fun askAgain(context: Context) {
        if (suppressed) return
        prefs(context).edit().putBoolean(KEY_PENDING, true).apply()
        _pending.value = true
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
