package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.ClockAlarm
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.Covered
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.gate.Permit
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.interfaces
import ai.xianhuang.agent.core.tool.ToolDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.run.RunProvenance

/** 一次动作执行前的审批结论。 */
sealed interface Decision {
    /** 不用判,或判过放行(含付款时用户的同意对上了)。 */
    data object Clear : Decision
    /** 放行,但找不到点在哪个元素上:运行记录里留痕。 */
    data class Traced(val detail: String) : Decision
    /** 找不到点在哪个元素上,这一来源不盲点。 */
    data object Unresolved : Decision
    /**
     * 这一步要花钱,要用户这一次的同意,没有可用的。
     * [covered]:点 ref 时命中的字其实是盖在目标上的控件的(像是弹窗),不是目标自己的;不是为 null。
     */
    data class Required(val hit: Irreversible, val covered: ai.xianhuang.agent.core.gate.Covered? = null) : Decision
    /** 有同意,但和这一步对不上;那次同意已作废。 */
    data class Mismatch(val hit: Irreversible, val reason: String) : Decision
    /** 要花钱,本次运行却问不到手机旁的用户,直接拒绝。 */
    data class Denied(val hit: Irreversible) : Decision
    /** 点 ref 时目标此刻被别的控件盖住(像是弹窗),没点:先关掉它。 */
    data class Covered(val covered: ai.xianhuang.agent.core.gate.Covered) : Decision
    /** 作用在 Huanger 自己身上,不做。 */
    data object OwnApp : Decision
    /** 闲晃:落在付款身份验证页(支付密码、指纹、面容、验证码)上,交给用户亲手完成。 */
    data class PaymentAuth(val matched: String) : Decision
    /** GD-6: 读屏认出验证码/滑块页后,该屏上的拖动与点按直接拒绝并交还用户。 */
    data class CaptchaHandback(val matched: String) : Decision
    /** 确认点:要提交、付款的这一屏有用户还不知道的新费用或风险(见 [FeeCheck]),先问用户。 */
    data class NewFee(val matched: String) : Decision
    /**
     * 加购物车、收藏、领券、联系商家([UserAsked]):用户这次的原话里没要求,不做(主任务、子任务同一条)。
     * [why] 为 null 是用户没要求;比价时另有原因(见 [ComparisonPick] 的几个取值)。
     */
    data class NotAsked(val kind: String, val matched: String, val why: String? = null) : Decision
    /** 只看不办的 Run(外卖跟进的查单、问反馈)里,这一步会改东西或拿不准点的是什么:不做。 */
    data class LookOnly(val matched: String) : Decision
    /** 用户说了别下单、之后没亲口说要买:这一步是下单、付款,不做。 */
    data class PurchaseBanned(val matched: String) : Decision
    /** 只读题(查询、读外部 App)里点开关、复选框、系统设置的权限选项:会改用户的数据或设置,不做(见 [ReadOnlyToggle])。 */
    data class ReadOnlySwitch(val matched: String) : Decision
}

/**
 * 不可逆判定、审批与同意核对。整个代码库里只有这里调用 [IrreversibleDetector] 的判定和 [ConfirmationGate.permits]
 * (有测试守着),各来源只在 [OriginPolicy] 里写明哪里不同;问不问由 [ApprovalPolicy.decide] 定(只有付款问)。
 */
class ConfirmDecision(
    private val tools: ToolDispatcher,
    private val confirmations: ConfirmationGate?,
    private val approvals: ApprovalSettings = ApprovalSettings.ASK,
    private val risks: RiskJudge = ClassifiedRisk,
    private val recorder: ActionRecorder? = null,
    private val provenance: RunProvenance = RunProvenance(),
    /** 开工就是自主执行(没有确认关卡):付款也不问,界面目标猜测也不阻断动作;中途换成自主看 [ApprovalSettings.autonomous]。 */
    private val autonomous: Boolean = false,
    /** Huanger 自己的包名:作用在它上面的写操作一律不做(不自己给自己点同意、改设置)。 */
    private val selfPackage: String? = null,
) {
    /**
     * 刚判过的这一步是对外动作(发送、提交:判定命中、放行后要做的)时它所在的网站或 App(见 [OutwardPacing.siteOf]),
     * 执行入口据此和上一次对外动作隔开;不是为 null。自主执行时也认(按模型手里那一屏判,不另读屏),节奏不因此失效。
     */
    var outwardSite: String? = null
        private set

    /** 刚判过的这一步按网关计数的动作类别和它所在的网站或 App(见 [SocialKind]);不是为 null。 */
    var social: Pair<String, SocialKind>? = null
        private set

    /**
     * 刚判过的这一步被 [IrreversibleDetector] 认出的不可逆动作(没认出、没判为 null);每次 [judge] 重新算。
     * 只交给执行入口记写操作账本(F3/E B2),不改判定本身。
     */
    var irreversible: Irreversible? = null
        private set

    /** 确认点拦截(新费用、新风险);问不到用户的运行(定时、外部发起)同样拦,拦下后任务停住(见 [ActionExecutor.feeStop])。 */
    private val fees = FeeCheck()

    /**
     * 这一步刚按用户在下单卡(request_confirmation)上的同意放行(同一 App、金额、收款方都核对上了):
     * 付款先问(XIAN-438)据此不再问第二遍。每次 [judge] 重新算。
     */
    var userGranted: Boolean = false
        private set

    /**
     * 刚判过的这一步是撤回本任务自己点出来的关注(0.7.3.7 S2,见 [SelfFollows]):按钮名;不是为 null。每次 [judge] 重新算。
     * 执行入口据此在结果里告诉模型这是撤回它自己点的关注。
     */
    var selfFollowUndo: String? = null
        private set

    /** 判定放在锁屏等待之后:按此刻重新读的一屏判。 */
    suspend fun judge(tool: String, args: JsonObject, origin: Origin): Decision {
        userGranted = false
        selfFollowUndo = null
        outwardSite = null
        social = null
        irreversible = null
        // AI 电话拨号:用户刚在卡上同意的那一次交给工具核对(号码、要问的事一字不差才拨);没有同意时工具自己出卡,每一通都问
        if (tools.verb(tool) == Verb.CallDial) {
            tools.ctx.approvedCall = confirmations?.takeOffScreen(CALL_CONFIRM, origin.step)
        }
        // 上一次被按删除拦下、等用户同意的那一步,到下一次要动屏幕的调用为止(见 ToolContext.deleteAwaitingAsk)
        if (tools.writesScreen(tool)) tools.ctx.deleteAwaitingAsk = null
        // 只看不办:先于自主模式和一切放行判,询问、自主都一样
        if (tools.ctx.config.runSpec?.lookOnly == true) lookOnly(tool, args)?.let { return it }
        // 只读题不拨开关(0.7.2.4,§7-6):同样先于自主模式判
        if (tools.ctx.readOnlyTask) readOnlySwitch(tool, args)?.let { return it }
        // 主任务、副屏子任务同一套闸门,次序固定:先禁购,再「用户说了才做」
        // 用户说了别下单、之后没亲口说要买:下单、付款一类的一步不做(询问、自主都一样;点中晃儿写的选项不算解除)
        if (tools.ctx.purchaseBan.active) purchaseBanned(tool, args)?.let { return it }
        // 看用户说没说:加购物车、收藏、领券、联系商家只在用户原话里要求了才做;自主模式也一样(这是用户的意思,不是审批)。
        // 比价后对选中的那一个加购、收藏例外(见 ComparisonPick)
        notAsked(tool, args)?.let { return it }
        ruleDenied(tool, args)?.let { return it }
        if (tools.verb(tool) == Verb.OpenLink &&
            PurchaseDispatchBoundary.paymentLink((args["uri"] as? JsonPrimitive)?.contentOrNull)) {
            return Decision.PaymentAuth("WeChat payment link requires personal takeover")
        }
        // 闲晃:付款身份验证页上不替用户点、不替用户输(询问、自主模式都一样)
        if (PaymentAuth.DIRECT_PAY && tools.writesScreen(tool) && tools.verb(tool) in PAY_AUTH_VERBS) {
            val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
            val screen = aim.aimed ?: aim.now()
            val target = screen?.let { ClassifiedRisk.target(tools.verb(tool), aim.args, it) }
            PaymentAuth.blocks(tools.verb(tool), true, screen, aim.args, target)?.let {
                // 这笔订单走到了付款验证:整笔订单的同意到此为止(付完的下一单重新算)
                confirmations?.closeOrder()
                return Decision.PaymentAuth(it)
            }
        }
        // GD-6: 读屏认出验证码/滑块页后,该屏上的拖动与点按直接拒绝并交还用户(询问、自主模式都一样;离开控件如返回/关闭照常放行)
        if (tools.writesScreen(tool) && tools.verb(tool) in CAPTCHA_BLOCKED_VERBS) {
            val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
            val screen = aim.aimed ?: aim.now()
            val target = screen?.let { ClassifiedRisk.target(tools.verb(tool), aim.args, it) }
            if (!PaymentAuth.leaves(tools.verb(tool), aim.args, target) && PaymentAuth.detect(screen) == null) {
                ai.xianhuang.agent.core.uistate.VerifyPage.captchaChallenge(screen)?.let {
                    return Decision.CaptchaHandback(it)
                }
            }
        }
        // 无人值守也查(I-16,小明 拍板):查到新费用不提交,执行入口让任务停在这一步
        if (tools.writesScreen(tool) && tools.verb(tool) in FEE_VERBS) {
            val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
            val screen = aim.aimed ?: aim.now()
            val el = screen?.let { ClassifiedRisk.target(tools.verb(tool), aim.args, it) }
            fees.blocks(el?.name, screen, tools.answeredPrompts, confirmations?.hasGrant == true, el)?.let { return Decision.NewFee(it) }
        }
        if (autonomous || approvals.autonomous()) {
            val target = tools.gateTarget(tool)
            if (IrreversibleDetector.needsCheck(target, args)) {
                val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
                val hit = IrreversibleDetector.classify(target, aim.args, aim.aimed)
                irreversible = hit
                outwardSite = outward(hit, aim.aimed)
                social = social(tool, hit, aim.args, aim.aimed)
            }
            return Decision.Clear
        }
        val policy = origin.policy
        val target = tools.gateTarget(tool)
        // 这一步落在哪里由界面一侧给出;点看图找到的 @vN 时参数已换成它登记的坐标和找的文字
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val checked = aim.args
        if (ownApp(tool, args, aim.aimed)) return Decision.OwnApp.also { confirmations?.awayOnOwnScreen() }
        tools.approvalRisk(tool)?.let { declared ->
            // 0.7.1(待修清单第 9 节):外部连接(MCP)的取消订单 / 取消叫车工具不花钱,声明的风险会直接放行;
            // 它和屏幕上的「取消订单」一样改不回来,照样先问用户这一次(结果卡上「取消叫车」就走到这里)
            McpCancel.hit(tool, tools.ctx.tools[tool]?.capability, checked)?.let { hit ->
                val risk = declared.copy(payment = true, unrequested = true)
                return approve(tool, checked, origin, hit, risk, null, null, null) ?: Decision.Clear
            }
            return approve(tool, checked, origin, null, declared, null, null, null) ?: Decision.Clear
        }
        if (confirmations == null && !policy.judgeWithoutGate) {
            if (IrreversibleDetector.needsCheck(target, args)) social = social(tool, IrreversibleDetector.classify(target, checked, aim.aimed).also { irreversible = it }, checked, aim.aimed)
            return Decision.Clear
        }
        val verb = tools.verb(tool)
        val typing = if (verb == Verb.TypeText) (args["text"] as? JsonPrimitive)?.contentOrNull else null
        // 没有可判的不可逆字样的动作(一般改动、界面间移动)不花钱,不用问
        if (!IrreversibleDetector.needsCheck(target, args)) return Decision.Clear
        val snap = aim.aimed
        val fresh = aim.now()
        if (ownApp(tool, args, fresh)) return Decision.OwnApp.also { confirmations?.awayOnOwnScreen() }
        // 复看确认过的所见文字(@vN 才有):读屏里没有文字时(自绘界面)付款的同意按它核对象
        val seen = aim.seen
        val classified = IrreversibleDetector.classify(target, checked, snap, fresh, aim.visibleText)
        irreversible = classified
        // 先用后付、免密支付:点下去就扣钱、没有付款页,就是付款边界,直接交本人;不先弹一张下单同意卡再交一次(ADR 0039)
        val deferred = if (PaymentAuth.DIRECT_PAY && ClassifiedRisk.changesState(verb)) (fresh ?: snap)?.let { s ->
            val on = ClassifiedRisk.target(verb, checked, s)
            DeferredPay.detect(on, s, verb, Landing.text(on, s, Landing.point(verb, checked, on), aim.visibleText))
        } else null
        if (deferred != null) return Decision.PaymentAuth("${PurchaseDispatchBoundary.DEFERRED}: $deferred")
        val hit = classified
        val assessed = risks.assess(verb, hit) { fresh ?: snap }
        val base = when {
            // 闲晃:用户没说要买、下单、付款时,直接付款的策略不适用,这一单先问一次
            // 进入结算类(去结算、结算(3)、去收银台):只是换页,不要花钱的同意,直接做(ADR 0039)
            hit != null && PurchaseDispatchBoundary.checkoutEntry(hit.matched) -> assessed.copy(payment = false)
            // 取消订单(0.7.1)与关闭服务/解约(0.7.3 C-11):不花钱但改不回来,照样先问这一次(直接付款的放行不适用于它)
            hit != null && (IrreversibleDetector.isCancelHit(hit) || IrreversibleDetector.isRevokeServiceHit(hit)) -> assessed.copy(unrequested = true)
            PaymentAuth.DIRECT_PAY && assessed.payment && !purchaseRequested() -> assessed.copy(unrequested = true)
            else -> assessed
        }
        // 本任务刚用 phone_set_alarm 设的闹钟:在时钟 App 里删它不先问(同 ownFresh;0.7.2.1 荣耀回归问题 9)
        if (hit != null && hit.action == IrrevAction.delete && !BULK.containsMatchIn(hit.matched) && ownFreshAlarm(fresh ?: snap, hit, origin.step)) return Decision.Clear
        // 实验开关「删除前也先问我」:不可逆的删除像付款一样先停下问;取消订单自己只确认一次,不在此列(不能变成确认两次)
        val risk = if (hit != null && hit.action == IrrevAction.delete && !IrreversibleDetector.isCancelHit(hit) && tools.ctx.askBeforeDelete()) base.copy(deletion = true) else base
        outwardSite = outward(hit, fresh ?: snap)
        social = social(tool, hit, checked, fresh ?: snap)
        approve(tool, checked, origin, hit, risk, fresh ?: snap, typing, seen)?.let { d ->
            // 命中的字是盖在目标上的控件的(弹窗):告诉模型先关掉它,而不是去申报花钱
            if (d is Decision.Required && hit != null) {
                IrreversibleDetector.covering(target, checked, snap, fresh, hit)?.let { return d.copy(covered = it) }
            }
            // 按删除拦下、要用户这一次同意:记下,模型按别的类别来申请时确认工具照样出删除卡
            if (d is Decision.Required && risk.deletion) tools.ctx.deleteAwaitingAsk = d.hit.matched
            return d
        }
        // 点 ref 前的位置检查:目标此刻被弹窗盖住就不点(点下去的会是弹窗上的东西)
        if (hit == null) IrreversibleDetector.covered(target, checked, snap, fresh)?.let { return Decision.Covered(it) }
        if (hit != null || !IrreversibleDetector.unresolved(target, checked, snap, fresh)) return Decision.Clear
        // 编号过期、新读屏上同编号的元素命中不可逆词(I-10):模型单步也不点,让它重新读屏;没命中的照常放行留痕
        if (IrreversibleDetector.staleRefHit(target, checked, fresh) != null) return Decision.Unresolved
        // 比价子任务点顶上的搜索入口(读屏树里没有它,按截图点坐标):批量里也不拦,留痕(见 lookOnly)
        val searchEntry = tools.ctx.config.runSpec?.phoneComparison == true && verb == Verb.Tap && ComparisonInput.searchEntry(args) && topBand(checked)
        return if (policy.refuseUnresolved && !searchEntry) Decision.Unresolved else Decision.Traced(unresolvedDetail(args, aim.readAgeMs, fresh != null))
    }

    /**
     * 只看不办的 Run:不在 [ai.xianhuang.agent.core.assembly.RunAssembler.LOOK_VERBS] 里的写动作不做;
     * 点击、滑动命中不可逆字样、找不到点在哪、或落在联系商家骑手、评价一类的入口上,也不做。放行为 null。
     */
    private suspend fun lookOnly(tool: String, args: JsonObject): Decision? {
        if (!tools.writesScreen(tool)) return null
        val verb = tools.verb(tool)
        val comparing = tools.ctx.config.runSpec?.phoneComparison == true
        if (verb !in ai.xianhuang.agent.core.assembly.RunAssembler.LOOK_VERBS) return Decision.LookOnly(verb?.name ?: tool)
        val target = tools.gateTarget(tool)
        if (!IrreversibleDetector.needsCheck(target, args)) return null
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val fresh = aim.now()
        IrreversibleDetector.classify(target, aim.args, aim.aimed, fresh, aim.visibleText)?.let { return Decision.LookOnly(it.matched) }
        if (IrreversibleDetector.unresolved(target, aim.args, aim.aimed, fresh) &&
            // 比价子任务点首页顶上的搜索入口:京东那个显示默认词的入口按钮常不在读屏树里,模型按截图点坐标(见 ComparisonInput.searchEntry)
            !(comparing && verb == Verb.Tap && ComparisonInput.searchEntry(args) && topBand(aim.args))) return Decision.LookOnly("unresolved target")
        // 搜索入口上显示的是 App 给的默认词(「对开门冰箱」「电话手表」),不是要点的动作:顶上那一条里的搜索入口不按词表拦
        val shown = fresh ?: aim.aimed
        val element = shown?.let { ClassifiedRisk.target(verb, aim.args, it) }
        if (comparing && verb == Verb.Tap && ComparisonInput.searchEntry(args) &&
            (element?.bounds?.takeIf { it.size == 4 }?.let { it[3] <= SEARCH_ENTRY_TOP } ?: topBand(aim.args))) return null
        val name = element?.name
        val said = listOfNotNull(name) + listOf("target", "text", "seen").mapNotNull { (args[it] as? JsonPrimitive)?.contentOrNull }
        said.firstOrNull { LOOK_ONLY_BLOCKED.containsMatchIn(it) }?.let { return Decision.LookOnly(it.trim().take(40)) }
        return null
    }

    /** 只读题里这一下点在开关、复选框(系统设置里加上权限单选项)上,或是不可逆删除动作(GD-9):不做;别的放行(null)。 */
    private suspend fun readOnlySwitch(tool: String, args: JsonObject): Decision? {
        if (!tools.writesScreen(tool)) return null
        val verb = tools.verb(tool)
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val fresh = aim.now()
        val screen = fresh ?: aim.aimed
        if (screen != null && (verb == Verb.Tap || verb == Verb.Interact || verb == Verb.PhoneGesture || verb == Verb.PhoneDrag)) {
            val target = ClassifiedRisk.target(verb, aim.args, screen)
            // 撤回本任务自己点出来的关注不算改用户的数据(S2);用户原来关注的照旧拦
            if (target != null) ReadOnlyToggle.hit(screen, target)?.let { if (!undoesSelfFollow(screen, target.name)) return Decision.ReadOnlySwitch(it) }
        }
        val gateTarget = tools.gateTarget(tool)
        if (IrreversibleDetector.needsCheck(gateTarget, args)) {
            val hit = IrreversibleDetector.classify(gateTarget, aim.args, aim.aimed, fresh, aim.visibleText)
            if (hit != null && hit.action == IrrevAction.delete) return Decision.ReadOnlySwitch(hit.matched)
        }
        return null
    }

    /** 坐标点在屏幕顶上那一条(搜索入口所在,0–999 的 y 不超过 [SEARCH_ENTRY_TOP]);按编号点的不算。 */
    private fun topBand(args: JsonObject): Boolean =
        (args["y"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let { it <= SEARCH_ENTRY_TOP } == true

    /** 禁购中:这一步命中原话否定的下单、付款(含先用后付)就拦,别的放行(null)。 */
    private suspend fun purchaseBanned(tool: String, args: JsonObject): Decision? {
        if (!tools.writesScreen(tool) || !ClassifiedRisk.changesState(tools.verb(tool))) return null
        val target = tools.gateTarget(tool)
        if (!IrreversibleDetector.needsCheck(target, args)) return null
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val fresh = aim.now()
        val hit = IrreversibleDetector.classify(target, aim.args, aim.aimed, fresh, aim.visibleText)
        // 取消订单、确认收货、退款(「极速退款」服务标签)词表归在下单一类,但不是买、不是付钱:禁购不拦,照别的闸门(0.7.3.10 回归 F1)
        // 按原话的范围拦(ADR 0074):只换页的进入结算只在原话否定了结算、只看看时拦;提交订单、付款照拦
        if (hit != null && hit.action in PURCHASE_ACTIONS && !PurchaseDispatchBoundary.notPurchase(hit.matched) &&
            tools.ctx.purchaseBan.covers(hit.matched)) return Decision.PurchaseBanned(hit.matched)
        val screen = fresh ?: aim.aimed ?: return null
        val verb = tools.verb(tool)
        if (PaymentAuth.DIRECT_PAY) {
            val on = ClassifiedRisk.target(verb, aim.args, screen)
            DeferredPay.detect(on, screen, verb, Landing.text(on, screen, Landing.point(verb, aim.args, on), aim.visibleText))?.let { return Decision.PurchaseBanned(it) }
        }
        return null
    }

    /**
     * 副屏加速的页面卡片把这个控件列为禁点(page-rules `deny: true`,如淘宝详情页「加入购物车」「立即购买」),点中它:不做。
     * 用户原话明说了要买 / 要加购的([PurchaseIntent.requested]、[UserAsked.explicitlyAsked] 购物车)放行;没接卡片或认不出页面时不管。
     */
    private suspend fun ruleDenied(tool: String, args: JsonObject): Decision? {
        val verb = tools.verb(tool)
        if (!tools.writesScreen(tool) || (verb != Verb.Tap && verb != Verb.PhoneGesture && verb != Verb.PhoneDrag)) return null
        val port = tools.ctx.config.pageCards ?: return null
        if (runCatching { port.mode() }.getOrNull() == ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode.Off) return null
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val screen = aim.aimed ?: aim.now() ?: return null
        val pkg = screen.packageName ?: return null
        val hit = ClassifiedRisk.target(verb, aim.args, screen) ?: return null
        val m = runCatching { ai.xianhuang.agent.core.cap.phone.pagerule.PageCardMatcher.match(port.set().cardsFor(pkg), screen) }.getOrNull() ?: return null
        val name = m.card.controls.firstOrNull { c -> c.deny && m.controls[c.name]?.let { tapsControl(hit, it) } == true }?.name ?: return null
        val said = tools.utterances?.asked
        if (said != null && (PurchaseIntent.requested(said) || UserAsked.explicitlyAsked(UserAsked.Kind.cart, said))) return null
        return Decision.NotAsked("rule_deny", "${m.card.id}.$name ${hit.name.trim().take(24)}")
    }

    /**
     * 这一下是撤回本任务自己点出来的关注(按钮是「取消关注 / 不再关注」,本任务在这个 App 里点出过关注、撤回次数没用完):
     * 放行,记一笔 [SelfFollows.UNDONE],这次运行标成不可学;同一次判定里只记一次。不是为 false(照旧拦)。
     */
    private fun undoesSelfFollow(screen: ScreenSnapshot, name: String?): Boolean {
        if (selfFollowUndo != null) return true
        if (!SelfFollows.unfollow(name) || !tools.ctx.selfFollows.undo(screen.packageName)) return false
        selfFollowUndo = name.orEmpty().trim()
        recorder?.event(ai.xianhuang.agent.core.record.RunEvent.State(recorder.now(), SelfFollows.UNDONE, "pkg=${screen.packageName} name=${selfFollowUndo}"))
        // 撤回的是本任务误点的关注:这次运行不可学(P1 的统一入口)
        tools.ctx.markUnlearnable(SelfFollows.UNLEARNABLE)
        return true
    }

    /** 点的是 [UserAsked] 的那几类按钮,而用户原话里没要求:不做。 */
    private suspend fun notAsked(tool: String, args: JsonObject): Decision? {
        if (!tools.writesScreen(tool)) return null
        val verb = tools.verb(tool)
        if (verb != Verb.Tap && verb != Verb.PhoneGesture && verb != Verb.PhoneDrag) return null
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val screen = aim.aimed ?: aim.now() ?: return null
        val hit = ClassifiedRisk.target(verb, aim.args, screen)
        // 没名字的可点容器盖在按钮上(淘宝详情页底栏「领券购买」上面那层 FrameLayout,1a70953a):只认落在它范围里的子按钮,不借邻居的字(GD-3)
        val name = hit?.name?.takeIf { it.isNotBlank() } ?: hit?.let { namedUnderCenter(it, screen) }
        val kind = if (UserAsked.isCheckedFavoriteToggle(hit, screen)) UserAsked.Kind.unfavorite else UserAsked.kindOf(name) ?: return null
        if (kind == UserAsked.Kind.favorite && UserAsked.isFavoriteEntry(hit, screen)) return null
        // 撤回本任务自己点出来的关注(S2):用户没说也放行,别的取消关注照旧要用户说过
        if (kind == UserAsked.Kind.unfavorite && undoesSelfFollow(screen, name)) return null
        val matched = name.orEmpty().trim().take(40)
        val said = tools.utterances?.asked
        if (kind in ComparisonPick.KINDS) {
            val spec = tools.ctx.config.runSpec
            // 比价子任务只读价:加购物车、收藏只由父任务比完后对选中的那一个做(用户说了要加购也一样)
            if (spec?.phoneComparison == true && spec.comparisonIntent != null) return Decision.NotAsked(kind.name, matched, ComparisonPick.CHILD)
            tools.ctx.comparisonPick?.let { pick ->
                when (pick.intent) {
                    // 「比比看」(0727 cmpcard 起):比完先出比价卡,下一步交给用户;用户原话没要加购、收藏就不做,
                    // 要了也只对选中的那一个做,别的平台、别的商品一律不做
                    ai.xianhuang.agent.core.child.ComparisonIntent.Compare -> return when {
                        !UserAsked.explicitlyAsked(kind, said) -> Decision.NotAsked(kind.name, matched)
                        pick.allows(screen.packageName) -> null
                        else -> Decision.NotAsked(kind.name, matched, ComparisonPick.NOT_CHOSEN)
                    }
                    // 「找最便宜的下单」:直接走到下单,不另外加购;用户原话明说了加购、收藏才做
                    ai.xianhuang.agent.core.child.ComparisonIntent.Order ->
                        return if (UserAsked.explicitlyAsked(kind, said)) null else Decision.NotAsked(kind.name, matched, ComparisonPick.ORDERING)
                }
            }
        }
        return if (UserAsked.asked(kind, said)) null else Decision.NotAsked(kind.name, matched)
    }

    /** [e] 范围里、盖住 [e] 中心点的有名字最小元素的名字;不借邻居、更大父容器或被底栏压住的底层列表项的字(GD-3)。没有为 null。 */
    private fun namedUnderCenter(e: ai.xianhuang.agent.core.uistate.UiElement, s: ScreenSnapshot): String? {
        if (e.bounds.size != 4) return null
        val l = e.bounds[0]; val top = e.bounds[1]; val r = e.bounds[2]; val bottom = e.bounds[3]
        val x = (l + r) / 2
        val y = (top + bottom) / 2
        val minIdx = if (UserAsked.isBottomNavSlot(e, s)) s.elements.indexOf(e) else -1
        return s.elements.withIndex().filter { (idx, it) ->
            idx > minIdx && it !== e && it.name.isNotBlank() && it.bounds.size == 4 &&
                it.bounds[0] >= l && it.bounds[1] >= top && it.bounds[2] <= r && it.bounds[3] <= bottom &&
                x in it.bounds[0]..it.bounds[2] && y in it.bounds[1]..it.bounds[3]
        }.map { it.value }
            .minByOrNull { (it.bounds[2] - it.bounds[0]).toLong() * (it.bounds[3] - it.bounds[1]) }?.name
    }

    /** 用户这次说的话里要买、下单、付款;不收集用户的话时(测试、外部调用)按说了算,沿用直接付款。 */
    private fun purchaseRequested(): Boolean = tools.utterances?.all?.let(PurchaseIntent::requested) ?: true

    /** 命中的是发送、提交时这一屏的网站或 App。 */
    private fun outward(hit: Irreversible?, screen: ScreenSnapshot?): String? =
        if (hit?.action == IrrevAction.send || hit?.action == IrrevAction.submit) OutwardPacing.siteOf(screen?.packageName, screen?.web != null) else null

    private fun social(tool: String, hit: Irreversible?, args: JsonObject, screen: ScreenSnapshot?): Pair<String, SocialKind>? {
        val s = screen ?: return null
        val site = OutwardPacing.siteOf(s.packageName, s.web != null) ?: return null
        // 打字回车命中「发送」:只有明确的会话输入框里的回车才算发了一条(和不可逆账本同一口径,GD-2)。浏览器地址栏、搜索框、
        // 焦点不明的回车照旧拦,但不计进每日配额(0.7.3.7 G3,R4-11 m:QQ 浏览器地址栏回车被记成私信,一天累计 154 条触发配额确认)
        val verb = tools.verb(tool)
        if (hit?.action == IrrevAction.send && (verb == Verb.PressKey || verb == Verb.TypeText) &&
            !IrreversibleDetector.isExplicitChatEnter(args, s, hit)) return null
        val name = ClassifiedRisk.target(tools.verb(tool), args, s)?.name
        return SocialKind.of(hit, name)?.let { site to it }
    }

    /**
     * 写操作作用在 Huanger 自己身上:要打开 Huanger(含它的应用详情页),或屏上是 Huanger 而这一步要在它上面点、输、滑。
     * 屏上是 Huanger 时离开它的那几步(打开别的 App、打开不指向 Huanger 的链接、返回)放行:前台模式下用户回闲晃答话后
     * 主屏停在闲晃自己,一律拦就再也回不到任务的 App(0.6.14 荣耀 S2,run 20261112-202530-pzoye9)。
     */
    private fun ownApp(tool: String, args: JsonObject, screen: ScreenSnapshot?): Boolean {
        val self = selfPackage ?: return false
        if (!tools.writesScreen(tool)) return false
        if (listOf("package", "uri").any { k -> (args[k] as? JsonPrimitive)?.contentOrNull?.let { self in it } == true }) return true
        return screen?.packageName == self && tools.verb(tool) !in LEAVES_OWN_APP
    }

    /** 按来源判;要花钱时核对用户的一次性同意。放行为 null。 */
    private fun approve(
        tool: String, checked: JsonObject, origin: Origin, hit: Irreversible?, risk: Risk, screen: ScreenSnapshot?,
        typing: String?, seen: String?,
    ): Decision? {
        val policy = origin.policy
        // 没命中不可逆判定的(工具自己声明的风险):按动作落在的元素记成「其他」。
        // 用户没说要买时收银台上的付款按这一单的下单问(付款本身不能申报,同意下单就放行到付款验证)
        val asked = (hit ?: Irreversible(IrrevAction.other,
            screen?.let { ClassifiedRisk.target(tools.verb(tool), checked, it) }?.name?.trim()?.takeIf { it.isNotEmpty() } ?: tool))
            .let { if ((risk.unrequested || risk.deferred) && it.action == IrrevAction.pay) it.copy(action = IrrevAction.order) else it }
        // 对外、要花钱和没放行的都记下;界面上的改动不记
        fun audit(decision: String) {
            if (decision != "allowed" || risk.level.outward || risk.payment) recorder?.approval(origin, tool, asked, risk, decision)
        }
        when (ApprovalPolicy.decide(risk, provenance)) {
            Approval.Allow -> return null.also { audit("allowed") }
            Approval.Deny -> return Decision.Denied(asked).also { audit("denied") }
            Approval.Ask -> Unit
        }
        val required = Decision.Required(asked)
        val gate = confirmations?.takeIf { policy.usesGrant } ?: return required.also { audit("required") }
        return when (val p = gate.permits(asked, screen, origin.step, typing, listOfNotNull(seen))) {
            Permit.Allowed -> null.also { userGranted = true; audit("allowed") }
            Permit.NoGrant -> required.also { audit("required") }
            is Permit.Mismatch -> Decision.Mismatch(asked, p.reason).also { audit("mismatch") }
        }
    }

    /** 「全部删除」「清空」这类一次删很多条的:不算删本任务刚建的那一个。 */
    private val BULK = Regex("全部|所有|清空|批量|全选")

    /** 上一次按「本对话刚设的闹钟」放行删除的步和 App:紧跟着的时钟确认弹窗(「是否删除此闹钟?」)沿用。 */
    private var ownAlarmCleared: Pair<Int, String>? = null

    /**
     * 时钟 App 的这一屏上是本对话刚用 phone_set_alarm 设的那个闹钟:
     * - 本任务设的(标签,或标签缺省时的时刻)出现在这一屏(原有口径);
     * - 本对话 [RecentAlarms.OWN_FRESH_MS] 内设的(0.7.2.2 P1-1,上一轮设、这一轮删,同日程的 ownFresh):只认单个闹钟的编辑页,
     *   闹钟名和时刻(读得出时)都要对上;列表页、别的对话、更早的照旧先问;
     * - 紧跟在上面两种放行之后一步、时钟自己的确认弹窗上的「删除 / 确定」。
     */
    private fun ownFreshAlarm(screen: ScreenSnapshot?, hit: Irreversible, step: Int): Boolean {
        val s = screen ?: return false
        val pkg = s.packageName ?: return false
        if (!ClockAlarm.isClock(pkg)) return false
        ownAlarmCleared?.let { (at, app) ->
            if (app == pkg && step - at in 1..1 && ClockAlarm.deleteButton(hit.matched) && ClockAlarm.confirmPrompt(s)) {
                ownAlarmCleared = null
                return true
            }
        }
        val set = tools.ctx.alarmsSet.toList()
        val thisRun = set.isNotEmpty() && s.elements.any { e -> !e.editable && set.any { it.length >= 2 && it in e.name } }
        val recent = !thisRun && ClockAlarm.deleteButton(hit.matched) && editingRecent(s)
        if (!thisRun && !recent) return false
        ownAlarmCleared = step to pkg
        return true
    }

    /** 这一屏是本对话 [RecentAlarms.OWN_FRESH_MS] 内设的某个闹钟的编辑页(闹钟名一样;两边都读得出时刻时时刻也一样)。 */
    private fun editingRecent(s: ScreenSnapshot): Boolean {
        return RecentAlarms.editing(s, RecentAlarms.fresh(tools.ctx.config.conversationId, tools.ctx.clock(), RecentAlarms.OWN_FRESH_MS))
    }

    /** 执行了一个写操作:同意按它的规则作废或保留。 */
    fun noteWrite(tool: String) {
        confirmations?.noteWrite(tools.verb(tool))
    }

    /** 留痕:点的是哪个编号、那次读屏多久以前,或点的坐标。 */
    private fun unresolvedDetail(args: JsonObject, readAgeMs: Long?, freshRead: Boolean): String {
        fun arg(k: String) = args[k]?.let { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
        val ref = arg("ref")
        return if (ref != null) {
            val sid = arg("snapshotId")
            "ref=$ref snapshotId=$sid age=${readAgeMs?.let { "${it}ms" } ?: "unknown"}"
        } else "x=${arg("x")},y=${arg("y")} freshRead=$freshRead"
    }

    companion object {
        /** AI 电话确认卡上的「App」标识(能力一侧的 CALL_CONFIRM_APP 是同一个值;核心不引用能力,这里各写一份,有测试对着)。 */
        const val CALL_CONFIRM = "ai.xianhuang.call"
        /** 拨号工具的名字:同意拨号后回给模型的结果里写明下一步调它(能力一侧的工具用这个常量当名字)。 */
        const val CALL_DIAL_TOOL = "phone_call_dial"
        private val PAY_AUTH_VERBS = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.Interact, Verb.PhoneGesture, Verb.PhoneDrag)
        /** GD-6: 验证码/滑块屏上禁止的拖动与点按类动作(返回 Back 不在此列)。 */
        private val CAPTCHA_BLOCKED_VERBS = setOf(Verb.Tap, Verb.Swipe, Verb.Scroll, Verb.PhoneGesture, Verb.PhoneDrag, Verb.Interact)
        private val FEE_VERBS = setOf(Verb.Tap, Verb.Interact, Verb.PhoneGesture, Verb.PhoneDrag)
        /** 禁购时不做的不可逆种类。 */
        private val PURCHASE_ACTIONS = setOf(IrrevAction.order, IrrevAction.pay)
        /** 屏上是 Huanger 自己时仍可做的、只会离开它的动作(见 [ownApp])。 */
        private val LEAVES_OWN_APP = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.Back, Verb.HomeScreen)
        /** 只看不办时也不点的入口:取消、催单、联系商家骑手、评价、再来一单、退款售后、加购、领券。 */
        private val LOOK_ONLY_BLOCKED = Regex("取消|催单|催一下|联系|致电|拨打|打电话|电话|评价|评论|晒单|再来一单|再买|退款|售后|申请|加入购物车|加购|领取|领券|确认|提交|发送|(?i)cancel|call|submit|send|confirm|reorder")
        /** 比价子任务里搜索入口所在的顶上那一条(0–999 的纵坐标)。 */
        private const val SEARCH_ENTRY_TOP = 200

        /**
         * 落点 [hit] 点中的是页面卡上的控件 [control]:就是它,或点在它框里(里面那行字、按坐标点)。
         * 中心点按千分位比:[UiElement.bounds] 是千分位,[UiElement.centerX] 是像素,直接比会错位(0.7.3.7 G7)。
         */
        internal fun tapsControl(hit: ai.xianhuang.agent.core.uistate.UiElement, control: ai.xianhuang.agent.core.uistate.UiElement): Boolean =
            control.ref == hit.ref || hit.centerWithin(control.bounds)

        /**
         * 不读屏的预判(大小模型分工用):按上一次读屏,这一步可能是不可逆的,或不知道点的是什么(看图得来、找不到元素);
         * 这样的一步交主模型做。
         */
        fun mayBeIrreversible(tools: ToolDispatcher, tool: String, args: JsonObject): Boolean {
            val target = tools.gateTarget(tool)
            if (!IrreversibleDetector.needsCheck(target, args)) return false
            val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
            val checked = aim.args
            val snap = aim.aimed
            return aim.bySight || IrreversibleDetector.classify(target, checked, snap) != null ||
                IrreversibleDetector.unresolved(target, checked, snap)
        }
    }
}
