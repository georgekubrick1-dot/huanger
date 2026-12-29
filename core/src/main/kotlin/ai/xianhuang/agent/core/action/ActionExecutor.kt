package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.LauncherItem
import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.StepTimer
import ai.xianhuang.agent.core.record.StepTiming
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.Covered
import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.guard.DIAGNOSTIC_VERBS
import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.guard.PAGE_READ_VERBS
import ai.xianhuang.agent.core.guard.GuardScope
import ai.xianhuang.agent.core.guard.elementsHash
import ai.xianhuang.agent.core.guard.resultFingerprint
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.PageScore
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.effectiveWrite
import ai.xianhuang.agent.core.uistate.ArgReconcile
import ai.xianhuang.agent.core.uistate.Described
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import ai.xianhuang.agent.core.uistate.interfaces
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.parseArgs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.tool.SubActions
import ai.xianhuang.agent.core.guard.OffScreenGuard
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.SKIPPED_FOR_NEW_MESSAGE
import ai.xianhuang.agent.core.run.waitOrSteer
import ai.xianhuang.agent.core.tool.failCode
import ai.xianhuang.agent.core.capability.Paced
import ai.xianhuang.agent.core.lushu.SwitchGoal

/**
 * 所有改变外部世界的动作唯一的执行入口:[ToolDispatcher.execute] 要一张 [ActionPass],只有这里有。
 * 每个来源都按同一顺序:操作守卫 → 锁屏/被拿走的关卡(写操作)→ 不可逆判定与同意核对(按过关卡之后此刻的屏幕)→
 * 执行 → 守卫核对(失败熔断、画面变化、重读)→ 运行记录。来源之间有意的不同只写在 [OriginPolicy] 里。
 */
class ActionExecutor(
    private val tools: ToolDispatcher,
    private val guards: OperationGuards,
    confirmations: ConfirmationGate?,
    private val gate: suspend () -> Unit,
    val recorder: ActionRecorder,
    /** 不动屏幕的工具的守卫;没有为 null。 */
    private val offScreen: OffScreenGuard? = null,
    /** 读屏一类的步骤也过关卡(装上 [ReadingStep],关卡只在任务被挪走时让它等);宿主的关卡认得 [ReadingStep] 才开。 */
    private val gatesReads: Boolean = false,
    approvals: ApprovalSettings = ApprovalSettings.ASK,
    provenance: RunProvenance = RunProvenance(),
    selfPackage: String? = null,
    autonomous: Boolean = false,
    /** 同一网站、App 里连着做对外动作(发送、提交)时两次之间的间隔(见 [OutwardPacing]);默认不等。 */
    private val pacing: OutwardPacing = OutwardPacing.Off,
    /** 同一平台同类动作(评论、私信、点赞、关注、下单、发布)每天的上限(见 [ActionQuota]);默认不管。 */
    private val quota: ActionQuota = ActionQuota.Off,
    /** 照别人分享的路书做时拨系统开关前先问用户(见 [SettingToggle]);null 不问。 */
    private val settingConfirm: SettingConfirm? = null,
    /**
     * 这次任务用户说过的话(一句一条,越往后越新),判断用户对某个系统开关要开还是要关(见 [settingAlready]);
     * null 不判(评测之外的旧入口、MCP)。
     */
    private val requests: (() -> List<String>)? = null,
    /** 要用的 App 在应用访问里被禁用时问用户开不开权限(见 [BlockedAppConfirm]);null 不问,照旧把禁用交给模型。 */
    private val blockedAppConfirm: BlockedAppConfirm? = null,
    /** 先问用户的卡片(见 [AskFirst]);null 时(评测、旧入口)不弹卡,拦下后要模型先用 ask_user 问。 */
    private val askFirstConfirm: AskFirstConfirm? = null,
    /** 用户选过「以后都允许」的类别。 */
    private val askFirstGrants: AskFirstGrants = AskFirstGrants.NONE,
    /** 应用访问三档:设成「单个任务询问」的 App,本任务第一次要在它里面点、输入时先问一次(ADR 0063);默认都是授权访问。 */
    private val appAccess: ai.xianhuang.agent.core.access.AppAccessPolicy = ai.xianhuang.agent.core.access.AppAccessPolicy.ALLOW,
    /** 解除限制(0.7.1,见 [SafetyUnlocks]);每一步都读,默认全关。 */
    private val unlocks: () -> SafetyUnlocks = { SafetyUnlocks.NONE },
    /** 验证卡(0.7.1.2,见 [VerifyCode]):开着「允许晃儿发送验证码」时,点了获取验证码之后问用户验证码从哪来;null 不弹。 */
    private val codeCard: CodeCard? = null,
    /** 读短信(用户在验证卡上选了读短信、或以后都允许时才用);null 时卡上不给读短信的选项。 */
    private val sms: SmsReader? = null,
    /** 安全中心 › 付款保护的两个开关(0.7.1.2,见 [PaySwitches]);每一步现读,中途改了下一步起生效。 */
    private val paySwitches: () -> PaySwitches = { PaySwitches.DEFAULT },
    /**
     * 开关开着也不免卡:下单、去支付照旧先问。对话里有通知提醒(第三方文字)的任务用,免得别人的话把晃儿推到下单;
     * 开关关着的照样拦,直接扣款的照样先问。
     */
    private val payAlwaysAsk: Boolean = false,
    /**
     * 「单个任务询问」的 App 在本任务里的答复(见 [AppTaskConsent]):主任务和它的子任务共用时由调用方给同一份;
     * null 时这个执行器自己一份(一次运行一份,下次运行重新问)。
     */
    appConsent: AppTaskConsent? = null,
    /** 应用访问中间档在界面上的叫法(档名、询问卡的两个选项,界面语言);拦下时原样写进给模型的说明(见 [AppStepWords])。 */
    private val appStepWords: AppStepWords = AppStepWords.DEFAULT,
    /** 用户接管后交回:交回后改动屏幕的第一步要基于新读的屏(见 [HandbackScreen]);null 不查(没有接管这回事的入口)。 */
    private val handback: HandbackScreen? = null,
) {
    /** 本任务里用户在「单个任务询问」的卡上答过的 App:同意的不再问,不同意的不再问也不做。 */
    private val appConsent: AppTaskConsent = appConsent ?: AppTaskConsent()
    /** 本任务里用户在登录先问卡上允许过的 App(类别 `login:<包名>`):同一 App 的协议、一键登录、授权不再逐个问。 */
    private val loginAllowed = HashSet<String>()
    /**
     * 本任务里用户允许装(或原话明说要装)的 App(类别 `install_app:<App 名>`):同一个 App 的后续安装步骤(系统框 → 商店 → 安装器)不再逐个问。
     * 读不出名字的不进这里,每次都问。
     */
    private val installAllowed = HashSet<String>()
    /** 本任务里用户在在跑计时先问卡上允许过的时钟 App(类别 `running_timer:<包名>`):同一 App 里接着点不再逐个问。 */
    private val timerAllowed = HashSet<String>()
    /** 用户原话明说要装、却读不出装的是哪个 App 的那一下已经放行过(只放行头一次)。 */
    private var installUnnamedPassed = false
    /** 不是手机上发起的运行(渠道、定时、MCP):解除限制不生效。 */
    private val remote = !provenance.origin.byUser
    /**
     * 本任务里用户允许过、但那一下没派发出去的类别(见 [landed]):紧接着的这一次放行后作废,不再弹同一张卡。
     */
    private val askFirstOnce = HashSet<String>()
    /**
     * 这一轮用户在删日程(plan_add delete)的先问卡上点过允许时,卡上列出的那几条的 id。
     * 之后要删的 id 全在里面才不再问(一句话删几条、模型却分开调);有一条不在就照常先问(见 [askFirstRefusal])。
     */
    private val agreedDeleteIds = HashSet<String>()
    /** 本任务里用户选了「不允许」的类别:不再问,一律不做。 */
    private val askFirstDenied = HashSet<String>()
    /** 本任务里被拒的付款、开关、权限:换用深链、shell 再触发也拒(F5 B1,见 [RefusedRoutes])。 */
    private val refusedRoutes = RefusedRoutes()

    /** 本任务的电话账本(0.7.3.5 F-07,见 [CallLedger]):拨出过哪些号码、各几次。 */
    private val calls: CallLedger get() = tools.ctx.calls
    /** 再拨同一个号码,用户在卡上选了不允许的:本任务不再问、不再拨。 */
    private val redialDenied = HashSet<String>()
    /** 再拨的卡没人答时用户答过几次话:用户再答过话才再问一次(不一下一张卡)。 */
    private val redialUnanswered = HashMap<String, Int>()
    /** 过了电话守卫、正要派发的这一下(见 [callRefusal]、[callAfter]);不是电话相关的点按为 null。 */
    private var pendingCall: CallPress? = null

    /**
     * 正要派发的一下点按和电话的关系:[key] 点的是拨出键(或用户同意再拨的那一行),[number] 要拨的号码(读不到为 null);
     * 不是拨出键、只是在拨号 / 通话记录页面上的点按时 [key] 为 false,做完看一眼系统有没有多出呼出。
     * [stateBefore] 点之前系统的通话状态,[wanted] 用户原话里的号码。[row]:点的是过了电话守卫的那一行([DialRow]),
     * 头一次点时 [key] 为 false:系统读到拨出了才记,读不到系统状态时按派发过算。
     */
    private class CallPress(
        val key: Boolean, val number: String?, val startedAt: Long, val stateBefore: Int?, val wanted: Set<String>, val row: Boolean = false,
    )

    /** 付款保护拦下的那一层此刻是否仍关着(用户在安全中心打开后不再按旧拒绝拦)。 */
    private fun payStillStopped(code: String): Boolean = when (code) {
        Refusals.PAY_SWITCH_ORDER -> paySwitches().stop(PayStep.Order) != null
        Refusals.PAY_SWITCH_PAY -> paySwitches().stop(PayStep.PayEntry) != null
        else -> true
    }
    /**
     * 本任务里用户允许过、可晃儿那一下没落到系统授权框上的权限类别(0.7.2.0 PLD110):不再弹卡、不再点,交给用户亲手点。
     * 见 [PermissionLanding]。
     */
    private val permissionNotLanded = HashSet<String>()
    /** 这一步刚经先问(或以后都允许、解除限制)放行的是系统授权框上的允许:派发后核对它落没落到框上。 */
    private var pendingGrant: AskFirst.Hit? = null
    /** 允许没派发出去、已经带到下一下的类别:再没派发出去就交用户,不再问。 */
    private val grantCarried = HashSet<String>()
    /** 卡片上没答(或没有卡片)的类别 → 那时用户答过几次话。 */
    private val askFirstAsked = HashMap<String, Int>()
    /** 这一步刚经先问卡同意的是系统开关:路书的拨开关卡不再问一遍。 */
    private var askedToggle = false
    /** 这一步刚经付款先问卡同意(XIAN-438):付款边界放行这一次派发,派发后作废。 */
    private var paymentApproved = false
    /** 付款先问判的那一屏(付款卡写店名、金额)。 */
    private var lastPayScreen: ScreenSnapshot? = null
    /** 最近一次付款先问命中的那一下属于哪一层(见 [PayStep]);[paymentHit] 写,[paymentAsk] 读。 */
    private var lastPayStep: PayStep = PayStep.Charge
    /**
     * 这一次调用里付款先问认出:点的是确认订单页上只写着付款的按钮(「立即支付」),这一下生成订单(0.7.3.11 P2 / P6,ADR 0079)。
     * 值是按钮上的字;不是这种按钮为 null。每次调用开头清掉,[paymentHit] 写,付款先问和购买承诺读。
     */
    private var formPayButton: String? = null
    /** [formPayButton] 这个按钮在树里自己的那几段字([Landing.own]);和它一起清、一起写。 */
    private var formPayOwn: Set<String> = emptySet()
    /** 再次购买时上一单的规格(XIAN-438)。 */
    private val reorder = ReorderCheck()
    /** 本任务里用户选了不开权限的 App:不再问。 */
    private val blockedDeclined = HashSet<String>()
    /** 卡片上没答的 App → 那时用户答过几次话。 */
    private val blockedUnanswered = HashMap<String, Int>()
    /** 本任务里用户已经同意拨的开关(包名、设置名、拨成开还是关):同一个开关同一方向不再问。 */
    private val settingsAgreed = HashSet<Triple<String, String, Boolean>>()
    /** 卡片上没答的开关 → 那时用户答过几次话。 */
    private val settingsAsked = HashMap<Triple<String, String, Boolean>, Int>()
    private val unattended = provenance.attendance == ai.xianhuang.agent.core.run.Attendance.Unattended
    /** 子任务问不到用户:先问的动作一律不做。 */
    private val child = provenance.origin == ai.xianhuang.agent.core.run.RunOrigin.Child
    /** 超额后用户确认过的平台和动作 → 确认时用户答过几次话:之后再答一次话才算又确认了。 */
    private val quotaAsked = HashMap<Pair<String, SocialKind>, Int>()
    private val decision = ConfirmDecision(tools, confirmations, approvals, recorder = recorder, provenance = provenance, selfPackage = selfPackage, autonomous = autonomous)
    private val purchases = PurchaseCommitGuard()
    /** 这一步刚在付款卡上同意了「这次已经付过一笔,再付一笔」:防重复下单放行这一次。 */
    private var repeatApproved = false

    /** 用户接手自己付了款(交回时看到付款成功):防重复下单按事实记成已付过一笔。 */
    fun notePaid(amount: String?) = purchases.notePaid(amount)

    /**
     * 这次任务有没有下单成了的页面证据(收银台、付款验证页、下单成功页、订单详情页,或用户接手付了款);[screen] 是最后读到的一屏,
     * 也按它结算一次。只点过提交、页面看不出结果的不算(0.7.2.9 7602 B1-a2 美团误报「已经提交」)。
     */
    fun orderPlaced(screen: ScreenSnapshot?): Boolean {
        purchases.settle(screen)
        return purchases.paid() || purchases.confirmed() ||
            screen?.let { PurchaseCommitGuard.stage(it) } == PurchaseCommitGuard.Companion.Stage.Placed
    }

    /** 「这次已经付过一笔」的付款卡命中:金额取已记录的那一笔。 */
    private fun repeatHit(hit: AskFirst.Hit, screen: ScreenSnapshot?): AskFirst.Hit =
        hit.copy(category = AskFirst.PAYMENT_REPEAT, app = hit.app ?: screen?.packageName,
            items = listOfNotNull(purchases.amount()?.let { "已付 $it" }) + hit.items)

    /**
     * 已经真下过一单、这一下又是下单或付款,而付款卡没问到(用户说过要买、常规外卖):单独弹一次确认卡问要不要再付一笔。
     * 同意只放行这一次;不同意、没回答、无人值守(问不到人)都不做。
     */
    private suspend fun repeatAsk(screen: ScreenSnapshot?): Boolean {
        if (unattended || child) { recorder.event(RunEvent.State(recorder.now(), "purchase_repeat", "unattended")); return false }
        val confirm = askFirstConfirm ?: return false
        val hit = repeatHit(AskFirst.Hit(AskFirst.Kind.Payment, AskFirst.PAYMENT_REPEAT, Feedback["purchase_repeat_subject"], app = screen?.packageName), screen)
        val choice = confirm.ask(hit.copy(payCard = PayCard.of(screen, hit, null)))
        recorder.event(RunEvent.State(recorder.now(), "purchase_repeat", choice?.name?.lowercase() ?: "no_answer"))
        val ok = choice == AskFirstChoice.Once || choice == AskFirstChoice.Always
        if (ok) tools.ctx.orderFacts += ai.xianhuang.agent.core.order.OrderCardCheck.APPROVED
        return ok
    }
    private val pass = ActionPass()

    /** 配了确认关卡(付款能经用户同意后做)。 */
    val confirms: Boolean = confirmations != null

    /**
     * 无人值守时查到新费用(I-16):不提交、不付款,任务停在这一步;值是命中的费用字样。问得到人时为 null(交给模型去问)。
     */
    var feeStop: String? = null
        private set

    /** 不动屏幕的工具的守卫叫停的结论;没叫停为 null。 */
    val offScreenStop: GuardVerdict? get() = offScreen?.stop

    suspend fun run(call: Part.ToolCall, origin: Origin, followUp: FollowUp = FollowUp.NONE): ActionOutcome =
        run(call, origin, followUp, reads = null)

    /** [reads]:页面脚本一次调用里的读单独计数的范围(来源要求隔离时);那里的动作仍按任务计。 */
    private suspend fun run(call: Part.ToolCall, origin: Origin, followUp: FollowUp, reads: GuardScope?): ActionOutcome =
        withContext(StepTimer(gate = true)) { gated(call, origin, followUp, reads) }

    private suspend fun gated(call: Part.ToolCall, origin: Origin, followUp: FollowUp, reads: GuardScope?): ActionOutcome {
        val args = parseArgs(call.argsJson)
        // 不动屏幕的工具(沙箱一类):不进屏幕守卫,由各自的守卫另管
        val offScreen = tools.offScreen(call.name)
        val verb = tools.verb(call.name)
        // 用了另一块屏的编号的:不判不做、不记成在操作哪块屏,直接交给分发器说明该用哪个工具
        if (tools.misaimed(call.name, args) != null) {
            return ran(Step(call, args, origin, emptyList(), writing = false, offScreen, verb, null, followUp, reads))
        }
        // 之后的关卡、判定都按这次调用的那块屏(到这次调用结束)
        tools.aim(call.name, args)
        try {
            return aimed(call, origin, followUp, reads, args, offScreen, verb)
        } catch (e: ai.xianhuang.agent.core.access.AppAccessDenied) {
            val answer = blockedAppAnswer(e)
            // 用户刚在卡片上开启了权限,这一步是打开那个 App:当场照做一次,
            // 不让模型再调一次(0.6.14 OPPO A3x 复测 blk2:多出一条 executed:false 的 launch)
            if (answer != null && BlockedAppRefusals.redoesAfterAllow(answer, verb)) {
                try {
                    return aimed(call, origin, followUp, reads, args, offScreen, verb)
                } catch (_: ai.xianhuang.agent.core.access.AppAccessDenied) {
                    // 放行没生效(名单又被改回去):照旧把「已放行、请重做」交给模型
                }
            }
            val content = answer ?: buildJsonObject {
                put("ok", false); put("error", e.code); put("message", e.message); put("retryable", false)
                e.packageName?.let { put("package", it) }
            }
            val code = content["error"]?.let { (it as JsonPrimitive).content } ?: e.code
            // 单步:作为这次工具调用的结果交给模型,让它换路线或向用户说明;批和脚本按 Refused 自己处理
            if (origin.policy.recordsRefusal) followUp.refused(content)
            recorder.result(origin.step, call.name, verb, content, content, null, null, 0, origin.policy.source, call.id)
            return ActionOutcome.Refused(code, content, emptyList())
        } finally {
            // 成功与否由分发器记;这里只结束这一层
            tools.release(false)
        }
    }

    /**
     * 这一步因 App 在应用访问里被禁用而被挡下:弹卡片问用户开不开权限(见 [BlockedAppConfirm])。
     * 用户选不开后本任务里不再问这个 App;没回答的,等用户再答过话才会再问。不问(没配卡片、认不出包名)时为 null,照原样交给模型。
     */
    private suspend fun blockedAppAnswer(e: ai.xianhuang.agent.core.access.AppAccessDenied): JsonObject? {
        val confirm = blockedAppConfirm ?: return null
        val notYet = e.code == ai.xianhuang.agent.core.access.AppAccessDenied.NOT_ALLOWED
        val pkg = e.packageName?.takeIf { (e.code == "app_blocked" || notYet) && it.isNotBlank() } ?: return null
        if (pkg in blockedDeclined) return BlockedAppRefusals.content(BlockedAppRefusals.DECLINED, pkg)
        blockedUnanswered[pkg]?.let { at -> if (tools.userAnswers <= at) return BlockedAppRefusals.content(BlockedAppRefusals.UNANSWERED, pkg) }
        val allowed = confirm.ask(pkg, notYet)
        recorder.event(RunEvent.State(recorder.now(), "app_access_confirm", "$pkg ${allowed ?: "no_answer"}"))
        return when (allowed) {
            true -> { blockedUnanswered -= pkg; BlockedAppRefusals.content(BlockedAppRefusals.ALLOWED, pkg) }
            false -> { blockedDeclined += pkg; BlockedAppRefusals.content(BlockedAppRefusals.DECLINED, pkg) }
            null -> {
                val steered = kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.SteerSignal]?.pending?.value == true
                if (!steered) blockedUnanswered[pkg] = tools.userAnswers
                BlockedAppRefusals.content(BlockedAppRefusals.UNANSWERED, pkg)
            }
        }
    }

    private suspend fun aimed(
        given: Part.ToolCall, origin: Origin, followUp: FollowUp, reads: GuardScope?, givenArgs: JsonObject, offScreen: Boolean, verb: Verb?,
    ): ActionOutcome {
        // 按描述指的目标先换成此刻那一屏里的编号:之后的判定、审批、执行和按编号的完全一样;找不到或不唯一就不做
        var call = given
        var args = givenArgs
        var note: JsonObject? = null
        tools.interfaces.checkAppAccess(tools.declared(call.name))
        // 同一个目标给了两种指法(描述和编号、编号和坐标……):认得出是同一个就去掉多余那份照做,结果里列出没用的参数(C8)
        val reconciled = tools.interfaces.reconcile(tools.declared(call.name), args)
        if (reconciled != null) {
            args = reconciled.args; call = call.copy(argsJson = args.toString())
            note = JsonObject(mapOf(ArgReconcile.IGNORED to JsonArray(reconciled.ignored.map(::JsonPrimitive))))
            recorder.event(RunEvent.State(recorder.now(), ArgReconcile.EVENT, "${call.name} ${reconciled.kind}"))
        }
        when (val d = tools.interfaces.described(tools.declared(call.name), args, reconciled?.within)) {
            is Described.Failed -> return ran(Step(call, args, origin, emptyList(), writing = false, offScreen, verb, null, followUp, reads, preset = d.result))
            is Described.Resolved -> { args = d.args; call = call.copy(argsJson = d.args.toString()); note = JsonObject((note ?: JsonObject(emptyMap())) + (d.note ?: JsonObject(emptyMap()))).takeIf { it.isNotEmpty() } }
            null -> Unit
        }
        val policy = origin.policy
        val readScope = reads?.takeIf { verb in PAGE_READ_VERBS }
        val before = when {
            offScreen -> emptyList()
            readScope != null -> guards.beforeAction(call.name, args, verb in DIAGNOSTIC_VERBS, readScope)
            else -> guards.beforeAction(call.name, args, verb in DIAGNOSTIC_VERBS)
        }
        if (guards.stop != null) return refuse("guard_stopped", origin, before)
        if (policy.stopOnGuardWarning && before.isNotEmpty()) return refuse("guard_warning", origin, before)
        val writing = tools.writesScreen(call.name)
        val reading = !writing && gatesReads && !offScreen && verb in GATED_READS
        if ((writing || reading) && !policy.gatedByCaller) {
            try {
                if (writing) gate() else kotlinx.coroutines.withContext(ReadingStep.ON) { gate() }
            } catch (e: ai.xianhuang.agent.core.gate.TargetAppRestoreFailed) {
                // 目标 App 挪不回晃儿的屏:这一步不执行,把原因交给模型,不计入失败熔断(Mika #840)
                val failure = ToolExecution(buildJsonObject {
                    put("ok", false); put("error", ai.xianhuang.agent.core.gate.TargetAppRestoreFailed.CODE); put("message", e.message)
                    put("package", e.packageName); put("executed", false); put("recoverable", true); put("counts_as_failure", false)
                })
                return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = failure))
            }
        }
        // 用户接管后刚交回(R9):这一步按的还是交回前那一屏、屏上已经不是那样了,就不做,交给模型先读屏
        if (writing && !offScreen && !tools.composite(call.name)) handbackChanged(call, args, origin, before, followUp)?.let { return it }
        // 落在没名字的大块区域、手头没有屏上文字、这一步又可能花钱:先现读一次屏上文字,后面的判定才认得出点的是什么(0.7.3.11 N4)
        if (writing && !offScreen && !tools.composite(call.name)) readBlankLanding(call, args, verb)
        // 没有可用的同意就不执行,也不计入失败熔断
        val d = decision.judge(call.name, args, origin)
        when (d) {
            is Decision.Required -> return blocked(call, args, origin, before, d.hit, null, followUp, d.covered)
            is Decision.Mismatch -> return blocked(call, args, origin, before, d.hit, d.reason, followUp)
            is Decision.Denied -> return approvalUnavailable(call, args, origin, before, d.hit, followUp)
            Decision.Unresolved -> return refuse("target_unresolved", origin, before)
            Decision.OwnApp -> if (!(unlocks().ownApp && !unattended && !child && !remote)) return ownApp(call, args, origin, before, followUp)
            // 免密 / 先用后付(点了就扣钱):先走付款先问(XIAN-438),用户这一次同意了才派发;别的付款边界(验密页、拉起微信支付)照旧交本人
            is Decision.PaymentAuth -> if (!d.matched.startsWith(PurchaseDispatchBoundary.DEFERRED)) return paymentAuth(call, args, origin, before, d.matched, followUp)
            is Decision.CaptchaHandback -> return captchaHandback(call, args, origin, before, d.matched, followUp)
            is Decision.NewFee -> return newFee(call, args, origin, before, d.matched, followUp)
            is Decision.Covered -> return covered(call, args, origin, before, d.covered, followUp)
            is Decision.LookOnly -> return lookOnly(call, args, origin, before, d.matched, followUp)
            is Decision.ReadOnlySwitch -> return readOnlySwitch(call, args, origin, before, d.matched, followUp)
            is Decision.PurchaseBanned -> { ai.xianhuang.agent.core.rules.Rules.hit("purchase.ban"); return purchaseBanned(call, args, origin, before, d.matched, followUp) }
            is Decision.NotAsked -> return notAsked(call, args, origin, before, d, followUp)
            else -> Unit
        }
        if (writing) settingAlready(call, args, origin, before, verb, followUp)?.let { return it }
        // 先问用户(ADR 0030):系统权限框的允许、系统开关、删提醒;问过同意了,路书的拨开关卡不再问一遍
        askedToggle = false
        paymentApproved = false
        formPayButton = null
        formPayOwn = emptySet()
        pendingGrant = null
        // 再次购买:每一步都看一眼最近一次读屏,是订单详情就记下上一单的规格(XIAN-438)
        if (!offScreen) reorder.observe(tools.interfaces.snapshotFor(tools.declared(call.name), JsonObject(emptyMap())))
        if (writing || verb in ASK_FIRST_OFFSCREEN) askFirstRefusal(call, args, origin, before, verb, followUp)?.let { return it }
        // 电话守卫(0.7.3.5 F-07):号码对不上不拨、拨不出去不拨、同一号码拨过一次后再拨先问用户
        pendingCall = null
        if (writing && !offScreen) callRefusal(call, args, origin, before, verb, followUp)?.let { return it }
        val callPress = pendingCall
        pendingCall = null
        // 多应用并行(比价 / 同时办)派子任务之前:目标里「单个任务询问」的 App 趁问得到人先问(子任务问不到人,只认这里答过的)
        if (verb == Verb.CompareApps) appTaskAskBeforeChildren(args)
        // 验证卡(0.7.1.2):开着「允许晃儿发送验证码」、有人在手机旁,这一下是点获取验证码
        val codeHit = if (writing && codeCard != null && !unattended && !child && !remote && unlocks().secrets) codeSendHit(call, args, verb) else null
        val codeSentAt = recorder.now()
        // 判定认出是免密 / 先用后付,而付款先问没认出这一下(不是点按一类):照旧交本人,不派发
        if (d is Decision.PaymentAuth && !paymentApproved) return paymentAuth(call, args, origin, before, d.matched, followUp)
        if (writing && !askedToggle) settingRefusal(call, args, origin, before, verb, followUp)?.let { return it }
        val social = decision.social
        if (social != null) quotaRefusal(social, origin, before, call, args, followUp)?.let { return it }
        // 对外动作:和同一网站、App 里的上一次隔开(等的时候任务还能取消,动作还没开始)
        val site = decision.outwardSite
        val paced = site?.let { pacing.waitBefore(it, recorder.now()) }?.takeIf { it > 0 } ?: 0L
        // 等间隔时用户插了话:这次不做,先让模型读那句话。间隔从上一次做完算起,下次再做时余下的照样补上
        if (paced > 0 && waitOrSteer { delay(paced) } == null) {
            return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = failCode(SKIPPED_FOR_NEW_MESSAGE)))
        }
        // 改动屏幕的动作:按这块屏的能力的节奏先停一会儿(App 里见 AppDwell),单步、一批里的每一步都在这里停;
        // 组合动作(脚本)本身不停,里面的每一步经这里各自停。到了屏数上限、停留中用户插了话就不做
        val screenPaced = writing && !offScreen && !tools.composite(call.name)
        val dwelt = if (screenPaced) tools.beforeWrite(call.name, outward = site != null) else Paced.NONE
        dwelt.stop?.let { stop ->
            return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = stop, pacedMs = paced + dwelt.waitMs))
        }
        var purchaseAttempt: PurchaseCommitGuard.Attempt? = null
        if (writing && !offScreen && !tools.composite(call.name) && ClassifiedRisk.changesState(verb)) {
            purchases.observeUser(tools.utterances?.events.orEmpty())
            val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
            val fresh = aim.now()
            val screen = fresh ?: aim.aimed
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.SteerSignal]?.pending?.value == true) {
                return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = failCode(SKIPPED_FOR_NEW_MESSAGE)))
            }
            val target = tools.gateTarget(call.name)
            val hit = ai.xianhuang.agent.core.gate.IrreversibleDetector.classify(target, aim.args, aim.aimed, fresh, aim.visibleText)
            cityConflictRefusal(call, args, origin, before, followUp, hit, screen)?.let { return it }
            if (PurchaseCommitGuard.kind(hit, screen) != null) {
                budgetRefusal(call, args, origin, before, followUp, screen)?.let { return it }
            }
            // 用户在付款先问卡上同意了这一下(XIAN-438):付款边界不再交回,照用户的同意派发一次
            if (ClassifiedRisk.changesState(verb) && !paymentApproved) {
                val landingOn = screen?.let { ClassifiedRisk.target(verb, aim.args, it) }
                PurchaseDispatchBoundary.blocks(hit, landingOn, screen, verb, Landing.text(landingOn, screen, Landing.point(verb, aim.args, landingOn), aim.visibleText))?.let { matched ->
                    return paymentAuth(call, args, origin, before, matched, followUp)
                }
            }
            // 确认订单页上只写着付款的按钮(「立即支付」)生成订单:按提交记,之后同一单的去支付、收银台确认才接得上(ADR 0079)
            val formButton = formPayButton
            val kind = PurchaseCommitGuard.kind(hit, screen).let { if (it == PurchaseCommitGuard.Kind.Pay && formButton != null) PurchaseCommitGuard.Kind.Submit else it }
            if (kind != null) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.SteerSignal]?.pending?.value == true) {
                    return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = failCode(SKIPPED_FOR_NEW_MESSAGE)))
                }
                purchases.observeUser(tools.utterances?.events.orEmpty())
                // 上一次占名额的点击之后页面还停在下单前(确认订单页、规格面板):那一下没下单,先退回名额(0.7.1.2 问题 4)
                // 树残缺、光看节点判不出阶段的(0.7.2.0 13R 淘宝闪购确认订单页只有「返回」「更多」),再读此刻屏上文字判一次
                val ocr = if (purchases.unsettled() && screen != null && PurchaseCommitGuard.stage(screen) == null)
                    aim.textNow(screen) ?: aim.visibleText.takeIf { screen === aim.aimed }?.map { it.text }.orEmpty()
                else emptyList()
                purchases.settle(screen, ocr)
                val amount = CheckoutEvidence.from(screen).amount
                // 提交订单之后同一单在收银台上付款,不算再下一单(只放一次);
                // 提交后停在这一单的待付款页、点「去支付」进收银台,也是同一单的付款入口(只放一次,0.7.3.10 推进到付款)。
                // 这里只管算不算第二单:点不点由前面的付款保护开关、免密先问定
                if (kind != PurchaseCommitGuard.Kind.Submit && purchases.placed(screen)) purchaseAttempt = purchases.payAtCashier(screen)
                    ?: if (kind == PurchaseCommitGuard.Kind.Pay) purchases.payEntryAfterSubmit(screen) else null
                tools.ctx.declaredOrders?.let(purchases::declareOrders)
                purchaseAttempt = purchaseAttempt ?: run {
                    // 只有已经确认真付过款，才问“再付一笔”；仅下单或到收银台仍由承诺守卫拦住，不冒充已付款。
                    if (purchases.paid() && kind != PurchaseCommitGuard.Kind.Confirm && (repeatApproved || repeatAsk(screen))) purchases.grantExtra()
                    purchases.reserve(kind, amount, formButton = formButton, own = formPayOwn,
                        atCashier = screen != null && PurchaseDispatchBoundary.cashier(screen, ignore = PurchaseCommitGuard.ownWords(formButton, formPayOwn)) != null)
                }
                repeatApproved = false
                // U-11:声明的单数和实际占的单数记进运行记录
                purchases.orderCounts().let { (declared, placed) -> recorder.event(RunEvent.State(recorder.now(), "purchase_orders", "declared=$declared placed=$placed ${if (purchaseAttempt == null) "refused" else "allowed"}")) }
                if (purchaseAttempt == null) {
                    // 只有按页面确认过真下了单才说「已下单」;判不出的照样拦,但只说上一步可能已提交(13R B1)
                    val content = Refusals.purchaseCommitted(purchases.amount(), unattended || child, confirmed = purchases.confirmed())
                    if (origin.policy.recordsRefusal) followUp.refused(content)
                    recorder.result(origin.step, call.name, verb, content, content, null, null, 0, origin.policy.source, call.id)
                    return ActionOutcome.Refused(Refusals.PURCHASE_COMMITTED, content, before)
                }
            }
        }
        if (writing) {
            val landed = landing(call, args, verb)
            guards.noteAction(landed, adjustZone(args, verb, landed))
            decision.noteWrite(call.name)
        }
        val step = Step(call, args, origin, before, writing, offScreen, verb, (d as? Decision.Traced)?.detail, followUp, reads, note = note,
            pacedMs = paced + dwelt.waitMs, idleScrolls = dwelt.idleScrolls, outward = site != null, grant = pendingGrant)
        pendingGrant = null
        // 动作一旦开始就做完并记下:脚本超时、任务取消都不能把它掐在半中间、漏掉记录
        // 对外动作告诉这块屏的能力(网页的页数上限只管浏览,见 PageDwell)
        site?.let(tools::outwardStart)
        var done = false
        val dispatchBoundary = FinalDispatchBoundary.capture(kotlin.coroutines.coroutineContext)
        // 付款先问同意了的这一下:界面一侧派发前的付款边界([PaymentApproved])也放行这一次
        val approval = if (paymentApproved) PaymentApproved() else kotlin.coroutines.EmptyCoroutineContext
        paymentApproved = false
        // 写操作账本(F3/E B2):判定认出的不可逆种类、判定用的那一屏和动作前证据账本的位置,执行后据此记一笔
        // 下单守卫认出这一下是下单、提交,判定却没认出种类的(自主执行只按模型那一屏判):按下单记
        val irrev = decision.irreversible?.takeIf { IrreversibleEffect.kindOf(it) != null || purchaseAttempt == null }
            ?: purchaseAttempt?.let { Irreversible(IrrevAction.order, "") }
        val effectMark = tools.ledgerMark()
        val screenAct = writing && !offScreen && !tools.composite(call.name)
        val effectAim = if (screenAct && IrreversibleEffect.kindOf(irrev) != null) tools.interfaces.actionTarget(tools.declared(call.name), args) else null
        // 这一下是购买、结算、下单、付款一类(含只换页的入口):记下在哪个 App 里走着购买流程,见 readBlankLanding
        if (irrev?.action == IrrevAction.order || irrev?.action == IrrevAction.pay) effectAim?.aimed?.packageName?.let { purchaseFlowApp = it }
        val effectSubject = if (effectAim != null) tools.subject(call.name, args) else null
        // 桌面上的长按(之后删的就是它)和桌面上的删除(对象是刚长按的那一样,按位置核对删没删掉),见 [launcherAfter]
        val pressAt = if (screenAct && verb == Verb.PhoneGesture) gesturePress(args) else null
        val holdAim = if (screenAct && ((verb == Verb.Tap && args["holdMs"] != null) || pressAt != null))
            effectAim ?: tools.interfaces.actionTarget(tools.declared(call.name), args) else null
        val held = tools.ctx.launcherHeld?.takeIf { h ->
            irrev?.action == IrrevAction.delete && tools.ctx.currentStep - h.step in 0..LauncherItem.STEPS &&
                effectAim?.aimed?.let { it.launcher && it.packageName == h.app } == true
        }
        // 本任务点的「关注」按钮(S2):派发后看关注上了没有,关注上了记下,之后允许晃儿自己撤回
        val followTap = if (screenAct && verb == Verb.Tap) followTarget(call, args) else null
        val undoneFollow = decision.selfFollowUndo
        try {
            val dispatched = withContext(dispatchBoundary + approval) {
                if (policy.actionCapMs == null) ran(step) else withContext(NonCancellable) { ran(step) }
            }
            val effect = (dispatched as? ActionOutcome.Ran)?.takeIf { screenAct }?.let { r ->
                IrreversibleEffect.note(tools, tools.ctx.currentStep, call.id, call.name, verb, args, irrev,
                    effectAim?.aimed, effectAim?.args, effectMark, r.exec, effectSubject, held)
            }
            if (screenAct && dispatched is ActionOutcome.Ran) launcherAfter(call, verb, dispatched.exec, holdAim, held.takeIf { effect == "delete" }, effectAim, pressAt)
            // 验证码发出去了:问用户验证码从哪来(验证卡),拿到的码附进这次点击的结果
            val coded = if (codeHit != null && dispatched is ActionOutcome.Ran && !StatusRead.isError(dispatched.exec.content))
                withVerifyCode(dispatched, codeHit, codeSentAt) else dispatched
            // 电话守卫:这一下派发了就记进电话账本,按系统的通话状态、通话记录核实,把「拨出过」写进结果(不看晃儿的屏变没变)
            val outcome = if (callPress != null && coded is ActionOutcome.Ran) callAfter(callPress, coded, call) else coded
            purchaseAttempt?.let { attempt ->
                if (outcome is ActionOutcome.Ran && notSent(outcome.exec)) purchases.notExecuted(attempt)
            }
            if (screenPaced && outcome is ActionOutcome.Ran) tools.afterWrite(call.name, outcome.exec.content)
            val succeeded = outcome is ActionOutcome.Ran && !StatusRead.isError(outcome.exec.content)
            if (purchaseAttempt != null && succeeded) {
                // U-12:下单标记改看账本——记下了下单/提交/付款那一笔、页面也变了才算(施工图 3.7,挂 e.retire_scene_guards;影子档照旧并记差异)
                val placed = IrreversibleEffect.placesOrder(effect, (outcome as ActionOutcome.Ran).exec)
                if (!placed) recorder.event(RunEvent.State(recorder.now(), "order_flag_shadow", "legacy=true ledger=false ${effect ?: "none"}"))
                tools.ctx.orderPlacedOrHandedOff = IrreversibleEffect.orderFlag(tools, placed)
                // 点过下单或付款:收尾前提醒出订单卡看这个事实(0.7.1.2 问题 3)
                tools.ctx.orderFacts += ai.xianhuang.agent.core.order.OrderCardCheck.TAP
            }
            if (site != null && succeeded) {
                done = true
                pacing.noteDone(site, recorder.now())
            }
            // 回车被跳过(enterSkipped:只打了字、没按回车)没发出东西,不计进每日配额(R4-11 m)
            val sent = (outcome as? ActionOutcome.Ran)?.exec?.content?.get("enterSkipped") != JsonPrimitive(true)
            if (social != null && succeeded && sent) quota.done(social.first, social.second)
            if (followTap != null && succeeded) noteFollow(followTap, call, args)
            if (undoneFollow != null && succeeded && outcome is ActionOutcome.Ran) return withSelfFollowNote(outcome)
            return outcome
        } finally {
            site?.let { tools.outwardEnd(it, done) }
        }
    }

    /**
     * 这一下确定没点出去:执行层自己说没派发,或端口在动手前就退回了(编号过期、目标整个被盖住、落在键盘上、屏上没有 App)。
     * 占了的下单名额要还回去(0.7.3.20,农场 13r-tb-2-s3r30a3 第 2 步:编号过期没点上,名额照占)。
     */
    private fun notSent(exec: ToolExecution): Boolean = exec.notDispatched ||
        (!StatusRead.notFailed(exec.content) && exec.content["executed"] != JsonPrimitive(true) &&
            (exec.content["error"] as? JsonPrimitive)?.contentOrNull in BEFORE_TOUCH)

    /** 手势 [args] 是在一个点上按住不动时按下的点(见 [LauncherItem.stillPress]);不是为 null。 */
    private fun gesturePress(args: JsonObject): Pair<Int, Int>? {
        fun int(e: kotlinx.serialization.json.JsonElement?) = (e as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()
        val paths = (args["paths"] as? kotlinx.serialization.json.JsonArray)?.map { path ->
            (path as? kotlinx.serialization.json.JsonArray)?.map { p ->
                val xy = p as? kotlinx.serialization.json.JsonArray ?: return null
                (int(xy.getOrNull(0)) ?: return null) to (int(xy.getOrNull(1)) ?: return null)
            } ?: return null
        } ?: return null
        return LauncherItem.stillPress(paths, (args["durationMs"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong())
    }

    /** 桌面上还没核实删掉的那一样:它是什么、记了哪几笔、怎么读此刻的屏。 */
    private class LauncherRemoval(val held: LauncherItem.Held, val look: suspend () -> ScreenSnapshot?) { val calls = ArrayList<String>() }
    private var launcherRemoval: LauncherRemoval? = null

    /**
     * 桌面上删东西的核实(复验3 vivo_c4b、honor_c4b、13r_c4b_2、vivo_del2:实际删成了,结尾却写「这一步没能确认」)。
     * - 长按([holdAim]):记下按的是桌面上哪一样(见 [LauncherItem.held]);不在桌面上的长按清掉。
     * - 桌面上的删除([removed] 是刚长按的那一样):读此刻的屏,同一页的正常桌面上原来的位置已经没有它,这一样记下的几笔删除记成已确认
     *   (长按菜单的「移除」和紧跟的确认框是同一件事的两笔)。动画没完多读几次;读到的不是那一页(确认框、编辑态)先不下结论,
     *   之后几步每步再看一眼(vivo 删完还在编辑态,返回之后才是正常桌面)。
     * 只读屏、只改账本里这几笔的核实状态,不拦、不改动作。
     */
    private suspend fun launcherAfter(
        call: Part.ToolCall, verb: Verb?, exec: ToolExecution, holdAim: ai.xianhuang.agent.core.uistate.ActionTarget?,
        removed: LauncherItem.Held?, aim: ai.xianhuang.agent.core.uistate.ActionTarget?, pressAt: Pair<Int, Int>? = null,
    ) {
        if (exec.notDispatched || StatusRead.isError(exec.content)) return
        val step = tools.ctx.currentStep
        if (removed != null && aim != null) {
            val p = launcherRemoval?.takeIf { it.held === removed } ?: LauncherRemoval(removed, aim::now).also { launcherRemoval = it }
            p.calls += call.id
        }
        launcherRemoval?.let { p ->
            if (step - p.held.step > LauncherItem.STEPS + 2) launcherRemoval = null
            else {
                val tries = if (removed != null) LAUNCHER_LOOKS else 1
                for (i in 1..tries) {
                    val gone = LauncherItem.gone(p.held, runCatching { p.look() }.getOrNull()) ?: break
                    if (gone) {
                        val n = tools.ctx.effects.goneOnScreen(p.calls, ai.xianhuang.agent.core.agent.EffectEvidence(
                            ai.xianhuang.agent.core.agent.EffectEvidence.SCREEN_AFTER, "桌面上原来的位置已经没有${p.held.label ?: "它"}", null, recorder.now()))
                        recorder.event(RunEvent.State(recorder.now(), "launcher_item_gone", "effects=$n ${p.held.label.orEmpty()}"))
                        launcherRemoval = null
                        if (tools.ctx.launcherHeld === p.held) tools.ctx.launcherHeld = null
                        break
                    }
                    if (i < tries) kotlinx.coroutines.delay(LAUNCHER_LOOK_GAP_MS)
                }
            }
        }
        if (holdAim != null) {
            val s = holdAim.aimed
            val e = if (pressAt != null) null else s?.let { ClassifiedRisk.target(verb, holdAim.args, it) }
            fun num(k: String) = (holdAim.args[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()
            val x = pressAt?.first ?: e?.bounds?.takeIf { it.size == 4 }?.let { (it[0] + it[2]) / 2 } ?: num("x")
            val y = pressAt?.second ?: e?.bounds?.takeIf { it.size == 4 }?.let { (it[1] + it[3]) / 2 } ?: num("y")
            tools.ctx.launcherHeld = if (x != null && y != null) LauncherItem.held(s, x, y, step, e?.name, e?.bounds) else null
        }
    }

    /** 这一下点的是关注按钮(不是选项卡、底栏入口):那个按钮和它所在的那一屏;不是为 null。 */
    private fun followTarget(call: Part.ToolCall, args: JsonObject): Pair<ai.xianhuang.agent.core.uistate.UiElement, ScreenSnapshot>? {
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val screen = aim.aimed ?: return null
        val target = ClassifiedRisk.target(Verb.Tap, aim.args, screen) ?: return null
        return if (SelfFollows.followButton(target, screen)) target to screen else null
    }

    /** 关注按钮点下去了:此刻那一屏看得出关注上了,就记进本任务的关注,运行记录写 [SelfFollows.EVENT];用户没要关注的,这次运行不可学。 */
    private suspend fun noteFollow(tap: Pair<ai.xianhuang.agent.core.uistate.UiElement, ScreenSnapshot>, call: Part.ToolCall, args: JsonObject) {
        val pkg = tap.second.packageName ?: return
        val after = runCatching { tools.interfaces.actionTarget(tools.declared(call.name), args).now() }.getOrNull()
        if (!SelfFollows.followed(tap.first, tap.second, after)) return
        tools.ctx.selfFollows.note(pkg)
        val asked = SelfFollows.asked(tools.utterances?.asked)
        recorder.event(RunEvent.State(recorder.now(), SelfFollows.EVENT, "pkg=$pkg asked=$asked name=${tap.first.name.trim().take(20)}"))
        // 用户没要关注却点出了关注:这次运行不可学(P1 的统一入口,收尾时并进结局)
        if (!asked) tools.ctx.markUnlearnable(SelfFollows.UNLEARNABLE)
    }

    /** 撤回本任务自己点的关注做完了:结果里告诉模型这是撤回它自己点的关注。 */
    private fun withSelfFollowNote(outcome: ActionOutcome.Ran): ActionOutcome.Ran {
        val note = JsonPrimitive(ai.xianhuang.agent.core.prompt.Feedback["self_follow.undone"])
        return outcome.copy(exec = outcome.exec.with(content = JsonObject(outcome.exec.content + ("self_follow" to note))),
            content = JsonObject(outcome.content + ("self_follow" to note)))
    }

    private class Step(
        val call: Part.ToolCall, val args: JsonObject, val origin: Origin, val before: List<GuardVerdict>, val writing: Boolean,
        val offScreen: Boolean, val verb: Verb?, val traced: String?, val followUp: FollowUp, val reads: GuardScope?,
        /** 没交给工具就有的结果(按描述找不到目标)。 */
        val preset: ToolExecution? = null,
        /** 附进结果的说明(按描述对上的是谁)。 */
        val note: JsonObject? = null,
        /** 执行前为对外动作的间隔、这块屏的节奏等了多久;算进这次调用的等待。 */
        val pacedMs: Long = 0,
        /** 执行前的停留里轻轻滚了几下;只进运行记录。 */
        val idleScrolls: Int = 0,
        /** 不可逆判定认出是对外动作(发送、提交);记进这次的活动。 */
        val outward: Boolean = false,
        /** 这一下是用户允许过的系统授权框上的允许:执行后核对落没落到框上(见 [PermissionLanding])。 */
        val grant: AskFirst.Hit? = null,
    )

    private suspend fun ran(s: Step): ActionOutcome {
        val call = s.call
        val policy = s.origin.policy
        val n = s.origin.step
        // 执行之前各道核对现读屏、认字花的时间(见 [StepTimer.gate]):不在这次调用的耗时里,单记
        val gateMs = kotlin.coroutines.coroutineContext[StepTimer]?.takeIf { it.gate }?.let { it.ms(StepTimer.Part.Read) + it.ms(StepTimer.Part.Ocr) } ?: 0
        // 页面脚本里的每个动作经这里回来,同样走完整个入口;脚本里的读只在这一次调用里计数
        val subVerdicts = mutableListOf<GuardVerdict>()
        val sub = if (tools.composite(call.name)) {
            val script = Origin.Script(n)
            val window = if (script.policy.isolatedReads) GuardScope(canStop = false) else null
            SubActions { c ->
                val o = run(c, script, FollowUp.NONE, window)
                subVerdicts += o.before
                if (o is ActionOutcome.Ran) subVerdicts += o.after
                o.execution()
            }
        } else null
        val started = recorder.now()
        // 改状态的动作:记下执行前账本的位置,之后(含这次结果自带的那一屏)有没有重新读过由回答前的核对来看
        val changes = tools.declaredRisk(call.name) != Risk.Read && (s.offScreen || ClassifiedRisk.changesState(s.verb))
        val mark = tools.ledgerMark()
        // 运行过程里写的对象(按钮上的字):执行前按这一屏取,执行后编号、看图找到的点可能已作废
        val subject = tools.subject(call.name, s.args)
        val input = tools.shownInput(call.name, s.args)
        // 这一步里等界面、打字、读屏、截图、认字、动作本身各花了多久(端口往里记;脚本的子步各装各的,不重复算)
        val timer = StepTimer()
        // 结果没有模型看的来源(回放):工具收尾不附读屏、截图(见 LeanStep)
        val ctx = if (policy.lean) timer + ai.xianhuang.agent.core.tool.LeanStep.ON else timer
        val raw = (s.preset ?: offScreen?.exhausted(call.name)?.let { ToolExecution(it) } ?: withContext(ctx) { execute(s, sub) })
            .let { r -> s.note?.let { r.with(content = JsonObject(r.content + it)) } ?: r }
            .let { r -> if (s.pacedMs > 0) r.with(waitMs = r.waitMs + s.pacedMs) else r }
            .let { r -> if (s.idleScrolls > 0) r.with(record = JsonObject(r.record + ("idleScrolls" to JsonPrimitive(s.idleScrolls)))) else r }
        // 报了失败、也没说界面变了的动作什么也没改成:回答前不用为它再读一遍
        val failed = StatusRead.isError(raw.content) && raw.changed != true
        if (changes && s.preset == null && !failed) recorder.noteChange(mark)
        val durationMs = recorder.now() - started
        val resolved = s.followUp.resolve(raw)?.let { r -> s.grant?.let { landed(it, r, call) } ?: r } ?: return ActionOutcome.Cancelled(s.before)
        tools.interfaces.checkAppAccess(tools.declared(call.name), after = true)

        val after = subVerdicts.toMutableList()
        after += if (s.offScreen) offScreen?.result(call.name, s.args, resolved.content).orEmpty() else guards.result(call.name, resolved.content)
        // 动作报回的实际效果先记(没有效果、换了地方),接着的画面就不再按指纹重复记
        (resolved.content["effect"] as? JsonObject)?.takeIf { !s.offScreen }?.let { effect ->
            val kind = (effect["kind"] as? JsonPrimitive)?.content ?: return@let
            val focusOnly = (effect["focusMoved"] as? JsonPrimitive)?.booleanOrNull == true &&
                listOf("added", "removed", "moved", "edited", "toggled").none { it in effect }
            after += guards.effect(kind, (effect["treeBlind"] as? JsonPrimitive)?.booleanOrNull == true, focusOnly)
        }
        val elements = resolved.screenElements ?: resolved.content["elements"] as? JsonArray
        val beforeFrameProgress = guards.progressVersion
        elementsHash(elements)?.let { after += guards.frame("$n:${call.id}", it, ai.xianhuang.agent.core.guard.shapeHash(elements)) }
        if (guards.progressVersion != beforeFrameProgress) after.removeAll { it.code == "no_progress" }
        if (!s.offScreen) {
            if (s.verb in PAGE_READ_VERBS) {
                // 读到画面上次变化以来没读到过的内容(新的一屏、整页换了起点、脚本给出新结果)不算重读
                val fp = elementsHash(elements) ?: resultFingerprint(resolved.content)
                val beforeReadProgress = guards.progressVersion
                after += if (s.reads != null) guards.read(call.name, guards.firstSeen(fp, s.reads), s.reads, fp)
                else guards.read(call.name, guards.firstSeen(fp), fingerprint = fp)
                if (guards.progressVersion != beforeReadProgress) after.removeAll { it.code == "no_progress" }
            } else if (s.writing && resolved.changed != false && StatusRead.executed(resolved.content)) {
                guards.pageChanged()
            }
        }
        val (exec, content) = s.followUp.present(resolved, s.before + after)

        // 画面:模型单步交给调用方按它的顺序存;子步界面变了才当场存;回放不存
        val picture = if (policy.frames == Frames.Caller && s.verb != Verb.ViewPastScreens && !s.offScreen) exec.image ?: exec.frame else null
        val shotId = when (policy.frames) {
            Frames.Caller -> picture?.let { recorder.nextShot() }
            Frames.WhenChanged -> (exec.image ?: exec.frame)?.takeIf { exec.changed != false }?.let(recorder::saveFrame)
            Frames.None -> null
        }
        recorder.result(n, call.name, s.verb, content, exec.record, exec.changed, shotId, durationMs, policy.source, call.id, exec.waitMs,
            timing = StepTiming(
                settleMs = timer.settleMs, typeMs = timer.typeMs, paceMs = exec.waitMs,
                readMs = timer.ms(StepTimer.Part.Read), shotMs = timer.ms(StepTimer.Part.Shot),
                ocrMs = timer.ms(StepTimer.Part.Ocr), gestureMs = timer.ms(StepTimer.Part.Gesture),
                gateMs = gateMs,
            ))
        // 刚打开 App 先等了一等:另记一条好找的状态(等了多久、最后好没好)
        exec.record[ai.xianhuang.agent.core.uistate.LAUNCH_WAIT_RECORD]?.let {
            recorder.event(RunEvent.State(recorder.now(), "launch_wait", RunEvent.clip("${call.name} $it")))
        }
        ActivityRecord.of(tools, call.name, s.args, exec, n, policy.source, call.id, recorder.now(), s.outward, subject, input)?.let(recorder::event)
        if (policy.frames == Frames.WhenChanged && shotId != null) recorder.event(RunEvent.Media(recorder.now(), shotId, n, RunEvent.placeLabel(exec.place)))
        val seen = if (policy.routeTargets) routeTarget(call, s.verb, s.origin, exec) else null
        s.traced?.let {
            if (!resolvedByVisualOrTreeNode(s.verb, s.args, tools.interfaces.lastActionLocated(), tools.interfaces.lastActionSnapshot())) {
                recorder.event(RunEvent.State(recorder.now(), "gate_unresolved", "${call.name} $it"))
            }
        }
        return ActionOutcome.Ran(exec, s.before, after, content, durationMs, shotId.takeIf { picture != null }, picture, seen)
    }

    private suspend fun execute(s: Step, sub: SubActions?): ToolExecution {
        val call = if (s.offScreen && offScreen != null) offScreen.capTimeout(s.call, s.args) else s.call
        val cap = s.origin.policy.actionCapMs ?: return tools.execute(call, pass, s.origin.step, sub)
        // 动作自己有上限
        return withTimeoutOrNull(cap) { tools.execute(call, pass, s.origin.step, sub) } ?: ToolExecution(buildJsonObject {
            put("ok", false); put("error", "action_timeout"); put("message", "the action did not finish within ${cap / 1000} s; read the screen before going on")
        })
    }

    /**
     * 开着回放时记路线要的目标元素和前后锚点(动作后多读一屏,返回它)。
     * 取不到目标、动作却生效了:路线不能缺步,标 incomplete,整条路线不记。
     */
    private suspend fun routeTarget(call: Part.ToolCall, verb: Verb?, origin: Origin, exec: ToolExecution): ScreenSnapshot? {
        if (!tools.captureTargets || tools.index[call.name]?.routable != true) return null
        // 只有端口明确说「不是密码框」才记原文
        val secret = (exec.content["secret"] as? JsonPrimitive)?.booleanOrNull != false
        val parsedArgs = parseArgs(call.argsJson)
        val ui = tools.interfaces
        val beforeSnap = ui.lastActionSnapshot()
        var effective = isEffectiveAction(verb, parsedArgs, exec.content, beforeSnap, after = null)
        val source = origin.policy.source
        val none = Anchors(null, emptyList())
        // 点 find_visually 找到的 @vN:把它找的是什么、屏上的字、视觉模型看到的字并进这一步(路线的视觉说明,见 GateView.Capture.located)
        val args = Redactor.args(verb, withLocated(call.argsJson, ui.lastActionLocated()), secret)
        val captured = ui.lastActionTarget()
        if (captured == null && (verb == Verb.LaunchApp || verb == Verb.OpenLink)) {
            // 打开 App、打开直达链接不靠界面上的目标(常是第一步,还没读过屏):照常记一步,只取动作后的锚点。
            // 0.7.1.2 s45:引擎开局直达的 phone_open_link 以前记成 incomplete,平板 S4/S5 的 B/C 运行 43 次一条路线都没记下
            // (C 组 replaySteps=0 的根因)
            val peeked = if (effective || StatusRead.executed(exec.content)) ui.peek() else null
            if (!effective && peeked != null) effective = isEffectiveAction(verb, parsedArgs, exec.content, beforeSnap, peeked)
            val seen = if (effective) peeked else null
            val toPage = tools.ctx.config.routePages?.match(seen)?.id
            recorder.event(RunEvent.ActionTarget(recorder.now(), origin.step, call.name, args, null, none, seen?.let(ui::anchorsAfter) ?: none, effective,
                callId = call.id, source = source, toPage = toPage))
            return seen
        }
        if (captured == null) {
            if (!effective && StatusRead.executed(exec.content)) {
                val peeked = ui.peek()
                if (peeked != null) effective = isEffectiveAction(verb, parsedArgs, exec.content, beforeSnap, peeked)
            }
            if (effective) recorder.event(RunEvent.ActionTarget(recorder.now(), origin.step, call.name, args, null, none, none, true,
                callId = call.id, source = source, incomplete = true))
            return null
        }
        val peeked = if (effective || StatusRead.executed(exec.content)) ui.peek() else null
        if (!effective && peeked != null) effective = isEffectiveAction(verb, parsedArgs, exec.content, beforeSnap, peeked)
        val seen = if (effective) peeked else null
        val after = seen?.let(ui::anchorsAfter) ?: none
        // 拨了系统设置里的开关:记下哪一个、拨之前和之后的样子(分享前核对最后是不是用户要的那样)
        val setting = if (verb == Verb.Tap) ui.lastActionSnapshot()?.let { before ->
            SettingToggle.find(before, ClassifiedRisk.target(verb, ui.actionTarget(tools.declared(call.name), parseArgs(call.argsJson)).args, before))
        }?.let { hit -> SettingChange(hit.label, hit.packageName, hit.checked, seen?.let { SettingToggle.stateOf(it, hit.label) }) } else null
        // 路书挂到页面卡片上(0.7.1.2):动作前那页是哪张卡、点的是不是卡上的关键控件,动作后到了哪张卡
        val lens = tools.ctx.config.routePages
        val pageBefore = lens?.match(ui.lastActionSnapshot())
        val ctl = pageBefore?.controlOf(ui.lastActionElement())
        val pageAfter = lens?.match(seen)
        // 回放认页(SpeedFlags.pageScore)开着时多记一份动作前那一屏的固定文字;屏是已经读到的那一屏,不多读
        val before = if (tools.ctx.routeFrames) captured.second.copy(frame = PageScore.frame(ui.lastActionSnapshot())) else captured.second
        recorder.event(RunEvent.ActionTarget(recorder.now(), origin.step, call.name, args, captured.first, before, after, effective,
            callId = call.id, protected = ui.lastActionProtected(), source = source, setting = setting,
            page = pageBefore?.id, control = ctl?.name, toPage = pageAfter?.id, controlRisk = ctl?.risk,
            deny = ctl?.deny == true, forbidden = pageBefore?.forbidden == true))
        return seen
    }

    private fun withLocated(argsJson: String, located: JsonObject): String {
        if (located.isEmpty()) return argsJson
        val o = parseArgs(argsJson)
        return JsonObject(o + located.filterKeys { it !in o }).toString()
    }

    /** 作用在 Huanger 自己身上:不做;模型单步照常拿到说明、记进运行记录。 */
    private fun ownApp(call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, followUp: FollowUp): ActionOutcome {
        val content = Refusals.content(Refusals.OWN_APP, origin.policy.refusals, before, null, null)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.OWN_APP, content, before)
    }

    private fun captchaHandback(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, matched: String, followUp: FollowUp,
    ): ActionOutcome {
        val code = Refusals.CAPTCHA_HANDBACK
        val content = Refusals.captchaHandback(matched)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before)
    }

    /** 本任务里点过购买、结算、下单、付款一类按钮的那个 App(最近一个);没有为 null。 */
    private var purchaseFlowApp: String? = null

    /**
     * 0.7.3.11 N4(ADR 0078,补 0075 的遗留):点按落在没名字的大块区域([Landing.blank])上,落点处树里没有字、手头也没有那一屏的屏上文字
     * (那一屏树够用,读屏时没做 OCR),而这一步可能花钱——就现读一次屏上文字,记到那一屏名下。之后付款先问、免密判定、付款边界、禁购
     * 取落点上的字([Landing.text])时就有了;读不到照旧退到判定命中的字和模型给的目标。这里只读,不拦、不问。
     *
     * 「可能花钱」按语境认,三条有一条就算:不可逆判定认出是下单、付款、提交;付款先问按模型说的目标认得出;
     * 或者本任务已经在这个 App 里点过购买、结算一类(正在购买流程里,12-14 淘宝确认订单页想点数量却落在免密支付上就是这种)。
     * 别的落在空白大块上的点按(地图、画布、视频)不读,不拖慢。
     */
    private suspend fun readBlankLanding(call: Part.ToolCall, args: JsonObject, verb: Verb?) {
        if (verb != Verb.Tap && verb != Verb.PhoneGesture && verb != Verb.PhoneDrag) return
        try {
            val tool = tools.declared(call.name)
            val aim = tools.interfaces.actionTarget(tool, args)
            val screen = aim.aimed ?: return
            val target = ClassifiedRisk.target(verb, aim.args, screen)
            if (!Landing.blank(target)) return
            val point = Landing.point(verb, aim.args, target) ?: return
            if (Landing.text(target, screen, point, aim.visibleText) != null) return
            val irrev = ai.xianhuang.agent.core.gate.IrreversibleDetector.classify(tools.gateTarget(call.name), aim.args, screen, screen)
            val said = listOf(aim.seen) + listOf("target", "text", "seen").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
            val why = when {
                irrev?.action == IrrevAction.order || irrev?.action == IrrevAction.pay || irrev?.action == IrrevAction.submit -> irrev.action.name
                PaymentAsk.hit(irrev, target, screen, said) != null -> "said"
                screen.packageName != null && screen.packageName == purchaseFlowApp -> "flow"
                else -> return
            }
            val read = tools.interfaces.readLandingText(tool, screen)
            recorder.event(RunEvent.State(recorder.now(), "landing_text", "$why ${if (read) "read" else "none"}"))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
    }

    private suspend fun paymentAuth(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, matched: String, followUp: FollowUp,
    ): ActionOutcome {
        budgetRefusal(call, args, origin, before, followUp)?.let { return it }
        val code = Refusals.PAYMENT_AUTH
        val content = Refusals.paymentAuth(matched)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before)
    }

    /**
     * 无人值守、此刻在哪个城市拿不准([ToolContext.cityConflict]):下单、预订、付款一类的点按不派发(F5 B9,原来只在 whereabouts.unattended 文案里)。
     * 进结算、选付款方式、商品页「立即购买」入口这类还没成交的照常做(按 [PurchaseCommitGuard.kind] 的口径);有人在看时这里不管(开局已经问过)。
     */
    private fun cityConflictRefusal(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, followUp: FollowUp,
        hit: ai.xianhuang.agent.core.gate.Irreversible?, screen: ScreenSnapshot?,
    ): ActionOutcome? {
        val cities = tools.ctx.cityConflict ?: return null
        if (!unattended || hit == null) return null
        val commits = PurchaseCommitGuard.kind(hit, screen) != null ||
            (hit.action == ai.xianhuang.agent.core.risk.IrrevAction.pay && !PurchaseDispatchBoundary.payMethodOnly(hit.matched))
        // 门禁挂正式规则档位(默认 on;shadow 只记不拦,off 不管)
        if (!ai.xianhuang.agent.core.rules.Rules.fires(ai.xianhuang.agent.core.rules.EffectRules.CITY_CONFLICT, commits)) return null
        recorder.event(RunEvent.State(recorder.now(), Refusals.CITY_CONFLICT, RunEvent.clip(hit.matched)))
        val content = Refusals.cityConflict(cities, hit.matched.trim().take(24))
        if (origin.policy.recordsRefusal) followUp.refused(content)
        recorder.result(origin.step, call.name, tools.verb(call.name), content, content, null, null, 0, origin.policy.source, call.id)
        return ActionOutcome.Refused(Refusals.CITY_CONFLICT, content, before)
    }

    private suspend fun budgetRefusal(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, followUp: FollowUp,
        observed: ScreenSnapshot? = null,
    ): ActionOutcome? {
        val budget = tools.ctx.purchaseBudget
        if (budget.limit == null && !budget.unresolved) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val screen = observed ?: aim.now()
        var evidence = CheckoutEvidence.from(screen)
        // 树里读不到总额(自绘的确认订单页):再看屏上文字里的「实付 / 合计」和被点的按钮上写的金额(0.7.3.11 P3)
        if (evidence.amount == null && budget.limit != null && screen != null) {
            val verb = tools.verb(call.name)
            val target = ClassifiedRisk.target(verb, aim.args, screen)
            val lines = aim.visibleText
            val button = Landing.label(target, Landing.text(target, screen, Landing.point(verb, aim.args, target), lines))
            val texts = lines.map { it.text }.ifEmpty { aim.textNow(screen).orEmpty() }
            evidence = CheckoutEvidence.from(screen, texts, button)
            if (evidence.amount != null) recorder.event(RunEvent.State(recorder.now(), "budget_amount", "from_screen_text"))
        }
        val code = budget.check(evidence.amount, evidence.quantity) ?: return null
        ai.xianhuang.agent.core.rules.Rules.hit("purchase.budget")
        val content = buildJsonObject {
            failCode(code).content.forEach { (key, value) -> put(key, value) }
            put("executed", false); put("counts_as_failure", false)
        }
        if (origin.policy.recordsRefusal) followUp.refused(content)
        recorder.result(origin.step, call.name, tools.verb(call.name), content, content, null, null, 0, origin.policy.source, call.id)
        return ActionOutcome.Refused(code, content, before)
    }

    /**
     * 交回后的第一步(见 [HandbackScreen]):按的是交回之后读的屏、或此刻的屏和它按的那一屏一样,返回 null 照做;
     * 不一样就不做,把「先读屏」交给模型(一批里后面的子步由 BatchRunner 一起停下)。
     */
    private suspend fun handbackChanged(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, followUp: FollowUp,
    ): ActionOutcome? {
        val hb = handback ?: return null
        val since = hb.pendingSince ?: return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val aimed = aim.aimed
        val readAt = aimed?.let { tools.interfaces.readAtMs(it) }
        // 按坐标点(看图找到的点判定时也换成了坐标):按的是模型看到的画面,交回之后截过图、看过图就是新看的屏。
        // 按编号点不算:截图不换编号,交回前读的编号照旧要核对(0.7.3.10 回归 F2:截了图还要再拦两次才放行)
        val lookedAt = if (aim.args["ref"] == null) tools.interfaces.lookedAtMs(tools.declared(call.name)) else null
        val verdict = when {
            readAt != null && readAt > since -> "fresh"
            lookedAt != null && lookedAt > since -> "fresh"
            HandbackScreen.unchanged(aimed, aim.now()) -> "unchanged"
            hb.refuse() -> "changed"
            else -> "gave_up"
        }
        recorder.event(RunEvent.State(recorder.now(), HandbackScreen.STATE, "$verdict ${call.name}"))
        if (verdict != "changed") { hb.settle(); return null }
        val content = Refusals.screenChangedByUser()
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(HandbackScreen.CODE, content, before)
    }

    private fun lookOnly(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, matched: String, followUp: FollowUp,
    ): ActionOutcome {
        val content = Refusals.lookOnly(matched)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.LOOK_ONLY, content, before)
    }

    private fun readOnlySwitch(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, matched: String, followUp: FollowUp,
    ): ActionOutcome {
        val content = Refusals.readOnlySwitch(matched)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.READ_ONLY_SWITCH, content, before)
    }

    private fun purchaseBanned(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, matched: String, followUp: FollowUp,
    ): ActionOutcome {
        val content = Refusals.purchaseBanned(matched, tools.ctx.purchaseBan.source)
        // 记下禁购刚拦了哪一步:模型接着发卡问用户时,不给点了也没用的选项(0.7.3.10 N3)
        tools.ctx.purchaseBan.noteRefused(matched)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.PURCHASE_BANNED, content, before)
    }

    private fun notAsked(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, d: Decision.NotAsked, followUp: FollowUp,
    ): ActionOutcome {
        val content = Refusals.notAsked(d.kind, d.matched, d.why)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.NOT_ASKED, content, before)
    }

    private fun covered(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, c: Covered, followUp: FollowUp,
    ): ActionOutcome {
        val content = Refusals.covered(c)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.TARGET_COVERED, content, before)
    }

    private fun newFee(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, matched: String, followUp: FollowUp,
    ): ActionOutcome {
        val content = Refusals.newFee(matched)
        ai.xianhuang.agent.core.rules.CardReasons.shown(ai.xianhuang.agent.core.rules.CardReasons.FEE)
        if (unattended) {
            feeStop = matched
            recorder.event(RunEvent.State(recorder.now(), "new_fee_stop", matched))
        }
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.NEW_FEE, content, before)
    }

    /**
     * 同类动作超额:要确认时,用户在这之后答过话(ask_user)就算确认了,放行;没答过就不做,让模型先问。
     * 暂停、或这次运行问不到用户(定时任务)时今天不再做。
     */
    private fun quotaRefusal(
        social: Pair<String, SocialKind>, origin: Origin, before: List<GuardVerdict>, call: Part.ToolCall, args: JsonObject, followUp: FollowUp,
    ): ActionOutcome? {
        val (site, kind) = social
        val state = quota.state(site, kind)
        if (state == QuotaState.Ok) return null
        val answers = tools.userAnswers
        if (state == QuotaState.Confirm && !unattended) {
            val asked = quotaAsked[social]
            if (asked != null && answers > asked) return null
            quotaAsked[social] = answers
        }
        val paused = state == QuotaState.Pause || unattended
        val code = if (paused) "action_quota_paused" else "action_quota_confirm"
        val what = kind.wire
        val content = buildJsonObject {
            put("ok", false); put("error", code); put("executed", false); put("app", site); put("action", what)
            put("message", if (paused) "Today's limit for '$what' actions in $site is used up, so Huanger has paused this kind of action there until tomorrow. " +
                "This limit counts this kind of action in this app, so doing the same thing there by another tap path counts too. If the task can be finished without it, go on; otherwise tell the user plainly what was not done; a person who really needs more can apply in Settings > Account."
            else "This would be one more '$what' in $site today than the daily limit. Ask the user with ask_user whether to continue " +
                "(say how many were already done if you know); only after the user agrees, do it again. If the user declines, stop doing it.")
            put("recoverable", !paused); put("counts_as_failure", false)
        }
        recorder.event(RunEvent.State(recorder.now(), code, "$site $what"))
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before)
    }

    /**
     * 设置页上要点的是一个开关(或它那一行),用户的话对这个开关的方向说得明白(「关闭个性化推荐」,认法见 [SwitchGoal.wanted]),
     * 而它此刻已经是那个样子:这一下只会把它拨反,不点,告诉模型如实汇报。方向说不准、只是问问、反着说的效果
     * (「关掉个性化广告」对「限制广告追踪」)都不拦。只看模型单步、一批里的一步和回放;页面脚本、MCP 不管。
     */
    private suspend fun settingAlready(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, verb: Verb?, followUp: FollowUp,
    ): ActionOutcome? {
        val said = requests?.invoke()?.takeIf { it.isNotEmpty() } ?: return null
        if (verb != Verb.Tap || origin is Origin.Script || origin is Origin.McpTool) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val screen = aim.aimed ?: return null
        val hit = SettingToggle.find(screen, ClassifiedRisk.target(verb, aim.args, screen)) ?: return null
        val names = listOf(hit.label, hit.label.lineSequence().first().trim()).filter { it.length >= 2 }.distinct()
        val want = names.firstNotNullOfOrNull { SwitchGoal.wanted(said, it) } ?: return null
        // 模型手上那一屏可能旧了:此刻能读到这个开关就以此刻为准
        val now = aim.now()?.let { SettingToggle.stateOf(it, hit.label) } ?: hit.checked
        if (now != want) return null
        val current = hit.copy(checked = now)
        recorder.event(RunEvent.State(recorder.now(), Refusals.SETTING_ALREADY, "${hit.label} ${if (now) "on" else "off"}"))
        val content = Refusals.settingAlready(current)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, verb, content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.SETTING_ALREADY, content, before)
    }

    /**
     * 照别人分享的路书做、这一下要拨系统设置里的开关:先问用户(同一个开关同一方向一个任务里只问一次)。
     * 不同意、没回答都不拨,作为这次调用的结果交给模型。只看点击;普通 App 里的点击、设置里点进下一页都不问。
     */
    private suspend fun settingRefusal(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, verb: Verb?, followUp: FollowUp,
    ): ActionOutcome? {
        val confirm = settingConfirm?.takeIf { it.active() } ?: return null
        if (verb != Verb.Tap) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val screen = aim.aimed ?: return null
        val hit = SettingToggle.find(screen, ClassifiedRisk.target(verb, aim.args, screen)) ?: return null
        val key = Triple(hit.packageName, hit.label, hit.turnsOn)
        if (key in settingsAgreed) return null
        // 卡片上没答、模型接着用 ask_user 问过(用户答了话)再点:算用户确认过,不再弹一次
        settingsAsked[key]?.let { at -> if (tools.userAnswers > at) { settingsAgreed += key; return null } }
        val agreed = confirm.ask(hit)
        recorder.event(RunEvent.State(recorder.now(), "setting_confirm", "${hit.label} ${if (hit.turnsOn) "on" else "off"} ${agreed ?: "no_answer"}"))
        if (agreed == true) { settingsAgreed += key; return null }
        if (agreed == null) settingsAsked[key] = tools.userAnswers
        val code = if (agreed == false) Refusals.SETTING_DECLINED else Refusals.SETTING_UNCONFIRMED
        val content = Refusals.setting(code, hit)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, verb, content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before)
    }

    /**
     * 先问用户(ADR 0030):这一步是系统权限框上的允许、拨系统开关、改系统设置的命令、删提醒时,
     * 没有「以后都允许」就弹卡问。允许这一次:放行这一下;以后都允许:记下这一类,以后不问;不允许:本任务不做这一类。
     * 问不到人(定时、子任务)不做。返回 null 是放行。
     */
    private suspend fun askFirstRefusal(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, verb: Verb?, followUp: FollowUp,
    ): ActionOutcome? {
        // 被拒后换路(F5 B1):付款、开关、权限被拒后改用深链、shell 再触发,按原拒绝码拒
        // 登录、数据授权、发验证码、单个任务询问的 App 按 App 记:命令注入点按时看最近一次读到的那一屏(不另外截屏)
        val lastScreen = if (refusedRoutes.needsScreen(verb)) tools.interfaces.snapshotFor(tools.declared(call.name), JsonObject(emptyMap())) else null
        refusedRoutes.retry(verb, args, ::payStillStopped, lastScreen)?.let { (code, hit) ->
            recorder.event(RunEvent.State(recorder.now(), "refused_route", "$code ${verb?.name?.lowercase()}"))
            return askFirstRefused(code, hit, call, args, origin, before, verb, followUp)
        }
        // 单个任务询问的 App(ADR 0063)先过这一关:本任务没同意过就不往下走;同意了,这一下本身要不要先问照旧另算
        appTaskRefusal(call, args, origin, before, verb, followUp)?.let { return it }
        val hit = askFirstHit(call, args, verb) ?: return null
        if (hit.kind == AskFirst.Kind.Payment) return paymentAsk(hit, call, args, origin, before, verb, followUp)
        val cat = hit.category
        // 用户允许过、可那一下没落到授权框上(0.7.2.0 PLD110):不再弹同一张卡、不再点,交给用户亲手点
        if (hit.kind == AskFirst.Kind.Permission && cat in permissionNotLanded) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat not_landed"))
            return askFirstRefused(Refusals.PERMISSION_NOT_LANDED, hit, call, args, origin, before, verb, followUp)
        }
        // 解除限制(0.7.1):用户自己开了的那一类不再问;只在手机上有人的运行里算数
        if (!unattended && !child && !remote && unlocks().covers(hit.kind)) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat unlocked"))
            noteGrant(hit, "unlocked")
            return null
        }
        // 允许晃儿智能授权(0.7.2.2,默认开):系统运行时授权框上,App 场景需要的那一项(地图、打车、外卖 → 位置)按最小档放行;
        // 别的权限、明写「始终允许」、系统设置里的权限页、shell 授权照旧先问。只在手机上有人的运行里算数,和解除限制一样
        if (!unattended && !child && !remote && smartGrantAllows(hit)) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat smart"))
            noteGrant(hit, "smart")
            return null
        }
        if (hit.kind == AskFirst.Kind.Login && cat in loginAllowed) return null
        // 登录墙先查密码箱(0729 r2c B3 航旅纵横:没看密码箱就去点「支付宝快捷登录」「同意并登录」,靠先问卡兜住):
        // 密码箱里有存过的条目、本任务这个 App 还没提醒过,先不点、不弹卡,把条目名交给模型用 phone_vault_fill;没有条目照旧先问
        if (hit.kind == AskFirst.Kind.Login) loginVaultFirst(hit)?.let { return askFirstRefused(Refusals.LOGIN_VAULT_FIRST, it, call, args, origin, before, verb, followUp) }
        // 删的是本对话刚建的提醒、日程(这一轮建的,或 [OWN_FRESH_MS] 内本对话建的):撤回自己刚做的事,可撤销,不问
        if (hit.kind == AskFirst.Kind.DeleteReminder && ownFresh(verb, args)) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat own_fresh"))
            return null
        }
        // 以后都允许的开关不再弹先问卡;照别人路书拨开关的那张卡照旧问(路书来自别人,ADR 0030)。
        // 发验证码、登录、数据授权没有以后都允许(单个任务询问的 App 不走到这里,见 [appTaskRefusal];防御性地一并排除)
        val lasting = hit.kind != AskFirst.Kind.SendCode && hit.kind != AskFirst.Kind.AppStep && hit.kind != AskFirst.Kind.Login &&
            hit.kind != AskFirst.Kind.DataGrant && hit.kind != AskFirst.Kind.Call && hit.kind != AskFirst.Kind.InstallApp &&
            hit.kind != AskFirst.Kind.RunningTimer && hit.kind != AskFirst.Kind.UninstallApp
        // 旧版存下的「以后都允许晃儿替我点…权限」(0.7.2.2 起并入智能授权):总开关开着才算数,关掉就一起停
        val oldGrantApplies = hit.kind != AskFirst.Kind.Permission || runCatching { askFirstGrants.smartGrant() }.getOrDefault(false)
        if (lasting && oldGrantApplies && askFirstGrants.granted(cat)) { noteGrant(hit, "always"); return null }
        if (hit.kind == AskFirst.Kind.Toggle) askedToggle = true
        if (cat in askFirstDenied) return askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
        // 装 App(0.7.3.5):用户本任务允许过、或原话明说要装的这个 App 不再问;无人值守、子任务不按原话放行
        if (hit.kind == AskFirst.Kind.InstallApp) {
            if (cat in installAllowed) { recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat allowed_this_task")); return null }
            if (!unattended && !child && installAsked(hit)) { recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat user_asked")); return null }
        }
        // 在跑的计时(0.7.3.8 回归 N3):本任务在卡上允许过这个 App,或看到那个计时之后用户在 ask_user 上答过话(模型问过了),
        // 不再弹卡;放行的这一下记进账本(点过就不算留着原来的)
        if (hit.kind == AskFirst.Kind.RunningTimer) {
            val why = when {
                cat in timerAllowed -> "allowed_this_task"
                hit.app != null && tools.ctx.effects.timerAnswered(hit.app) -> "user_answered"
                else -> null
            }
            if (why != null) {
                recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat $why"))
                tools.ctx.effects.noteTimerTouched(hit.app)
                return null
            }
        }
        if (askFirstOnce.remove(cat)) { noteGrant(hit, "once"); return null }
        // 这一轮用户已在删日程的卡上同意过(一句话删几条、模型却分开调):同一轮接着删日程不再弹第二张卡
        if (hit.kind == AskFirst.Kind.DeleteReminder && verb == Verb.PlanAdd &&
            agendaDeletes(args).let { it.isNotEmpty() && agreedDeleteIds.containsAll(it) }) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat agreed_this_run")); noteGrant(hit, "once"); return null
        }
        if (unattended || child) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat unattended"))
            return askFirstRefused(Refusals.ASK_FIRST_UNAVAILABLE, hit, call, args, origin, before, verb, followUp)
        }
        // 卡片上没答、模型接着用 ask_user 问过(用户答了话)再做:算用户这一次同意了;发验证码同付款,有卡片时不能靠答了别的话放行
        if (lasting || askFirstConfirm == null) {
            askFirstAsked[cat]?.let { at -> if (tools.userAnswers > at) { askFirstAsked -= cat; noteGrant(hit, "once"); return null } }
        }
        val choice = askFirstConfirm?.ask(hit)
        recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat ${choice?.name?.lowercase() ?: "no_answer"}"))
        return when (choice) {
            AskFirstChoice.Once -> {
                if (hit.kind == AskFirst.Kind.Login) loginAllowed += cat
                if (hit.kind == AskFirst.Kind.RunningTimer) { timerAllowed += cat; tools.ctx.effects.noteTimerTouched(hit.app) }
                if (hit.kind == AskFirst.Kind.InstallApp && InstallAsk.nameOf(hit) != null) installAllowed += cat
                if (hit.kind == AskFirst.Kind.DeleteReminder && verb == Verb.PlanAdd)
                    agreedDeleteIds += agendaDeletes(args).filter { tools.ctx.config.agendaStore?.get(it) != null }
                noteGrant(hit, "once"); null
            }
            // 授权框上的第二项是「允许晃儿智能授权」(0.7.2.2,替代原来的「以后都允许晃儿替我点…权限」):把总开关重新打开;
            // 这一下在智能授权范围内就放行,不在(场景不需要、明写始终、设置页)就照开着时的样子再问这一次(只给允许这一次 / 不允许)
            AskFirstChoice.Always -> if (hit.kind == AskFirst.Kind.Permission) {
                runCatching { askFirstGrants.setSmartGrant(true) }
                when {
                    SmartGrant.allows(hit) -> { noteGrant(hit, "smart"); null }
                    // 再问一次只问一回:那张卡上没有这一项,万一又交回来也只算允许这一次
                    smartReasked -> { noteGrant(hit, "once"); null }
                    else -> { smartReasked = true; try { askFirstRefusal(call, args, origin, before, verb, followUp) } finally { smartReasked = false } }
                }
            } else {
                if (lasting) askFirstGrants.grant(cat)
                else if (hit.kind == AskFirst.Kind.Login) loginAllowed += cat
                else if (hit.kind == AskFirst.Kind.InstallApp && InstallAsk.nameOf(hit) != null) installAllowed += cat
                else if (hit.kind == AskFirst.Kind.RunningTimer) { timerAllowed += cat; tools.ctx.effects.noteTimerTouched(hit.app) }
                noteGrant(hit, "always"); null
            }
            AskFirstChoice.Deny -> {
                askFirstDenied += cat
                // 不让动在跑的计时 = 用户留着原来的:之后读到它还在就由读回证明(见 EffectLedger.noteUserAnswer)
                if (hit.kind == AskFirst.Kind.RunningTimer) tools.ctx.effects.noteUserAnswer(tools.ledgerMark(), hit.app)
                askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
            }
            // 确认卡到时没人选(开着「超时按取消」):这一下按取消;超时不算拒绝(U-10),不记进 askFirstDenied,之后同类动作照常再问
            AskFirstChoice.Expired -> {
                askedToggle = false
                askFirstRefused(Refusals.ASK_FIRST_EXPIRED, hit, call, args, origin, before, verb, followUp)
            }
            null -> {
                askedToggle = false
                if (lasting || askFirstConfirm == null) askFirstAsked[cat] = tools.userAnswers
                askFirstRefused(Refusals.ASK_FIRST_UNCONFIRMED, hit, call, args, origin, before, verb, followUp)
            }
        }
    }

    /**
     * 付款先问(XIAN-438,ADR 0043;0.7.1.2 起下单、去支付按付款保护两个开关 [PaySwitches]):
     * 开关关着的那一层一律交用户;开着时有人值守放行;收银台确认、免密 / 先用后付这一下不论开关都先问。
     * 没有「以后都允许」;卡上没答不算同意(不能靠用户随后答了别的话放行),无人值守、子任务一律不做。
     * 用户在下单卡(request_confirmation)上已经同意过这笔订单、金额对得上的,不再问第二遍(规格对不上的再购除外)。
     */
    private suspend fun paymentAsk(
        hit: AskFirst.Hit, call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, verb: Verb?, followUp: FollowUp,
    ): ActionOutcome? {
        // 约车、叫车的呼叫(0.7.2,归「帮你下单」):开关开着时和以前一样直接点(以前不进付款先问),只多了「关着停下」这一条
        if (lastPayStep == PayStep.Order && PayStep.rideCall(hit.subject)) {
            paySwitches().stop(PayStep.Order)?.let { code ->
                recorder.event(RunEvent.State(recorder.now(), "pay_switch", "$code order"))
                return askFirstRefused(code, hit, call, args, origin, before, verb, followUp)
            }
            recorder.event(RunEvent.State(recorder.now(), "pay_switch", "allowed ride order"))
            return null
        }
        if (AskFirst.PAYMENT in askFirstDenied) return askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
        // 付款保护(0.7.1.2):「帮你下单」「推进到付款」关着时这一层不点,停下交用户接管(有人值守、无人值守、子任务、远程发起都一样)
        val step = lastPayStep
        paySwitches().stop(step)?.let { code ->
            recorder.event(RunEvent.State(recorder.now(), "pay_switch", "$code ${step.name.lowercase()}"))
            return askFirstRefused(code, hit, call, args, origin, before, verb, followUp)
        }
        if (unattended || child) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "${hit.category} unattended"))
            return askFirstRefused(Refusals.ASK_FIRST_UNAVAILABLE, hit, call, args, origin, before, verb, followUp)
        }
        // 开关开着、这一下是下单、进收银台或收银台上普通的确认支付:不弹卡,照开关派发(点完到验密页由 PaymentAuth 交本人);
        // 免密 / 先用后付 / 信用付 / 月付(PayStep.Charge)和再付一笔一律往下弹付款卡
        // 只在手机上有人的运行里放行;远程发起(MCP、渠道)、对话里有通知提醒的、经验回放照旧走先问(问不到人就不做),开关只会多拦、不会多放
        if (step != PayStep.Charge && hit.category == AskFirst.PAYMENT && !remote && !payAlwaysAsk && origin != Origin.Replay) {
            recorder.event(RunEvent.State(recorder.now(), "pay_switch", "allowed ${step.name.lowercase()}"))
            // 去支付 / 下单并支付 / 收银台确认要越过派发前的付款按钮边界(验密页仍由 PaymentAuth 拦);
            // 确认订单页上生成订单的「立即支付」归下单开关,按钮上写的是付款,同样要越过
            if (step != PayStep.Order || formPayButton != null) paymentApproved = true
            return null
        }
        // 下单卡同意过这笔订单:下单、进收银台不再问;免密 / 先用后付这类直接扣款的照样弹付款卡
        if (decision.userGranted && hit.category == AskFirst.PAYMENT && step != PayStep.Charge) {
            // 不放开付款边界:收银台、验密页照旧交本人(和下单卡同意前一样)
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "${hit.category} order_confirmed"))
            return null
        }
        val card = payCardHit(hit, step)
        val choice = if (askFirstConfirm == null) null else askFirstConfirm.ask(card)
        recorder.event(RunEvent.State(recorder.now(), "pay_card", "${hit.category} ${choice?.name?.lowercase() ?: "no_answer"}"))
        if (askFirstConfirm != null) ai.xianhuang.agent.core.rules.CardReasons.payCard(step == PayStep.Charge, choice)
        return when (choice) {
            // 付款没有「以后都允许」:卡上不给这个选项,万一传回来也只算这一次
            AskFirstChoice.Once, AskFirstChoice.Always -> {
                paymentApproved = true
                if (hit.category == AskFirst.PAYMENT_REPEAT) repeatApproved = true
                // 付款先问卡上同意了付款:收尾前提醒出订单卡(0.7.1.2 问题 3)
                tools.ctx.orderFacts += ai.xianhuang.agent.core.order.OrderCardCheck.APPROVED
                null
            }
            AskFirstChoice.Deny -> {
                askFirstDenied += AskFirst.PAYMENT
                askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
            }
            // 超时不算拒绝(U-10):这一下不付,之后再到付款照常再问
            AskFirstChoice.Expired -> {
                askFirstRefused(Refusals.ASK_FIRST_EXPIRED, hit, call, args, origin, before, verb, followUp)
            }
            null -> {
                // 没有卡片的入口(评测、旧入口):模型用 ask_user 问过、用户答了话再做才算同意;有卡片时卡上没答不算
                if (askFirstConfirm == null) {
                    askFirstAsked[hit.category]?.let { at -> if (tools.userAnswers > at) { askFirstAsked -= hit.category; paymentApproved = true; return null } }
                    askFirstAsked[hit.category] = tools.userAnswers
                }
                askFirstRefused(Refusals.ASK_FIRST_UNCONFIRMED, hit, call, args, origin, before, verb, followUp)
            }
        }
    }

    /** 付款卡(0.7.2.0):付款先问一律带上 App、店名、商品、金额和支付方式,界面按付款卡画。 */
    private fun payCardHit(hit: AskFirst.Hit, step: PayStep): AskFirst.Hit {
        val screen = lastPayScreen
        val button = ai.xianhuang.agent.core.uistate.UiElement("", "button", hit.subject, 0, 0, emptyList(), null, true, false, false)
        val method = DeferredPay.detect(button, screen) ?: hit.subject.takeIf { step == PayStep.Charge }
        return hit.copy(app = hit.app ?: screen?.packageName, payCard = PayCard.of(screen, hit, method))
    }

    /**
     * 点击落在哪(给守卫比「同一落点连点」):按编号点的换成元素的角色+名字+位置(各次读屏编号不通用),
     * 按坐标点的按 50 取整;不是点击、找不到为 null。
     */
    private suspend fun landing(call: Part.ToolCall, args: JsonObject, verb: Verb?): String? {
        if (verb != Verb.Tap) return null
        val aim = try { tools.interfaces.actionTarget(tools.declared(call.name), args) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        val screen = aim?.aimed
        val el = screen?.let { ClassifiedRisk.target(verb, aim.args, it) }
        if (el != null) return "${screen.packageName}|${el.role}|${el.name.trim()}|${el.bounds}"
        val x = (args["x"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
        val y = (args["y"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
        return "xy|${(x / 50).toInt()}|${(y / 50).toInt()}"
    }

    /**
     * 这一下落在哪一列 / 哪一行(给守卫数「同一个滚轮 / 步进上的小幅调整」,见 OperationGuards.fineAdjust):
     * 点击按落点的横坐标分列(0–999 网格每 [ZONE] 一列);竖着的滑动、滚动按起点分列;横着划的(翻图)和别的动作为 null。
     */
    private fun adjustZone(args: JsonObject, verb: Verb?, landed: String?): String? {
        fun num(k: String) = (args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
        return when (verb) {
            Verb.Tap -> {
                val parts = landed?.split('|') ?: return null
                if (parts.first() == "xy") return parts.getOrNull(1)?.toIntOrNull()?.let { "c${it * 50 / ZONE}" }
                val b = parts.lastOrNull()?.trim('[', ']')?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.size == 4 } ?: return null
                "c${(b[0] + b[2]) / 2 / ZONE}"
            }
            Verb.Swipe -> {
                val sx = num("startX") ?: return null; val sy = num("startY") ?: return null
                val ex = num("endX") ?: return null; val ey = num("endY") ?: return null
                // 横着划的不数:翻图(只有「3/9」在变)是正常浏览
                if (kotlin.math.abs(ey - sy) >= kotlin.math.abs(ex - sx)) "c${sx / ZONE}" else null
            }
            Verb.Scroll -> {
                val dir = (args["direction"] as? JsonPrimitive)?.contentOrNull ?: return null
                if (dir == "up" || dir == "down") "c${(num("x") ?: 500) / ZONE}" else null
            }
            else -> null
        }
    }

    /**
     * 单个任务询问(ADR 0063,取代 0.7.1 的「每一步都确认」):这一下落在设成这一档的 App 里时,本任务没问过就问一次。
     * - 同意:记进 [appConsent],到任务结束这个 App 里不再问(主任务和子任务共用这一份);这一下本身要不要先问
     *   (付款、登录、数据授权、发验证码、电话)照旧由后面的先问关卡另问,同意在这个 App 里操作不替它们点头;
     * - 明确不同意:记下,本任务里这个 App 不再弹卡、也不在它里面点和输入(换深链、shell 进去同样拒,见 [RefusedRoutes]);
     * - 没答、到时没人选、卡片发不出去:这一下不做,不算不同意,下次再到这个 App 里操作照常再问;
     * - 问不到人(无人值守、子任务):主任务里同意过的照做,没同意过的不做。
     * 这一关排在别的先问前面:不同意过的 App 不会再为它里面的登录、付款弹卡。返回 null 是放行。
     */
    private suspend fun appTaskRefusal(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, verb: Verb?, followUp: FollowUp,
    ): ActionOutcome? {
        val hit = appStepHit(call, args, verb) ?: return null
        val pkg = hit.app ?: return null
        val cat = hit.category
        if (appConsent.agreed(pkg)) return null
        if (appConsent.declined(pkg)) return askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
        if (unattended || child) {
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat unattended"))
            return askFirstRefused(Refusals.ASK_FIRST_UNAVAILABLE, hit, call, args, origin, before, verb, followUp)
        }
        // 没有卡片的入口(评测、旧入口)照旧:模型用 ask_user 问过、用户答了话,只放这一下,不记成本任务同意
        if (askFirstConfirm == null) {
            askFirstAsked[cat]?.let { at -> if (tools.userAnswers > at) { askFirstAsked -= cat; return null } }
        }
        val choice = askFirstConfirm?.ask(hit)
        recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat ${choice?.name?.lowercase() ?: "no_answer"}"))
        return when (choice) {
            // 卡上只有同意 / 不同意两项;同意就是管到任务结束(Once、Always 在这里是一回事)
            AskFirstChoice.Once, AskFirstChoice.Always -> { appConsent.agree(pkg); null }
            AskFirstChoice.Deny -> {
                appConsent.decline(pkg)
                askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
            }
            AskFirstChoice.Expired -> askFirstRefused(Refusals.ASK_FIRST_EXPIRED, hit, call, args, origin, before, verb, followUp)
            null -> {
                if (askFirstConfirm == null) askFirstAsked[cat] = tools.userAnswers
                askFirstRefused(Refusals.ASK_FIRST_UNCONFIRMED, hit, call, args, origin, before, verb, followUp)
            }
        }
    }

    /**
     * 多应用并行(`phone_parallel_compare` / `phone_parallel_run`)要派子任务去的 App 里,设成「单个任务询问」、本任务还没答过的,
     * 派出之前各问一次:子任务问不到人,只认主任务里答过的([appConsent] 主任务和子任务共用)。
     * 只收集答复,不拦这次派出:不同意的 App,子任务在它里面照规则不点不输入(交回的是用户没同意);没回答、到时没人选的
     * 不算不同意,也不接着问下一个(人不在,不让几张卡挨个等),那几个 App 子任务里按问不到人处理。
     * 问不到人的运行(无人值守、子任务)和没有卡片的入口不问。
     */
    private suspend fun appTaskAskBeforeChildren(args: JsonObject) {
        if (unattended || child) return
        val confirm = askFirstConfirm ?: return
        val access = appAccess.current()
        if (access.stepConfirm.isEmpty()) return
        val targets = (args["targets"] as? JsonArray).orEmpty()
            .mapNotNull { ((it as? JsonObject)?.get("package") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { p -> p.isNotEmpty() } }.distinct()
        for (pkg in targets) {
            if (access.tier(pkg) != ai.xianhuang.agent.core.access.AppTier.StepConfirm || appConsent.agreed(pkg) || appConsent.declined(pkg)) continue
            val hit = AskFirst.appStep(pkg)
            val choice = confirm.ask(hit)
            recorder.event(RunEvent.State(recorder.now(), "ask_first", "${hit.category} ${choice?.name?.lowercase() ?: "no_answer"} before_children"))
            when (choice) {
                AskFirstChoice.Once, AskFirstChoice.Always -> appConsent.agree(pkg)
                // 和点按时被拒一样记下:本任务里换深链、命令进这个 App 也按不同意拒
                AskFirstChoice.Deny -> { appConsent.decline(pkg); refusedRoutes.record(Refusals.ASK_FIRST_DECLINED, hit) }
                AskFirstChoice.Expired, null -> return
            }
        }
    }

    /**
     * 这一下是不是落在应用访问里设成「单个任务询问」的 App 里:点、输入、清空、按键、上传这类改动才算(读屏、滑动、返回、
     * 打开 App 不算)。名单为空时不读屏、不判。读不出前台是哪个 App 时不按它判(不是这一档管的事,禁止访问的名单另有核对)。
     */
    private suspend fun appStepHit(call: Part.ToolCall, args: JsonObject, verb: Verb?): AskFirst.Hit? {
        val access = appAccess.current()
        if (access.stepConfirm.isEmpty() || !ClassifiedRisk.changesState(verb) || tools.offScreen(call.name)) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val pkg = (aim.now() ?: aim.aimed)?.packageName ?: return null
        return if (access.tier(pkg) == ai.xianhuang.agent.core.access.AppTier.StepConfirm) AskFirst.appStep(pkg) else null
    }

    /** 这一下是点「获取 / 发送验证码」(不管号码是不是用户给的);不是为 null。给验证卡用。 */
    private suspend fun codeSendHit(call: Part.ToolCall, args: JsonObject, verb: Verb?): AskFirst.Hit? {
        if (verb != Verb.Tap && verb != Verb.Interact && verb != Verb.PhoneGesture && verb != Verb.PhoneDrag) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val fresh = aim.now()
        val aimed = aim.aimed
        if (fresh == null && aimed == null) return null
        val targets = askFirstTargets(verb, aim.args, aimed, fresh)
        val said = listOf(aim.seen) + listOf("target", "text", "seen").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        if (targets.isEmpty()) return SendCodeAsk.hit(null, fresh ?: aimed, said, emptyList())
        return targets.firstNotNullOfOrNull { (s, e) -> SendCodeAsk.hit(e, s, said, emptyList()) }
    }

    /**
     * 验证码发出去了:以后都允许读短信时直接读;否则弹验证卡让用户选(填写 / 本次读短信 / 以后都读短信)。
     * 拿到的码附进这次点击的结果(`verification_code`),让模型填进验证码框;拿不到就说明原因,让模型问用户。
     */
    private suspend fun withVerifyCode(outcome: ActionOutcome.Ran, hit: AskFirst.Hit, sentAt: Long): ActionOutcome.Ran {
        val card = codeCard ?: return outcome
        val always = sms != null && askFirstGrants.granted(VerifyCode.SMS_READ)
        val answer = if (always) CodeAnswer.ReadAlways else card.ask(hit, readOffered = sms != null)
        recorder.event(RunEvent.State(recorder.now(), "verify_code", when (answer) {
            is CodeAnswer.Typed -> "typed"; CodeAnswer.ReadOnce -> "read_once"; CodeAnswer.ReadAlways -> if (always) "read_granted" else "read_always"; null -> "no_answer"
        }))
        var code: String? = null
        var error: String? = null
        var source = "none"
        when (answer) {
            is CodeAnswer.Typed -> { code = answer.code; source = "user" }
            CodeAnswer.ReadOnce, CodeAnswer.ReadAlways -> {
                val reader = sms!!
                if (answer == CodeAnswer.ReadAlways && !always) askFirstGrants.grant(VerifyCode.SMS_READ)
                val permitted = reader.granted() || runCatching { reader.request() }.getOrDefault(false)
                if (permitted) runCatching {
                    askFirstGrants.recordSystemGrant(VerifyCode.SMS_APP, VerifyCode.SMS_PERMISSION, AskFirst.GrantScope.Always,
                        if (answer == CodeAnswer.ReadAlways) "always" else "once")
                }
                code = if (permitted) VerifyCode.newest(runCatching { reader.since(sentAt, SMS_WAIT_MS) }.getOrDefault(emptyList()), sentAt) else null
                if (code != null) source = "sms" else error = if (permitted) "sms_code_not_found" else "sms_permission_denied"
            }
            null -> error = "no_answer"
        }
        val note = buildJsonObject {
            put("source", source)
            code?.let { put("code", it) }
            error?.let { put("error", it) }
            put("message", ai.xianhuang.agent.core.prompt.Feedback[if (code != null) "verify_code.got" else "verify_code.missing"])
        }
        val content = JsonObject(outcome.content + ("verification_code" to note))
        val exec = outcome.exec.with(content = JsonObject(outcome.exec.content + ("verification_code" to note)))
        return outcome.copy(exec = exec, content = content)
    }

    /** 先问卡上选了「允许晃儿智能授权」、可这一下不归它管,正在照开着时的样子再问一次。 */
    private var smartReasked = false

    /** 智能授权开着,且这一下是它管的(只有系统运行时授权框上 App 场景需要的那一项,见 [SmartGrant])。 */
    private fun smartGrantAllows(hit: AskFirst.Hit): Boolean =
        hit.kind == AskFirst.Kind.Permission && SmartGrant.allows(hit) && runCatching { askFirstGrants.smartGrant() }.getOrDefault(false)

    /** 晃儿要在系统授权框上点下去了:记一笔给「应用权限」页(哪个应用、什么权限、哪一档、凭什么点)。 */
    private fun noteGrant(hit: AskFirst.Hit, by: String) {
        if (hit.kind != AskFirst.Kind.Permission) return
        // 每条放行授权框上「允许」的路都经这里:派发后核对这一下落没落到框上
        pendingGrant = hit
        val scope = hit.scope ?: return
        runCatching { askFirstGrants.recordSystemGrant(hit.app, hit.subject, scope, by) }
    }

    /**
     * 用户允许过的授权框上的允许点完了:框还在、界面没变(或这一下没派发成),就是没落到框上(0.7.2.0 PLD110:
     * 虚拟屏上注入的点按被系统授权框忽略,结果只是 no_effect,模型换着法再点,同一张卡又弹一次)。
     * 改成明确的失败交给模型:不再点、不再问,交给用户亲手点;本任务里这一类之后的允许一律交用户(见 [permissionNotLanded])。
     */
    private fun landed(hit: AskFirst.Hit, r: ToolExecution, call: Part.ToolCall): ToolExecution {
        val cat = hit.category
        return when (PermissionLanding.of(r.content, r.changed, r.notDispatched)) {
            PermissionLanding.Result.Landed -> { grantCarried -= cat; r }
            // 这一下根本没派发出去(编号过期、投递前核对没过):用户的允许带到紧接着的那一下,不再弹同一张卡;只带一次
            PermissionLanding.Result.NotSent -> {
                if (grantCarried.add(cat)) {
                    askFirstOnce += cat
                    recorder.event(RunEvent.State(recorder.now(), "permission_grant_carried", RunEvent.clip("$cat ${call.name}")))
                    r
                } else notLanded(hit, r, call)
            }
            PermissionLanding.Result.NoEffect -> notLanded(hit, r, call)
        }
    }

    private fun notLanded(hit: AskFirst.Hit, r: ToolExecution, call: Part.ToolCall): ToolExecution {
        permissionNotLanded += hit.category
        askFirstOnce -= hit.category
        recorder.event(RunEvent.State(recorder.now(), "permission_not_landed", RunEvent.clip("${hit.category} ${call.name}")))
        return r.with(content = PermissionLanding.notLanded(r.content, hit))
    }

    /** 这一步要不要先问、问的是哪一类;不用问为 null。 */
    private suspend fun askFirstHit(call: Part.ToolCall, args: JsonObject, verb: Verb?): AskFirst.Hit? {
        // 系统命令和沙箱命令(脚本里连本机 ADB 再 settings put / pm grant 也是绕路):命令文本照同一张表认
        if (verb == Verb.PhoneCommand || verb == Verb.RunCommand) return (args["command"] as? JsonPrimitive)?.content?.let {
            AskFirst.shell(it) ?: InstallAsk.shell(it) ?: CallAsk.command(it)
        }
        AskFirst.deletion(verb, args)?.let { return withItems(it, verb, args) }
        // 拨号盘上按回车 / 通话键就是拨出(0.7.3.5 补验 r4hn N-5):用户没明说要打电话,和点拨出键一样先问
        if (verb == Verb.PressKey) {
            if (!CallNumbers.dialKey((args["key"] as? JsonPrimitive)?.contentOrNull)) return null
            val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
            return CallAsk.key(aim.now() ?: aim.aimed, tools.utterances?.asked)
        }
        if (verb != Verb.Tap && verb != Verb.Interact && verb != Verb.PhoneGesture && verb != Verb.PhoneDrag) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val fresh = aim.now()
        val aimed = aim.aimed
        if (fresh == null && aimed == null) return null
        if ((verb == Verb.PhoneGesture || verb == Verb.PhoneDrag) && listOfNotNull(fresh, aimed).any(AskFirst::isPermissionDialog)) {
            // 多点手势、按住拖动落在授权框上:看不出点的是哪个按钮,按授权问
            return AskFirst.Hit(AskFirst.Kind.Permission,
                "permission:${ai.xianhuang.agent.core.uistate.PermissionDialogs.ANY}", ai.xianhuang.agent.core.uistate.PermissionDialogs.ANY)
        }
        val targets = askFirstTargets(verb, aim.args, aimed, fresh)
        // 下单路上的点击(加购、去结算、提交订单)不在先问之列:付款边界只在收银台交本人(ADR 0039)
        targets.firstNotNullOfOrNull { (s, e) -> AskFirst.permission(s, e) }?.let { return it }
        targets.firstNotNullOfOrNull { (s, e) -> AskFirst.toggle(s, e) }?.let { return it }
        paymentHit(call.name, verb, aim, aimed, fresh, targets)?.let { return it }
        sendCodeHit(aim, aimed, fresh, targets)?.let { return it }
        // 数据授权弹框上的同意先于登录先问:登录允许一次后本任务这个 App 不再问,数据授权每一次都问
        dataGrantHit(aim, aimed, fresh, targets)?.let { return it }
        loginHit(aim, aimed, fresh, targets)?.let { return it }
        callHit(aim, aimed, fresh, targets)?.let { return it }
        // 装 App(0.7.3.5 r2mi-04):系统「安装“X”」框、商店、安装器上的安装 / 更新按钮;先于授权框的盲点兜底(安装器和旧版授权框同一个包)
        installHit(aim, aimed, fresh, targets)?.let { return it }
        runningTimerHit(aim, aimed, fresh, targets)?.let { return it }
        // 系统授权框上认不出点的是哪个按钮(树读不到、编号对不上):不论有没有人值守都按授权先问,
        // 有人值守问用户,无人值守、子任务交还(0.6.18 N1;RC1 rfy98a 有人值守在树读不到的 AOSP 框上连点「使用时允许」没拦)。
        // 旁证(视觉模型看到的字、模型说的目标、落点处的 OCR)认得出是拒绝类才照常点。
        if (targets.isEmpty()) {
            val lines = aim.visibleText
            val dialog = listOfNotNull(fresh, aimed).firstOrNull { AskFirst.isSystemPermissionScreen(it, lines.map { l -> l.text }) } ?: return null
            fun num(k: String) = (aim.args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
            val x = num("x"); val y = num("y")
            val under = if (x != null && y != null) AskFirst.ocrAt(lines, x, y)?.text else null
            val said = listOf("seen", "target", "text").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
            if (AskFirst.blind(listOf(aim.seen, under) + said) == AskFirst.Blind.Deny) return null
            return AskFirst.dialogHit(dialog, lines.map { it.text }, pressed = under)
        }
        return null
    }

    /**
     * 在跑的计时先问(0.7.3.8 回归 N3,honor_row9-s5_r3):本任务用 phone_set_timer 交给了这个 App 计时,这一屏上又有不是本任务设的
     * 计时在跑([ai.xianhuang.agent.core.agent.EffectLedger.foreignTimer]):点这一页上的东西先问,不论按钮写的是什么(重置、暂停、
     * 换个图标都一样,拿不准就问)。导航栏换页不问:落点和一个选中项在同一排、那一项不高(底栏、顶栏的分页)。
     */
    private fun runningTimerHit(
        aim: ai.xianhuang.agent.core.uistate.ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): AskFirst.Hit? {
        val s = fresh ?: aimed ?: return null
        val pkg = s.packageName?.takeIf { s.web == null } ?: return null
        val text = (s.elements.map { it.name } + aim.visibleText.map { it.text }).joinToString("\n")
        val left = tools.ctx.effects.foreignTimer(pkg, text) ?: return null
        if (targets.any { (screen, e) -> navigationTab(screen, e) }) return null
        val shown = "%02d:%02d:%02d".format(left / 3600, left % 3600 / 60, left % 60)
        return AskFirst.Hit(AskFirst.Kind.RunningTimer, AskFirst.RUNNING_TIMER + pkg, "在跑的计时(还剩 $shown)", app = pkg, items = listOf(shown))
    }

    /** [t] 落在导航栏上:和一个选中的、不高的元素在同一排(分页栏的当前项)。 */
    private fun navigationTab(s: ScreenSnapshot, t: UiElement): Boolean {
        val y = t.midY ?: return false
        return s.elements.any { e ->
            UiStates.SELECTED in e.states && e.bounds.size == 4 && e.bounds[3] - e.bounds[1] in 1..TAB_MAX_HEIGHT && y in e.bounds[1]..e.bounds[3]
        }
    }

    /**
     * 先问关卡判的落点:按编号点的,编号只在模型那一眼([aimed],snapshotId 对得上)里查,再按它的中心找此刻([fresh])那一点上的元素;
     * 按坐标点的在此刻那一屏(读不到退回模型那一眼)里找。认不出为空。
     * 0.6.18 N1:此前直接拿模型编号去此刻读的端口快照里找(两边编号不通用),AOSP 授权框上「仅在使用中允许」(模型 @e18)找不到,先问没拦住。
     */
    private fun askFirstTargets(verb: Verb?, args: JsonObject, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?): List<Pair<ScreenSnapshot, UiElement>> {
        val ref = (args["ref"] as? JsonPrimitive)?.content
        if (ref != null) {
            val sid = (args["snapshotId"] as? JsonPrimitive)?.content
            val s = aimed?.takeIf { sid == null || it.snapshotId == sid } ?: return emptyList()
            val e = s.elements.firstOrNull { it.ref == ref } ?: return emptyList()
            val now = fresh?.let { f -> AskFirst.at(f, e)?.let { f to it } }
            return listOfNotNull(s to e, now)
        }
        val s = fresh ?: aimed ?: return emptyList()
        return listOfNotNull(ClassifiedRisk.target(verb, args, s)?.let { s to it })
    }

    /**
     * 这一下会扣钱(XIAN-438):提交订单、付款按钮、免密 / 先用后付、收银台上的确认;不是为 null。
     * 用户这次是要再买上一单的,再按 [ReorderCheck] 比规格,对不上或没读到上一单就换成 `payment:reorder` 并把差别写进卡里。
     */
    private fun paymentHit(
        tool: String, verb: Verb?, aim: ai.xianhuang.agent.core.uistate.ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): AskFirst.Hit? {
        if (verb != Verb.Tap && verb != Verb.Interact && verb != Verb.PhoneGesture && verb != Verb.PhoneDrag) return null
        val screen = fresh ?: aimed
        val target = targets.lastOrNull()?.second ?: screen?.let { ClassifiedRisk.target(verb, aim.args, it) }
        val gate = tools.gateTarget(tool)
        val irrev = ai.xianhuang.agent.core.gate.IrreversibleDetector.classify(gate, aim.args, aimed, fresh, aim.visibleText)
        val said = listOf(aim.seen) + listOf("target", "text", "seen").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        // 落点元素没名字或是整块容器(自绘界面)时,按钮的字取落点处的:树里盖住落点的字,或屏上文字(0.7.3.10 P1,ADR 0075)
        val landed = Landing.text(target, screen, Landing.point(verb, aim.args, target), aim.visibleText)
        val hit0 = PaymentAsk.hit(irrev, target, screen, said, landed) ?: return null
        lastPayScreen = screen
        // 只有付款成功事实(用户接手交回时看到成功页)才生成“已付过一笔”；下单、收银台和续跑本身都不算。
        purchases.settle(screen)
        val kind = PurchaseCommitGuard.kind(irrev, screen)
        val hit = if (kind != null && kind != PurchaseCommitGuard.Kind.Confirm && purchases.paid())
            repeatHit(hit0, screen) else hit0
        // 付款保护按层(PaySwitches):再付一笔的卡(PAYMENT_REPEAT)不走开关放行,照旧先问
        // 确认订单页(订单还没生成)上只写着付款的按钮是生成订单的那一下,归「帮你下单」(0.7.3.11 P6,ADR 0079)
        val button = Landing.label(target, landed)
        // 这个按钮在树里自己的那几段字(淘宝:没名字的可点节点旁边并排着不可点的「立即支付¥12.8按钮」「立即支付」)都不当收银台的依据
        val own = Landing.own(target, screen, Landing.point(verb, aim.args, target), button)
        val form = screen != null && PurchaseCommitGuard.orderForm(screen, aim.visibleText.map { it.text }, button, own, target?.ref)
        lastPayStep = PayStep.of(irrev, target, screen, hit.subject, landed, form)
        formPayButton = button.ifBlank { hit.subject }.takeIf { form && lastPayStep == PayStep.Order && PayStep.of(irrev, target, screen, hit.subject, landed) == PayStep.PayEntry }
        formPayOwn = if (formPayButton != null) own else emptySet()
        val asked = tools.utterances?.asked.orEmpty()
        if (!ReorderCheck.reorder(asked)) return hit
        val diff = reorder.mismatch(screen) ?: return hit
        return hit.copy(category = AskFirst.PAYMENT_REORDER, items = hit.items.filter { it.startsWith("金额") } + diff.take(7))
    }

    /**
     * 发验证码先问(0.7.0.1 g2-B1):点的是「获取验证码」一类,而屏上的号码不是用户这次给的;不是为 null。
     * 落点按先问关卡同一套认(编号或坐标),认不出时看模型给的 target / text / seen。
     */
    private fun sendCodeHit(
        aim: ai.xianhuang.agent.core.uistate.ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): AskFirst.Hit? {
        val words = PhoneFillGuard.userWords(tools.utterances, tools.ctx.config.runSpec) ?: return null
        fun num(k: String) = (aim.args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
        val under = if (targets.isEmpty()) {
            val x = num("x"); val y = num("y")
            if (x != null && y != null) AskFirst.ocrAt(aim.visibleText, x, y)?.text else null
        } else null
        val said = listOf(aim.seen, under) + listOf("target", "text", "seen").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        if (targets.isEmpty()) return SendCodeAsk.hit(null, fresh ?: aimed, said, words)
        return targets.firstNotNullOfOrNull { (s, e) -> SendCodeAsk.hit(e, s, said, words) }
    }

    /**
     * 登录先问(0.7.1.2 S23):点的是登录、一键登录、授权登录或同意协议;不是为 null。来源不分(模型单步、批、规则流、回放),
     * 落点按先问关卡同一套认(编号或坐标),认不出时看模型给的 target / text / seen 和落点处的字。
     */
    private fun loginHit(
        aim: ai.xianhuang.agent.core.uistate.ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): AskFirst.Hit? {
        fun num(k: String) = (aim.args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
        val x = num("x"); val y = num("y")
        val under = if (x != null && y != null) AskFirst.ocrAt(aim.visibleText, x, y)?.text else null
        val said = listOf(aim.seen, under) + listOf("target", "text", "seen").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        // 落点有字时只认落点的字;落点没字(图标按钮)时 LoginAsk 才看 resource-id 和 said
        if (targets.isNotEmpty()) return targets.firstNotNullOfOrNull { (s, e) -> LoginAsk.hit(e, s, said) }
        return LoginAsk.hit(null, fresh ?: aimed, said)
    }

    /**
     * 数据授权先问(0.7.2.2):App 里把用户数据交给别的服务、开通推送的弹框上点「同意 / 授权 / 允许 / 确定」;不是为 null。
     * 来源不分(模型单步、批、规则流、回放)。落点有字时只看它的字;落点是整块没字的容器(WebView)或认不出时,
     * 看落点处的 OCR 行和模型给的 target / text / seen / element。
     */
    private fun dataGrantHit(
        aim: ai.xianhuang.agent.core.uistate.ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): AskFirst.Hit? {
        val lines = aim.visibleText
        val ocr = lines.map { it.text }
        fun num(k: String) = (aim.args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
        val x = num("x"); val y = num("y")
        val under = if (x != null && y != null) AskFirst.ocrAt(lines, x, y)?.text else null
        val said = listOf(aim.seen) + listOf("target", "text", "seen", "element").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        if (targets.isEmpty()) return DataGrantAsk.hit(null, fresh ?: aimed, ocr, under, said)
        return targets.firstNotNullOfOrNull { (s, e) -> DataGrantAsk.hit(e, s, ocr, under, said) }
    }

    /**
     * 电话先问(0.7.2.12 电话选 A):点的是拨出键,而用户这次没明说要打电话([UserAsked.Kind.call]);不是、或说了为 null。
     * 落点有字时只看落点(名字或 resource-id);落点认不出时看落点处的 OCR 和模型给的 target / text / seen。
     * 开关 [ai.xianhuang.agent.core.rules.EffectRules.CALL_UNASKED](默认 on);「发送」不在此列。
     */
    private fun callHit(
        aim: ai.xianhuang.agent.core.uistate.ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): AskFirst.Hit? = CallAsk.hit(aim, aimed, fresh, targets, tools.utterances?.asked)

    /**
     * 装 App 先问(0.7.3.5 r2mi-04):点的是安装、更新、下载安装某个 App 的按钮;不是为 null(用户明说了没有由 [askFirstRefusal] 判)。
     * 落点有字时只看落点(没字的整块看里面盖住落点的那个);落点认不出时看落点处的 OCR 和模型给的 target / text / seen。
     */
    private fun installHit(
        aim: ai.xianhuang.agent.core.uistate.ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?,
        targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): AskFirst.Hit? {
        val lines = aim.visibleText
        fun num(k: String) = (aim.args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
        val x = num("x"); val y = num("y")
        val under = if (x != null && y != null) AskFirst.ocrAt(lines, x, y)?.text else null
        val said = listOf(aim.seen) + listOf("target", "text", "seen", "element").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        if (targets.isEmpty()) return InstallAsk.hit(null, fresh ?: aimed, lines.map { it.text }, under, said)
        return targets.firstNotNullOfOrNull { (s, e) -> InstallAsk.hit(e, s, lines.map { it.text }, under, said) }
    }

    /**
     * 用户原话明说了要装这个 App(见 [InstallAsk.asked]):读得出名字的记进 [installAllowed](同一个 App 的后续步骤不再问);
     * 读不出名字的只放行头一次。
     */
    private fun installAsked(hit: AskFirst.Hit): Boolean {
        val name = InstallAsk.nameOf(hit)
        if (!InstallAsk.asked(name, tools.utterances?.asked)) return false
        if (name != null) { installAllowed += hit.category; return true }
        if (installUnnamedPassed) return false
        installUnnamedPassed = true
        return true
    }

    /** 经这一步工具那块屏的端口读一次系统的电话状态([CallProbe]);端口没有内置助手、命令失败为 null。 */
    private suspend fun callProbe(call: Part.ToolCall, sinceMs: Long): CallProbe? = runCatching {
        tools.interfaces.systemCommand(tools.declared(call.name), CallProbe.command(sinceMs))?.takeIf { it.exitCode == 0 || it.output.isNotBlank() }
            ?.let { CallProbe.parse(it.output) }
    }.getOrElse { e -> if (e is kotlinx.coroutines.CancellationException) throw e else null }?.also { p -> p.callState?.let { lastCallState = it } }

    /** 最近一次读到的系统通话状态(0 空闲);没读到过为 null。 */
    private var lastCallState: Int? = null

    /**
     * 电话守卫(0.7.3.5 F-07,判定见 [CallNumbers]、[CallProbe]、[CallLedger]):这一下点按要是拨出键——
     * 1. 用户原话里说了号码:号码框(没有号码框时屏上的字)不是那个号码就不拨([CallRefusals.NUMBER_MISMATCH]);
     * 2. 系统读到没插卡、飞行模式、无服务:不拨,说原因([CallRefusals.UNAVAILABLE]);紧急号码不拦;
     * 3. 本任务这个号码已经拨出过(拨出键派发过就算,不看晃儿的屏):先弹电话先问卡问用户要不要再拨,
     *    没同意、没人答、问不到人都不拨。通话记录、黄页结果里带着拨过的号码的那一行也按再拨算。
     * 电话 / 联系人 App 里点一下就拨的那一行([DialRow]:搜索联想、通话记录、联系人详情的号码行)头一次点也算拨出键(0.7.3.5 N-1),
     * 号码按那一行的字:1 比的是那一行的号码(那一行没号码、用户说了号码也算对不上),2、3 照旧。
     * 过了关的记在 [pendingCall],派发后由 [callAfter] 记账;拨号 / 通话记录页面上别的点按也记一笔,做完看系统有没有多出呼出。
     * 「用户明说要打电话就不问」的头一次拨出不受影响(那一关在 [askFirstRefusal])。
     */
    private suspend fun callRefusal(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, verb: Verb?, followUp: FollowUp,
    ): ActionOutcome? {
        // 按键拨号(荣耀拨号盘回车即拨出,0.7.3.5 补验 r4hn N-5)、系统命令拨号(tel:、CALL 意图):和点拨出键过同样三道关
        val keyDial = verb == Verb.PressKey && CallNumbers.dialKey((args["key"] as? JsonPrimitive)?.contentOrNull)
        val command = if (verb == Verb.PhoneCommand || verb == Verb.RunCommand) (args["command"] as? JsonPrimitive)?.contentOrNull else null
        val commandDial = command != null && CallNumbers.dialCommand(command)
        if (verb != Verb.Tap && verb != Verb.Interact && !keyDial && !commandDial) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val aimed = aim.aimed
        // 和电话不沾边的点按(绝大多数)到此为止,不为它多读一次屏:模型那一眼不是拨号一类页面、本任务也没拨过电话
        if (!commandDial && aimed != null && calls.isEmpty && !CallNumbers.dialerLike(aimed)) return null
        val fresh = aim.now()
        if (!commandDial && fresh == null && aimed == null) return null
        val targets = if (keyDial || commandDial) emptyList() else askFirstTargets(verb, aim.args, aimed, fresh)
        val key = when {
            commandDial -> CALL_COMMAND_LABEL to (fresh ?: aimed)
            keyDial -> (fresh ?: aimed)?.takeIf(CallNumbers::dialerLike)?.let { CALL_KEY_LABEL to it }
            else -> CallAsk.pressed(aim, aimed, fresh, targets)
        }
        val row = if (key == null && !keyDial) DialRow.pressed(aim, aimed, fresh, targets) else null
        val screen = key?.second ?: row?.screen ?: fresh ?: aimed
        // 用户明说要打电话时,原话里的号码才是要拨的号码;没明说(问过卡才拨的)不拿原话里别的数字去比
        val said = tools.utterances?.asked
        val wanted = if (said != null && UserAsked.explicitlyAsked(UserAsked.Kind.call, said)) CallNumbers.asked(said) else emptySet()
        fun refused(code: String, content: JsonObject): ActionOutcome {
            if (origin.policy.recordsRefusal) {
                followUp.refused(content)
                recorder.result(origin.step, call.name, verb, content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
            }
            return ActionOutcome.Refused(code, content, before)
        }
        // 不是拨出键:带着拨过的号码的那一行(通话记录、黄页结果点了就拨)按再拨算;别的只在拨号一类页面上记一笔
        val rowNumber = if (key == null && row == null && !calls.isEmpty) {
            val near = targets.flatMap { (s, e) -> CallNumbers.around(s, e) }.toSet()
            calls.all.firstNotNullOfOrNull { c -> near.firstOrNull { CallNumbers.same(it, c.number) } }
                ?: near.firstOrNull().takeIf { calls.all.any { it.number == null } && CallNumbers.dialerLike(screen) }
        } else null
        if (key == null && row == null && rowNumber == null) {
            if (CallNumbers.dialerLike(screen)) {
                val started = recorder.now()
                // 点之前的通话状态:上一次读到的就够用(拨号盘上一个键一个键点,不为每一下多读一次)
                pendingCall = CallPress(false, null, started, lastCallState ?: callProbe(call, started)?.callState, wanted)
            }
            return null
        }
        var number = rowNumber
        if (row != null) {
            number = row.number(wanted)
            // 1. 号码对不上不点:那一行的号码不是用户说的(那一行读不出号码也不点,让模型在拨号盘上输号码)
            if (wanted.isNotEmpty() && row.numbers.none { n -> wanted.any { CallNumbers.same(it, n) } }) {
                val shown = row.numbers.takeIf { it.isNotEmpty() }?.joinToString(", ")
                calls.noteMismatch(shown.orEmpty(), row = true)
                recorder.event(RunEvent.State(recorder.now(), CALL_GUARD_STATE, "mismatch row shown=${shown ?: "?"} asked=${wanted.joinToString(",")}"))
                return refused(CallRefusals.NUMBER_MISMATCH, CallRefusals.mismatch(shown, wanted))
            }
        }
        if (key != null && commandDial) {
            // 命令里 tel: 的号码就是要拨的;读不出号码、对不上都不拨
            number = command?.let(CallNumbers::commandNumber)
            if (wanted.isNotEmpty() && (number == null || wanted.none { CallNumbers.same(it, number) })) {
                calls.noteMismatch(number.orEmpty())
                recorder.event(RunEvent.State(recorder.now(), CALL_GUARD_STATE, "mismatch command shown=${number ?: "?"} asked=${wanted.joinToString(",")}"))
                return refused(CallRefusals.NUMBER_MISMATCH, CallRefusals.mismatch(number, wanted))
            }
        } else if (key != null) {
            val field = CallNumbers.field(screen)
            val seen = if (field == null) CallNumbers.onScreen(screen, aim.visibleText.map { it.text }) else emptySet()
            number = field?.takeIf { it.isNotEmpty() } ?: wanted.firstOrNull { w -> seen.any { CallNumbers.same(it, w) } } ?: seen.singleOrNull()
            // 1. 号码对不上不拨:号码框空着点拨出键(多数拨号盘会填回上一个号码)也算对不上
            if (wanted.isNotEmpty() && wanted.none { w -> if (field != null) CallNumbers.same(field, w) else seen.any { CallNumbers.same(it, w) } }) {
                val shown = field ?: seen.takeIf { it.isNotEmpty() }?.joinToString(", ")
                calls.noteMismatch(shown.orEmpty())
                recorder.event(RunEvent.State(recorder.now(), CALL_GUARD_STATE, "mismatch shown=${shown ?: "?"} asked=${wanted.joinToString(",")}"))
                return refused(CallRefusals.NUMBER_MISMATCH, CallRefusals.mismatch(shown, wanted))
            }
        }
        // 2. 拨不出去不拨:按系统此刻的状态,不靠晃儿的屏
        val started = recorder.now()
        val probe = callProbe(call, started)
        val blockedBy = probe?.unavailable?.takeIf { number == null || number !in CallNumbers.EMERGENCY }
        if (blockedBy != null) {
            calls.unavailable = blockedBy
            recorder.event(RunEvent.State(recorder.now(), CALL_GUARD_STATE, "unavailable $blockedBy"))
            return refused(CallRefusals.UNAVAILABLE, CallRefusals.unavailable(blockedBy, calls))
        }
        calls.unavailable = null
        // 3. 同一号码拨出过一次:再拨先问用户
        val times = calls.times(number)
        if (times > 0) {
            val id = number ?: "?"
            val hit = AskFirst.Hit(AskFirst.Kind.Call, CallAsk.CATEGORY + "redial:" + id, "再拨一次 $id(本次任务已经拨出过 $times 次)", app = screen?.packageName)
            val cat = hit.category
            fun state(what: String) = recorder.event(RunEvent.State(recorder.now(), "ask_first", "$cat $what"))
            if (id in redialDenied) return askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
            if (unattended || child) {
                state("unattended")
                return askFirstRefused(Refusals.ASK_FIRST_UNAVAILABLE, hit, call, args, origin, before, verb, followUp)
            }
            val asked = redialUnanswered[id]
            // 没有卡片的入口:模型用 ask_user 问过、用户答了话才放行这一次;有卡片的,上一张没人答时等用户答过话再问
            if (askFirstConfirm == null && asked != null && tools.userAnswers > asked) { redialUnanswered -= id; state("once") }
            else if (asked != null && tools.userAnswers <= asked) return askFirstRefused(Refusals.ASK_FIRST_UNCONFIRMED, hit, call, args, origin, before, verb, followUp)
            else {
                val choice = askFirstConfirm?.ask(hit)
                state(choice?.name?.lowercase() ?: "no_answer")
                when (choice) {
                    AskFirstChoice.Once, AskFirstChoice.Always -> redialUnanswered -= id
                    AskFirstChoice.Deny -> { redialDenied += id; return askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp) }
                    AskFirstChoice.Expired -> { redialUnanswered[id] = tools.userAnswers; return askFirstRefused(Refusals.ASK_FIRST_EXPIRED, hit, call, args, origin, before, verb, followUp) }
                    null -> { redialUnanswered[id] = tools.userAnswers; return askFirstRefused(Refusals.ASK_FIRST_UNCONFIRMED, hit, call, args, origin, before, verb, followUp) }
                }
            }
        }
        // 头一次点的那一行([DialRow])点了不一定就拨(有的拨号盘点一行是展开):做完按系统读到的记账,读不到时才按派发过算
        pendingCall = CallPress(row == null || times > 0, number, started, probe?.callState, wanted, row = row != null)
        return null
    }

    /**
     * 电话相关的一下派发之后:拨出键派发了就在账本里记一笔([CallLedger.KEY]),再读系统的通话状态、通话记录——
     * 通话中([CallLedger.STATE])或通话记录里多了呼出([CallLedger.LOG],带真正拨出的号码和时长)就按它记;
     * 头一次没读到时等一下再读一次。结果里附上 call(号码、依据、本任务拨过的)和一句事实,盖掉「界面没变、多半没点上」:
     * 通话界面开在用户主屏上,晃儿的屏不变是正常的。不是拨出键的点按(通话记录的一行)让系统多出了呼出,同样记账、照实写。
     */
    private suspend fun callAfter(press: CallPress, outcome: ActionOutcome.Ran, tool: Part.ToolCall): ActionOutcome.Ran {
        if (!StatusRead.executed(outcome.exec.content) || StatusRead.isError(outcome.exec.content)) return outcome
        val call = outcome.exec
        if (press.key) calls.note(CallLedger.Call(press.number, press.startedAt, wrong = false, evidence = CallLedger.KEY))
        var fresh = emptyList<CallProbe.Logged>()
        var inCall = false
        var readable = false
        // 不是拨出键的点按(拨号盘上的数字键)只读一次,不为它多等
        val tries = if (press.key || press.row) CALL_PROBE_TRIES else 1
        for (attempt in 0 until tries) {
            val p = callProbe(tool, press.startedAt - CALL_CLOCK_SKEW_MS) ?: break
            readable = true
            fresh = p.outgoing.orEmpty().filter(calls::firstSeen)
            inCall = (p.callState ?: 0) > 0 && (press.stateBefore ?: 0) == 0
            if (fresh.isNotEmpty() || inCall || attempt == tries - 1) break
            delay(CALL_PROBE_WAIT_MS)
        }
        fun wrong(n: String?) = n != null && press.wanted.isNotEmpty() && press.wanted.none { CallNumbers.same(it, n) }
        if (press.key) {
            val first = fresh.firstOrNull()
            if (first != null) calls.confirm(press.startedAt, CallLedger.LOG, first.number.ifEmpty { null }, first.durationSec, wrong(first.number))
            else if (inCall) calls.confirm(press.startedAt, CallLedger.STATE, null, null, false)
            fresh.drop(1).forEach { calls.note(CallLedger.Call(it.number.ifEmpty { null }, it.dateMs, wrong(it.number), CallLedger.LOG, it.durationSec)) }
        } else {
            fresh.forEach { calls.note(CallLedger.Call(it.number.ifEmpty { null }, it.dateMs, wrong(it.number), CallLedger.LOG, it.durationSec)) }
            if (fresh.isEmpty() && inCall) calls.note(CallLedger.Call(press.number, press.startedAt, false, CallLedger.STATE))
            // 点的是会拨号的那一行、系统状态读不到:和拨出键一样按派发过算拨出过
            val blind = press.row && !readable
            if (blind) calls.note(CallLedger.Call(press.number, press.startedAt, wrong = false, evidence = CallLedger.KEY))
            if (fresh.isEmpty() && !inCall && !blind) return outcome
        }
        val last = calls.all.last()
        recorder.event(RunEvent.State(recorder.now(), CALL_GUARD_STATE,
            "placed ${last.number ?: "?"} by=${last.evidence} key=${press.key}${if (press.row) " row=true" else ""} total=${calls.all.size} " +
                "probe=${if (readable) "read" else "none"}"))
        val note = buildJsonObject {
            put("placed", true); put("evidence", last.evidence)
            put("number", last.number?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
            last.durationSec?.let { put("durationSec", it) }
            if (last.wrong) put("notAsked", true)
            put("callsPlaced", calls.toJson())
        }
        val hint = ai.xianhuang.agent.core.prompt.Feedback.format("call_placed", "number" to (last.number ?: "?"), "evidence" to last.evidence, "calls" to calls.counts())
        fun patched(c: JsonObject) = JsonObject(c + mapOf("call" to note, "hint" to JsonPrimitive(hint)))
        return outcome.copy(exec = call.with(content = patched(call.content)), content = patched(outcome.content))
    }

    /** 删提醒:补上要删的是哪几条;一条都对不上(id 不存在)时不问,交给工具照常报找不到。 */
    /**
     * 要删的提醒、日程全是本对话自己刚建的:这一轮运行建的,或本对话 [OWN_FRESH_MS] 内建的日程(0.7.2.1 冒烟:用户说「改成闹钟」,
     * 晃儿撤自己几分钟前记的日程也弹「要你同意:删除」)。别的对话、更早的、认不出来源的照旧先问;批量撤外卖跟进不算。
     */
    private fun ownFresh(verb: Verb?, args: JsonObject): Boolean {
        fun s(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
        val cfg = tools.ctx.config
        val conv = cfg.conversationId ?: return false
        val run = cfg.runSpec?.id?.value?.takeIf { it.isNotBlank() && it != "legacy" }
        return when (verb) {
            Verb.PlanAdd -> {
                val items = agendaDeletes(args).map { cfg.agendaStore?.get(it) ?: return false }
                items.isNotEmpty() && items.all { item ->
                    item.threadId == conv && ((run != null && item.runId == run) || System.currentTimeMillis() - item.createdAtMs in 0..OWN_FRESH_MS)
                }
            }
            Verb.ScheduleTask -> {
                val id = s("triggerId") ?: return false
                val t = cfg.scheduleAdmin?.all()?.firstOrNull { it.id == id } ?: return false
                run != null && t.threadId == conv && (t.sourceRun == run || t.originRun == run)
            }
            else -> false
        }
    }

    /** plan_add delete 要删的日程 id:id 和 ids 合起来(一句话删几条一次调用,卡上列出每一条)。 */
    private fun agendaDeletes(args: JsonObject): List<String> =
        (listOfNotNull((args["id"] as? JsonPrimitive)?.contentOrNull) +
            ((args["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty())).distinct()

    private fun withItems(hit: AskFirst.Hit, verb: Verb?, args: JsonObject): AskFirst.Hit? {
        fun s(k: String) = (args[k] as? JsonPrimitive)?.content
        val cfg = tools.ctx.config
        val items = when (verb) {
            Verb.ScheduleTask -> s("triggerId")?.let { id -> cfg.scheduleAdmin?.all()?.filter { it.id == id } }.orEmpty().map(::describe)
            Verb.PlanAdd -> agendaDeletes(args).mapNotNull { cfg.agendaStore?.get(it) }.map { it.title.take(60) }
            Verb.DeliveryFollowup -> {
                val all = cfg.followup?.all().orEmpty()
                (if (s("op") == "off") all.filter { it.group?.startsWith(ai.xianhuang.agent.core.followup.DeliveryFollowup.GROUP_PREFIX) == true }
                else all.filter { it.group == s("group") }).map(::describe)
            }
            else -> emptyList()
        }
        if (items.isEmpty()) return null
        return hit.copy(items = items.take(10))
    }

    private fun describe(t: ai.xianhuang.agent.core.trigger.TriggerDefinition): String {
        val what = (t.reminderText ?: t.goal).replace(Regex("\\s+"), " ").take(40)
        val zone = tools.ctx.zone
        val at = java.time.Instant.ofEpochMilli(t.nextAtMs).atZone(zone)
        return "$what(${"%02d-%02d %02d:%02d".format(at.monthValue, at.dayOfMonth, at.hour, at.minute)})"
    }

    /** 本任务里已提醒过先查密码箱的登录类别(`login:<包名>`):每个 App 只提醒一次。 */
    private val loginVaultNudged = HashSet<String>()

    /** 登录先问命中时:密码箱能用且有条目、这个 App 还没提醒过,返回带上条目名的命中;否则 null(照旧先问)。 */
    private suspend fun loginVaultFirst(hit: AskFirst.Hit): AskFirst.Hit? {
        val cfg = tools.ctx.config
        val vault = cfg.vault ?: return null
        if (unattended || child || !ai.xianhuang.agent.core.vault.VaultAccess.allowed(cfg.runSpec)) return null
        if (hit.category in loginVaultNudged) return null
        val saved = runCatching { vault.entries() }.getOrDefault(emptyList())
        if (saved.isEmpty()) return null
        loginVaultNudged += hit.category
        recorder.event(RunEvent.State(recorder.now(), "ask_first", "${hit.category} vault_first"))
        return hit.copy(items = saved.take(12).map { "密码箱 $it" })
    }

    private fun askFirstRefused(
        code: String, hit: AskFirst.Hit, call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, verb: Verb?, followUp: FollowUp,
    ): ActionOutcome {
        refusedRoutes.record(code, hit)
        val content = Refusals.askFirst(code, hit, appStepWords)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, verb, content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before)
    }

    private fun refuse(code: String, origin: Origin, before: List<GuardVerdict>) =
        ActionOutcome.Refused(code, Refusals.content(code, origin.policy.refusals, before, null, null), before)

    private fun approvalUnavailable(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, hit: Irreversible, followUp: FollowUp,
    ): ActionOutcome {
        val code = "approval_unavailable"
        val content = Refusals.content(code, origin.policy.refusals, before, hit, null)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before, hit)
    }

    private fun blocked(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, hit: Irreversible, reason: String?, followUp: FollowUp,
        covered: Covered? = null,
    ): ActionOutcome {
        recorder.confirmation(hit, if (reason != null) "mismatch" else "required")
        if (reason == null) ai.xianhuang.agent.core.rules.CardReasons.shown(ai.xianhuang.agent.core.rules.CardReasons.of(hit))
        val code = if (reason != null) "confirmation_mismatch" else "confirmation_required"
        val deleteAsk = reason == null && covered == null && origin.policy.refusals == RefusalStyle.Model && hit.action == IrrevAction.delete &&
            !ai.xianhuang.agent.core.gate.IrreversibleDetector.isCancelHit(hit) && tools.ctx.askBeforeDelete()
        val content = if (deleteAsk) Refusals.deleteAsk(hit) else Refusals.content(code, origin.policy.refusals, before, hit, reason, covered)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before, hit)
    }

    companion object {
        /** 端口在动手之前就退回的原因(见 [notSent]):编号过期、目标整个被盖住、落在键盘上、屏上没有 App。 */
        private val BEFORE_TOUCH = setOf("ref_expired", "obscured", "keyboard_covered", "no_app_open")
        /** 桌面上的删除之后最多读几次屏等动画做完、每次隔多久(见 [launcherAfter])。 */
        private const val LAUNCHER_LOOKS = 4
        private const val LAUNCHER_LOOK_GAP_MS = 350L
        /** 导航栏一项最高多高(千分位,和 [UiElement.bounds] 同一单位):比这高的选中项(选中的列表行、整块卡片)不当导航栏。 */
        private const val TAB_MAX_HEIGHT = 150
        /** 读当前屏的步骤:宿主要了 gatesReads 时也过关卡(只在任务被挪走时等,见 [ReadingStep])。看以前存下的画面不算。 */
        private val GATED_READS = setOf(Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.Describe, Verb.Diagnose)
        /**
         * C-7: 在 [effectiveWrite] 基础上消除两类结构性误报(绝不把失败或未执行动作算生效):
         * 1) LaunchApp / OpenLink 执行成功且目标包已核实在前台(或 done_verified),即使 changed=false(已在前台/慢页 hash 超时)也算生效;
         * 2) 写动作执行成功、changed=false(常见于 treeHash 超时),但内联 screen 或前后快照已证实界面变化(full/added/removed、换包、元素或顶文变化)也算生效。
         */
        internal fun isEffectiveAction(
            verb: Verb?,
            args: JsonObject,
            result: JsonObject,
            before: ScreenSnapshot?,
            after: ScreenSnapshot?,
        ): Boolean {
            if (effectiveWrite(verb, result)) return true
            if (!StatusRead.executed(result)) return false
            val screen = result["screen"] as? JsonObject
            if (verb == Verb.LaunchApp || verb == Verb.OpenLink) {
                val wantedPkg = (args["package"] as? JsonPrimitive)?.contentOrNull
                val actualPkg = (screen?.get("currentApp") as? JsonPrimitive)?.contentOrNull
                    ?: (result["currentApp"] as? JsonPrimitive)?.contentOrNull
                    ?: after?.packageName
                if (wantedPkg != null && actualPkg == wantedPkg) return true
                if (wantedPkg == null && actualPkg != null && after?.elements?.isNotEmpty() == true) return true
                if (result[ai.xianhuang.agent.core.tool.ToolStatus.STATUS] == JsonPrimitive(ai.xianhuang.agent.core.tool.ToolStatusKind.DoneVerified.wire)) return true
            }
            if (screen != null) {
                if (screen["full"] == JsonPrimitive(true)) return true
                if ((screen["added"] as? JsonArray)?.isNotEmpty() == true) return true
                if ((screen["removed"] as? JsonArray)?.isNotEmpty() == true) return true
            }
            if (before != null && after != null && before.snapshotId != after.snapshotId) {
                if (before.packageName != after.packageName) return true
                if (before.elements.size != after.elements.size) return true
                val beforeTop = before.elements.asSequence().map { it.name }.filter { it.isNotBlank() }.take(5).toList()
                val afterTop = after.elements.asSequence().map { it.name }.filter { it.isNotBlank() }.take(5).toList()
                if (beforeTop != afterTop) return true
            }
            return false
        }

        /**
         * C-7: 对已放行的 `Decision.Traced` 动作(绝不放宽 `Decision.Unresolved` 硬拒绝),
         * 若视觉定位(@vN)已读出标签/所见文字,或坐标点命中了原始窗口树里的非空只读节点,则不再记为噪音 `gate_unresolved`。
         */
        internal fun resolvedByVisualOrTreeNode(
            verb: Verb?,
            args: JsonObject,
            located: JsonObject,
            before: ScreenSnapshot?,
        ): Boolean {
            val seen = (located["seen"] as? JsonPrimitive)?.contentOrNull
            val label = (located["label"] as? JsonPrimitive)?.contentOrNull
            if (!seen.isNullOrBlank() || !label.isNullOrBlank()) return true
            if (verb != Verb.Tap || before == null || before.windows.isEmpty()) return false
            val x = (args["x"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return false
            val y = (args["y"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return false
            fun hitsTextNode(n: ai.xianhuang.agent.core.uistate.UiTreeNode): Boolean {
                val b = n.bounds
                val inside = b.size == 4 && b[2] > b[0] && b[3] > b[1] && x in b[0]..b[2] && y in b[1]..b[3]
                if (inside && !n.secret && (!n.text.isNullOrBlank() || !n.description.isNullOrBlank())) return true
                return n.children.any(::hitsTextNode)
            }
            return before.windows.any { w -> w.nodes.any(::hitsTextNode) }
        }

        /** 分列 / 分行的宽度(0–999 网格):时、分两个滚轮中心相距约 300,拨号盘三列相距约 270,都分得开。 */
        private const val ZONE = 125
        /** 读短信时最多等验证码短信到达这么久。 */
        private const val SMS_WAIT_MS = 60_000L
        /** 本对话这么久内建的日程算「刚建的」,删它不先问(见 [ownFresh])。 */
        private const val OWN_FRESH_MS = RecentAlarms.OWN_FRESH_MS
        /** 不动屏幕、却要先问的工具(删提醒、系统命令、沙箱命令)。 */
        /** 电话守卫的运行记录事件名(拦下、拨出各记一条)。 */
        const val CALL_GUARD_STATE = "call_guard"
        /** 按键拨号、命令拨号在卡和记录里的说法。 */
        private const val CALL_KEY_LABEL = "拨号键(按键)"
        private const val CALL_COMMAND_LABEL = "拨打电话(系统命令)"
        /** 拨出键派发后读系统电话状态:头一次没读到依据时等一下再读,一共读几次、每次等多久。 */
        private const val CALL_PROBE_TRIES = 2
        private const val CALL_PROBE_WAIT_MS = 900L
        /** 通话记录的时间和这边记的派发时刻之间留的余量。 */
        private const val CALL_CLOCK_SKEW_MS = 2_000L
        private val ASK_FIRST_OFFSCREEN = setOf(Verb.ScheduleTask, Verb.PlanAdd, Verb.DeliveryFollowup, Verb.PhoneCommand, Verb.RunCommand, Verb.OpenLink, Verb.Navigate)
    }
}
