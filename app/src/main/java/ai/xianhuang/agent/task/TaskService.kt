package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import android.widget.Toast
import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.R
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.ConversationTitler
import ai.xianhuang.agent.memory.MemoryRuntime
import ai.xianhuang.agent.chat.SharedFile
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.Conversation
import ai.xianhuang.agent.core.model.ModelSession
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.agent.JudgedOutcome
import ai.xianhuang.agent.ui.Verdict
import ai.xianhuang.agent.ui.VerdictMode
import ai.xianhuang.agent.ui.VerdictView
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.trigger.ConditionOutcome
import ai.xianhuang.agent.core.run.ChannelPeer
import ai.xianhuang.agent.core.run.Delivery
import ai.xianhuang.agent.core.run.DeliveryState
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.SendOutcome
import ai.xianhuang.agent.core.run.ChannelInteraction
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.takeover.TakeoverActivity
import ai.xianhuang.agent.ui.MainActivity
import ai.xianhuang.agent.ui.ScreenCopy
import ai.xianhuang.agent.ui.StatusCopy
import ai.xianhuang.agent.ui.ToolLabels
import ai.xianhuang.agent.ui.step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger
import ai.xianhuang.agent.core.cap.web.KeptPageClose

/**
 * 这条通知照发、照进通知栏,但不响、不振、不弹横幅:用系统的分组提醒规则(只让组摘要提醒,这条是组里的普通通知,
 * 组里没有摘要),和系统自己的「静音通知」是同一个做法;不换频道、不新建频道。安卓 8 起都有,Huanger 支持的系统都能用。
 */
internal fun Notification.Builder.alertQuietly(): Notification.Builder =
    setGroup(QUIET_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)

private const val QUIET_GROUP = "ai.xianhuang.agent.quiet"

/**
 * 前台服务:在 Agent 虚拟屏上跑任务,单个任务的状态与执行在 [TaskRun],运行中的任务登记在 [TaskRegistry]。
 * 开关 parallelTasks 关着时同一时间只跑一个,别的对话交来的任务排在后面(不论从哪里交来,都不丢);
 * 打开时不同对话的任务可以同时跑,各占一块虚拟屏,上限见 [ParallelCapability],超出的排队。
 * 每个任务各有一组通知(编号与按钮请求码按 [TaskRun.slot] 分开,按钮带着对话编号),
 * 前台常驻通知是其中一个任务的进度通知,同时有几个任务时注明「n 个任务进行中」。
 * 任务在跑时屏幕常亮([KeepAwake],不改系统设置和亮度);任务期间目标 App 静音(原模式持久化,异常退出后下次启动恢复),
 * AgentLoop 的 gate 由 [TaskGate] 实现:熄屏/锁屏等待解锁,App 被挪到主屏或手机操作助手断开则暂停到用户点「继续」。
 * Agent 请求接管或提问时另发一条醒目的通知,接管流程见 [Takeover]。
 *
 * 前台服务类型用 specialUse:dataSync 在安卓 15 有每日 6 小时上限且语义不符;
 * specialUse 没有运行时限制,只需在清单里写明子类型。
 */
class TaskService : Service() {
    internal val taskState: TaskCenterState get() = (application as ai.xianhuang.agent.HuangerApp).taskState
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** 最近一次 start 时读到的开关;关着时登记处上限恒为 1。 */
    @Volatile private var parallel = false
    private val center by lazy {
        TaskCenter<TaskRun>(::limit, { it.conversationId }, { it.key }, (application as ai.xianhuang.agent.HuangerApp).runStore,
            (application as ai.xianhuang.agent.HuangerApp).resources,
            // 不操作手机的任务不占屏名额,开跑只受这道安全上限;开关关着时照旧一次一个
            activeCap = { if (parallel) MAX_ACTIVE_TASKS else 1 }) { c, g ->
            TaskRun(c, g, this, scope, freeSlot(), parallel)
        }
    }
    private val outbox get() = (application as ai.xianhuang.agent.HuangerApp).outbox
    private val localChannel by lazy { LocalChannel { _, delivery ->
        if (delivery is Delivery.Ask) {
            center.byConversation(delivery.threadId)?.let(::refreshNotifications)
            SendOutcome.Delivered
        } else {
            val resultId = if (delivery is Delivery.Result && center.byConversation(delivery.threadId)?.parallel == false) ID_RESULT
                else resultSlot(delivery.id, ::nextResultId)
            notifyDelivery(this, delivery, resultId)
        }
    } }
    /** 前台常驻通知属于哪个任务;收尾后留着,直到换成别的任务。 */
    @Volatile private var foreground: TaskRun? = null
    private val notifyLock = Any()
    /** 「需要你」通知是因为用户正看着这个对话才安静发出的任务([TaskRun.key]);App 退到后台时要补提醒一次。在 [notifyLock] 内读写。 */
    private val quietWhileViewing = mutableSetOf<String>()
    @Volatile private var lastStartId = 0

    internal val clipLock get() = center.clipLock
    internal val takeoverQueue get() = center.takeoverQueue
    internal fun rememberRecord(run: TaskRun, recordId: String) {
        center.markRecord(run, recordId)
        run.mcpExternalId?.let { (application as ai.xianhuang.agent.HuangerApp).remoteTasks.rememberRun(it, recordId) }
        // 跟进的这一段(含不记轮次的条件检查)记进它并进的那一轮,「运行过程」把几段合成一个
        run.parentRunKey?.let { root ->
            runCatching { ConversationStore.shared(this).addStage(run.conversationId, root, recordId) }
                .onFailure { Log.w(TAG, "could not link follow-up stage", it) }
        }
        checkpointTurn(run)
    }

    /**
     * 定时、跟进到点的这一次并进哪一轮(见 [ai.xianhuang.agent.core.followup.FollowupLink]):按时段账本键找到计划,
     * 再在这个对话已有的轮次里找建它的那一轮。读不到就不并。
     */
    private fun followupParent(store: ConversationStore, conversationId: String, triggerKey: String?): String? = runCatching {
        val id = triggerKey?.substringBeforeLast(':', "")?.takeIf(String::isNotEmpty) ?: return null
        val plan = TriggerRuntime.list(this).firstOrNull { it.id == id }
        ai.xianhuang.agent.core.followup.FollowupLink.parent(plan, store.turns(conversationId, includeRunning = true))
    }.onFailure { Log.w(TAG, "could not resolve follow-up parent", it) }.getOrNull()
    /** 几个任务共用的屏幕常亮锁。 */
    internal val wakeLock by lazy { SharedWakeLock(ScreenWakeLock(this)) }

    private fun limit(): ParallelLimit {
        if (!parallel) return ParallelLimit(1, null)
        val lowRam = getSystemService(ActivityManager::class.java).isLowRamDevice
        return ParallelCapability.detect(Build.VERSION.SDK_INT, lowRam, FeatureFlags.get(this).parallelMax(), taskState.secondDisplayFailed,
            perk = (application as? ai.xianhuang.agent.HuangerApp)?.account?.parallelPerk())
            .also { taskState._parallelLimit.value = it }
    }

    /** 登记处里没人用的最小槽位;只在登记处的锁内调用。 */
    private fun freeSlot(): Int {
        val used = center.runs().map { it.slot }.toSet()
        return generateSequence(0) { it + 1 }.first { it !in used }
    }

    internal fun reservePackage(pkg: String, runKey: String, stillUsed: () -> Boolean) = center.reserve(pkg, runKey, stillUsed)
    internal fun packageFree(pkg: String, runKey: String, stillUsed: () -> Boolean) = center.appFree(pkg, runKey, stillUsed)
    internal suspend fun awaitPackage(pkg: String, runKey: String, timeoutMs: Long, free: suspend () -> Boolean) =
        center.awaitApp(pkg, runKey, timeoutMs, free)

    /** 这个对话空着就当场开始;还有任务就留着,它收尾时([onRunEnded])交出来。查与留在同一把锁里。 */
    internal fun deferMessage(threadId: String, text: String) {
        if (center.deferOrStart(threadId, text)) start(this, text, threadId)
    }

    internal fun interaction(threadId: String) = ChannelInteraction(outbox, localChannel,
        ChannelPeer(LocalChannel.ID, "phone-owner", threadId))

    /** 任务结束后留在后台的那一页(见 [ai.xianhuang.agent.cap.web.PageKeeper]):留着时服务不退,前台通知换成它的。 */
    private val keeper get() = (application as ai.xianhuang.agent.HuangerApp).pageKeeper

    /**
     * [run] 第一次要建副屏(打开、点 App、截屏读屏):占一块屏名额,满了就排着等(先 [onWait] 排第几),
     * 前面的任务收尾交还时自动接着做。已经占着的直接返回。见 [TaskCenter.awaitScreen]。
     */
    internal suspend fun awaitScreen(run: TaskRun, onWait: (Int) -> Unit) {
        center.awaitScreen(run) { position ->
            onWait(position)
            armQueueWatchdog(ConversationStore.shared(this))
        }
        publishRuns()
    }

    internal fun otherRunHasDisplay(run: TaskRun) = center.running().any { it !== run && it.displayId.value >= 0 }
    internal fun hasActiveRuns() = center.running().isNotEmpty()
    internal fun hasQueuedRuns() = center.queued().isNotEmpty()

    private fun publishRuns() {
        val r = center.runs()
        taskState._runs.value = r
        taskState._activeConversations.value = r.map { it.conversationId }
        taskState._screenHolders.value = center.screenHolders().map { it.key }.toSet()
    }

    private fun id(base: Int, run: TaskRun) = base + SLOT_STRIDE * run.slot

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        // 留着的那一页变了:通知跟着换;关掉了而没有任务时退出前台、停掉服务
        // 只跟「留着 → 换了 / 关了」:开头那个「没有」不算,免得和正在开始的任务抢着停服务
        scope.launch {
            var had = false
            keeper.page.collect { p ->
                if (p == null && !had) return@collect
                had = p != null
                onKeptPage(p)
            }
        }
        // App 退到后台:看着对话时安静发出、还没处理的「需要你」先撤再按当前状态重发,让它补一次横幅(XIAN-457)
        scope.launch {
            (application as ai.xianhuang.agent.HuangerApp).foreground.visible.collect { visible ->
                if (!visible) remindAfterLeaving()
            }
        }
        // 没结束的运行在 App 启动时就处理过了;这里只补一道(进程里只做一次),并把此刻在跑的运行排除在外
        (application as ai.xianhuang.agent.HuangerApp).runRecovery.recover(center.runs().map { RunId(it.key) }.toSet())
    }

    private fun waitKeyOf(intent: Intent) = intent.getIntExtra(EXTRA_WAIT_KEY, -1).takeIf { it >= 0 }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // 通知按钮带着任务编号,只作用于那个任务(它已结束就不起作用);应用内的按钮作用于显示中的任务
        val run = if (intent?.hasExtra(EXTRA_RUN) == true) intent.getStringExtra(EXTRA_RUN)?.let(center::byKey) else taskState.shownRun
        when (intent?.action) {
            ACTION_START -> begin(intent.getStringExtra(EXTRA_GOAL).orEmpty(), intent.getStringExtra(EXTRA_CONVERSATION),
                messageId = intent.getStringExtra(EXTRA_MESSAGE_ID), aside = intent.getBooleanExtra(EXTRA_ASIDE, false),
                separate = intent.getBooleanExtra(EXTRA_SEPARATE, false),
                card = intent.getStringExtra(EXTRA_CARD)?.let { c -> intent.getStringExtra(EXTRA_CARD_USE)?.let { c to it } })
            ACTION_START_TRIGGER -> begin(intent.getStringExtra(EXTRA_GOAL).orEmpty(), intent.getStringExtra(EXTRA_CONVERSATION),
                provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended),
                triggerKey = intent.getStringExtra(EXTRA_TRIGGER_KEY),
                triggerActionGoal = intent.getStringExtra(EXTRA_TRIGGER_ACTION),
                triggerThreadId = intent.getStringExtra(EXTRA_TRIGGER_THREAD),
                triggerFocus = intent.getBooleanExtra(EXTRA_TRIGGER_FOCUS, false))
            ACTION_START_MCP -> intent.getStringExtra(EXTRA_MCP_ID)?.let { id ->
                if ((application as ai.xianhuang.agent.HuangerApp).remoteTasks.claimStart(id)) {
                    begin(intent.getStringExtra(EXTRA_GOAL).orEmpty(), intent.getStringExtra(EXTRA_CONVERSATION),
                        provenance = RunProvenance(RunOrigin.Mcp,
                            Attendance.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_ATTENDANCE) } ?: Attendance.Unattended),
                        mcpExternalId = id)
                }
            }
            ACTION_CANCEL_MCP -> intent.getStringExtra(EXTRA_MCP_ID)?.let { id -> center.runs().firstOrNull { it.mcpExternalId == id } }
                ?.let { r -> if (center.cancelIfQueued(r)) cancelQueued(r) else r.cancel() }
            ACTION_CANCEL -> {
                // 0732 final-gate F-3:取证用,记下停止来自带任务编号的按钮还是不带编号的外部调用(评测、无障碍关闭兜底)
                android.util.Log.i("TaskService", "cancel run=${run?.key} keyed=${intent.hasExtra(EXTRA_RUN)}")
                if (run != null && center.cancelIfQueued(run)) cancelQueued(run) else run?.cancel()
            }
            ACTION_RESUME -> run?.resume()
            ACTION_PAUSE -> run?.pause()
            ACTION_TAKE_OVER -> run?.takeOver(waitKeyOf(intent))
            ACTION_GRAB -> run?.grab()
            ACTION_HAND_BACK -> run?.handBack(waitKeyOf(intent))
            ACTION_FINISHED_MYSELF -> run?.finishedMyself(waitKeyOf(intent))
            ACTION_SKIP -> run?.skip(waitKeyOf(intent))
            ACTION_PUT_ASIDE -> run?.putAside(waitKeyOf(intent))
            ACTION_ANSWER -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()
                    ?: intent.getStringExtra(EXTRA_ANSWER)
                if (!text.isNullOrBlank()) run?.answer(text.trim(), unsure = intent.getBooleanExtra(EXTRA_ROUTE_UNSURE, false), tooLate = ::answerTooLate)
            }
            ACTION_CLOSE_KEPT_PAGE -> keeper.close(KeptPageClose.User)
            ACTION_APPROVE, ACTION_APPROVE_TASK, ACTION_DECLINE -> {
                val key = if (intent.hasExtra(ConfirmationNotifier.EXTRA_REQUEST)) intent.getIntExtra(ConfirmationNotifier.EXTRA_REQUEST, 0) else null
                run?.confirm(when (intent.action) {
                    ACTION_APPROVE -> ConfirmChoice.Once
                    ACTION_APPROVE_TASK -> ConfirmChoice.Task
                    else -> ConfirmChoice.Deny
                }, key)
            }
        }
        if (!taskState._busy.value && keeper.page.value == null) stopSelf(startId)
        return START_NOT_STICKY
    }

    /**
     * 用户在多任务里把闲晃划掉。有任务在跑、在收尾或留着页时什么都不做:前台服务撑着进程,任务接着跑。
     *
     * 划掉就杀进程的机型(小米)上,这次「任务被移除」还没处理完进程就没了:系统把它当成没送达的启动,连同那条前台通知
     * 留着这个服务,稍后在新进程里重建服务、重新贴出旧通知,再把这次移除补送过来。新进程里没有任务(上一轮已由
     * [RunRecovery] 标成中断并告知「运行中断」),那条通知却还写着被杀那一刻的进度、带着「停止」,看上去任务还在跑
     * (0.7.3.5 红米回归 R15)。这里认出这种情况([leftoverAfterTaskRemoved])就退出前台、撤掉那条通知。
     * 不在这里 stopSelf:拿不到系统那边最新的启动编号,不带编号地停会把恰好同时到的新任务(startForegroundService)一起停掉;
     * 空着的服务留到下一次启动命令或下一个任务结束时照常停。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!leftoverAfterTaskRemoved(taskState._busy.value, center.runs().size, keeper.page.value != null)) return
        Log.i(TAG, "task removed with nothing running: dropping the leftover progress notification")
        foreground = null
        synchronized(notifyLock) { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun begin(newGoal: String, requestedConversation: String?,
        provenance: RunProvenance = RunProvenance(), triggerKey: String? = null,
        triggerActionGoal: String? = null, triggerThreadId: String? = null, mcpExternalId: String? = null, messageId: String? = null,
        triggerFocus: Boolean = false, card: Pair<String, String>? = null, aside: Boolean = false, separate: Boolean = aside) {
        parallel = FeatureFlags.get(this).speedFlags().parallelTasks
        // 同一对话里正在执行或排队的任务收到新原话时，交给它的 Inbox。
        requestedConversation?.let(center::byConversation)?.let { existing ->
            if (provenance.origin == RunOrigin.Ui) {
                if (messageId != null) existing.steer(newGoal, messageId, aside, separate) else existing.steer(newGoal)
                keepForeground()
                return
            }
        }
        // 插话到的时候那个任务已经收尾:作为这个对话的下一件事,不因服务还在收尾而丢掉
        if (messageId != null && requestedConversation != null) {
            deferMessage(requestedConversation, newGoal)
            keepForeground()
            return
        }
        if (triggerKey != null && center.runs().any { it.triggerWindowKey == triggerKey &&
                it.conditionCheck == (triggerActionGoal != null) }) {
            keepForeground()
            return
        }
        // 别的对话的任务正在跑、并行关着(或已到上限)时不丢:登记处让它排在后面,那个任务收尾时放出来。
        // 对话页先等服务空下来再交过来,但查完到交到之间别处(定时、电脑)可能先开始了一个,这里同样排上
        val store = ConversationStore.shared(this)
        val conversationId = requestedConversation ?: store.newConversation()
        // 运行创建/入队时记下对话此刻的持久代次:对话在它收尾前被删,代次会加一,这次的写回随之作废。
        // 删掉之后新触发的计划取到的是加过的新代次,照旧能在原编号下写出结果。
        val epoch = store.epoch(conversationId)
        // 定时和电脑交来的任务不丢:这个对话还有任务时排在它后面
        val queueHere = provenance.origin == RunOrigin.Trigger || provenance.origin == RunOrigin.Mcp
        when (val r = center.tryStart(conversationId, newGoal, queueInConversation = queueHere, epoch = epoch)) {
            StartResult.AlreadyRunningInConversation -> keepForeground()
            is StartResult.Queued -> {
                nameConversation(store, conversationId, newGoal, provenance, r.run)
                r.run.conversationEpoch = epoch
                r.run.provenance = provenance
                r.run.triggerWindowKey = triggerKey
                r.run.triggerActionGoal = triggerActionGoal
                r.run.triggerThreadId = triggerThreadId
                r.run.triggerFocus = triggerFocus
                if (provenance.origin == RunOrigin.Trigger && triggerActionGoal == null)
                    r.run.systemNote = ai.xianhuang.agent.ui.biz.ScheduleGroups.systemNote(triggerKey, newGoal)
                if (provenance.origin == RunOrigin.Trigger) r.run.parentRunKey = followupParent(store, conversationId, triggerKey)
                if (triggerKey != null) center.store.get(ai.xianhuang.agent.core.run.RunId(r.run.key))?.let {
                    center.store.save(it.copy(triggerWindowKey = triggerKey))
                }
                r.run.mcpExternalId = mcpExternalId
                card?.let { (c, u) -> r.run.card = c; r.run.cardUseId = u }
                startTurn(store, r.run)
                taskState._busy.value = true
                taskState._conversationId.value = conversationId
                // 先登记再显示:界面收到它的状态时,任务列表里已经有它(对话、原话)
                publishRuns()
                // 清空成功标准、运行编号,显示排队
                if (center.running().none { it.conversationId == conversationId }) r.run.show()
                r.run.queue(r.position)
                keepForeground()
                armQueueWatchdog(store)
            }
            is StartResult.Started -> {
                nameConversation(store, conversationId, newGoal, provenance, r.run)
                taskState._busy.value = true
                taskState._conversationId.value = conversationId
                // 清空成功标准、运行编号,状态置为「正在准备」
                val run = r.run
                run.conversationEpoch = epoch
                run.provenance = provenance
                run.triggerWindowKey = triggerKey
                run.triggerActionGoal = triggerActionGoal
                run.triggerThreadId = triggerThreadId
                run.triggerFocus = triggerFocus
                // 定时任务、外卖跟进到点:这一轮不是用户发的,对话里不显示内部指令原文(见 Turn.systemNote)
                if (provenance.origin == RunOrigin.Trigger && triggerActionGoal == null)
                    run.systemNote = ai.xianhuang.agent.ui.biz.ScheduleGroups.systemNote(triggerKey, newGoal)
                // 跟进(查单、问反馈、一次性复查)并进建它的那一轮的「运行过程」
                if (provenance.origin == RunOrigin.Trigger) run.parentRunKey = followupParent(store, conversationId, triggerKey)
                if (triggerKey != null) center.store.get(ai.xianhuang.agent.core.run.RunId(run.key))?.let {
                    center.store.save(it.copy(triggerWindowKey = triggerKey))
                }
                run.mcpExternalId = mcpExternalId
                card?.let { (c, u) -> run.card = c; run.cardUseId = u }
                startTurn(store, run)
                // 先登记再显示:界面收到它的状态时,任务列表里已经有它(对话、原话)
                publishRuns()
                run.show()
                val fg = foreground
                if (fg != null && fg !== run && fg in center.running()) keepForeground()
                else {
                    foreground = run
                    startInForeground(run, progressNotification(run, run.state.value))
                }
                launch(run, store)
                // 定时任务开始了:让对话页把它的对话前置(见 TaskCenterState.triggerStarted)
                if (provenance.origin == RunOrigin.Trigger) taskState._triggerStarted.value = conversationId
            }
        }
    }

    /**
     * 用户(或电脑)在新对话里交来的第一句话:后台请模型起一个标题记下(只起一次,起不出来就不记)。
     * 已经聊过的对话里来了新的一句:判它接着当前话题、回到之前的话题还是全新话题并记下(历史记录里按话题列),
     * 结论挂在 [TaskRun.topicVerdict] 上,开跑前按它挑交给任务的之前几轮(见 [launch])。
     * 话题判断按 [run] 的决策模型模式接(记录写进这一轮)。
     */
    private fun nameConversation(store: ConversationStore, id: String, first: String, provenance: RunProvenance, run: TaskRun) {
        if (provenance.origin != RunOrigin.Ui && provenance.origin != RunOrigin.Mcp) return
        val turnIndex = runCatching { store.turns(id).size }.getOrDefault(0)
        val env = TaskEnvironment.of(this@TaskService)
        // 起标题也属于这段对话,和对话里的任务用同一个会话号
        val session = ModelSession.of(id)
        val models = {
            listOfNotNull(env.lightModelFactory(this@TaskService, session), env.modelFactory(this@TaskService, session))
        }
        if (turnIndex == 0) {
            scope.launch(Dispatchers.IO) {
                runCatching { ConversationTitler.ensure(store, id, first, models) }.onFailure { if (it is CancellationException) throw it }
            }
            return
        }
        run.topicVerdict = scope.async(Dispatchers.IO) {
            try {
                ConversationTitler.judgeTopic(store, id, turnIndex, first, models, run.decider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "topic judgment failed", e)
                ai.xianhuang.agent.core.agent.TopicScope.Verdict.Same
            }
        }
    }

    /** 已经在前台(或即将收尾)时再次进入前台:用前台那个任务的进度通知。 */
    private fun keepForeground() {
        val fg = foreground
        if (fg != null) startInForeground(fg, progressNotification(fg, fg.state.value))
        else startInForeground(null, preparingNotification())
    }

    @Volatile private var queueWatchdog: kotlinx.coroutines.Job? = null

    /**
     * 排队兜底:有任务在排队(等开跑,或已在跑、等一块屏)时每隔一会儿看一眼。队首排了 [QUEUE_STUCK_MS] 以上、
     * 挡着它的任务(等开跑的看所有在跑的,等屏的只看占着屏的)却已经在收尾(循环结束了)超过 [ENDING_GRACE_MS] 的,
     * 记一条诊断,强制把它的名额交回去,放出排着的任务。
     * 收尾的每一步都有上限(见 [BoundedCleanup]),正常走不到这里;这是收尾之外的地方卡住时的最后一道。
     */
    private fun armQueueWatchdog(store: ConversationStore) {
        if (queueWatchdog?.isActive == true) return
        queueWatchdog = scope.launch {
            while (center.anyWaiting()) {
                kotlinx.coroutines.delay(QUEUE_CHECK_MS)
                center.stuckHolders(QUEUE_STUCK_MS, ENDING_GRACE_MS) { it.endingAt }.forEach { stuck ->
                    Log.w(TAG, "queue watchdog: run ${stuck.key} has been ending since ${stuck.endingAt}, " +
                        "oldest wait since ${center.oldestWait()}; releasing its slot")
                    onRunEnded(stuck, store)
                }
            }
        }
    }

    /**
     * 交给任务的之前几轮按话题挑(0.7.2.3):等这一句的话题结论(最多 [TOPIC_WAIT_MS],到点按接着当前话题算),
     * 回到旧话题只交那个话题的轮次、全新话题一轮不交(各留一句说明),其余照旧全交。出任何错都照旧全交。
     */
    private suspend fun topicPrior(store: ConversationStore, run: TaskRun, all: List<Turn>): List<Turn> {
        val pending = run.topicVerdict ?: return all
        return runCatching {
            val verdict = withTimeoutOrNull(TOPIC_WAIT_MS) { pending.await() } ?: ai.xianhuang.agent.core.agent.TopicScope.Verdict.Same
            if (verdict == ai.xianhuang.agent.core.agent.TopicScope.Verdict.Same) return all
            val topics = store.topics(run.conversationId).map { ai.xianhuang.agent.core.agent.TopicScope.Topic(it.start, it.title) }
            keepLastTurn(all, ai.xianhuang.agent.core.agent.TopicScope.priorFor(all, store.owners(run.conversationId, all.size), topics, verdict), verdict)
                .also { Log.i(TAG, "topic scope ${verdict.javaClass.simpleName}: ${all.size} -> ${it.size} prior turns") }
        }.getOrElse { if (it is CancellationException) throw it; all }
    }

    private fun launch(run: TaskRun, store: ConversationStore) {
        run.job = scope.launch {
            center.markRunning(run)
            // 定时任务没人在场,卡住了没人停:跑过设置里的最长运行时间就停下(默认不限制;移植上游 Mika #659)
            val limitMinutes = if (run.triggerWindowKey != null) FeatureFlags.get(this@TaskService).triggerRunMinutes() else null
            val result = try {
                val all = runCatching { store.turns(run.conversationId) }.getOrDefault(emptyList()).map(::withKeptState)
                val prior = topicPrior(store, run, all)
                // 卡在不响应取消的阻塞调用里时,停止也要停得下来(见 [awaitAbandoning])
                val work: suspend () -> TaskState = {
                    awaitAbandoning(scope, STOP_GRACE_MS, { Log.w(TAG, "run ${run.key} did not finish within ${STOP_GRACE_MS} ms of stop; abandoning it") }) { run.execute(prior) }
                }
                if (limitMinutes == null) work() else withTimeout(limitMinutes * 60_000L) { work() }
            } catch (e: TimeoutCancellationException) {
                if (limitMinutes != null) TaskState.Failed(tr(R.string.task_trigger_time_limit, limitMinutes), FailKind.TimeLimit)
                else TaskState.Cancelled
            } catch (e: CancellationException) {
                TaskState.Cancelled
            } catch (e: RemoteException) {
                run.shellDied = true
                TaskState.Failed(SHELL_DIED, FailKind.Environment)
            } catch (e: ai.xianhuang.agent.core.access.AppAccessDenied) {
                val reason = when (e.code) {
                    "app_blocked" -> tr(R.string.task_app_blocked, e.packageName ?: tr(R.string.task_app_this_app))
                    "app_access_unavailable" -> tr(R.string.task_app_access_unavailable)
                    "app_access_protected" -> tr(R.string.task_app_protected)
                    else -> tr(R.string.task_app_unverified)
                }
                TaskState.Failed(reason, FailKind.Environment)
            } catch (e: Exception) {
                // 任务里没接住的异常:记一笔异常栈,不然发布包里只看得到「没有完成」查不出原因(精简包缺权限就是这样查到的)
                android.util.Log.w("TaskService", "task failed with ${e::class.java.name}", e)
                TaskState.Failed(tr(R.string.task_error, e.message ?: e::class.simpleName), FailKind.Environment)
            }
            // shell 进程没了,虚拟屏和上面的 App 一起没了;任务没法接着做
            val end = run.withEffectsHandback(when {
                run.shellDied && result !is TaskState.Succeeded -> TaskState.Failed(SHELL_DIED, FailKind.Environment)
                // 到了总时长兜底被停下:不是用户停的,如实说做得太久
                run.totalLimitHit && result == TaskState.Cancelled ->
                    TaskState.Failed(tr(R.string.task_total_limit, (TOTAL_LIMIT_MS / 60_000).toInt()), FailKind.StepLimit)
                run.callLimitHit && result == TaskState.Cancelled -> TaskState.Failed(tr(R.string.task_call_limit), FailKind.StepLimit)
                run.stepStallHit && result == TaskState.Cancelled ->
                    TaskState.Failed(tr(R.string.task_step_stall, (StepStall.STEP_STALL_MS / 60_000).toInt()), FailKind.StepLimit)
                else -> result
            })
            // 停下了:界面当场显示已停止,交代随后补上(先登记「正在整理」,界面收到终态时就知道还有话要来)
            val draft = if (end == TaskState.Cancelled) run.draftText() else null
            val stopRunId = run.runId.value?.takeIf { end == TaskState.Cancelled && !run.conditionCheck && run.hasStopMaterial(draft) }
            stopRunId?.let { id -> taskState._summarizing.update { it + id } }
            run.mcpExternalId?.let { (application as ai.xianhuang.agent.HuangerApp).remoteTasks.ended(it, end, run.steers.value) }
            run.end(end)
            if (!run.conditionCheck) {
                val event = when (end) {
                    is TaskState.Succeeded -> ai.xianhuang.agent.account.ClientTelemetry.Event.Succeeded
                    is TaskState.Failed -> ai.xianhuang.agent.account.ClientTelemetry.Event.Failed
                    TaskState.Cancelled -> ai.xianhuang.agent.account.ClientTelemetry.Event.Cancelled
                    else -> null
                }
                event?.let { ai.xianhuang.agent.account.ClientTelemetry.record(this@TaskService, it) }
                // 规则命中上报(0.7.2.2):服务端没打开时这一句什么都不做
                run.runId.value?.let { id -> runCatching { (application as ai.xianhuang.agent.HuangerApp).ruleHits.taskEnded(id, end == TaskState.Cancelled) } }
                // 主循环规则级统计(0.7.2.12):服务端没打开时这一句什么都不做
                run.runId.value?.let { id -> runCatching { (application as ai.xianhuang.agent.HuangerApp).loopRuleStats.taskEnded(id) } }
                // 使用统计(App 知识、技能、工具):同一个开关,服务端还要声明收才报
                run.runId.value?.let { id -> runCatching { (application as ai.xianhuang.agent.HuangerApp).usageStats.taskEnded(id) } }
                // 屏图原料上传(0.7.2.2):服务端没打开、不是 Wi-Fi 时这一句什么都不做
                runCatching { (application as ai.xianhuang.agent.HuangerApp).screenTraces.taskEnded() }
            }
            if (!run.conditionCheck) recordTurn(store, run.conversationId, run.goal, end, run.runId.value, run.sharedFiles.value, run.joinedSteers(), run.usedGroups, run.joinedInterrupted(), run.joinedFinished(), run.interactions, run.narrations(), run.narrationTimes(), run.startedAt, runKey = run.key, replies = run.replies(), prices = run.priceQuotes, systemNote = run.systemNote, parentRunKey = run.parentRunKey, scheduled = run.provenance.origin == RunOrigin.Trigger, safety = run.safety(), paused = run.pausePressed, runEpoch = run.conversationEpoch)
            stopRunId?.let { summarizeStop(run, it, draft, store) }
            if (end is TaskState.Failed && !run.conditionCheck) run.runId.value?.let { summarizeFailure(run, it, end.reason, store) }
            if (run.conditionCheck) {
                val outcome = if (end is TaskState.Succeeded) ConditionOutcome.parse(end.answer)
                    else ConditionOutcome.Error((end as? TaskState.Failed)?.reason ?: tr(R.string.task_condition_interrupted))
                TriggerRuntime.checked(this@TaskService, run.triggerWindowKey.orEmpty(), run.triggerActionGoal.orEmpty(),
                    run.triggerThreadId.orEmpty(), outcome)
                if (outcome is ConditionOutcome.Error) {
                    val failure = TaskState.Failed(tr(R.string.task_check_unfinished, outcome.reason), FailKind.Environment)
                    // 周期任务的检查在原对话编号下跑,失败也不往原对话里写(0.6.17),只发通知
                    if (!runCatching { TriggerRuntime.runsAway(this@TaskService, run.triggerWindowKey.orEmpty()) }.getOrDefault(false)) recordTurn(store, run.conversationId, run.goal, failure, run.runId.value, interactions = run.interactions, at = run.startedAt, parentRunKey = run.parentRunKey, scheduled = run.provenance.origin == RunOrigin.Trigger, runEpoch = run.conversationEpoch)
                    runCatching { notifyResult(run, failure, "condition:${run.key}") }
                        .onFailure { Log.w(TAG, "condition failure notification failed", it) }
                }
                center.markDelivered(run)
                onRunEnded(run, store)
                return@launch
            }
            val deliveryId = "result:${run.key}"
            center.markResult(run, describe(end).second, deliveryId, successful = end is TaskState.Succeeded)
            run.clearTakeoverStage()
            synchronized(notifyLock) { getSystemService(NotificationManager::class.java).cancel(id(ID_ATTENTION, run)) }
            // 0732 修法 E1(U-2):交出了回答的先判结局(进程级作用域,服务退出也判完),判出来再发结果通知;
            // 等太久(VERDICT_WAIT_MS)先发「已结束,核对中」,判出来再回写一次通知。紧急回退(Legacy)照旧先发
            val verdictMode = runCatching { FeatureFlags.get(this@TaskService).verdictMode(serverSwitchOverrides()) }.getOrDefault(VerdictMode.Unconfirmed)
            VerdictView.mode = verdictMode
            val judging = if (end is TaskState.Succeeded) MemoryRuntime.of(this@TaskService).scope.async {
                val r = runCatching { run.settleOutcome(end, store) }.onFailure { Log.w(TAG, "outcome judging failed", it) }
                // 判定没回写结局(没判成、没开起判定):把「核对中」的占位换掉,不一直挂着(用户叫停已写 user_stopped 时不覆盖)
                if (r.getOrNull() == null) run.runId.value?.let { rid -> withContext(Dispatchers.IO) {
                    runCatching { store.updateTurn(run.conversationId, rid) { t -> if (t.result == VerdictView.JUDGING) t.copy(result = unjudgedResult(r.isFailure), resultSeen = false) else t } }
                } }
                r.getOrNull()
            } else {
                // 失败或取消不判结局,但仍走 settleOutcome 补调路书/卡片执行回报、子路线和评测收尾
                MemoryRuntime.of(this@TaskService).scope.launch {
                    runCatching { run.settleOutcome(end, store) }.onFailure { Log.w(TAG, "unfinished outcome settle failed", it) }
                }
                null
            }
            val early = if (judging == null || verdictMode == VerdictMode.Legacy) null
                else withTimeoutOrNull(VERDICT_WAIT_MS) { judging.await() ?: JudgedOutcome(RunOutcome.Unknown) }
            var delivered = false
            val app = applicationContext
            runCatching {
                RunLearning.launchAfter(MemoryRuntime.of(this@TaskService).scope, {
                    val shown = if (judging == null) null else ledgerVerdict(verdictOf(early, judging.isCompleted, verdictMode, run.verdictResultWire), end)
                    delivered = notifyResult(run, end, deliveryId, shown, run.verdictResultWire) == DeliveryState.Delivered
                    // 没办成的结局不用再判,送达就当场结束定时窗口;办成的等判完结局再记(只办了一部分的不能先记成送达,
                    // 否则一次性计划已被删掉);服务先退出时由 onDestroy 的 recoverAfterServiceStop 收尾
                    if (delivered && end !is TaskState.Succeeded) run.triggerWindowKey?.let { key ->
                        runCatching { TriggerRuntime.actionFailed(app, key, describe(end).second) }
                            .onFailure { Log.w(TAG, "could not record trigger result", it) }
                    }
                }) {
                    // 交出之后:回答按用户的要求判结局(记进运行记录和这一轮对话),只从办成的学
                    val judged = judging?.await()
                    // 先发了「核对中」的通知:判出来原地更新那一条(同一个通知编号,不再响,见 resultSlot)
                    if (delivered && early == null && judging != null && verdictMode != VerdictMode.Legacy) runCatching {
                        notifyResult(run, end, deliveryId + JUDGED_SUFFIX, ledgerVerdict(verdictOf(judged ?: JudgedOutcome(RunOutcome.Unknown), true, verdictMode, run.verdictResultWire), end), run.verdictResultWire)
                    }.onFailure { Log.w(TAG, "verdict notification update failed", it) }
                    // 回答如实说没办成、只办了一部分的,和放弃一样记成没办成;没判成的照交出算
                    val notDone = judged?.outcome == RunOutcome.Partial || judged?.outcome == RunOutcome.NotPossible
                    if (delivered && notDone && end is TaskState.Succeeded) run.triggerWindowKey?.let { key ->
                        runCatching { TriggerRuntime.actionFailed(app, key, judged?.reason?.ifBlank { null } ?: describe(end).second) }
                            .onFailure { Log.w(TAG, "could not downgrade trigger result", it) }
                    } else if (delivered && end is TaskState.Succeeded) run.triggerWindowKey?.let { key ->
                        runCatching { TriggerRuntime.delivered(app, key) }
                            .onFailure { Log.w(TAG, "could not record trigger result", it) }
                    }
                    if (run.provenance.origin.byUser) runCatching { run.learnAfter(end, judged?.outcome, store) }
                        .onFailure { if (it !is LearningSkipped) Log.w(TAG, "learning after run failed", it) }
                }
            }.onFailure { Log.w(TAG, "result notification failed", it) }
            if (delivered) center.markDelivered(run)
            onRunEnded(run, store)
        }
        // 收尾前被取消(服务退出)、放出来还没跑就被停掉时,替它拿着的屏幕锁没交出去也没放开:这里放开
        run.job?.invokeOnCompletion { run.wakeHandoff?.release(); run.wakeHandoff = null }
    }

    /**
     * 停止之后写交代,记成这一轮的回答(结局照旧是取消)。用进程级作用域在后台写:不挡着收尾、下一件事和再点停止,服务退出也写完。
     * 写好或写不成都从「正在整理」里拿掉。
     */
    private fun summarizeStop(run: TaskRun, runId: String, draft: String?, store: ConversationStore) {
        MemoryRuntime.of(this).scope.launch {
            try {
                val text = runCatching { run.stopSummary(draft) }.onFailure { Log.w(TAG, "stop summary failed", it) }.getOrNull()
                if (text != null) withContext(Dispatchers.IO) {
                    runCatching { store.updateTurn(run.conversationId, runId) { it.copy(outcome = text) } }
                        .onFailure { Log.w(TAG, "could not save stop summary", it) }
                }
            } finally {
                taskState._summarizing.update { it - runId }
            }
        }
    }

    /** 失败通知仍只给短原因;对话里补上已确认的进度,下一次「继续」不会把它当成没做过。 */
    private fun summarizeFailure(run: TaskRun, runId: String, reason: String, store: ConversationStore) {
        MemoryRuntime.of(this).scope.launch {
            val text = runCatching { run.checkpointSummary() }
                .onFailure { if (it is CancellationException) throw it; Log.w(TAG, "failure summary failed", it) }.getOrNull()
            if (text != null) withContext(Dispatchers.IO) {
                runCatching { store.updateTurn(run.conversationId, runId) { it.copy(outcome = reason + "\n" + text) } }
                    .onFailure { Log.w(TAG, "could not save failure summary", it) }
            }
        }
    }

    /** 任务收尾之后:都结束了就退出前台;还有别的任务就把前台交给它们,并放出排队的任务。 */
    private fun onRunEnded(run: TaskRun, store: ConversationStore) {
        // 正常收尾和排队看门狗都可能来交名额:只交一次
        if (!run.released.compareAndSet(false, true)) return
        dropAttention(run)
        val wasShown = taskState.shownRun === run
        val started = center.onEnded(run)
        // 收尾时替接班的拿着的屏幕锁交给第一个放出来的;没有放出来的(排着的被取消、同一对话还有任务在跑)就放开
        run.wakeHandoff?.let { lease ->
            run.wakeHandoff = null
            started.firstOrNull()?.let { it.wakeHandoff = lease } ?: lease.release()
        }
        publishRuns()
        if (wasShown) started.firstOrNull { it.conversationId == run.conversationId }?.show()
        // 对话空出来就开始留给它的话,不等别的对话的任务;没赶上的插话先,用户排的队后(一次一件,这件做完再下一件)
        val deferred = center.takeReady()
        val queued = (application as ai.xianhuang.agent.HuangerApp).followUps.let { q ->
            // 用户按了停止:排着的不自动开始,留在排队条上等用户点「现在开始」
            // 决策卡上点「暂停」不算按了停止:后面排着的马上开始(暂停就是为了不让它们干等)
            if ((run.state.value == TaskState.Cancelled && !run.pausePressed) || center.byConversation(run.conversationId) != null ||
                deferred.any { it.first == run.conversationId }) emptyList()
            else q.pendingFor(run.conversationId).take(1).filter { q.remove(it.id) }.map { it.conversationId to it.text }
        }
        val ready = deferred + queued
        if (center.runs().isEmpty()) {
            if (ready.isNotEmpty()) {
                ready.forEach { (threadId, message) -> begin(message, threadId) }
                return
            }
            // 还留着一页在后台运行:前台通知换成它的,服务不退(进程靠它撑着);关掉时由 [onKeptPage] 退出
            val kept = keeper.page.value
            if (kept != null) {
                synchronized(notifyLock) {
                    startForeground(ID_KEPT, keptNotification(kept))
                    getSystemService(NotificationManager::class.java).cancel(id(ID_PROGRESS, run))
                }
                foreground = null
                taskState._busy.value = false
                return
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            // 先取编号再放开:放开之后才到的新任务会带来更新的编号,这里的 stopSelf 就不会把它停掉
            val id = lastStartId
            taskState._busy.value = false
            stopSelf(id)
            return
        }
        // 先换成「正在准备」:放出来的任务可能正好接过前台,通知不能还写着排队
        started.forEach { it.dequeue() }
        if (foreground === run) center.running().firstOrNull()?.let { next ->
            foreground = next
            startInForeground(next, progressNotification(next, next.state.value))
        }
        synchronized(notifyLock) { getSystemService(NotificationManager::class.java).cancel(id(ID_PROGRESS, run)) }
        started.forEach {
            launch(it, store)
            refreshNotifications(it)
        }
        center.queued().forEachIndexed { i, q -> q.queue(i + 1) }
        center.running().forEach(::refreshNotifications)
        ready.forEach { (threadId, message) -> begin(message, threadId) }
    }

    /** 排队中的任务被取消(已移出队伍):没开跑,直接记为已取消。 */
    private fun cancelQueued(run: TaskRun) {
        run.handoffUnconsumed(cancelled = true)
        run.mcpExternalId?.let { (application as ai.xianhuang.agent.HuangerApp).remoteTasks.ended(it, TaskState.Cancelled, run.steers.value) }
        // 排着队的定时任务被取消:它的定时窗口也要结束,不然一直挂着、下次到点认领不了
        run.triggerWindowKey?.let { key -> TriggerRuntime.actionFailed(this, key, Conversation.CANCELLED_OUTCOME) }
        run.end(TaskState.Cancelled)
        recordTurn(ConversationStore.shared(this), run.conversationId, run.goal, TaskState.Cancelled, null, interactions = run.interactions, at = run.startedAt, runKey = run.key, scheduled = run.provenance.origin == RunOrigin.Trigger, runEpoch = run.conversationEpoch)
        run.mcpExternalId = null
        publishRuns()
        center.queued().forEachIndexed { i, q -> q.queue(i + 1) }
    }

    /**
     * 留着的那一页变了:还留着就发(或换)它的常驻通知——没有任务在跑时它就是前台通知;关掉了就撤掉通知,
     * 这时没有任务就退出前台、停掉服务。
     */
    private fun onKeptPage(page: ai.xianhuang.agent.cap.web.KeptPage?) {
        val nm = getSystemService(NotificationManager::class.java)
        synchronized(notifyLock) {
            val idle = center.runs().isEmpty()
            if (page != null) {
                if (idle && foreground == null) startForeground(ID_KEPT, keptNotification(page)) else nm.notify(ID_KEPT, keptNotification(page))
                return
            }
            nm.cancel(ID_KEPT)
            if (!idle || taskState._busy.value) return
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(lastStartId)
        }
    }

    /** 留在后台的那一页的常驻通知:站点、离自动关还剩多久(倒计时),按钮「关闭网页」「打开对话」。 */
    private fun keptNotification(page: ai.xianhuang.agent.cap.web.KeptPage): Notification {
        val close = PendingIntent.getService(
            this, REQUEST_CLOSE_KEPT, Intent(this, TaskService::class.java).setAction(ACTION_CLOSE_KEPT_PAGE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.kept_notif_title))
            .setContentText(page.host)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // 时间那里倒计时到自动关的那一刻(通知文字不会过时)
            .setWhen(page.closesAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            .setContentIntent(openApp(page.conversationId))
            .addAction(Notification.Action.Builder(null, tr(R.string.kept_close), close).build())
            .addAction(Notification.Action.Builder(null, tr(R.string.kept_open_chat), openApp(page.conversationId)).build())
            .build()
    }

    /**
     * 给模型的上文里,留页那一轮的页面此刻是不是还开着:记着「留着」却已经不在了(Huanger 中途退出过)的,按已关算。
     */
    private fun withKeptState(t: Turn): Turn =
        if (t.keptPage != null && t.keptPageClosed == null && keeper.page.value?.runId != t.runId) t.copy(keptPageClosed = KeptPageClose.AppExit.wire) else t

    /**
     * 用户发出这一轮(任务登记好、开跑或排上)时先存进对话,状态是进行中([Conversation.RUNNING]),带着运行账本编号 [TaskRun.key]:
     * 进程被杀后 [RunRecovery] 按它把这一轮改成中断,不另补一轮。定时条件检查不记轮次,这里也不记。写盘失败不影响任务。
     */
    private fun startTurn(store: ConversationStore, run: TaskRun) {
        if (run.conditionCheck) return
        runCatching { store.startTurn(run.conversationId, Turn(run.goal, "", Conversation.RUNNING, runKey = run.key, at = run.startedAt, systemNote = run.systemNote, parentRunKey = run.parentRunKey,
            card = run.card, cardUseId = run.cardUseId,
            scheduled = run.provenance.origin == RunOrigin.Trigger), runEpoch = run.conversationEpoch) }
            .onFailure { Log.w(TAG, "could not save running turn", it) }
    }

    /**
     * 进行中那一轮的关键节点(拿到运行记录编号、插话交给任务、提问与回答):把此刻的编号、插话和来回补进存下的那条。
     * 在后台写,写的时候取最新的;那一轮已经结束(收尾写了结局)就什么都不改。
     */
    internal fun checkpointTurn(run: TaskRun) {
        if (run.conditionCheck) return
        val store = ConversationStore.shared(this)
        scope.launch(Dispatchers.IO) {
            runCatching {
                store.updateRunning(run.conversationId, run.key) {
                    it.copy(runId = run.runId.value ?: it.runId, steers = run.joinedSteers(), interruptedReplies = run.joinedInterrupted(),
                        finishedReplies = run.joinedFinished(), interactions = run.interactions, narrations = run.narrations(), narrationTimes = run.narrationTimes(),
                        replies = run.replies().map { r -> r.text }, replyTimes = run.replies().map { r -> r.at },
                        safetyNotes = run.safety().notes, safetyCounts = run.safety().counts)
                }
            }.onFailure { Log.w(TAG, "could not checkpoint running turn", it) }
        }
    }

    /**
     * 任务结束时记一轮,后续消息可带上它作参考:开始时存下的那条进行中的轮([runKey])换成结局,没有那条就接在最后。
     * 写盘失败不影响任务结果。
     */
    private fun recordTurn(store: ConversationStore, id: String, goal: String, end: TaskState, runId: String?, files: List<SharedFile> = emptyList(),
        steers: List<String> = emptyList(), groups: List<String> = emptyList(), interrupted: List<String> = emptyList(),
        finished: List<String> = emptyList(), interactions: List<ai.xianhuang.agent.core.agent.Interaction> = emptyList(),
        narrations: List<String> = emptyList(), narrationTimes: List<Long> = emptyList(), at: Long = 0L, runKey: String? = null,
        replies: List<BodyReply> = emptyList(), prices: List<ai.xianhuang.agent.core.general.PriceQuote> = emptyList(), systemNote: String? = null, parentRunKey: String? = null, scheduled: Boolean = false,
        safety: SafetyState = SafetyState(), paused: Boolean = false, runEpoch: Long? = null) {
        val turn = when {
            // 决策卡上点了「暂停」:不是失败也不是放弃,记成已暂停(界面写「已暂停」,留断点续跑卡)
            end == TaskState.Cancelled && paused -> Turn(goal, Conversation.PAUSED_OUTCOME, Conversation.PAUSED)
            else -> when (end) {
            // 没核对过的(聊天、回答里没有可核对的值)和核实过的一样记成 succeeded;核对过却没能核实的才记 unverified
            is TaskState.Succeeded -> (if (end.doubtful) Turn(goal, end.answer, "unverified", end.note, unconfirmed = end.unconfirmed) else Turn(goal, end.answer, "succeeded"))
                // 0732 修法 E1:判定出来之前记「核对中」,判定回写 result(见 TaskRun.settleOutcome),界面按判定显示,不先当办成
                .copy(result = recordedResult(end), stop = end.stop?.wire)
            // 如实停下的(P1)记下停法:界面据此不弹恢复卡
            is TaskState.Failed -> Turn(goal, end.reason, "failed", stop = end.stop?.wire)
            TaskState.Cancelled -> Turn(goal, Conversation.CANCELLED_OUTCOME, "cancelled")
            else -> return
        } }.copy(runId = runId, steers = steers, groups = groups, interruptedReplies = interrupted, finishedReplies = finished, interactions = interactions, narrations = narrations,
            narrationTimes = narrationTimes, at = at, endedAt = System.currentTimeMillis(),
            replies = replies.map { it.text }, replyTimes = replies.map { it.at }, prices = prices, systemNote = systemNote, parentRunKey = parentRunKey, scheduled = scheduled,
            safetyNotes = safety.notes, safetyCounts = safety.counts)
            // 这一轮留下了一页:记下站点(已经关了的连同原因),对话页那一轮下面据此显示
            .let { t -> keeper.recordFor(runId)?.let { (host, closed) -> t.copy(keptPage = host, keptPageClosed = closed) } ?: t }
        // 带上创建时的对话代次:对话在收尾前被删了的话,这一轮写不回去(不会把已删的对话写回来)
        runCatching { store.finishTurn(id, runKey, turn, files, runEpoch) }.onFailure { Log.w(TAG, "could not save conversation turn", it) }
    }

    /**
     * 按此刻的状态重画通知。多个协程都会调用,串行并在锁内取最新状态:
     * 否则拿着旧状态的一方可能在新状态撤掉通知之后又把它发出来。
     */
    internal fun refreshNotifications(run: TaskRun) {
        if (ai.xianhuang.agent.BuildConfig.STORE) return
        synchronized(notifyLock) {
            val shown = run.shownState() ?: return
            if (!shown.isActive() || center.isQueued(run)) return
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(id(ID_PROGRESS, run), progressNotification(run, shown))
            val attention = attentionNotification(run, shown)
            if (attention != null) nm.notify(id(ID_ATTENTION, run), attention) else {
                nm.cancel(id(ID_ATTENTION, run))
                quietWhileViewing.remove(run.key)
            }
        }
    }

    /** 不再等用户(按了停止、任务结束):撤掉这个任务的「需要你回答/处理」通知。 */
    internal fun dropAttention(run: TaskRun) {
        synchronized(notifyLock) {
            getSystemService(NotificationManager::class.java).cancel(id(ID_ATTENTION, run))
            quietWhileViewing.remove(run.key)
        }
    }

    /**
     * App 退到后台时:因为用户正看着对话才安静发出的「需要你」通知,先撤掉再按此刻状态重发。
     * 同一编号的通知带着 setOnlyAlertOnce,原地更新不会再提醒,所以要先撤;胶囊还亮着时重发仍是安静的。
     */
    private fun remindAfterLeaving() {
        val runs = synchronized(notifyLock) {
            val keys = quietWhileViewing.toSet()
            quietWhileViewing.clear()
            center.running().filter { it.key in keys }.onEach {
                getSystemService(NotificationManager::class.java).cancel(id(ID_ATTENTION, it))
            }
        }
        runs.forEach(::refreshNotifications)
    }

    /**
     * 闲晃自己的界面此刻在前台(任一页面,见 [ai.xianhuang.agent.capsule.AppForeground]):任务的进度和「需要你」都在 App 里看得到,
     * 通知照进通知栏但不弹横幅(0.7.2.7,用户反馈:在 App 里对话时顶上还弹「晃儿:… / MCP 服务器连接失败」)。
     */
    private fun inApp(): Boolean =
        ai.xianhuang.agent.ui.MainActivity.foreground || (application as ai.xianhuang.agent.HuangerApp).foreground.visible.value

    /** 已交还、循环还没往下走的那一小段:不再显示接管按钮。 */
    private fun awaitingUser(run: TaskRun, state: TaskState) =
        state !is TaskState.WaitingTakeover || run.takeoverStage.value != Takeover.Stage.None

    /** 主屏一次只交一个 App:接管排在别的任务后面时先不给接管按钮。 */
    private fun takeoverFirst(run: TaskRun) = run.takeover?.let(takeoverQueue::isFirst) ?: true

    /** 用 [run] 的进度通知编号进前台;还没有任务对象时用第一个槽位的。 */
    private fun startInForeground(run: TaskRun?, n: Notification) {
        // 应用商店精简包:没有前台服务和通知
        if (ai.xianhuang.agent.BuildConfig.STORE) return
        val nid = run?.let { id(ID_PROGRESS, it) } ?: ID_PROGRESS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(nid, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(nid, n)
        }
    }

    private fun progressNotification(run: TaskRun, state: TaskState, quiet: Boolean = inApp()): Notification {
        val (_, text) = describe(state, { ConfirmationNotifier.appLabel(this, it) }, eta = run.eta.value)
        val warning = run.muteFailedFor?.let { "\n" + tr(R.string.task_may_make_sound) }.orEmpty() +
            (if (state is TaskState.WaitingTakeover && !takeoverFirst(run)) "\n$TAKEOVER_QUEUED" else "")
        val b = Notification.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.task_notif_title, ScreenCopy.plain(run.systemNote ?: run.goal)))
            .setContentText(text + warning)
            .setStyle(Notification.BigTextStyle().bigText(text + warning))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
        // App 在前台:进度只静默更新通知栏,不弹横幅(用户在 ROM 里给这个频道开了横幅也一样);不改频道,用户的频道设置不动
        if (progressQuiet(quiet)) b.alertQuietly()
        val active = center.running().size
        if (active >= 2) b.setSubText(trPlural(R.plurals.task_active, active))
        when (state) {
            is TaskState.WaitingTakeover ->
                if (awaitingUser(run, state) && takeoverFirst(run)) takeoverActions(run).forEach(b::addAction)
                else b.addAction(action(run, tr(R.string.chat_stop), ACTION_CANCEL, 2))
            is TaskState.WaitingInput -> {
                b.addAction(replyAction(run, state.options))
                b.addAction(action(run, tr(R.string.chat_stop), ACTION_CANCEL, 2))
            }
            else -> {
                if (state is TaskState.Held && state.reason.resumable) b.addAction(action(run, tr(R.string.chat_continue), ACTION_RESUME, 1))
                b.addAction(action(run, tr(R.string.chat_stop), ACTION_CANCEL, 2))
            }
        }
        return b.build()
    }

    /** 忙着却还没有任务对象时(收尾被打断等)也得马上进前台。 */
    private fun preparingNotification(): Notification = Notification.Builder(this, CHANNEL_PROGRESS)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("闲晃")
        .setContentText(PREPARING)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(openApp())
        .apply { if (progressQuiet(inApp())) alertQuietly() }
        .build()

    private fun answerTooLate() = Handler(Looper.getMainLooper()).post {
        Toast.makeText(this, getString(R.string.input_too_late, INPUT_TIMEOUT_MINUTES), Toast.LENGTH_LONG).show()
    }

    /**
     * 等待接管或回答时另发的醒目通知;其余状态没有。
     * 悬浮胶囊正显示在亮着的屏幕上时照发,但安静地进通知栏(胶囊已经变橙,见 [alertQuietly]);锁屏、胶囊关着或画不出来时照旧弹出。
     * 闲晃在前台(任一页面)时也安静发(卡片在 App 里,XIAN-457;0.7.2.7 起不限这个任务的对话),见 [attentionQuiet]。
     */
    private fun attentionNotification(run: TaskRun, state: TaskState): Notification? {
        if (!awaitingUser(run, state)) return null
        val capsuleShowing = (application as ai.xianhuang.agent.HuangerApp).capsule.showing.value
        val watching = inApp()
        val quiet = attentionQuiet(capsuleShowing, watching)
        // 只记「因为 App 在前台才安静」的:退到后台时补提醒;胶囊亮着本来就安静,不算
        if (watching && !capsuleShowing) quietWhileViewing.add(run.key) else quietWhileViewing.remove(run.key)
        if (state is TaskState.WaitingConfirmation) {
            return ConfirmationNotifier.build(
                this, CHANNEL_ATTENTION, state, TaskService::class.java, ACTION_APPROVE, ACTION_DECLINE, openApp(),
                codeOffset = SLOT_STRIDE * run.slot, runExtra = EXTRA_RUN to run.key, quiet = quiet, approveTaskAction = ACTION_APPROVE_TASK,
            )
        }
        if (state is TaskState.WaitingTakeover && !takeoverFirst(run)) return null
        val (title, text) = when (state) {
            is TaskState.WaitingTakeover -> {
                val extra = takeoverExtra(run, state)
                val payment = StatusCopy.paymentLines(state.item, state.amount, state.address)
                val behind = run.takeover?.let(takeoverQueue::behind) ?: 0
                val waiting = if (behind > 0) trPlural(R.plurals.task_behind, behind) else null
                takeoverTitle(state.reason, state.permission) to listOfNotNull(state.message, payment, extra, waiting).joinToString("\n")
            }
            // 付款卡(0.7.2.0):通知上写付款卡的字,按钮是「确认付款」「不付了」
            is TaskState.WaitingInput -> state.payCard?.let { card ->
                getString(R.string.pay_card_kind) to "${ai.xianhuang.agent.ui.PayCardCopy.text(card, state.payApp) { ConfirmationNotifier.appLabel(this, it) }}\n${getString(R.string.pay_card_note)}"
            } ?: (getString(R.string.input_title) to "${state.prompt}\n${getString(R.string.no_answer_note)}")
            else -> return null
        }
        val b = Notification.Builder(this, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setOnlyAlertOnce(true) // 同一次等待里换按钮不再响铃;离开等待时撤掉,下一次会重新提醒
            // 定时任务跑到一半要你处理(「需要你」频道):点开就是它在跑的那个对话(周期任务是新开的那个)
            .setContentIntent(if (run.provenance.origin == RunOrigin.Trigger) openApp(run.conversationId) else openApp())
        if (quiet) b.alertQuietly()
        when (state) {
            is TaskState.WaitingTakeover -> takeoverActions(run).forEach(b::addAction)
            is TaskState.WaitingInput -> {
                b.addAction(replyAction(run, state.options))
                // 安卓通知最多显示 3 个按钮,所以是「回复」+ 两个选项(哪两个、按钮上写什么见 AttentionButtons:放不下的换短说法,点了回的仍是原话);
                // 全部选项都放进回复的快捷选项(RemoteInput choices),多出的选项在那里能选到
                AttentionButtons.of(state).forEachIndexed { i, btn -> b.addAction(answerAction(run, btn.answer, i, btn.title)) }
            }
            else -> Unit
        }
        return b.build()
    }

    /**
     * 接管通知正文里状态那一句:付款页不对写页面名;其余按 [TakeoverNotes.note](挪动失败、重新打开、换屏会刷新页面);
     * 已交到用户手上又没有别的要说时写「已把这个 App 放到主屏…」。换屏会刷新页面那句和交出的提示同时写,不互相盖掉。
     */
    private fun takeoverExtra(run: TaskRun, state: TaskState.WaitingTakeover): String? {
        val t = run.takeover
        val problem = t?.problem?.value
        if (problem == Takeover.Problem.NotPaymentPage) return getString(R.string.takeover_not_cashier, t.movedPage.value ?: "?")
        val note = TakeoverNotes.note(problem, t?.pageRefreshes?.value == true) { getString(it) }
        val handedHint = if (problem == null && run.takeoverStage.value == Takeover.Stage.HandedOver)
            getString(ai.xianhuang.agent.ui.TakeoverCopy.noticeHandedOverHint(t?.handedInPlace?.value == true, t?.handedWebPage?.value == true, state.reason == "payment")) else null
        return listOfNotNull(handedHint, note).joinToString("\n").ifEmpty { null }
    }

    private fun takeoverTitle(reason: String, permission: String?): String {
        ai.xianhuang.agent.ui.TakeoverCopy.permissionTitle(permission)?.let { return getString(it) }
        val label = when (reason) {
            "captcha" -> R.string.takeover_reason_captcha
            "login" -> R.string.takeover_reason_login
            "access_blocked" -> R.string.takeover_reason_access_blocked
            "payment" -> R.string.takeover_reason_payment
            "decision" -> R.string.takeover_reason_decision
            else -> return getString(R.string.takeover_title)
        }
        return getString(R.string.takeover_title_reason, getString(label))
    }

    private fun takeoverActions(run: TaskRun): List<Notification.Action> {
        val cancel = action(run, getString(R.string.action_cancel_task), ACTION_CANCEL, 2)
        // 付款接管:用户刷完指纹 / 输完密码点「已付款」交回(去向同「处理好了」)
        val paid = (run.state.value as? TaskState.WaitingTakeover)?.reason == "payment"
        return if (run.takeoverStage.value == Takeover.Stage.HandedOver) listOf(
            takeoverAction(run, getString(if (paid) R.string.takeover_card_paid else R.string.action_hand_back), ACTION_HAND_BACK, 4),
            takeoverAction(run, getString(R.string.action_finished_myself), ACTION_FINISHED_MYSELF, 5),
            cancel,
        ) else listOf(
            takeoverAction(run, getString(R.string.action_take_over), ACTION_TAKE_OVER, 3),
            takeoverAction(run, getString(R.string.action_skip), ACTION_SKIP, 7),
            cancel,
        )
    }

    /** 经由不显示界面的 Activity:从通知启动 Activity 才会收起通知栏。 */
    private fun takeoverAction(run: TaskRun, title: String, action: String, code: Int): Notification.Action {
        val pi = PendingIntent.getActivity(
            this, code + SLOT_STRIDE * run.slot, Intent(this, TakeoverActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_RUN, run.key)
                .apply { run.takeover?.let { putExtra(EXTRA_WAIT_KEY, it.waitKey) } },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, title, pi).build()
    }

    private fun replyAction(run: TaskRun, options: List<String>?): Notification.Action {
        val input = RemoteInput.Builder(KEY_REPLY).setLabel(getString(R.string.reply_hint))
            .apply { if (!options.isNullOrEmpty()) setChoices(options.toTypedArray()) }
            .build()
        // 回复内容要由系统填进 Intent,只能用可变的 PendingIntent(Intent 是显式的)
        val pi = PendingIntent.getService(
            this, 6 + SLOT_STRIDE * run.slot, Intent(this, TaskService::class.java).setAction(ACTION_ANSWER).putExtra(EXTRA_RUN, run.key),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, getString(R.string.action_reply), pi).addRemoteInput(input).build()
    }

    /** [title] 是按钮上的字(放不下时是短说法,见 [AttentionButtons]);回的是 [option] 原话。 */
    private fun answerAction(run: TaskRun, option: String, index: Int, title: String = option): Notification.Action {
        val pi = PendingIntent.getService(
            this, 10 + index + SLOT_STRIDE * run.slot,
            Intent(this, TaskService::class.java).setAction(ACTION_ANSWER).putExtra(EXTRA_ANSWER, option).putExtra(EXTRA_RUN, run.key),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, title, pi).build()
    }

    /**
     * 定时任务这次又没成,连上之前接连失败的到了 [FAILURE_STREAK_NOTICE] 次及以上时是总次数(含这次):
     * 通知标题写明连着失败了几次、提醒去暂停或修改,免得每次只看到一条普通的失败。查不到记录时按没有连续失败算。
     */
    private fun failureStreak(run: TaskRun, end: TaskState): Int? {
        val key = run.triggerWindowKey ?: return null
        if (end is TaskState.Succeeded || end == TaskState.Cancelled) return null
        val streak = runCatching { TriggerRuntime.failureStreakBefore(this, key) }.getOrDefault(0) + 1
        return streak.takeIf { it >= FAILURE_STREAK_NOTICE }
    }

    private fun serverSwitchOverrides(): Map<String, Boolean> =
        runCatching { (application as ai.xianhuang.agent.HuangerApp).serverSwitches.speedOverrides.current() }.getOrDefault(emptyMap())

    private suspend fun notifyResult(run: TaskRun, end: TaskState, deliveryId: String, verdict: Verdict? = null, verdictRaw: String? = run.verdictResultWire): DeliveryState {
        // 决策卡上点了暂停:写「已暂停」,不写任务已停止(0.7.1.2)
        val (title, text) = (if (run.pausePressed && end == TaskState.Cancelled) tr(R.string.chat_paused) to tr(R.string.task_paused_body) else describe(end, verdict = verdict, verdictRaw = verdictRaw)).let { plain ->
            val streak = failureStreak(run, end) ?: return@let plain
            tr(R.string.trigger_failed_streak, streak) to "${plain.second}\n${tr(R.string.trigger_failed_streak_hint)}"
        }
        val peer = ChannelPeer(LocalChannel.ID, "phone-owner", run.conversationId)
        // 在原对话里跑的定时任务:点开定位到这一轮(PlanRouting.resultTarget);新开的对话直接打开
        val focus = run.key.takeIf { run.triggerFocus && run.provenance.origin == RunOrigin.Trigger }
        val delivered = outbox.deliver(localChannel, peer, Delivery.Result(deliveryId, run.conversationId, text, title = title, focusRun = focus))
        // 这段对话之前中断过、通知栏还留着「运行中断，可在对话里重新发起」:用户重新发起(从断点继续)并交出了回答,那条提示已经过时,撤掉
        if (staleInterruptedNotice(end, run.provenance.origin.byUser)) dropInterruptedNotices(this, run.conversationId)
        if (delivered.state != DeliveryState.Delivered) Log.w(TAG, "result delivery ${delivered.state}: $deliveryId")
        return delivered.state
    }

    private fun action(run: TaskRun, title: String, action: String, code: Int): Notification.Action {
        val pi = PendingIntent.getService(
            this, code + SLOT_STRIDE * run.slot, Intent(this, TaskService::class.java).setAction(action).putExtra(EXTRA_RUN, run.key),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, title, pi).build()
    }

    private fun openApp(threadId: String? = null) = openApp(this, threadId)

    override fun onDestroy() {
        scope.cancel()
        // 服务没了就撑不住进程:留着的那一页如实关掉,对话里记下
        keeper.close(KeptPageClose.AppExit)
        getSystemService(NotificationManager::class.java).cancel(ID_KEPT)
        if (center.runs().isNotEmpty()) {
            // 标中断后当场善后(定时窗口、补送、告知、写进对话):进程还在,不等下次启动;用 App 级作用域,服务没了也做完
            center.store.interruptUnfinished()
            val app = application as ai.xianhuang.agent.HuangerApp
            center.runs().forEach { r -> r.mcpExternalId?.let { app.remoteTasks.ended(it, TaskState.Failed(tr(R.string.task_interrupted), FailKind.Interrupted), r.steers.value) } }
            (application as ai.xianhuang.agent.HuangerApp).runRecovery.settleInterrupted()
            taskState._state.value = TaskState.Failed(tr(R.string.task_interrupted), FailKind.Interrupted)
            taskState._runs.value = emptyList()
            taskState._activeConversations.value = emptyList()
            taskState.shownRun = null
        }
        taskState._busy.value = false // 收尾被取消时也不能一直挡着新任务
        // 结果已存下、判结局还在 App 作用域里跑时服务先退出了:还挂着的定时窗口照进程重启的规矩收尾
        runCatching { TriggerRuntime.recoverAfterServiceStop(this) }
            .onFailure { Log.w(TAG, "could not recover trigger windows after service stop", it) }
        super.onDestroy()
    }

    companion object {
        /** 定时任务连着失败到这么多次(含这次)起,结果通知里写明连续失败。 */
        internal const val FAILURE_STREAK_NOTICE = 3

        /** 建通知频道;重复建没有副作用。App 启动时的恢复也要用,所以不依赖服务实例。 */
        internal fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            val names = mapOf(CHANNEL_PROGRESS to tr(R.string.channel_progress), CHANNEL_RESULT to tr(R.string.channel_result),
                CHANNEL_ATTENTION to tr(R.string.channel_attention), CHANNEL_AGENDA to tr(R.string.channel_agenda))
            // 旧的结果频道建成了较低级别,App 调不高;换新 id,旧的删掉免得设置里多一项
            nm.deleteNotificationChannel(OLD_CHANNEL_RESULT)
            CHANNEL_IMPORTANCE.forEach { (id, importance) -> nm.createNotificationChannel(NotificationChannel(id, names.getValue(id), importance)) }
        }

        internal fun openApp(context: Context, threadId: String? = null, focus: String? = null): PendingIntent = PendingIntent.getActivity(
            context, (focus ?: threadId)?.hashCode() ?: 0,
            openAppIntent(context, threadId).apply { if (focus != null) putExtra(MainActivity.EXTRA_FOCUS, focus) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** 打开 Huanger;给了 [threadId] 时直接到那个对话。通知和悬浮胶囊共用。 */
        internal fun openAppIntent(context: Context, threadId: String? = null): Intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (threadId != null) putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, threadId) }

        /** 并行时结果通知的下一个编号(循环使用)。 */
        internal fun nextResultId() = ID_RESULT_FIRST + resultCount.getAndIncrement() % RESULT_IDS

        /** 判定出来后回写的那条结果通知的投递编号后缀(先发了「已结束,核对中」,见修法 E1)。 */
        internal const val JUDGED_SUFFIX = ":judged"
        private val slots = object : LinkedHashMap<String, Int>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > RESULT_IDS
        }

        /**
         * 结果通知用哪个编号:判定回写([JUDGED_SUFFIX])沿用原来那条的编号,原地更新,不新发一条(0732 修法 E1 续);
         * 其余取 [fresh] 并记下。只在并行时用(只跑一个任务时本来就固定是 [ID_RESULT])。
         */
        internal fun resultSlot(deliveryId: String, fresh: () -> Int): Int = synchronized(slots) {
            val base = deliveryId.removeSuffix(JUDGED_SUFFIX)
            slots[base] ?: fresh().also { slots[base] = it }
        }

        /** 结果与提示发成通知(服务里的与 App 启动时恢复用的共用);[resultId] 是结果通知的编号。 */
        internal fun notifyDelivery(context: Context, delivery: Delivery, resultId: Int): SendOutcome {
            // 应用商店精简包不发通知:结果只在对话里
            if (ai.xianhuang.agent.BuildConfig.STORE) return SendOutcome.Delivered
            val nm = context.getSystemService(NotificationManager::class.java)
            when (delivery) {
                // 晃儿主界面在前台(用户正看着对话)时不弹任务完成通知,结果只在应用内显示;切到别的 App 才弹(移植上游 Mika 29774152d)
                is Delivery.Result -> if (resultNotificationShown(ai.xianhuang.agent.ui.MainActivity.foreground || appVisible(context))) nm.notify(resultId, Notification.Builder(context, CHANNEL_RESULT)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(delivery.title)
                    .setContentText(delivery.text)
                    .setStyle(Notification.BigTextStyle().bigText(delivery.text))
                    // 点结果通知定位到这一轮的回答并闪烁(0.6.17,见 ChatFocus);原对话里跑的定时任务优先它那一轮
                    .setContentIntent(openApp(context, delivery.threadId, ai.xianhuang.agent.ui.ChatFocus.of(
                        ai.xianhuang.agent.ui.ChatFocus.run(delivery.focusRun), ai.xianhuang.agent.ui.ChatFocus.fromDelivery(delivery.id))))
                    .setAutoCancel(true)
                    // 判定回写是原地更新同一条:不再响一次、弹一次横幅
                    .setOnlyAlertOnce(delivery.id.endsWith(JUDGED_SUFFIX))
                    .build())
                // 「运行中断」那条按对话挂标签:进程被杀过,编号记不住,之后靠标签从通知栏里找回来撤掉(见 dropInterruptedNotices)
                is Delivery.Notice -> nm.notify(if (RunRecovery.isInterruptedNotice(delivery.id)) interruptedTag(delivery.threadId) else null, nextResultId(), Notification.Builder(context, CHANNEL_RESULT)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle("闲晃")
                    // 中断、补送失败/不明的提示:定位到那一轮(0.7.2.1,见 ChatFocus.fromDelivery)
                    .setContentText(delivery.text).setContentIntent(openApp(context, delivery.threadId, ai.xianhuang.agent.ui.ChatFocus.fromDelivery(delivery.id)))
                    // 闲晃在前台时这句在对话里已经看得到:照进通知栏,不弹横幅(0.7.2.7)
                    .apply { if (progressQuiet(ai.xianhuang.agent.ui.MainActivity.foreground || appVisible(context))) alertQuietly() }
                    .setAutoCancel(true).build())
                is Delivery.Ask, is Delivery.Progress -> {}
            }
            return SendOutcome.Delivered
        }

        /** 「运行中断」提示通知的标签,一段对话一个。 */
        internal fun interruptedTag(threadId: String) = "interrupted:$threadId"

        /**
         * 这次结束后要不要撤掉这段对话的「运行中断」提示:用户自己发起的这一轮([byUser],含「从断点继续」)交出了回答才撤
         * (0.7.3.5 荣耀回归 F-11:06:19 续跑办成后那条提示到 06:46 还留在通知栏)。没办成、停下的不撤(提示说的「可重新发起」还成立);
         * 定时任务在同一段对话里跑完的也不撤,那不是用户重新发起的。
         */
        internal fun staleInterruptedNotice(end: TaskState, byUser: Boolean): Boolean = byUser && end is TaskState.Succeeded

        /** 撤掉 [threadId] 这段对话留在通知栏里的「运行中断」提示(按 [interruptedTag] 找,进程重启过也找得到);没有就什么都不做。 */
        internal fun dropInterruptedNotices(context: Context, threadId: String) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val tag = interruptedTag(threadId)
            runCatching { nm.activeNotifications.filter { it.tag == tag }.forEach { nm.cancel(it.tag, it.id) } }
        }

        /**
         * 「需要你」通知要不要安静发(照进通知栏,不响不弹横幅):胶囊正亮着([capsuleShowing]),
         * 或闲晃在前台([viewingRunChat],0.7.2.7 起任一页面都算,不再只限这个任务的对话)——App 里已经有卡片,横幅是重复提醒。
         * App 在后台、锁屏时照常弹出;退到后台时补一次(见 remindAfterLeaving)。
         */
        internal fun attentionQuiet(capsuleShowing: Boolean, viewingRunChat: Boolean): Boolean = capsuleShowing || viewingRunChat

        /** 进度通知要不要安静发:闲晃在前台(任一页面)时不弹横幅,只静默更新通知栏;在后台、锁屏时照旧。 */
        internal fun progressQuiet(appInForeground: Boolean): Boolean = appInForeground

        /** 闲晃任一界面此刻看得见(对话页、网页接管页等,见 [ai.xianhuang.agent.capsule.AppForeground])。 */
        private fun appVisible(context: Context): Boolean =
            (context.applicationContext as? ai.xianhuang.agent.HuangerApp)?.foreground?.visible?.value == true

        /** 任务完成通知弹不弹:主界面([ai.xianhuang.agent.ui.MainActivity])此刻看得见就不弹,结果在应用内已经看得到。 */
        internal fun resultNotificationShown(mainVisible: Boolean): Boolean = !mainVisible

        /** 追问等回答的时限:交给 AgentLoop,通知和卡片上写的分钟数也从这里来。 */
        const val INPUT_TIMEOUT_MS = AgentLoop.DEFAULT_INPUT_TIMEOUT_MS
        const val INPUT_TIMEOUT_MINUTES = INPUT_TIMEOUT_MS / 60_000
        const val ACTION_START = "ai.xianhuang.agent.task.START"
        const val ACTION_START_TRIGGER = "ai.xianhuang.agent.task.START_TRIGGER"
        const val ACTION_START_MCP = "ai.xianhuang.agent.task.START_MCP"
        const val ACTION_CANCEL_MCP = "ai.xianhuang.agent.task.CANCEL_MCP"
        const val ACTION_CANCEL = "ai.xianhuang.agent.task.CANCEL"
        const val ACTION_RESUME = "ai.xianhuang.agent.task.RESUME"
        /** 决策卡上的「暂停」:停下这次任务、放出名额,这一轮记成已暂停(见 [TaskRun.pause])。 */
        const val ACTION_PAUSE = "ai.xianhuang.agent.task.PAUSE"
        const val ACTION_TAKE_OVER = "ai.xianhuang.agent.task.TAKE_OVER"
        /** 小画面左上角「接管」:不等任务来问,直接把副屏上的 App 拉到主屏。 */
        const val ACTION_GRAB = "ai.xianhuang.agent.task.GRAB"
        const val ACTION_HAND_BACK = "ai.xianhuang.agent.task.HAND_BACK"
        const val ACTION_FINISHED_MYSELF = "ai.xianhuang.agent.task.FINISHED_MYSELF"
        const val ACTION_SKIP = "ai.xianhuang.agent.task.SKIP"
        /** 网页接管界面按了系统返回键:先放着,回到等待接管。 */
        const val ACTION_PUT_ASIDE = "ai.xianhuang.agent.task.PUT_ASIDE"
        /** 接管通知按钮带的「第几次等待」,见 [Takeover.waitKey]。 */
        const val EXTRA_WAIT_KEY = "ai.xianhuang.agent.task.WAIT_KEY"
        const val ACTION_ANSWER = "ai.xianhuang.agent.task.ANSWER"
        const val ACTION_APPROVE = "ai.xianhuang.agent.task.APPROVE"
        const val ACTION_APPROVE_TASK = "ai.xianhuang.agent.task.APPROVE_TASK"
        /** 关掉任务结束后留在后台的那一页(通知上的按钮)。 */
        const val ACTION_CLOSE_KEPT_PAGE = "ai.xianhuang.agent.task.CLOSE_KEPT_PAGE"
        const val ACTION_DECLINE = "ai.xianhuang.agent.task.DECLINE"
        private const val EXTRA_GOAL = "goal"
        private const val EXTRA_CARD = "lushu_card"
        private const val EXTRA_CARD_USE = "lushu_card_use"
        private const val EXTRA_MESSAGE_ID = "message_id"
        private const val EXTRA_CONVERSATION = "conversation"
        private const val EXTRA_TRIGGER_KEY = "trigger_key"
        private const val EXTRA_TRIGGER_ACTION = "trigger_action"
        private const val EXTRA_TRIGGER_THREAD = "trigger_thread"
        /** 定时任务在原对话里跑(一次性、短期跟进):结果通知点开定位到这一轮,见 PlanRouting.resultTarget。 */
        private const val EXTRA_TRIGGER_FOCUS = "trigger_focus"
        private const val EXTRA_MCP_ID = "mcp_id"
        private const val EXTRA_ATTENDANCE = "attendance"
        private const val EXTRA_ANSWER = "answer"
        private const val EXTRA_ROUTE_UNSURE = "route_unsure"
        private const val EXTRA_ASIDE = "aside"
        private const val EXTRA_SEPARATE = "separate"
        /** 通知按钮所属任务的编号([TaskRun.key])。 */
        const val EXTRA_RUN = "ai.xianhuang.agent.task.RUN"
        /** 等用户回答确认最多这么久,到时按不同意(不在手机旁时任务不会一直挂着,也绝不自动同意)。 */
        const val CONFIRM_TIMEOUT_MS = AgentLoop.USER_WAIT_LIMIT_MS
        private const val KEY_REPLY = "reply"
        const val CHANNEL_ATTENTION = "task_attention"
        const val CHANNEL_PROGRESS = "task_progress"
        const val CHANNEL_RESULT = "task_result_v2"
        /**
         * 「安排提醒」:到点的固定提醒(schedule_task 带 reminder)走这个频道,建成会弹出的级别(0.6.17)。
         * 频道建好后重要程度只有用户能改,所以是新 id,不复用结果频道。
         */
        const val CHANNEL_AGENDA = "agenda_reminder"
        internal const val OLD_CHANNEL_RESULT = "task_result"
        /** 各通知频道建立时的级别;「需要你」(接管、提问、确认)和结果要弹出,进度保持安静。用户之后调低的,App 改不回来。 */
        internal val CHANNEL_IMPORTANCE = mapOf(
            CHANNEL_PROGRESS to NotificationManager.IMPORTANCE_LOW,
            CHANNEL_RESULT to NotificationManager.IMPORTANCE_HIGH,
            CHANNEL_ATTENTION to NotificationManager.IMPORTANCE_HIGH,
            CHANNEL_AGENDA to NotificationManager.IMPORTANCE_HIGH,
        )
        private const val ID_PROGRESS = 1
        internal const val ID_RESULT = 2
        private const val ID_ATTENTION = 3
        /** 留在后台的那一页的常驻通知(全局只有一页,不分槽位)。 */
        private const val ID_KEPT = 4
        private const val REQUEST_CLOSE_KEPT = 99
        /** 第 n 个槽位的任务通知编号与请求码都加 n × 它;第一个槽位与只跑一个任务时一样。 */
        private const val SLOT_STRIDE = 100
        /** 并行时结果通知的编号段,在槽位编号之外;循环使用,最多同时留这么多条。 */
        private const val ID_RESULT_FIRST = 10_000
        private const val RESULT_IDS = 1_000
        private val resultCount = AtomicInteger()
        private val TAKEOVER_QUEUED: String get() = tr(R.string.task_takeover_queued)
        private const val TAG = "HuangerTask"
        /**
         * 开跑前最多等话题结论多久;到点这一轮按接着当前话题算(之前几轮全交),判断在后台照样做完、记下话题。
         * 轻量模型一般 1~3 秒回来;不让每一句追问都多等到大模型那么久。
         */
        internal const val TOPIC_WAIT_MS = 4_000L
        /**
         * U-14:判成新话题时也把紧挨着的上一轮交出去(「那就第二个吧」被判成新话题,一轮上文都不交,模型不知道「第二个」是什么)。
         * 话题判断可能判错,上一轮留着让模型自己判断接不接;回到旧话题、同一话题不动。
         */
        internal fun keepLastTurn(all: List<Turn>, scoped: List<Turn>, verdict: ai.xianhuang.agent.core.agent.TopicScope.Verdict): List<Turn> {
            if (verdict !is ai.xianhuang.agent.core.agent.TopicScope.Verdict.New) return scoped
            val last = all.lastOrNull { !ai.xianhuang.agent.core.agent.TopicScope.notUserTurn(it) } ?: return scoped
            return if (last in scoped) scoped else scoped + last
        }
        /** 排队看门狗:多久看一次、队首排多久才查、占名额的任务收尾多久算卡住(收尾各步上限之和之外再留余量)。 */
        internal const val QUEUE_CHECK_MS = 30_000L
        internal const val QUEUE_STUCK_MS = 3 * 60_000L
        internal const val ENDING_GRACE_MS = 2 * 60_000L
        /**
         * 同时在跑的任务最多几个(含不碰手机的问答、读日程、搜索):并行屏名额最多 3 块,再多留一倍给不占屏的。
         * 不占屏的任务不建虚拟屏、不截帧,开销主要是一条模型循环(逐步请求,不并发)和几条旁路协程;
         * 6 个同时请求模型仍在一般服务端并发额度内。再多就在开头排队(「前面还有 n 个任务」)。
         */
        internal const val MAX_ACTIVE_TASKS = 6
        val TOO_OLD: String get() = tr(R.string.task_too_old)
        internal val PREPARING: String get() = tr(R.string.runtime_preparing)
        val SHELL_DIED: String get() = tr(R.string.task_shell_died)

        /** 循环的状态里哪些可以由发布写出去。 */
        internal fun loopMayPublish(state: TaskState) = state.isActive()

        /** 开始一个任务;别的对话的任务在跑而不能同时跑时排在它后面。[conversationId] 为空表示新开一个对话(编号见 [conversationId])。 */
        /** [messageId] 给了时这是任务进行中插的话,界面按它跟这句话的去向。 */
        /** [card]、[cardUseId]:按路书卡片开这一轮(0.7.2,见 [TaskRun.card]);普通原话为 null。 */
        /** [aside]:提问卡挂着时分流判成另一件事的插话(0.7.3.7 D1,见 TaskRun.steer);[separate]:没有提问卡时判成另一件事的。 */
        fun start(context: Context, goal: String, conversationId: String? = null, messageId: String? = null,
            card: String? = null, cardUseId: String? = null, aside: Boolean = false, separate: Boolean = aside) {
            // 应用商店精简包没有前台服务权限:对话只在 App 开着时进行,按普通服务起
            if (ai.xianhuang.agent.BuildConfig.STORE) context.startService(
                Intent(context, TaskService::class.java).setAction(ACTION_START).putExtra(EXTRA_GOAL, goal)
                    .apply { if (conversationId != null) putExtra(EXTRA_CONVERSATION, conversationId) }
                    .apply { if (messageId != null) putExtra(EXTRA_MESSAGE_ID, messageId) }
                    .apply { if (aside) putExtra(EXTRA_ASIDE, true) }
                    .apply { if (separate) putExtra(EXTRA_SEPARATE, true) }
                    .apply { if (card != null && cardUseId != null) putExtra(EXTRA_CARD, card).putExtra(EXTRA_CARD_USE, cardUseId) },
            ) else context.startForegroundService(
                Intent(context, TaskService::class.java).setAction(ACTION_START).putExtra(EXTRA_GOAL, goal)
                    .apply { if (conversationId != null) putExtra(EXTRA_CONVERSATION, conversationId) }
                    .apply { if (messageId != null) putExtra(EXTRA_MESSAGE_ID, messageId) }
                    .apply { if (aside) putExtra(EXTRA_ASIDE, true) }
                    .apply { if (separate) putExtra(EXTRA_SEPARATE, true) }
                    .apply { if (card != null && cardUseId != null) putExtra(EXTRA_CARD, card).putExtra(EXTRA_CARD_USE, cardUseId) },
            )
        }

        /** [checkGoal] 是只读检查的完整指令(见 ConditionCheck),[condition] 是给人看的条件原文;动作仍用 [goal]。 */
        fun startTrigger(context: Context, goal: String, threadId: String, windowKey: String,
            checkGoal: String? = null, @Suppress("UNUSED_PARAMETER") condition: String? = null, focusRun: Boolean = false) {
            val checking = checkGoal != null
            val runGoal = checkGoal ?: goal
            context.startForegroundService(Intent(context, TaskService::class.java).setAction(ACTION_START_TRIGGER)
                .putExtra(EXTRA_GOAL, runGoal).putExtra(EXTRA_CONVERSATION, threadId)
                .putExtra(EXTRA_TRIGGER_KEY, windowKey).putExtra(EXTRA_TRIGGER_THREAD, threadId)
                .apply { if (checking) putExtra(EXTRA_TRIGGER_ACTION, goal) }
                .putExtra(EXTRA_TRIGGER_FOCUS, focusRun))
        }

        /** 电脑交来的任务([RemoteTaskHub]):记在 [conversation] 这个对话里,来源记成 MCP。 */
        fun startMcp(context: Context, goal: String, conversation: String, externalId: String, attendance: Attendance) {
            context.startForegroundService(Intent(context, TaskService::class.java).setAction(ACTION_START_MCP)
                .putExtra(EXTRA_GOAL, goal).putExtra(EXTRA_CONVERSATION, conversation)
                .putExtra(EXTRA_MCP_ID, externalId).putExtra(EXTRA_ATTENDANCE, attendance.name))
        }

        fun cancelMcp(context: Context, externalId: String) {
            val state = (context.applicationContext as ai.xianhuang.agent.HuangerApp).taskState
            if (state.runs.value.none { it.mcpExternalId == externalId }) return
            context.startService(Intent(context, TaskService::class.java).setAction(ACTION_CANCEL_MCP)
                .putExtra(EXTRA_MCP_ID, externalId))
        }

        /** [runKey] 见 [send];应用内的按钮带着屏上那个对话的任务编号,不会落到别的任务上。 */
        fun cancel(context: Context, runKey: String? = null) = send(context, ACTION_CANCEL, runKey = runKey)

        /** 用户点了「继续」:被挪走的 App 会被挪回 Huanger 的屏幕。 */
        fun resume(context: Context, runKey: String? = null) = send(context, ACTION_RESUME, runKey = runKey)
        fun pause(context: Context, runKey: String? = null) = send(context, ACTION_PAUSE, runKey = runKey)

        /** 「我来处理」:把 App 挪到主屏并恢复它的声音。 */
        fun takeOver(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_TAKE_OVER, waitKey, runKey)
        fun grab(context: Context, runKey: String? = null) = send(context, ACTION_GRAB, null, runKey)

        /** 「处理好了」:挪回虚拟屏、重新静音,Agent 先读屏核实再继续。 */
        fun handBack(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_HAND_BACK, waitKey, runKey)

        /** 前台胶囊的随时接管:只作用于仍在主屏运行的原任务,不挪屏、不批准任何等待中的写操作。 */
        fun handControl(context: Context, runKey: String, on: Boolean) {
            val run = (context.applicationContext as ai.xianhuang.agent.HuangerApp).taskState.runs.value.firstOrNull { it.key == runKey } ?: return
            if (run.displayId.value != 0 || !run.state.value.isActive()) return
            if (on && run.state.value !is TaskState.Running) return
            if (!on && !run.handControlActive.value) return
            // 收起亲手操作就是交回:和接管卡、通知上的「处理好了」同一条路(还有等着交回的接管一并交回)
            if (on) run.handControl(true) else run.handBack(null)
        }

        /** 「我自己做完了」:挪回虚拟屏,Agent 只核实结果并结束。 */
        fun finishedMyself(context: Context, waitKey: Int? = null, runKey: String? = null) =
            send(context, ACTION_FINISHED_MYSELF, waitKey, runKey)

        /** 「跳过」:不处理这一步,Agent 收到「没有发生交回」后自己换办法或如实汇报。 */
        fun skip(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_SKIP, waitKey, runKey)

        fun putAside(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_PUT_ASIDE, waitKey, runKey)

        /** U-4:这个任务此刻还收得下回答(没结束);结束了 [answer] 会丢掉这句,调用方先看这个,别显示「已回答」。 */
        fun canAnswer(context: Context, runKey: String? = null): Boolean = stateFor(context, runKey).isActive()

        /** 回答 Agent 的提问(ask_user)。 */
        /** [unsure]:分流没判断出这句是不是在回答(0.7.3.7 D1),照回答交,模型另收到一句说明。 */
        fun answer(context: Context, text: String, runKey: String? = null, unsure: Boolean = false) {
            if (!stateFor(context, runKey).isActive()) return
            context.startService(
                Intent(context, TaskService::class.java).setAction(ACTION_ANSWER).putExtra(EXTRA_ANSWER, text)
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) }
                    .apply { if (unsure) putExtra(EXTRA_ROUTE_UNSURE, true) },
            )
        }

        /** 同意编号为 [key] 的那次申报([ConfirmationNotifier.requestKey]);已经换成别的申报时不算数。 */
        fun approve(context: Context, key: Int, runKey: String? = null) = confirm(context, ACTION_APPROVE, key, runKey)

        /** 同意,并且本次任务内同类的不再问(只有卡上给了这一项的申报才算,见 ConfirmationGate.taskWide)。 */
        fun approveForTask(context: Context, key: Int, runKey: String? = null) = confirm(context, ACTION_APPROVE_TASK, key, runKey)

        /** 不同意:Agent 不再尝试这个操作,汇报现状后结束。 */
        fun decline(context: Context, key: Int, runKey: String? = null) = confirm(context, ACTION_DECLINE, key, runKey)

        private fun confirm(context: Context, action: String, key: Int, runKey: String?) {
            if (!stateFor(context, runKey).isActive()) return
            context.startService(
                Intent(context, TaskService::class.java).setAction(action).putExtra(ConfirmationNotifier.EXTRA_REQUEST, key)
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) },
            )
        }

        /** 该任务此刻的状态;任务已不在时为 Idle(动作作废)。[runKey] 为空时是显示中的任务。 */
        private fun stateFor(context: Context, runKey: String?): TaskState {
            val state = (context.applicationContext as ai.xianhuang.agent.HuangerApp).taskState
            return if (runKey == null) state.state.value else state.runs.value.firstOrNull { it.key == runKey }?.state?.value ?: TaskState.Idle
        }

        /** [runKey] 为空时作用于显示中的任务,否则只作用于该任务。 */
        private fun send(context: Context, action: String, waitKey: Int? = null, runKey: String? = null) {
            if (!stateFor(context, runKey).isActive()) return
            context.startService(
                Intent(context, TaskService::class.java).setAction(action).apply {
                    if (waitKey != null) putExtra(EXTRA_WAIT_KEY, waitKey)
                    if (runKey != null) putExtra(EXTRA_RUN, runKey)
                },
            )
        }

        internal fun TaskState.isActive() = when (this) {
            TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> false
            else -> true
        }

        /** 通知的标题和正文;[appLabel] 把包名换成 App 名。 */
        /** 交出回答后等判定最多这么久再发结果通知;超过先发「核对中」,判出来回写(0732 修法 E1)。 */
        internal const val VERDICT_WAIT_MS = 90_000L

        /**
         * 通知上的判定:[judged] 是等到的结局(null 是没等到),[finished] 判定已经结束。
         * 等到了按 [VerdictView.of] 定;没等到写「核对中」;紧急回退为 null(照旧「任务完成」)。
         */
        internal fun verdictOf(judged: JudgedOutcome?, finished: Boolean, m: VerdictMode, rawResult: String? = null): Verdict? = when {
            rawResult == VerdictView.USER_STOPPED -> Verdict.UserStopped
            rawResult?.startsWith(VerdictView.EXTERNAL_SOURCE_PREFIX) == true -> Verdict.ExternalSource
            m == VerdictMode.Legacy -> null
            judged == null -> if (finished) Verdict.Unconfirmed else Verdict.Checking
            else -> VerdictView.of(judged.outcome.wire, judged.seen, m = m)
        }

        /**
         * F3/E B6(施工图 3.6):结果通知的标题由账本状态定——交回答前对账仍有写操作没读回([TaskState.Succeeded.doubtful])时,
         * 判定说办成也写「未确认」,不写「任务完成」;判定说没办成的、紧急回退(null)的照旧。
         */
        internal fun ledgerVerdict(v: Verdict?, end: TaskState): Verdict? =
            if (v == Verdict.Done && (end as? TaskState.Succeeded)?.doubtful == true) Verdict.Unconfirmed else v

        /** 判定没回写结局时这一轮存的结局:判定出错记 unknown(界面写未确认),没开判定(没有可判的)清掉占位(按办成)。 */
        internal fun unjudgedResult(failed: Boolean): String? = if (failed) RunOutcome.Unknown.wire else null

        /** 记一轮时存的结局:交出回答的先记「核对中」占位,等判定回写;别的结局没有判定。 */
        internal fun recordedResult(end: TaskState): String? = if (end is TaskState.Succeeded) VerdictView.JUDGING else null

        /**
         * 「闲晃被划掉」送到了一个什么都没在做的服务:不忙([busy] 含收尾)、没有任务、没有留着的页。
         * 正常情况下这样的服务早就自己停了;还在的只会是进程被杀后系统重建出来的那个,它挂着的前台通知是上一个进程留下的旧进度。
         */
        internal fun leftoverAfterTaskRemoved(busy: Boolean, runs: Int, keptPage: Boolean): Boolean = !busy && runs == 0 && !keptPage

        private val stepLabels by lazy { ToolLabels(ai.xianhuang.agent.core.assembly.knownTools()) }

        /** 工具的内部名长这样:小写字母数字、下划线连着(phone_tap、do_steps、biz_route_save、mcp_xxx)。模型写的话不会只有这么一个词。 */
        private val INTERNAL_NAME = Regex("[a-z][a-z0-9]*(_[a-z0-9]+)+")

        /**
         * 进度通知正文里「在做什么」那一句。模型这一步没随调用写话时 [TaskState.Running.note] 是工具的内部名
         * (0.7.3.5 红米回归 R10:通知上写着「第 2 步:phone_tap」「第 6 步:do_steps」):换成步骤列表那套说法
         * ([ToolLabels.step]:「点击按钮」「操作手机 · 连续几步」),认不出的工具写「调用工具」,不把内部名露给用户。
         * 模型写了话的照原样。
         */
        internal fun runningNote(state: TaskState.Running): String {
            val note = state.note.trim()
            val internal = note.isNotEmpty() && (note == state.tool || stepLabels.info(note) != null || INTERNAL_NAME.matches(note))
            return if (internal) stepLabels.step(note).text else state.note
        }

        internal fun describe(state: TaskState, appLabel: (String) -> String = { it }, verdict: Verdict? = null, verdictRaw: String? = null, eta: ai.xianhuang.agent.core.eta.EtaView? = null): Pair<String, String> = (when (state) {
            TaskState.Idle -> "闲晃" to ""
            is TaskState.Running -> tr(R.string.task_running) to (state.progress?.let(StatusCopy::progress) ?: runningNote(state).let { note ->
                if (state.step == 0) note else ai.xianhuang.agent.ui.EtaCopy.note(state.step, note, eta).trimEnd(':', '：', ' ')
            })
            is TaskState.Held -> when {
                state.reason == TaskGate.LOCKED -> tr(R.string.task_wait_unlock) to tr(R.string.task_wait_unlock_body)
                state.reason.queued -> tr(R.string.chat_queued) to state.reason.why
                state.reason.resumable -> tr(R.string.chat_paused) to state.reason.why
                else -> tr(R.string.chat_waiting_for_you) to state.reason.why
            }
            is TaskState.WaitingTakeover -> (ai.xianhuang.agent.ui.TakeoverCopy.permissionTitle(state.permission)?.let { tr(it) } ?: tr(R.string.takeover_title)) to state.message
            is TaskState.WaitingInput -> state.payCard?.let { tr(R.string.pay_card_kind) to ai.xianhuang.agent.ui.PayCardCopy.text(it, state.payApp, appLabel) }
                ?: (tr(R.string.input_title) to state.prompt)
            is TaskState.WaitingConfirmation -> ConfirmationCopy.title(state.request) to ConfirmationCopy.body(state.request, appLabel(state.request.app))
            // 回答里的卡片占位([card:N])只在对话页插卡用,通知里去掉
            is TaskState.Succeeded -> ai.xianhuang.agent.core.biz.BizCardMarkers.strip(state.answer).let { answer ->
                // 0732 修法 E1(U-2):按判定写标题,不一律「任务完成」
                when (verdict) {
                    Verdict.Checking -> return@let tr(R.string.chat_verdict_checking) to answer
                    Verdict.Unconfirmed -> return@let tr(R.string.chat_verdict_unconfirmed) to answer
                    Verdict.NotDone -> return@let tr(R.string.task_not_done) to answer
                    Verdict.ExternalSource -> return@let (VerdictView.externalSourceLine(verdictRaw)
                        ?: tr(R.string.chat_verdict_external_source, "网页")) to answer
                    Verdict.UserStopped -> return@let tr(R.string.chat_verdict_user_stopped) to answer
                    else -> Unit
                }
                if (!state.doubtful) tr(R.string.task_done) to answer
                else tr(R.string.chat_unverified) to (state.note?.let { tr(R.string.task_reason, it) + "\n" }.orEmpty() + answer)
            }
            is TaskState.Failed -> tr(R.string.task_not_done) to state.reason
            TaskState.Cancelled -> tr(R.string.task_stopped) to tr(R.string.task_stopped_body)
        }).let { (title, body) -> ai.xianhuang.agent.core.privacy.Pii.maskPhones(title) to ai.xianhuang.agent.core.privacy.Pii.maskPhones(body) }
    }
}
