package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.core.tool.Risk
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
import ai.xianhuang.agent.core.uistate.Described
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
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
import ai.xianhuang.agent.core.routebook.SwitchGoal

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
    /** 应用访问(0.7.1 三档):设成「每一步都确认」的 App 上的改动先问;默认都照常。 */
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
) {
    /** 本任务里用户在「每一步都确认」的卡上选了「本任务都允许」的 App(类别 `app_step:<包名>`)。 */
    private val appStepAllowed = HashSet<String>()
    /** 本任务里用户在登录先问卡上允许过的 App(类别 `login:<包名>`):同一 App 的协议、一键登录、授权不再逐个问。 */
    private val loginAllowed = HashSet<String>()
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

    /** 不动屏幕的工具的守卫叫停的结论;没叫停为 null。 */
    val offScreenStop: GuardVerdict? get() = offScreen?.stop

    suspend fun run(call: Part.ToolCall, origin: Origin, followUp: FollowUp = FollowUp.NONE): ActionOutcome =
        run(call, origin, followUp, reads = null)

    /** [reads]:页面脚本一次调用里的读单独计数的范围(来源要求隔离时);那里的动作仍按任务计。 */
    private suspend fun run(call: Part.ToolCall, origin: Origin, followUp: FollowUp, reads: GuardScope?): ActionOutcome {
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
        blockedUnanswered[pkg]?.let { at -> if (tools.userAnswers <= at) return null }
        val allowed = confirm.ask(pkg, notYet)
        recorder.event(RunEvent.State(recorder.now(), "app_access_confirm", "$pkg ${allowed ?: "no_answer"}"))
        return when (allowed) {
            true -> { blockedUnanswered -= pkg; BlockedAppRefusals.content(BlockedAppRefusals.ALLOWED, pkg) }
            false -> { blockedDeclined += pkg; BlockedAppRefusals.content(BlockedAppRefusals.DECLINED, pkg) }
            null -> { blockedUnanswered[pkg] = tools.userAnswers; null }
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
        when (val d = tools.interfaces.described(tools.declared(call.name), args)) {
            is Described.Failed -> return ran(Step(call, args, origin, emptyList(), writing = false, offScreen, verb, null, followUp, reads, preset = d.result))
            is Described.Resolved -> { args = d.args; call = call.copy(argsJson = d.args.toString()); note = d.note }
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
        if (writing && !policy.gatedByCaller) gate()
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
            is Decision.NewFee -> return newFee(call, args, origin, before, d.matched, followUp)
            is Decision.Covered -> return covered(call, args, origin, before, d.covered, followUp)
            is Decision.LookOnly -> return lookOnly(call, args, origin, before, d.matched, followUp)
            is Decision.ReadOnlySwitch -> return readOnlySwitch(call, args, origin, before, d.matched, followUp)
            is Decision.PurchaseBanned -> return purchaseBanned(call, args, origin, before, d.matched, followUp)
            is Decision.NotAsked -> return notAsked(call, args, origin, before, d, followUp)
            else -> Unit
        }
        if (writing) settingAlready(call, args, origin, before, verb, followUp)?.let { return it }
        // 先问用户(ADR 0030):系统权限框的允许、系统开关、删提醒;问过同意了,路书的拨开关卡不再问一遍
        askedToggle = false
        paymentApproved = false
        pendingGrant = null
        // 再次购买:每一步都看一眼最近一次读屏,是订单详情就记下上一单的规格(XIAN-438)
        if (!offScreen) reorder.observe(tools.interfaces.snapshotFor(tools.declared(call.name), JsonObject(emptyMap())))
        if (writing || verb in ASK_FIRST_OFFSCREEN) askFirstRefusal(call, args, origin, before, verb, followUp)?.let { return it }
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
            val hit = ai.xianhuang.agent.core.gate.IrreversibleDetector.classify(target, aim.args, aim.aimed, fresh)
            if (PurchaseCommitGuard.kind(hit, screen) != null) {
                budgetRefusal(call, args, origin, before, followUp, screen)?.let { return it }
            }
            // 用户在付款先问卡上同意了这一下(XIAN-438):付款边界不再交回,照用户的同意派发一次
            if (ClassifiedRisk.changesState(verb) && !paymentApproved) {
                PurchaseDispatchBoundary.blocks(hit, screen?.let { ClassifiedRisk.target(verb, aim.args, it) }, screen)?.let { matched ->
                    return paymentAuth(call, args, origin, before, matched, followUp)
                }
            }
            val kind = PurchaseCommitGuard.kind(hit, screen)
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
                // 提交订单之后同一单在收银台上付款,不算再下一单(只放一次)
                if (kind != PurchaseCommitGuard.Kind.Submit && purchases.placed(screen)) purchaseAttempt = purchases.payAtCashier(screen)
                purchaseAttempt = purchaseAttempt ?: run {
                    // 只有已经确认真付过款，才问“再付一笔”；仅下单或到收银台仍由承诺守卫拦住，不冒充已付款。
                    if (purchases.paid() && kind != PurchaseCommitGuard.Kind.Confirm && (repeatApproved || repeatAsk(screen))) purchases.grantExtra()
                    purchases.reserve(kind, amount, atCashier = screen != null && PurchaseDispatchBoundary.cashier(screen) != null)
                }
                repeatApproved = false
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
        try {
            val dispatched = withContext(dispatchBoundary + approval) {
                if (policy.actionCapMs == null) ran(step) else withContext(NonCancellable) { ran(step) }
            }
            // 验证码发出去了:问用户验证码从哪来(验证卡),拿到的码附进这次点击的结果
            val outcome = if (codeHit != null && dispatched is ActionOutcome.Ran && dispatched.exec.content["ok"] != JsonPrimitive(false))
                withVerifyCode(dispatched, codeHit, codeSentAt) else dispatched
            purchaseAttempt?.let { attempt ->
                if (outcome is ActionOutcome.Ran && outcome.exec.notDispatched) purchases.notExecuted(attempt)
            }
            if (screenPaced && outcome is ActionOutcome.Ran) tools.afterWrite(call.name, outcome.exec.content)
            val succeeded = outcome is ActionOutcome.Ran && outcome.exec.content["ok"] != JsonPrimitive(false)
            if (purchaseAttempt != null && succeeded) {
                tools.ctx.orderPlacedOrHandedOff = true
                // 点过下单或付款:收尾前提醒出订单卡看这个事实(0.7.1.2 问题 3)
                tools.ctx.orderFacts += ai.xianhuang.agent.core.order.OrderCardCheck.TAP
            }
            if (site != null && succeeded) {
                done = true
                pacing.noteDone(site, recorder.now())
            }
            if (social != null && succeeded) quota.done(social.first, social.second)
            return outcome
        } finally {
            site?.let { tools.outwardEnd(it, done) }
        }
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
        val raw = (s.preset ?: offScreen?.exhausted(call.name)?.let { ToolExecution(it) } ?: execute(s, sub))
            .let { r -> s.note?.let { r.with(content = JsonObject(r.content + it)) } ?: r }
            .let { r -> if (s.pacedMs > 0) r.with(waitMs = r.waitMs + s.pacedMs) else r }
            .let { r -> if (s.idleScrolls > 0) r.with(record = JsonObject(r.record + ("idleScrolls" to JsonPrimitive(s.idleScrolls)))) else r }
        // 报了失败、也没说界面变了的动作什么也没改成:回答前不用为它再读一遍
        val failed = raw.content["ok"] == JsonPrimitive(false) && raw.changed != true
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
            } else if (s.writing && resolved.changed != false && resolved.content["ok"] == JsonPrimitive(true)) {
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
        recorder.result(n, call.name, s.verb, content, exec.record, exec.changed, shotId, durationMs, policy.source, call.id, exec.waitMs)
        // 刚打开 App 先等了一等:另记一条好找的状态(等了多久、最后好没好)
        exec.record[ai.xianhuang.agent.core.uistate.LAUNCH_WAIT_RECORD]?.let {
            recorder.event(RunEvent.State(recorder.now(), "launch_wait", RunEvent.clip("${call.name} $it")))
        }
        ActivityRecord.of(tools, call.name, s.args, exec, n, policy.source, call.id, recorder.now(), s.outward, subject, input)?.let(recorder::event)
        if (policy.frames == Frames.WhenChanged && shotId != null) recorder.event(RunEvent.Media(recorder.now(), shotId, n, RunEvent.placeLabel(exec.place)))
        val seen = if (policy.routeTargets) routeTarget(call, s.verb, s.origin, exec) else null
        s.traced?.let { recorder.event(RunEvent.State(recorder.now(), "gate_unresolved", "${call.name} $it")) }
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
        val effective = effectiveWrite(verb, exec.content)
        val source = origin.policy.source
        val none = Anchors(null, emptyList())
        val ui = tools.interfaces
        // 点 find_visually 找到的 @vN:把它找的是什么、屏上的字、视觉模型看到的字并进这一步(路线的视觉说明,见 GateView.Capture.located)
        val args = Redactor.args(verb, withLocated(call.argsJson, ui.lastActionLocated()), secret)
        val captured = ui.lastActionTarget()
        if (captured == null && (verb == Verb.LaunchApp || verb == Verb.OpenLink)) {
            // 打开 App、打开直达链接不靠界面上的目标(常是第一步,还没读过屏):照常记一步,只取动作后的锚点。
            // 0.7.1.2 s45:引擎开局直达的 phone_open_link 以前记成 incomplete,平板 S4/S5 的 B/C 运行 43 次一条路线都没记下
            // (C 组 replaySteps=0 的根因)
            val seen = if (effective) ui.peek() else null
            val toPage = tools.ctx.config.routePages?.match(seen)?.id
            recorder.event(RunEvent.ActionTarget(recorder.now(), origin.step, call.name, args, null, none, seen?.let(ui::anchorsAfter) ?: none, effective,
                callId = call.id, source = source, toPage = toPage))
            return seen
        }
        if (captured == null) {
            if (effective) recorder.event(RunEvent.ActionTarget(recorder.now(), origin.step, call.name, args, null, none, none, true,
                callId = call.id, source = source, incomplete = true))
            return null
        }
        val seen = if (effective) ui.peek() else null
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

    private suspend fun budgetRefusal(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, followUp: FollowUp,
        observed: ScreenSnapshot? = null,
    ): ActionOutcome? {
        val budget = tools.ctx.purchaseBudget
        if (budget.limit == null && !budget.unresolved) return null
        val screen = observed ?: tools.interfaces.actionTarget(tools.declared(call.name), args).now()
        val evidence = CheckoutEvidence.from(screen)
        val code = budget.check(evidence.amount, evidence.quantity) ?: return null
        val content = buildJsonObject {
            failCode(code).content.forEach { (key, value) -> put(key, value) }
            put("executed", false); put("counts_as_failure", false)
        }
        if (origin.policy.recordsRefusal) followUp.refused(content)
        recorder.result(origin.step, call.name, tools.verb(call.name), content, content, null, null, 0, origin.policy.source, call.id)
        return ActionOutcome.Refused(code, content, before)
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
                "Do not try another way to do it. Tell the user plainly; a person who really needs more can apply in Settings > Account."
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
        val hit = askFirstHit(call, args, verb) ?: appStepHit(call, args, verb) ?: return null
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
        if (hit.kind == AskFirst.Kind.AppStep && cat in appStepAllowed) return null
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
        // 发验证码、每步确认、登录、数据授权没有以后都允许
        val lasting = hit.kind != AskFirst.Kind.SendCode && hit.kind != AskFirst.Kind.AppStep && hit.kind != AskFirst.Kind.Login &&
            hit.kind != AskFirst.Kind.DataGrant
        // 旧版存下的「以后都允许晃儿替我点…权限」(0.7.2.2 起并入智能授权):总开关开着才算数,关掉就一起停
        val oldGrantApplies = hit.kind != AskFirst.Kind.Permission || runCatching { askFirstGrants.smartGrant() }.getOrDefault(false)
        if (lasting && oldGrantApplies && askFirstGrants.granted(cat)) { noteGrant(hit, "always"); return null }
        if (hit.kind == AskFirst.Kind.Toggle) askedToggle = true
        if (cat in askFirstDenied) return askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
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
                else if (hit.kind == AskFirst.Kind.AppStep) appStepAllowed += cat
                else if (hit.kind == AskFirst.Kind.Login) loginAllowed += cat
                noteGrant(hit, "always"); null
            }
            AskFirstChoice.Deny -> {
                askFirstDenied += cat
                askFirstRefused(Refusals.ASK_FIRST_DECLINED, hit, call, args, origin, before, verb, followUp)
            }
            // 确认卡到时没人选(开着「超时按取消」):按取消,本任务这一类不再问
            AskFirstChoice.Expired -> {
                askedToggle = false
                askFirstDenied += cat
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
            // 去支付 / 下单并支付 / 收银台确认要越过派发前的付款按钮边界(验密页仍由 PaymentAuth 拦)
            if (step != PayStep.Order) paymentApproved = true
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
            AskFirstChoice.Expired -> {
                askFirstDenied += AskFirst.PAYMENT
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
     * 应用访问里设成「每一步都确认」的 App(0.7.1):在它上面点、输入、按键这类改动先问。名单为空时不读屏、不判。
     * 读不出前台是哪个 App 时不按它判(不是这一档管的事,禁用名单另有核对)。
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
        if (verb != Verb.Tap && verb != Verb.Interact) return null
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
        if (verb == Verb.PhoneCommand || verb == Verb.RunCommand) return (args["command"] as? JsonPrimitive)?.content?.let(AskFirst::shell)
        AskFirst.deletion(verb, args)?.let { return withItems(it, verb, args) }
        if (verb != Verb.Tap && verb != Verb.Interact && verb != Verb.PhoneGesture) return null
        val aim = tools.interfaces.actionTarget(tools.declared(call.name), args)
        val fresh = aim.now()
        val aimed = aim.aimed
        if (fresh == null && aimed == null) return null
        if (verb == Verb.PhoneGesture) {
            // 多点手势点在授权框上:看不出点的是哪个按钮,按授权问
            if (listOfNotNull(fresh, aimed).any(AskFirst::isPermissionDialog)) return AskFirst.Hit(AskFirst.Kind.Permission,
                "permission:${ai.xianhuang.agent.core.uistate.PermissionDialogs.ANY}", ai.xianhuang.agent.core.uistate.PermissionDialogs.ANY)
            return null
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
        if (verb != Verb.Tap && verb != Verb.Interact) return null
        val screen = fresh ?: aimed
        val target = targets.lastOrNull()?.second ?: screen?.let { ClassifiedRisk.target(verb, aim.args, it) }
        val gate = tools.gateTarget(tool)
        val irrev = ai.xianhuang.agent.core.gate.IrreversibleDetector.classify(gate, aim.args, aimed, fresh)
        val said = listOf(aim.seen) + listOf("target", "text", "seen").map { (aim.args[it] as? JsonPrimitive)?.contentOrNull }
        val hit0 = PaymentAsk.hit(irrev, target, screen, said) ?: return null
        lastPayScreen = screen
        // 只有付款成功事实(用户接手交回时看到成功页)才生成“已付过一笔”；下单、收银台和续跑本身都不算。
        purchases.settle(screen)
        val kind = PurchaseCommitGuard.kind(irrev, screen)
        val hit = if (kind != null && kind != PurchaseCommitGuard.Kind.Confirm && purchases.paid())
            repeatHit(hit0, screen) else hit0
        // 付款保护按层(PaySwitches):再付一笔的卡(PAYMENT_REPEAT)不走开关放行,照旧先问
        lastPayStep = PayStep.of(irrev, target, screen, hit.subject)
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
        val content = Refusals.askFirst(code, hit)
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

    private companion object {
        /** 分列 / 分行的宽度(0–999 网格):时、分两个滚轮中心相距约 300,拨号盘三列相距约 270,都分得开。 */
        const val ZONE = 125
        /** 读短信时最多等验证码短信到达这么久。 */
        const val SMS_WAIT_MS = 60_000L
        /** 本对话这么久内建的日程算「刚建的」,删它不先问(见 [ownFresh])。 */
        const val OWN_FRESH_MS = RecentAlarms.OWN_FRESH_MS
        /** 不动屏幕、却要先问的工具(删提醒、系统命令、沙箱命令)。 */
        val ASK_FIRST_OFFSCREEN = setOf(Verb.ScheduleTask, Verb.PlanAdd, Verb.DeliveryFollowup, Verb.PhoneCommand, Verb.RunCommand, Verb.OpenLink, Verb.Navigate)
    }
}
