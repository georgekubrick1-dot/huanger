package ai.xianhuang.agent.task

import ai.xianhuang.agent.i18n.tr
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.run.StoredRun
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.ui.MainActivity
import ai.xianhuang.agent.core.trigger.PlanRouting
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerEngine
import ai.xianhuang.agent.core.trigger.ConditionOutcome
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.core.trigger.rescheduledTo
import ai.xianhuang.agent.core.trigger.afterCheck
import ai.xianhuang.agent.core.trigger.conditionCheckGoal
import ai.xianhuang.agent.core.trigger.revertFire
import ai.xianhuang.agent.settings.FeatureFlags
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 安卓闹钟的薄壳；时间与去重由持久化 TriggerStore 决定，闹钟广播可以重复来。 */
object TriggerRuntime {
    private var recovered = false
    /** 存下并布置闹钟;系统没准许准时闹钟(到点可能不准时或起不来)时引导用户去开一次,结果里照实说有没有提示到。 */
    @Synchronized fun schedule(context: Context, definition: TriggerDefinition, replaceExisting: Boolean = false): Scheduled {
        val store = store(context)
        if (replaceExisting) check(store.edit(definition)) { tr(R.string.trigger_deleted) }
        else store.upsert(definition)
        engine(context, store).rearm(System.currentTimeMillis())
        val granted = canScheduleExactly(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 只有通知真的发出去了才算提示过;没发出去下次再试
        val notified = ExactAlarmGuide.shouldPrompt(granted, prefs.getBoolean(PROMPTED, false)) && promptExactAlarm(context)
        if (notified) prefs.edit().putBoolean(PROMPTED, true).apply()
        return Scheduled(granted, notified)
    }

    /**
     * 模型在对话里改计划:同一把锁里再核一次归属再存,不会把刚删掉或换了对话的计划写回来。
     * 存时走 [FileTriggerStore.edit]:条件计划还在认领/检查中的那一次作废(Skipped,plan_edited),
     * 旧条件的检查结果不会再派发动作;检查规则没变时保留上次的检查状态(7b8becdc)。
     */
    @Synchronized fun edit(context: Context, threadId: String, id: String,
        change: (TriggerDefinition) -> TriggerDefinition): ai.xianhuang.agent.core.trigger.EditedSchedule? {
        val current = store(context).get(id)?.takeIf { it.threadId == threadId } ?: return null
        val plan = change(current)
        if (plan.id != id || plan.threadId != threadId) return null
        return ai.xianhuang.agent.core.trigger.EditedSchedule(plan, schedule(context, plan, replaceExisting = true))
    }

    /** 安卓 12 起进入「闹钟和提醒」授权页;旧版没有该权限,回到应用设置。 */
    fun exactAlarmSettings(context: Context): Intent =
        Intent(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM
            else Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 第一次没有权限就建了定时任务:发一条通知,点开就是授权页(任务在后台跑,不直接跳页面)。返回通知有没有发出去。 */
    private fun promptExactAlarm(context: Context): Boolean {
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled()) return false
        TaskService.ensureChannels(context)
        val open = PendingIntent.getActivity(context, PROMPTED.hashCode(), ai.xianhuang.agent.settings.SettingsJumpActivity.exactAlarm(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return runCatching { notifications.notify(PROMPTED.hashCode(), Notification.Builder(context, TaskService.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(ExactAlarmGuide.TITLE)
            .setContentText(ExactAlarmGuide.BODY).setStyle(Notification.BigTextStyle().bigText(ExactAlarmGuide.BODY))
            .setContentIntent(open).setAutoCancel(true).build()) }
            .onFailure { Log.w("HuangerTrigger", "exact alarm prompt failed", it) }.isSuccess
    }

    @Synchronized fun rearm(context: Context) {
        // 完全退出期间不布置闹钟;用户再打开 App 时重新布置
        if (ai.xianhuang.agent.settings.FeatureFlags.get(context).quitRequested()) { arm(context, null); return }
        engine(context, store(context)).rearm(System.currentTimeMillis())
    }

    /** 完全退出:撤掉系统闹钟(计划本身保留)。 */
    @Synchronized fun suspendAlarms(context: Context) { arm(context, null) }

    /** 设备时区变化后,跟随旧设备时区的当地时间计划重算到新时区;显式钉了其他时区的不动。没有基线(首次使用)就只记下当前时区。 */
    @Synchronized fun syncTimeZone(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = ZoneId.systemDefault().id
        val previous = prefs.getString(KEY_DEVICE_ZONE, null)
        prefs.edit().putString(KEY_DEVICE_ZONE, current).apply()
        if (previous == null || previous == current) return
        engine(context, store(context)).rezone(System.currentTimeMillis(), previous, ZoneId.of(current))
    }

    /** 本机这份定时任务是不是当前登录账号的;没登录或是别人的(没封存成的兜底情况)都不执行。 */
    private fun ownedBySignedIn(context: Context): Boolean =
        (context.applicationContext as? HuangerApp)?.account?.plainIsOurs() ?: false

    @Synchronized fun fire(context: Context) {
        when (fireSkip(ai.xianhuang.agent.settings.FeatureFlags.get(context).quitRequested(),
            { ai.xianhuang.agent.account.PrivacyGate.granted(context) }, { ownedBySignedIn(context) })) {
            null -> engine(context, store(context)).fire(System.currentTimeMillis())
            FireSkip.Quit -> Unit
            FireSkip.NoConsent -> Log.w("HuangerTrigger", "privacy policy not agreed yet; skipping")
            FireSkip.NotOwner -> Log.w("HuangerTrigger", "not signed in as the owner; skipping")
        }
    }

    enum class FireSkip { Quit, NoConsent, NotOwner }

    /**
     * 到点了跑不跑:完全退出期间不跑;还没同意隐私政策不跑(定时任务会读屏、发给模型,见 PrivacyGate);
     * 不是当前登录账号的不跑。跑就是 null。
     */
    fun fireSkip(quitRequested: Boolean, consented: () -> Boolean, owned: () -> Boolean): FireSkip? = when {
        quitRequested -> FireSkip.Quit
        !consented() -> FireSkip.NoConsent
        !owned() -> FireSkip.NotOwner
        else -> null
    }

    /** 只给 debug 包的测试钩子(TriggerFireNowReceiver)用:把 [id] 改到现在并照到点的路径认领派发,不查登录归属。 */
    @Synchronized internal fun fireForTest(context: Context, id: String) {
        val store = store(context)
        val now = System.currentTimeMillis()
        store.get(id)?.let { store.upsert(it.rescheduledTo(now - 1)) }
        engine(context, store).fire(now)
    }

    @Synchronized fun delivered(context: Context, key: String) {
        val store = store(context)
        store.mark(key, TriggerWindowState.Delivered)
        store.retireDeliveredOneShots()
        engine(context, store).rearm(System.currentTimeMillis())
    }

    @Synchronized fun actionFailed(context: Context, key: String, reason: String) {
        val store = store(context)
        if (store.windows().none { it.key == key }) return
        store.mark(key, TriggerWindowState.Failed, reason.take(160))
        engine(context, store).rearm(System.currentTimeMillis())
    }

    @Synchronized fun interrupted(context: Context, key: String, reason: String) {
        val store = store(context)
        if (!store.mark(key, TriggerWindowState.Unknown, reason)) return
        store.windows().firstOrNull { it.key == key }?.let { window ->
            store.get(window.triggerId)?.let { trigger ->
                if (!hasSavedResult(context, key)) runCatching { reportUncertain(context, trigger, key) }
                    .onFailure { Log.w("HuangerTrigger", "could not report interrupted task", it) }
            }
        }
        engine(context, store).rearm(System.currentTimeMillis())
    }

    /** 安排与对话的两本账(生成的对话、晃儿通知),见 [PlanLedger]。 */
    fun ledger(context: Context): PlanLedger = PlanLedger(context.filesDir)

    /** 到点这一刻的事实:原对话还在不在、点数是不是确知用完了(扣点开着且剩余 ≤ 0;不知道时照常跑)。 */
    internal fun facts(context: Context, trigger: TriggerDefinition): PlanRouting.Facts {
        val conversations = ConversationStore.shared(context)
        val exists = runCatching { conversations.turns(trigger.threadId, includeRunning = true).isNotEmpty() || conversations.title(trigger.threadId) != null }
            .getOrDefault(true)
        val points = (context.applicationContext as? HuangerApp)?.account?.points?.value
        val broke = points != null && points.enforced == true && points.remaining <= 0.0 && (points.weeklyRemaining ?: 0.0) <= 0.0
        return PlanRouting.Facts(originExists = exists, outOfPoints = broke)
    }

    /** 这一次([key])的执行写在哪个对话里:新开过对话的写那里;在原对话里跑的写原对话;周期任务还没开对话时不写(只通知)。 */
    private fun writeTarget(context: Context, trigger: TriggerDefinition, key: String): String? =
        ledger(context).venueOf(key) ?: trigger.threadId.takeIf {
            PlanRouting.route(trigger, facts(context, trigger).copy(outOfPoints = false)) is PlanRouting.Route.InOrigin
        }

    /** 这一次([key])是不是在原对话之外跑(周期任务、原对话已删):条件检查失败时不往原对话写。 */
    fun runsAway(context: Context, key: String): Boolean {
        val id = key.substringBeforeLast(':', "")
        val trigger = store(context).get(id) ?: return false
        return writeTarget(context, trigger, key) != trigger.threadId
    }

    /**
     * 所有入口(到点、立即执行、条件满足后派发动作)都经这里:按 [PlanRouting.route] 决定发通知、在原对话跑还是新开对话跑。
     * [checkGoal] 只给条件计划的那次只读检查用:检查在原对话的编号下跑(不记轮次、不插消息),满足后派发的动作再走一遍这里。
     */
    private fun dispatch(context: Context, store: FileTriggerStore, trigger: TriggerDefinition, key: String,
        checkGoal: String? = null, actionOnly: Boolean = false) {
        val facts = facts(context, trigger)
        when (val route = PlanRouting.route(trigger, facts)) {
            is PlanRouting.Route.Notice -> deliverNotice(context, store, trigger, key, route.target, PlanNotice.KIND_REMINDER,
                tr(R.string.trigger_reminder), trigger.reminderText.orEmpty())
            is PlanRouting.Route.OutOfPoints -> deliverNotice(context, store, trigger, key, route.target, PlanNotice.KIND_OUT_OF_POINTS,
                tr(R.string.plan_out_of_points_title), tr(R.string.plan_out_of_points_body, PlanRouting.planName(trigger)))
            is PlanRouting.Route.InOrigin ->
                if (checkGoal != null && !actionOnly) TaskService.startTrigger(context, trigger.goal, trigger.threadId, key, checkGoal, trigger.conditionGoal)
                else TaskService.startTrigger(context, trigger.goal, trigger.threadId, key, focusRun = true)
            is PlanRouting.Route.NewConversation ->
                // 条件计划先在原对话编号下只读检查(不开对话);满足了才新开对话跑动作
                if (checkGoal != null && !actionOnly) TaskService.startTrigger(context, trigger.goal, trigger.threadId, key, checkGoal, trigger.conditionGoal)
                else TaskService.startTrigger(context, trigger.goal, openVenue(context, trigger, key), key)
        }
    }

    /** 新开这一次的对话(同一时段只开一个):标题「安排名 · 日期」,记下来源安排。 */
    private fun openVenue(context: Context, trigger: TriggerDefinition, key: String): String {
        val ledger = ledger(context)
        ledger.venueOf(key)?.let { return it }
        val conversations = ConversationStore.shared(context)
        val id = conversations.newConversation()
        val due = key.substringAfterLast(':').toLongOrNull() ?: System.currentTimeMillis()
        val zone = trigger.calendarZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        val title = PlanRouting.conversationTitle(trigger, due, zone, context.resources.configuration.locales[0])
        conversations.setTitle(id, title)
        ledger.addChat(ai.xianhuang.agent.core.trigger.PlanChat(id, trigger.id, key, due, title, System.currentTimeMillis()))
        return id
    }

    /** 结果已存下、但判定还在 App 作用域里跑时服务可能先停了:把还挂着的定时窗口收尾。 */
    @Synchronized fun recoverAfterServiceStop(context: Context) {
        val store = store(context)
        recoverActive(context, store, "task service stopped before result confirmation")
        rearm(context)
    }

    @Synchronized fun checked(context: Context, key: String, goal: String, threadId: String, outcome: ConditionOutcome) {
        val store = store(context)
        val window = store.windows().firstOrNull { it.key == key && it.state == TriggerWindowState.Dispatched } ?: return
        if (outcome is ConditionOutcome.Error) {
            store.mark(window.key, TriggerWindowState.Failed, outcome.reason)
            return
        }
        outcome as ConditionOutcome.Checked
        val trigger = store.get(window.triggerId) ?: return
        val decision = trigger.afterCheck(outcome, System.currentTimeMillis(), slotMs = window.dueAtMs)
        store.upsert(decision.next)
        if (!decision.fire) {
            store.mark(window.key, TriggerWindowState.Skipped, decision.reason)
            return
        }
        store.mark(window.key, TriggerWindowState.ActionDispatched)
        try { dispatch(context, store, decision.next, key, actionOnly = true) }
        catch (e: Exception) { reportStartFailure(context, store, trigger, window.key, e, before = trigger) }
    }

    @Synchronized fun list(context: Context): List<TriggerDefinition> = store(context).all()

    /** 这个计划在 [key] 这一次之前接连失败了几次,见 [ai.xianhuang.agent.core.trigger.failureStreakBefore]。 */
    @Synchronized fun failureStreakBefore(context: Context, key: String): Int = ai.xianhuang.agent.core.trigger.failureStreakBefore(store(context).windows(), key)

    fun canScheduleExactly(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    @Synchronized fun snapshot(context: Context): TriggerSnapshot = store(context).let {
        TriggerSnapshot(it.all(), it.windows())
    }

    /** 暂停或恢复;改不了(没有这个计划、恢复跑过的一次性计划)时返回 false,见 [TriggerEngine.setEnabled]。 */
    @Synchronized fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean =
        store(context).let { engine(context, it).setEnabled(id, enabled, System.currentTimeMillis()) }

    @Synchronized fun remove(context: Context, id: String) {
        val store = store(context)
        store.remove(id)
        runCatching { ledger(context).removePlan(id) }
        engine(context, store).rearm(System.currentTimeMillis())
    }

    /** 撤掉一组计划(外卖跟进:订单取消、用户说收到了);返回几条。 */
    @Synchronized fun removeGroup(context: Context, group: String): Int {
        val store = store(context)
        return store.removeGroup(group).also { engine(context, store).rearm(System.currentTimeMillis()) }
    }

    /** 撤掉组名以 [prefix] 开头的全部计划(关掉外卖跟进时撤 "delivery:");返回几条。 */
    @Synchronized fun removeGroupPrefix(context: Context, prefix: String): Int {
        val store = store(context)
        return store.removeGroupPrefix(prefix).also { engine(context, store).rearm(System.currentTimeMillis()) }
    }

    @Synchronized fun reschedule(context: Context, id: String, nextAtMs: Long) {
        val store = store(context)
        store.get(id)?.let { trigger ->
            store.upsert(trigger.rescheduledTo(nextAtMs))
        }
        engine(context, store).rearm(System.currentTimeMillis())
    }

    @Synchronized fun runNow(context: Context, id: String) {
        check(ownedBySignedIn(context)) { "请先登录" }
        val store = store(context)
        val trigger = store.get(id) ?: error(tr(R.string.trigger_deleted))
        val window = store.claimNow(id, System.currentTimeMillis()) ?: error(tr(R.string.trigger_busy))
        try {
            dispatch(context, store, trigger, window.key, trigger.conditionCheckGoal(ZoneId.systemDefault()))
            store.mark(window.key, TriggerWindowState.Dispatched)
        } catch (e: Exception) {
            reportStartFailure(context, store, trigger, window.key, e)
            throw e
        } finally {
            engine(context, store).rearm(System.currentTimeMillis())
        }
    }

    private fun store(context: Context): FileTriggerStore {
        val store = FileTriggerStore(File(context.filesDir, "triggers-v3.json"))
        if (!recovered) {
            recoverActive(context, store, "process restarted before result was confirmed")
            recovered = true
        }
        return store
    }

    private fun recoverActive(context: Context, store: FileTriggerStore, reason: String) {
        store.windows().filter { it.state in setOf(
            TriggerWindowState.Claimed, TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched,
        ) }.forEach {
            val trigger = store.get(it.triggerId)
            if (trigger?.reminderText != null) {
                runCatching { dispatch(context, store, trigger, it.key) }
                    .onFailure { error -> store.mark(it.key, TriggerWindowState.Unknown, error::class.simpleName) }
            } else {
                store.mark(it.key, TriggerWindowState.Unknown, reason)
                if (trigger != null && !hasSavedResult(context, it.key))
                    runCatching { reportUncertain(context, trigger, it.key) }
                        .onFailure { error -> Log.w("HuangerTrigger", "could not report recovered task", error) }
            }
        }
    }

    private fun engine(context: Context, store: FileTriggerStore) = TriggerEngine(store,
        { at -> arm(context, at) }, isIdle = { !((context.applicationContext as HuangerApp).taskState.busy.value) }) { trigger, window ->
            try { dispatch(context, store, trigger, window.key, trigger.conditionCheckGoal(ZoneId.systemDefault())) }
            catch (e: Exception) { reportStartFailure(context, store, trigger, window.key, e); throw e }
        }

    /**
     * 不跑任务的一次(提醒文字、点数不足没跑):只发晃儿通知,不开对话,不往任何对话里插消息(0.6.17,见 docs/dev/agenda-conversation.md)。
     * 进晃儿通知列表([PlanLedger.addNotice],同一时段只记一次);有通知权限时另发系统通知(任务结果频道,IMPORTANCE_HIGH,悬浮弹出)。
     */
    private fun deliverNotice(context: Context, store: FileTriggerStore, trigger: TriggerDefinition, key: String,
        target: PlanRouting.Target, kind: String, title: String, text: String) {
        val origin = target as? PlanRouting.Target.OriginMessage
        val fresh = ledger(context).addNotice(PlanNotice(trigger.id, key, origin?.threadId.orEmpty(), text,
            key.substringAfterLast(':').toLongOrNull() ?: System.currentTimeMillis(), origin?.runKey, kind))
        // 提醒走 release 已合入的「安排提醒」频道(agenda_reminder,AgendaHeadsUp 管悬浮);点数不足走任务结果频道
        if (fresh) notifyTarget(context, key, title, text, target,
            if (kind == PlanNotice.KIND_REMINDER) TaskService.CHANNEL_AGENDA else TaskService.CHANNEL_RESULT)
        if (kind == PlanNotice.KIND_REMINDER) {
            store.mark(key, TriggerWindowState.Delivered)
            // 日程自带的到点提醒送达:那条日程标成已完成,日程页不再显示「待执行」
            runCatching { ai.xianhuang.agent.core.agenda.AgendaReminder.fired((context.applicationContext as HuangerApp).agenda,
                trigger, System.currentTimeMillis()) }.onFailure { Log.w("HuangerTrigger", "agenda status after reminder", it) }
        } else store.mark(key, TriggerWindowState.Failed, PlanNotice.KIND_OUT_OF_POINTS)
        store.retireDeliveredOneShots()
    }

    private fun reportStartFailure(context: Context, store: FileTriggerStore, trigger: TriggerDefinition,
        key: String, error: Exception, before: TriggerDefinition? = null) {
        val message = tr(R.string.trigger_not_started_body)
        Log.w("HuangerTrigger", "scheduled task could not start", error)
        store.mark(key, TriggerWindowState.Failed, tr(R.string.trigger_start_failed))
        if (before != null) store.get(trigger.id)?.let { store.upsert(it.revertFire(before)) }
        val conversations = ConversationStore.shared(context)
        val runId = "schedule-failed:$key"
        // 周期任务不往原对话写:开了新对话就写那里,还没开就只通知(点开去安排页)
        val thread = writeTarget(context, trigger, key)
        if (thread != null && conversations.turns(thread).none { it.runId == runId }) {
            conversations.append(thread, System.currentTimeMillis().let { now -> Turn(trigger.goal, message, "failed", runId = runId, at = now, endedAt = now, scheduled = true,
                systemNote = ai.xianhuang.agent.ui.biz.ScheduleGroups.systemNote(key, trigger.goal)) })
        }
        notifyTarget(context, key, tr(R.string.trigger_not_started), message,
            thread?.let { PlanRouting.Target.Conversation(it) } ?: PlanRouting.Target.PlanDetail(trigger.id))
    }

    private fun hasSavedResult(context: Context, key: String): Boolean =
        (context.applicationContext as HuangerApp).runStore.all().any {
            it.triggerWindowKey == key && it.reply != null
        }

    private fun reportUncertain(context: Context, trigger: TriggerDefinition, key: String) {
        val message = tr(R.string.trigger_interrupted_body)
        val conversations = ConversationStore.shared(context)
        val thread = writeTarget(context, trigger, key)
        if (thread != null) {
            val runs = (context.applicationContext as HuangerApp).runStore.all()
            writeUncertainTurn(runs, conversations, thread, trigger.goal, message, key)
        }
        notifyTarget(context, key, tr(R.string.trigger_unconfirmed), message,
            thread?.let { PlanRouting.Target.Conversation(it) } ?: PlanRouting.Target.PlanDetail(trigger.id))
    }

    /** 点通知去哪([PlanRouting.Target]):对话(带要定位的那一轮)或安排页。晃儿通知列表的条目用同一个。 */
    internal fun targetIntent(context: Context, target: PlanRouting.Target): Intent = when (target) {
        is PlanRouting.Target.OriginMessage -> TaskService.openAppIntent(context, target.threadId)
            .apply { ai.xianhuang.agent.ui.ChatFocus.run(target.runKey)?.let { putExtra(MainActivity.EXTRA_FOCUS, it) } }
        is PlanRouting.Target.Conversation -> TaskService.openAppIntent(context, target.threadId)
        is PlanRouting.Target.PlanDetail -> TaskService.openAppIntent(context, null)
            .putExtra(MainActivity.EXTRA_OPEN_BIZ, ai.xianhuang.agent.ui.biz.BizPage.encode(ai.xianhuang.agent.ui.biz.BizPage.Schedules))
    }

    /** 系统通知:没有通知权限时不发(晃儿通知列表照记,见 [PlanRouting.delivery])。 */
    private fun notifyTarget(context: Context, key: String, title: String, text: String, target: PlanRouting.Target,
        channel: String = TaskService.CHANNEL_RESULT) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        TaskService.ensureChannels(context)
        if (!PlanRouting.delivery(PlanRouting.Route.Notice(target), notifications.areNotificationsEnabled()).system) return
        val intent = targetIntent(context, target).apply {
            // 点开对话定位到这一次送达/没跑成的那一轮并闪烁(0.6.17,见 ChatFocus);已带 runKey 的优先
            // 提醒原文常被建它的那条回复原样引用:建它的那一轮找不到(旧计划没记)时按原文找(0.7.2.1)
            if (target !is PlanRouting.Target.PlanDetail) ai.xianhuang.agent.ui.ChatFocus.of(
                getStringExtra(MainActivity.EXTRA_FOCUS),
                ai.xianhuang.agent.ui.ChatFocus.text(text).takeIf { channel == TaskService.CHANNEL_AGENDA },
                ai.xianhuang.agent.ui.ChatFocus.window(key))?.let { putExtra(MainActivity.EXTRA_FOCUS, it) }
        }
        val open = PendingIntent.getActivity(context, key.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching { notifications.notify(key.hashCode(), Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open).setAutoCancel(true).build()) }
            .onFailure { Log.w("HuangerTrigger", "plan notification failed", it) }
    }

    private fun arm(context: Context, atMs: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, TriggerAlarmReceiver::class.java).setAction(ACTION)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        alarms.cancel(pending)
        val at = atMs?.takeUnless { FeatureFlags.get(context).quitRequested() }
        if (at != null) {
            if (canScheduleExactly(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    private const val ACTION = "ai.xianhuang.agent.task.TRIGGER_ALARM"
    private const val PREFS = "triggers"
    private const val PROMPTED = "exact_alarm_prompted"
    private const val KEY_DEVICE_ZONE = "device_timezone"
}

/**
 * 把定时运行「结果不明」写进对话 [threadId],带上这次运行创建时的对话代次(见 [StoredRun.epoch]):
 * 对话在运行期间被删过时代次已经加一,这次补写会被 [ConversationStore.append] 丢弃,不把已删的对话写回来。
 * 账本里没有这次运行(旧版本留下的记录)、或运行不在这个对话里时不带代次,和以前一样照写;已经有这条提示的不重复写。
 */
internal fun writeUncertainTurn(
    runs: List<StoredRun>,
    conversations: ConversationStore,
    threadId: String,
    goal: String,
    message: String,
    key: String,
) {
    val runId = "schedule-uncertain:$key"
    if (conversations.turns(threadId).any { it.runId == runId }) return
    val epoch = runs.lastOrNull { it.triggerWindowKey == key && it.threadId == threadId }?.epoch
    val now = System.currentTimeMillis()
    conversations.append(threadId, Turn(goal, message, "unverified", runId = runId, at = now, endedAt = now, scheduled = true,
        systemNote = ai.xianhuang.agent.ui.biz.ScheduleGroups.systemNote(key, goal)), runEpoch = epoch)
}

/**
 * 准时闹钟权限的引导:没开时只主动提醒一次,之后在安排页一直写明。
 * 正文写明它和通知里的悬浮开关(按品牌的叫法)不是同一个开关:用户开了悬浮通知以为都好了(0.7.3.8 小米用户报)。
 * 不写系统路径:通知点开直接就是「闹钟和提醒」授权页。
 */
object ExactAlarmGuide {
    val TITLE: String get() = tr(R.string.trigger_alarm_title)
    val BODY: String get() = tr(R.string.trigger_alarm_body, tr(ai.xianhuang.agent.settings.AgendaHeadsUp.switch.nameRes))

    fun shouldPrompt(granted: Boolean, prompted: Boolean): Boolean = !granted && !prompted
}

class TriggerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "ai.xianhuang.agent.task.TRIGGER_ALARM") return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            // 启动时还在后台解开个人数据(定时任务就在里面):等它做完再读,最多等 8 秒,超时这次不跑、下次闹钟再来
            try { if (ai.xianhuang.agent.account.AccountData.await(8_000)) TriggerRuntime.fire(context.applicationContext) else Log.w("HuangerTrigger", "account data not ready; alarm skipped") }
            catch (e: Exception) { Log.e("HuangerTrigger", "alarm dispatch failed", e) }
            finally { pending.finish() }
        }
    }
}
