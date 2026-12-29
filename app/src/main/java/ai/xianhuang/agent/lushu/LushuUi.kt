package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.LushuClient
import ai.xianhuang.agent.core.assembly.recordedTools
import ai.xianhuang.agent.core.model.ModelSession
import ai.xianhuang.agent.core.replay.RouteRecorder
import ai.xianhuang.agent.core.lushu.GoalEvidence
import ai.xianhuang.agent.core.lushu.RecordedLushu
import ai.xianhuang.agent.core.lushu.LushuSharer
import ai.xianhuang.agent.core.lushu.ShareRejectCode
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.replay.FilePlaywayStore
import ai.xianhuang.agent.task.TaskEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 进程里一份的路书界面状态:分享流程、问不问的规则、勋章等级、本机开关。由 [HuangerApp] 持有。 */
class LushuUi(private val app: HuangerApp) {
    val policy = ShareAskPolicy(app)
    val consent: ConsentGate = AppConsentGate(app.lushuConsent, policy)
    val backend: LushuBackend = ClientBackend(app.lushu)
    /** 0.7.2 路书卡片(广场、详情、我的路书、用这个),契约 v1 §3。 */
    val cardBackend: CardBackend by lazy { ClientCardBackend(ai.xianhuang.agent.account.cardui.LushuCardClient(app.account), backend) }
    val levels = LevelTracker.prefs(app) { app.account.user.value?.accountId }
    val prefs = LushuPrefs(app, { app.account.user.value?.accountId }, object : AutoShareRemote {
        override suspend fun get() = app.lushu.autoShareSetting()
        override suspend fun put(on: Boolean, updatedAt: Long, confirmVoid: Boolean) = app.lushu.putAutoShare(on, updatedAt, confirmVoid)
    })

    /** 自动分享开关以服务端为准:换账号(含登录)、回前台(至少隔 30 秒)时和服务端对一次。由 [HuangerApp] 启动时调。 */
    fun startSettingSync() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var last = 0L
        scope.launch {
            app.account.user.collect { u ->
                prefs.autoShare.accountChanged()
                if (u != null) runCatching { prewarm() }
                if (u != null) { last = System.currentTimeMillis(); runCatching { prefs.autoShare.reconcile() } }
            }
        }
        scope.launch {
            app.foreground.visible.collect { v ->
                if (v && app.account.user.value != null && System.currentTimeMillis() - last > 30_000L) {
                    last = System.currentTimeMillis(); runCatching { prefs.autoShare.reconcile() }
                }
            }
        }
    }
    val screens = RunScreens(File(app.filesDir, RunScreens.DIR))
    /** 上次取到的「我的路书」(按账号):路书页进来先摆上,等级不闪占位。退出登录随 RnCache 目录一起删。 */
    val mineCache = AccountSnapshot(
        { ai.xianhuang.agent.rn.RnCache.root(app) }, { app.account.user.value?.accountId },
        "lushu-mine", ai.xianhuang.agent.account.MyLushu.serializer(),
    )
    /**
     * 上次取到的开路人会员成长线(按账号,内存 + 本机文件)。0.7.0.3 只记在进程内存里,冷启动后第一次进页仍先画
     * 无等级再跳成「· 未解锁」;0.7.1 起落盘,并在登录态确定后预读,第一次进页首帧就是上次的样子。
     */
    val tracksCache = AccountSnapshot(
        { ai.xianhuang.agent.rn.RnCache.root(app) }, { app.account.user.value?.accountId },
        "lushu-tracks", kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.ui.biz.TrackInfo.serializer()),
    )

    /** 冷启动、换号登录后在 IO 线程把两份本机缓存读进内存,路书页第一帧用 [AccountSnapshot.peek] 就能拿到。 */
    fun prewarm() {
        runCatching { mineCache.read() }
        runCatching { tracksCache.read() }
    }

    /** 路书广场各筛选的第一页(进程内,按账号)。 */
    val plazaMemo = PlazaMemo { app.account.user.value?.accountId }
    /** 最近一次补分享列表(进程内)。 */
    val pendingMemo = kotlinx.coroutines.flow.MutableStateFlow<List<PendingShare>>(emptyList())

    val share: LushuShareFlow = LushuShareFlow(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        backend, consent, policy,
        signedIn = { app.account.user.value != null },
        draft = ::draft,
        session = { LushuClient.sessionOf(it) },
        updateTurn = { c, r, f -> app.conversations.updateTurn(c, r, f) },
        levels = levels,
        routeMissing = { tr(R.string.rb_playway_missing) },
        auto = prefs.autoShare,
        offNotice = { tr(R.string.rb_share_off) },
    )

    /** 授权升到 lushu-v5(路书不设步数门槛)后的重新同意弹窗,每个账号问一次(见 [LushuReconsent])。 */
    val reconsent: LushuReconsent = LushuReconsent(
        app,
        accountId = { app.account.user.value?.accountId },
        switchOn = { LushuAutoScope.switchOn(app.serverSwitches.speedOverrides.current()) },
        sharingOn = { app.lushuConsent.granted.value },
        autoShareOn = { prefs.autoShare.enabled },
        agreed = { app.lushuConsent.agreedCurrent() },
        agree = { app.lushuConsent.agreeCurrent() },
    )

    /**
     * 本机那条路线 + 这次的运行记录与最后一屏 → 待确认的草稿:原始控件树(本机只做 Pii 预遮盖),
     * 用轻量模型判达成(GoalJudge 拿到 GoalEvidence)。去隐私、起名由服务器做(路书 v3)。
     */
    private suspend fun draft(t: ShareTarget): LushuSharer.DraftResult? = withContext(Dispatchers.IO) {
        // 录制的路书:录完时已做好草稿(判达成、source=recorded)并落盘,这里直接用;超过 7 天的已清掉
        if (t.routeId != null && RecordedLushu.isRecorded(t.routeId)) {
            return@withContext recorded.get(t.routeId)?.let { LushuSharer.DraftResult.Ok(it) }
                ?: LushuSharer.DraftResult.Rejected(tr(R.string.rb_playway_missing), code = ShareRejectCode.PlaywayMissing)
        }
        val events = runCatching { RunStore(app).events(t.runId) }.getOrDefault(emptyList())
        val route = t.routeId?.let { id -> FilePlaywayStore.shared(app).all().firstOrNull { it.id == id } }
            ?.let { RouteRecorder.refreshForShare(it, t.goal, events, recordedTools()) }
            ?: lateRoute(t.goal, events)
            ?: return@withContext if (t.routeId == null) lateRejected(t.goal, events) else null
        val env = TaskEnvironment.of(app)
        val session = ModelSession.of(t.conversationId)
        val model = runCatching { env.lightModelFactory(app, session) ?: env.modelFactory(app, session) }.getOrNull()
        val evidence = events.takeIf { it.isNotEmpty() }?.let { GoalEvidence.from(t.goal, it, screens.get(t.runId)) }
        LushuSharer(model, appLabel = { ai.xianhuang.agent.task.appLabelOf(app, it) })
            .draft(route, t.goal, evidence, events = events, engine = ai.xianhuang.agent.BuildConfig.VERSION_NAME)
    }

    /**
     * 结束时没记下路线的办成任务:从运行记录现记一条只给分享用的(不进本机回放的路线库),中途问过用户也认(用户的回答已并进 [goal])。
     * 记不成、界面上一步实际操作都没有(不是路书)为 null。
     */
    private fun lateRoute(goal: String, events: List<ai.xianhuang.agent.core.record.RunEvent>) =
        events.takeIf { it.isNotEmpty() }
            ?.let { RouteRecorder.record(goal, it, System.currentTimeMillis(), recordedTools(), allowAsk = true, appVersion = ::versionOf) }
            ?.takeIf { LushuShareOffer.eligible(it) }

    private fun versionOf(pkg: String): String? = runCatching { app.packageManager.getPackageInfo(pkg, 0).versionName }.getOrNull()

    private fun lateRejected(goal: String, events: List<ai.xianhuang.agent.core.record.RunEvent>): LushuSharer.DraftResult.Rejected {
        fun no(@androidx.annotation.StringRes res: Int, code: ShareRejectCode) = LushuSharer.DraftResult.Rejected(tr(res), code = code)
        if (events.isEmpty()) return no(R.string.rb_playway_missing, ShareRejectCode.PlaywayMissing)
        RouteRecorder.record(goal, events, 0, recordedTools(), allowAsk = true) ?: return no(R.string.rb_late_unrecordable, ShareRejectCode.LateUnrecordable)
        return no(R.string.rb_late_too_short, ShareRejectCode.LateNoUiStep)
    }

    /** 列表加载时的离线预判(运行记录、本机路线);结束时没记路线的轮按运行编号缓存。 */
    private val pendingCheck = PendingCheck(
        events = { runCatching { RunStore(app).events(it) }.getOrDefault(emptyList()) },
        routes = { FilePlaywayStore.shared(app).all() },
        recordedDraft = { recorded.contains(it) },
        tools = ::recordedTools,
    )

    /** 「补分享」:本机对话记录里最近几天办成、能分享、还没分享过的任务(见 [PendingShares]);都在 IO 线程上做。 */
    suspend fun pending(): List<PendingShare> = withContext(Dispatchers.IO) {
        val c = app.conversations
        PendingShares.from(c.list().map { it.id to runCatching { c.turns(it.id) }.getOrDefault(emptyList()) }, System.currentTimeMillis(), pendingCheck.checker())
    }

    /** 录制路书录好的草稿,按路线编号落盘(控件树已做 Pii 预遮盖,输入的字按槽写 {n}),App 重启、覆盖安装后还能分享。 */
    private val recorded = ai.xianhuang.agent.core.lushu.RecordedDrafts(File(app.filesDir, ai.xianhuang.agent.core.lushu.RecordedDrafts.DIR))

    fun putRecorded(routeId: String, draft: ai.xianhuang.agent.core.lushu.ShareDraft) = recorded.put(routeId, draft)

    /** 录完后「把确认点存成我的技能」(默认不勾;勾了才起草一份待确认的个人技能)。 */
    val recordedSkill = RecordedSkillOption({ runCatching { ai.xianhuang.agent.memory.MemoryRuntime.of(app).skills() }.getOrNull() })

    /** 这一轮的分享入口现在该不该显示(没处理过、问的次数没超、授权没被关)。 */
    fun mayOffer(runId: String): Boolean = policy.mayAsk(runId)
}
