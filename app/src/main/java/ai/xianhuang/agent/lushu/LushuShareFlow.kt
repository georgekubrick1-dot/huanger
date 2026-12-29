package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.account.LushuRejected
import ai.xianhuang.agent.account.ShareResult
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.lushu.PreviewStep
import ai.xianhuang.agent.core.lushu.LushuSharer
import ai.xianhuang.agent.core.lushu.LushuDraft
import ai.xianhuang.agent.core.lushu.ShareDraft
import ai.xianhuang.agent.core.lushu.ShareRejectCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** 要分享的那一轮:哪个对话、哪次运行、本机哪条路线、用户原话、这一轮花了多少点(不知道为 null)。 */
/** [routeId] 为 null:结束时没记下路线,做草稿时从运行记录现记(见 LushuUi.draft)。 */
data class ShareTarget(val conversationId: String, val runId: String, val routeId: String?, val goal: String)

/** 分享弹层此刻的样子。 */
sealed interface ShareSheet {
    data object Hidden : ShareSheet
    /** 正在整理路线、判达成。 */
    data object Preparing : ShareSheet
    /** 没登录:先去登录。 */
    data object NeedsSignIn : ShareSheet
    /**
     * 预览:[task] 是任务(原话,格式类敏感信息已遮盖);[steps] 是要上传的那份路线的逐步说明。去隐私在服务端做。
     * [autoShare] 是「以后自动分享」的勾选,默认不勾;[autoShareOn] 这个账号已经开着自动分享,预览里只说一句已开启。
     */
    data class Preview(
        val task: String, val steps: List<PreviewStep>, val publishable: Boolean,
        val autoShare: Boolean = false,
        val autoShareOn: Boolean = false,
        /** 录制的路书:不返点、不写返点数额,只说计入贡献值和开路人等级;不给「以后自动分享」。 */
        val recorded: Boolean = false,
        /** 只能按位置点的路线([ShareDraft.blindOnly]):照常分享,提示别人参考时可能点不准。 */
        val blindOnly: Boolean = false,
    ) : ShareSheet
    data class Submitting(val preview: Preview) : ShareSheet
    /** 本机判定不能分享(或路书分享已在设置里关掉):[reason] 是给用户看的话;没有提交按钮。 */
    data class Rejected(val reason: String) : ShareSheet
    /** 服务器拒收或网络出错:[message] 原样给用户看;[preview] 还在,可以再试。 */
    data class Failed(val message: String?, val preview: Preview) : ShareSheet
}

/** 分享完的一次性通知:给 toast / 庆祝提示用。 */
sealed interface ShareEvent {
    /**
     * 上传完:[status] 是用户看得到的状态(`pending` 待分享 / `shared` 已分享);没生成或只是存档为 null(说「已记录」)。
     * [match] new_book/new_path/same_path,[role] pioneer/contributor;[auto] 自动分享的;[gate] 没生成时差什么。
     */
    data class Shared(
        val rebate: Double, val match: String?, val reason: String?, val auto: Boolean = false, val role: String? = null,
        val percent: Int? = null,
        val recorded: Boolean = false,
        val status: String? = null,
        val gate: ai.xianhuang.agent.account.PublishGate? = null,
    ) : ShareEvent
    /** 开路人勋章升级(比本机记住的等级高)。 */
    data class LevelUp(val level: PioneerLevel) : ShareEvent
    data class Withdrawn(val count: Int) : ShareEvent
    data class Error(val message: String?) : ShareEvent
}

/**
 * 结果卡片上(和「我的路书」的补分享里)「分享成路书」的整个流程:预览 → 提交 → 结果与勋章升级。
 * 预览和上传用的是同一份 [ShareDraft](不存在显示一套、上传一套)。只有用户本人点了「分享」,
 * 或本人在预览里勾过「以后自动分享」时([autoShare])才上传。
 * 0.7.1.2 起不再单独弹授权(路书规则随用户协议、隐私政策同意):[consent] 只是设置里的「路书分享」开关,默认开;
 * 关掉后不做草稿、不上传、不自动分享,点「去分享」只说一句已关闭([offNotice])。
 */
class LushuShareFlow(
    private val scope: CoroutineScope,
    private val backend: LushuBackend,
    private val consent: ConsentGate,
    private val policy: ShareAskPolicy?,
    private val signedIn: () -> Boolean,
    /** 本机路线做成草稿(读路线、脱敏、起名、判达成);路线不在了为 null。 */
    private val draft: suspend (ShareTarget) -> LushuSharer.DraftResult?,
    private val session: (conversationId: String) -> String?,
    /** 改那一轮存下的记录。 */
    private val updateTurn: (conversationId: String, runId: String, (Turn) -> Turn) -> Unit,
    private val levels: LevelTracker? = null,
    private val routeMissing: () -> String = { "route missing" },
    /** 「以后自动分享」开关(按账号,默认关)。 */
    private val auto: AutoShareSwitch? = null,
    /** 设置里关了「路书分享」时给用户看的话。 */
    private val offNotice: () -> String = { "route sharing off" },
) {
    private val _sheet = MutableStateFlow<ShareSheet>(ShareSheet.Hidden)
    val sheet: StateFlow<ShareSheet> = _sheet.asStateFlow()
    private val _events = MutableSharedFlow<ShareEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ShareEvent> = _events.asSharedFlow()

    /** 本机没分享成的原因码上报:只在已登录、路书分享开着时报,每轮最多一次(见 [RejectionReporter])。 */
    private val reporter = RejectionReporter(scope, backend) { signedIn() && consent.granted.value }

    private var target: ShareTarget? = null
    private var current: ShareDraft? = null
    private var job: Job? = null

    /** 点了「去分享」。 */
    fun open(t: ShareTarget) = start(t) { draft(t) }

    /**
     * 录制路书录完:草稿由录制那边做([make],带 `source: "recorded"`),之后的预览 → 提交和普通分享同一条路。
     * 不返点,预览里不写返点数额。
     */
    fun openRecorded(t: ShareTarget, make: suspend () -> LushuSharer.DraftResult?) = start(t, make)

    private fun start(t: ShareTarget, make: suspend () -> LushuSharer.DraftResult?) {
        job?.cancel()
        target = t
        current = null
        if (!signedIn()) { _sheet.value = ShareSheet.NeedsSignIn; return }
        // 设置里关了路书分享:不做草稿(原始控件树不离开本机),也不上报
        if (!consent.granted.value) { _sheet.value = ShareSheet.Rejected(offNotice()); return }
        _sheet.value = ShareSheet.Preparing
        job = scope.launch {
            val r = try { make() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                LushuSharer.DraftResult.Rejected(e.message ?: routeMissing(), code = ShareRejectCode.DraftError)
            }
            _sheet.value = when (r) {
                null -> {
                    reporter.report(t.runId, ShareRejectCode.PlaywayMissing, null, RejectionReporter.Source.Manual)
                    markRejected(t, ShareRejectCode.PlaywayMissing.wire, routeMissing())
                    ShareSheet.Rejected(routeMissing())
                }
                is LushuSharer.DraftResult.Rejected -> {
                    reporter.report(t.runId, r.code, r.pkg, RejectionReporter.Source.Manual)
                    if (lasting(r.code)) markRejected(t, r.code.wire, r.message)
                    ShareSheet.Rejected(r.message)
                }
                is LushuSharer.DraftResult.Ok -> {
                    // 做成了草稿:清掉这一轮以前的拒绝记录,等用户确认
                    markShareable(t)
                    current = r.draft
                    val recorded = r.draft.recorded
                    ShareSheet.Preview(r.draft.task, r.draft.preview, r.publishable,
                        autoShare = !recorded && auto?.enabled == true,
                        autoShareOn = !recorded && auto?.enabled == true, recorded = recorded,
                        blindOnly = !recorded && r.draft.blindOnly)
                }
            }
        }
    }

    /** 预览里勾/取消「以后自动分享」;提交成功后才生效。 */
    fun setAutoShare(on: Boolean) {
        _sheet.value = when (val s = _sheet.value) {
            is ShareSheet.Preview -> s.copy(autoShare = on)
            is ShareSheet.Failed -> s.copy(preview = s.preview.copy(autoShare = on))
            else -> s
        }
    }

    /**
     * 任务办成、记下了能分享的路线后调用:用户开了「以后自动分享」、已登录、路书分享开着 时,不弹预览直接做草稿并提交;
     * 只发达成判定([ShareDraft.verdict])为达成的:自动分享时用户不看预览,判定是唯一的关口;没判成、没达成的
     * 和本机判定不能分享的一样什么都不做,结果卡片上照常问,用户看过预览再决定。返回是否提交成功。
     * 没提交成的(本机草稿被拒、上传失败)上报原因码(每轮一次、失败静默);服务器拒收的由服务器自己记,不再报。
     */
    /** 收尾时这一轮会不会走自动分享:自动分享开着、已登录、路书分享开着。TaskRun 据此把入口直接记成 [ShareState.AUTO]。 */
    fun autoReady(): Boolean = auto?.enabled == true && signedIn() && consent.granted.value

    /**
     * 这条路线能不能不问就自动发([autoReady] 之外再看授权范围,见 [LushuAutoScope]):同意过 lushu-v5 的都能;
     * 没同意过的只发旧授权覆盖的,其余留在结果下面给「去分享」。TaskRun(主任务、并行子任务)自动提交前都先问这里。
     */
    fun autoReady(route: ai.xianhuang.agent.core.replay.Route): Boolean = autoReady() && autoCovers(route)

    /** 授权范围这一半(不看自动分享开关):同意过当前版本(lushu-v5),或旧授权本来就覆盖这条。 */
    fun autoCovers(route: ai.xianhuang.agent.core.replay.Route): Boolean =
        consent.agreedCurrent() || LushuAutoScope.coveredByOldConsent(route)

    suspend fun autoShare(t: ShareTarget): Boolean = autoShareReceipt(t).ok

    /** 同 [autoShare],另带上回包里的结果和没提交成的原因码([UploadReceipt]),给运行记录用。 */
    suspend fun autoShareReceipt(t: ShareTarget): UploadReceipt {
        val r = try { autoSubmit(t) } catch (e: CancellationException) { clearAuto(t); throw e } catch (e: Exception) { clearAuto(t); throw e }
        if (!r.ok) clearAuto(t)
        return r
    }

    /** 没自动提交成:「正在自动分享」退回普通入口(本机拒绝的另有 shareReject,照常显示原因)。 */
    private fun clearAuto(t: ShareTarget) {
        runCatching { updateTurn(t.conversationId, t.runId) { if (it.shareState == ShareState.AUTO) it.copy(shareState = null) else it } }
    }

    private suspend fun autoSubmit(t: ShareTarget): UploadReceipt {
        if (auto?.enabled != true || !signedIn() || !consent.granted.value) return UploadReceipt.not(UploadReceipt.NOT_READY)
        val made = try { draft(t) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            LushuSharer.DraftResult.Rejected(e.message.orEmpty(), code = ShareRejectCode.DraftError)
        }
        val d = when (made) {
            is LushuSharer.DraftResult.Ok -> made.draft
            is LushuSharer.DraftResult.Rejected -> {
                reporter.report(t.runId, made.code, made.pkg, RejectionReporter.Source.Auto)
                // 本机拒绝记到这一轮上:不再列进「待分享」,结果卡片上不再给「去分享」
                if (lasting(made.code)) markRejected(t, made.code.wire, made.message)
                return UploadReceipt.not(made.code.wire)
            }
            null -> {
                reporter.report(t.runId, ShareRejectCode.PlaywayMissing, null, RejectionReporter.Source.Auto)
                markRejected(t, ShareRejectCode.PlaywayMissing.wire, routeMissing())
                return UploadReceipt.not(ShareRejectCode.PlaywayMissing.wire)
            }
        }
        // 没判成、没达成:不自动提交,记成「未达成目标」(不列进「待分享」)。0.7.2.12 起没办成的一律不分享(只有开路人)
        if (!d.verdict.achieved) { markRejected(t, NOT_ACHIEVED, d.verdict.reason); return UploadReceipt.not(NOT_ACHIEVED) }
        markShareable(t)
        val result = try { backend.share(body(d, session(t.conversationId), consent.uploadVersion())) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            val code = uploadFailure(e)
            code?.let { reporter.report(t.runId, it, d.tree.packages.firstOrNull(), RejectionReporter.Source.Auto) }
            return UploadReceipt.failed(e, code)
        }
        runCatching {
            updateTurn(t.conversationId, t.runId) {
                shared(it, result, auto = true)
            }
        }
        policy?.shared()
        _events.tryEmit(ShareEvent.Shared(result.rebate, result.kind, result.explain, auto = true, role = result.role, percent = result.percent,
            status = result.visible, gate = result.publish.takeIf { !result.created }))
        celebrate()
        return UploadReceipt.of(result)
    }

    /**
     * 自动分享开着,但收尾时的方向核对判没达成、[autoShare] 根本没跑(TaskRun 里 LearnGate.mayAutoShare 不放行):
     * 这一轮记成「未达成目标」,不列进「待分享」、不再挂着「去分享」。自动分享没开时什么都不做(结果卡片上照常问)。
     */
    fun notAchieved(t: ShareTarget, reason: String?) {
        if (auto?.enabled != true || !signedIn() || !consent.granted.value) return
        markRejected(t, NOT_ACHIEVED, reason)
    }

    private fun markRejected(t: ShareTarget, code: String, note: String?) {
        runCatching { updateTurn(t.conversationId, t.runId) { it.copy(shareReject = code, shareRejectNote = note?.take(NOTE_MAX)) } }
    }

    private fun markShareable(t: ShareTarget) {
        runCatching {
            updateTurn(t.conversationId, t.runId) {
                if (it.shareReject == null) it else it.copy(shareReject = null, shareRejectNote = null)
            }
        }
    }

    /**
     * 上传完记到这一轮上:生成了就记分享号、返点(活动参赛者才有)、状态(待分享 / 已分享 / 已生成);没生成(没办成、步数不够)记成「已记录」
     * 并带上差什么([Turn.shareGate]),结果卡片不再给「去分享」。
     */
    private fun shared(turn: Turn, r: ShareResult, auto: Boolean): Turn =
        turn.copy(shareState = ShareState.SHARED, shareId = r.shareId?.takeIf { r.visible != null }, shareRebate = r.rebate, shareAuto = auto,
            shareMatch = r.kind, shareGate = ShareGateCode.encode(r.publish.takeIf { !r.created }), shareLifecycle = r.visible)

    /** 点了「分享」:直接提交(不再单独弹授权);预览期间在设置里关了路书分享的,不提交。 */
    fun confirm() {
        val p = previewOf(_sheet.value) ?: return
        if (!consent.granted.value) { _sheet.value = ShareSheet.Rejected(offNotice()); return }
        submit(p)
    }

    /** 关掉弹层(不分享)。没提交过的不算「不了」,结果卡片上的入口还在。 */
    fun close() {
        job?.cancel()
        _sheet.value = ShareSheet.Hidden
    }

    /** 结果卡片上点了「不了」:这一轮不再问。 */
    fun dismiss(conversationId: String, runId: String) {
        policy?.dismissed()
        runCatching { updateTurn(conversationId, runId) { it.copy(shareState = ShareState.DISMISSED) } }
    }

    /** 结果卡片上点了「撤回」。 */
    fun withdraw(conversationId: String, runId: String, shareId: String) {
        scope.launch {
            try {
                val n = backend.withdraw(shareId)
                runCatching { updateTurn(conversationId, runId) { it.copy(shareState = ShareState.WITHDRAWN) } }
                _events.tryEmit(ShareEvent.Withdrawn(n))
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _events.tryEmit(ShareEvent.Error(e.message))
            }
        }
    }

    private fun submit(p: ShareSheet.Preview) {
        val t = target ?: return
        val d = current ?: return
        _sheet.value = ShareSheet.Submitting(p)
        job = scope.launch {
            val raw: ShareResult = try {
                backend.share(body(d, session(t.conversationId), consent.uploadVersion()))
            } catch (e: CancellationException) { throw e } catch (e: LushuRejected) {
                _sheet.value = ShareSheet.Failed(e.message, p); return@launch
            } catch (e: HuangerError) {
                _sheet.value = if (e.status == 401) ShareSheet.NeedsSignIn else ShareSheet.Failed(e.message, p); return@launch
            } catch (e: Exception) {
                _sheet.value = ShareSheet.Failed(null, p); return@launch
            }
            // 用户在预览里亲手点了分享:服务端因为没开自动分享放在「待分享」的,接着把这一条分享出去(POST /me/lushu/:id/share),
            // 不让用户再去「我的路书」点一次;失败就留在待分享,那里还能再点。服务端回 409 带说明的(0.7.3.8 写操作路径先判后上线:
            // 「要先检查一下,检查通过后会自动分享」),把这句说明接在「已放进待分享」后面给用户看
            val mine = if (raw.visible == ShareResult.STATUS_PENDING && raw.shareId != null) runCatching { backend.shareMine(raw.shareId) } else null
            val held = (mine?.exceptionOrNull() as? HuangerError)?.takeIf { it.status == 409 }?.let { MyLushuViewModel.Notice.conflict(it).message }
            val result = if (mine?.isSuccess == true) raw.copy(lifecycle = ShareResult.STATUS_SHARED) else raw
            runCatching {
                updateTurn(t.conversationId, t.runId) { shared(it, result, auto = false) }
            }
            policy?.shared()
            if (p.autoShare && !p.recorded) auto?.set(true)
            _sheet.value = ShareSheet.Hidden
            _events.tryEmit(ShareEvent.Shared(result.rebate, result.kind, listOfNotNull(result.explain, held).joinToString("\n").ifEmpty { null },
                role = result.role, percent = result.percent, recorded = d.recorded,
                status = result.visible, gate = result.publish.takeIf { !result.created }))
            celebrate()
        }
    }

    /** 分享后看一眼开路人勋章:比本机记住的等级高就庆祝一次。 */
    private suspend fun celebrate() {
        val l = levels ?: return
        val up = runCatching { l.levelUp(backend.mine().pioneerLevel) }.getOrNull() ?: return
        _events.tryEmit(ShareEvent.LevelUp(up))
    }

    /** 上传失败的原因码;服务器拒收(它自己记了)和登录失效(报了也是 401)为 null,不报。 */
    private fun uploadFailure(e: Exception): ShareRejectCode? = when {
        e is LushuRejected -> null
        e is HuangerError && e.status == 401 -> null
        e is HuangerError && e.status == 429 -> ShareRejectCode.UploadLimited
        else -> ShareRejectCode.UploadFailed
    }

    private fun previewOf(s: ShareSheet): ShareSheet.Preview? = when (s) {
        is ShareSheet.Preview -> s
        is ShareSheet.Failed -> s.preview
        else -> null
    }

    companion object {
        /** 没达成目标(GoalJudge 判的;与服务端 PublishGate 的原因码同名),记在 [Turn.shareReject] 上。 */
        const val NOT_ACHIEVED = "goal_not_achieved"
        private const val NOTE_MAX = 200
        /** 手动分享时服务器说这条已经是已分享(409)。 */
        const val NOT_PENDING = "not_pending"

        /**
         * 这种拒绝会一直在(换个时间再点也一样):记到这一轮上、不再列进「待分享」。上传失败、限流、做草稿出异常这类
         * 一时的不记(下次还能再试)。
         */
        fun lasting(code: ShareRejectCode): Boolean =
            code != ShareRejectCode.UploadFailed && code != ShareRejectCode.UploadLimited && code != ShareRejectCode.DraftError && code != ShareRejectCode.Other

        private val SLOT = Regex("\\{\\d+\\}")
        /**
         * 界面上遮盖处写成什么。数据里(服务端、草稿、上传)的遮盖符仍是 ▢(U+25A2),只在给用户看时换掉:
         * ▢ 不在多数系统字体里,会落到符号后备字体画成一个孤零零的圆角方块,真机回归被当成「方块字(缺字)」(0.7.0.2 路书组)。
         * 下划线每种字体都有,读起来是「这里填了点什么」。
         */
        const val MASK_SHOWN = "___"

        /** 数据里的遮盖符(与服务端 pii.ts、core Pii.MASK 同一个字符),只用来判断有没有遮盖。 */
        const val MASK_DATA = "▢"

        /** 广场路书的任务名、步骤里的槽 {n},以及已经遮好的 ▢,给用户看时一律显示成 [MASK_SHOWN]。 */
        fun slotted(s: String): String = s.replace(SLOT, MASK_SHOWN).replace(MASK_DATA, MASK_SHOWN)

        /** 上传体;[consent] 是本人实际同意的授权版本(见 [ConsentGate.uploadVersion])。 */
        fun body(d: ShareDraft, session: String?, consent: String = ai.xianhuang.agent.core.lushu.LushuRules.CONSENT): JsonObject =
            Json.parseToJsonElement(LushuDraft.encode(d.body(session).copy(consent = consent))).jsonObject
    }
}

/**
 * 服务器给的离生成路书还差什么,压成一个字符串记在这一轮上([ai.xianhuang.agent.core.agent.Turn.shareGate]):
 * `原因码,原因码;有效步数;门槛`(达标时原因码为空)。老服务端没给为 null。
 */
object ShareGateCode {
    fun encode(g: ai.xianhuang.agent.account.PublishGate?): String? = g?.let { "${it.missing.joinToString(",")};${it.steps};${it.minSteps}" }

    fun decode(s: String?): ai.xianhuang.agent.account.PublishGate? {
        val parts = s?.split(';')?.takeIf { it.size == 3 } ?: return null
        val missing = parts[0].split(',').map(String::trim).filter(String::isNotEmpty)
        val steps = parts[1].toIntOrNull() ?: return null
        val min = parts[2].toIntOrNull() ?: return null
        return ai.xianhuang.agent.account.PublishGate(missing.isEmpty(), ai.xianhuang.agent.account.PublishGate.GOAL_NOT_ACHIEVED !in missing, steps, min, missing)
    }
}

/**
 * 给用户看的原因:比例的解释和少返的原因,原样拼在一起(都没有为 null)。rebateNote 是机器码(如 0.6.19.0 起没报名返点活动时的
 * `not_enrolled`,后端 ADR 0057)时不给用户看:返 0 本来就不提点数。
 */
internal val ShareResult.explain: String?
    get() = listOfNotNull(reason?.trim()?.takeIf(String::isNotEmpty), rebateNote?.trim()?.takeIf { it.isNotEmpty() && !MACHINE_CODE.matches(it) })
        .distinct().joinToString("\n").ifEmpty { null }

private val MACHINE_CODE = Regex("[a-z][a-z0-9_]*")

/**
 * 本机记住的开路人勋章等级(按账号);[levelUp] 在服务器给的等级比记住的高时记下并返回它(只庆祝一次),否则为 null。
 * 没给等级(老服务端、字段缺失)时什么都不做。
 */
class LevelTracker(private val read: () -> Int, private val write: (Int) -> Unit) {
    @Synchronized fun levelUp(level: PioneerLevel?): PioneerLevel? {
        val now = level?.level ?: return null
        val seen = read()
        if (now <= seen) return null
        write(now)
        return level
    }

    companion object {
        fun prefs(context: android.content.Context, accountId: () -> String?): LevelTracker {
            // 0.7.2 新规则旧等级清零(契约 I-4):换一份记录,老用户重新升到 L1~L3 也照常弹
            val p = context.applicationContext.getSharedPreferences("lushu-level-v2", android.content.Context.MODE_PRIVATE)
            fun key() = "pioneer:${accountId() ?: "-"}"
            return LevelTracker({ p.getInt(key(), 0) }, { p.edit().putInt(key(), it).apply() })
        }
    }
}

/** 「以后自动分享」开关:默认关;由用户在预览里勾选打开,在设置里关掉。 */
interface AutoShareSwitch {
    val enabled: Boolean
    fun set(on: Boolean)
}
