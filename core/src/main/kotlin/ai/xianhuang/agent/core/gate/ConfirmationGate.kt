package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.action.PaymentAuth
import ai.xianhuang.agent.core.action.PaymentResult
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import java.math.BigDecimal
import kotlin.math.abs
import ai.xianhuang.agent.core.tool.Verb

/** 模型申报的一次要花钱的操作;字段已去首尾空白、截短,界面上照此显示。[app] 是包名。 */
data class ConfirmationRequest(
    val action: IrrevAction, val target: String, val content: String, val amount: String?, val app: String,
    /** 同一对话里上一轮价格表里同一候选的价和这次申报的不同(见 [ai.xianhuang.agent.core.general.PriceTable.change]);没有为 null。 */
    val priceChange: ai.xianhuang.agent.core.general.PriceChange? = null,
)

sealed interface DeclareResult {
    /** 申报的 App 和前台不一致(或读不到前台),不交给用户。 */
    data object Mismatch : DeclareResult
    /** 本任务里用户已经拒绝过同一 App 的同类操作,不再问。 */
    data object Declined : DeclareResult
    /** 本任务里同一 App 同类操作的上一张确认卡没人答(超时),用户之后也还没说过话:不再问,但不是用户拒绝。 */
    data object Expired : DeclareResult
    /** 付款不走这里,走接管。 */
    data object Unsupported : DeclareResult
    data object Pending : DeclareResult
    /**
     * 同一任务里用户刚同意过删这个对象、那次同意因对象写法对不上屏幕作废了:这次如实重报的是同一个对象,
     * 沿用那次同意,不再问用户(0.7.2.9 r2 A6:同一 App + 删除 + 同一对象只确认一次)。已按这次申报记好同意。
     */
    data object Reused : DeclareResult
}

sealed interface Permit {
    data object Allowed : Permit
    /** 没有同意。 */
    data object NoGrant : Permit
    /** 有同意,但和这一步对不上(或已过期);这次同意已作废。 */
    data class Mismatch(val reason: String) : Permit
}

/**
 * 用户对一次要花钱的操作的同意(询问时只有付款要问):只放行紧接着的那一个匹配操作。
 * 同意绑定申报内容:同一前台 App、同类动作、对象出现在屏上(发送时在标题栏),发送时要发的字与申报相等,
 * 应付上下文里申报的金额在屏上;普通页面上的价格、待遇和区间不是应付金额,不参与核对;
 * 下一次命中的不可逆操作无论对不对得上都用掉它。中间做了打字以外的写操作(包括返回、打开 App)、
 * 或过了 [MAX_STEPS] 步,同意作废。只能同意这一次;只在一次任务内有效,任务开始和结束时 [reset]。
 * 例外:不花钱的删除(见 [taskWide])卡上多一项「本次任务内都允许」;用户这样选了之后,同类([SameKind]:动作、App、对象)
 * 的删除本任务里不再问([declare] 直接沿用、[permits] 对象在屏上就放行),同样到任务结束为止。
 * 花钱的(下单、提交、付款)、取消订单 / 订座、关闭服务 / 解约永远没有这一项,每次都问。
 * 任务循环和界面回答可能在不同线程,读写都加锁。
 */
class ConfirmationGate(
    /**
     * 同意下单时按一整笔订单算(闲晃直接付款的策略,见 [PaymentAuth.DIRECT_PAY]):这笔订单后面的提交订单、付款、选卡、
     * 确认付款都放行,不再一步一问;金额、收款方变了才重新问。到付款验证页或交给用户付款时结束。
     */
    private val orderFlow: () -> Boolean = { PaymentAuth.DIRECT_PAY },
) {
    /** [order]:按整笔订单放行的同意;[used]:已经放行过至少一步;[step]:同意或最近一次放行所在的步。 */
    private class Grant(val request: ConfirmationRequest, var step: Int, val order: Boolean = false, var used: Boolean = false) {
        /**
         * 同意之后要做的那一步落在了闲晃自己的界面上(见 [awayOnOwnScreen]):回到原处要走的几步(回桌面、打开 App、重新长按出菜单)
         * 不让这次同意作废,期限放长到 [AWAY_STEPS];别的照旧——只放行一次,下一个命中的不可逆操作不论对不对得上都用掉它。
         */
        var away: Boolean = false
        val maxSteps get() = if (away) AWAY_STEPS else MAX_STEPS
    }

    private var pending: ConfirmationRequest? = null
    private var grant: Grant? = null
    /**
     * 用户同意删除的那个对象(0.7.2.1 荣耀回归问题 9:删一个闹钟,列表 › 编辑页 › 删除按钮 › 确认弹窗连弹 5 张卡):
     * 同意用过一次后记下 App、对象和最近一次放行的步。之后同一 App 里的删除,对象还在屏上(或紧跟上一步的确认弹窗)就放行,
     * 别的对象、别的 App、隔太久([DELETE_FOLLOW_STEPS])的照常先问。不受中间的点按、返回影响;任务开始和结束时清掉。
     */
    private class AgreedDelete(val request: ConfirmationRequest, var step: Int, var screenId: String?)
    private var agreedDelete: AgreedDelete? = null
    private val declined = mutableSetOf<Pair<IrrevAction, String>>()
    /** 用户同意过、但因对象对不上屏幕作废的那次删除(同意本身是真的);下一次如实重报同一对象时沿用,只用一次。 */
    private var voidedDelete: ConfirmationRequest? = null
    private var voidedDeleteStep: Int = 0
    /**
     * [declined] 里因确认卡超时(没人答)记下的那些 → 超时时用户说过几句话(0.7.2.9 13R A3:超时被说成「你选择了不同意」)。
     * 用户之后又说了话(「继续」「再删一次」)就可以重新问一次;没说话前和拒绝一样不再问,但结果按超时说。
     */
    private val expired = mutableMapOf<Pair<IrrevAction, String>, Int>()
    /**
     * 修法 D 第 2 项(r2 M5-01):用户在卡上拒绝的那次申报和拒绝时用户说过几句话。之后用户又说了话、模型重新申报的对象或内容变了
     * (「把时间改成三点再发」),说明用户改了要求:清掉这条拒绝,重新出卡问一次(仍要用户在卡上同意,不放松任何边界)。
     * 内容没变、用户没再说话的照旧不再问。
     */
    private val declinedReq = mutableMapOf<Pair<IrrevAction, String>, Pair<ConfirmationRequest, Int>>()

    /** 正在问的那次能不能选「本次任务内都允许」(见 [taskWide])。 */
    private var pendingTaskWide = false
    /** 本任务内用户选过「本次任务内都允许」的那几类,每类留下当时的申报(放行时按它核对象在不在屏上)。 */
    private val taskGrants = mutableMapOf<SameKind, ConfirmationRequest>()

    /**
     * [step] 是申报所在的步数(沿用作废的删除同意时按它算过期);不知道时为 null,不沿用。
     * [userTurns] 是此刻用户在本任务里说过几句话(超时后再问要用户又说过话)。
     */
    @Synchronized fun declare(
        req: ConfirmationRequest, foregroundApp: String?, step: Int? = null, userTurns: Int = 0,
        /** 这次确认给不给「本次任务内都允许」;调用方按 [taskWide] 给,这里再核一遍。 */
        taskWide: Boolean = false,
    ): DeclareResult {
        if (req.action == IrrevAction.pay) return DeclareResult.Unsupported
        val key = req.action to req.app
        expired[key]?.let { at ->
            if (userTurns > at) { expired -= key; declined -= key } else return DeclareResult.Expired
        }
        declinedReq[key]?.let { (before, at) ->
            if (userTurns > at && changedRequest(before, req)) { declined -= key; declinedReq -= key }
        }
        if (key in declined) return DeclareResult.Declined
        if (foregroundApp == null || foregroundApp != req.app) return DeclareResult.Mismatch
        // 本任务内用户选过「本次任务内都允许」的同类(同一 App、同一对象的删除):不再问,按这次申报记好同意
        if (step != null && taskWide(req) && sameKind(req) in taskGrants) {
            pending = null
            grant = Grant(req, step)
            return DeclareResult.Reused
        }
        val v = voidedDelete
        voidedDelete = null
        if (v != null && step != null && sameDeleteObject(v, req) && step - voidedDeleteStep in 0..MAX_STEPS) {
            pending = null
            grant = Grant(req, step)
            return DeclareResult.Reused
        }
        pending = req
        pendingTaskWide = taskWide && taskWide(req)
        return DeclareResult.Pending
    }

    /** 同一 App 的删除、内容写的是同一个对象(去标点后相同,或一个包含另一个且至少 4 个字)。 */
    private fun sameDeleteObject(a: ConfirmationRequest, b: ConfirmationRequest): Boolean {
        if (a.action != IrrevAction.delete || b.action != IrrevAction.delete || a.app != b.app) return false
        val x = loose(a.content); val y = loose(b.content)
        if (x.length < 4 || y.length < 4) return false
        return x == y || x in y || y in x
    }

    /** [step] 是回答所在的步数,过期按它算。 */
    fun decide(approved: Boolean, step: Int = 0) {
        decide(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny, step)
    }

    /** 按用户的选择记一次性同意。[timedOut]:卡片没人答(不是用户拒绝),[userTurns] 是那时用户说过几句话。 */
    @Synchronized fun decide(choice: ConfirmChoice, step: Int, timedOut: Boolean = false, userTurns: Int = 0) {
        val req = pending ?: return
        pending = null
        val key = req.action to req.app
        if (!choice.approved) {
            declined += key
            if (timedOut) expired[key] = userTurns else expired -= key
            if (!timedOut) declinedReq[key] = req to userTurns
            return
        }
        // 本次任务内都允许:记下这一类;这一次照旧留一次性同意,紧接着的这一步按原样核对
        if (choice == ConfirmChoice.Task && pendingTaskWide && taskWide(req)) taskGrants[sameKind(req)] = req
        pendingTaskWide = false
        grant = Grant(req, step, order = req.action == IrrevAction.order && orderFlow())
    }

    /**
     * 不动屏幕的那一步(AI 电话拨号)来取用户刚在卡上同意的申报:[app] 是那类事的标识(不是前台 App)。
     * 有同意、是这一类、没过期就交出并用掉;是这一类但过期了也用掉、不交出;不是这一类的同意原样留着。
     * 只交出申报本身,对不对得上由取的一方按内容核对(号码、要问的事)。
     */
    @Synchronized fun takeOffScreen(app: String, step: Int): ConfirmationRequest? {
        val g = grant?.takeIf { it.request.app == app } ?: return null
        grant = null
        return g.request.takeIf { step - g.step <= g.maxSteps }
    }

    /** 本任务里用户选过「本次任务内都允许」的申报(界面、测试看);没有为空。 */
    val taskGranted: List<ConfirmationRequest> @Synchronized get() = taskGrants.values.toList()

    /** 这笔订单走到了付款验证页,或付款交给了用户:按整笔订单的同意到此为止。 */
    @Synchronized fun closeOrder() {
        if (grant?.order == true) grant = null
    }

    /** 按整笔订单的同意还在(这笔订单后面的步骤不再问)。 */
    val orderOpen: Boolean @Synchronized get() = grant?.order == true

    /**
     * 又申报了正在放行的这一笔订单(同一金额、同一收款方,在同一 App 或它拉起的付款 App):不再问用户,沿用那次同意。
     */
    @Synchronized fun sameOrder(req: ConfirmationRequest): Boolean {
        val g = grant?.takeIf { it.order } ?: return false
        val r = g.request
        val a = r.amount?.let { PaymentResult.amountOf(it) }
        val b = req.amount?.let { PaymentResult.amountOf(it) }
        val sameAmount = a != null && b != null && a.compareTo(b) == 0
        val samePayee = samePayee(r.target, req.target)
        return sameAmount && samePayee && (req.app == r.app || payApp(req.app))
    }

    /**
     * 取消订单:不花钱,模型申报成 other / order / delete / submit 哪一类都认(上一次是 other、再一次是 order 就是这样被拒了两回);
     * 不核金额和收款方(屏上的订单价不是要付的钱),只认同一 App、没过期;这次同意一定用掉(包括整笔订单的下单同意:
     * 下单同意不留着给后面真的下单用)。
     */
    private fun cancelPermits(g: Grant, hit: Irreversible, screen: ScreenSnapshot?, step: Int): Permit {
        grant = null
        val r = g.request
        val reason = when {
            r.action !in CANCEL_KINDS -> "approved ${r.action.name} but this step is a cancel (${hit.matched})"
            step - g.step > (if (g.order) ORDER_STEPS else MAX_STEPS) -> "the approval expired"
            screen?.packageName == null || screen.packageName != r.app -> "approved in ${r.app} but the screen shows ${screen?.packageName ?: "unknown"}"
            else -> return Permit.Allowed
        }
        return Permit.Mismatch(reason)
    }

    /**
     * 整笔订单的同意:付款也放行(这一步就是这笔订单的付款);同一 App 或它拉起的付款 App、银行 App;
     * 屏上有金额时要有申报的那个数;屏上写着收款方时要和申报的对象对得上。不对就作废,重新问。
     */
    private fun orderPermits(g: Grant, hit: Irreversible, screen: ScreenSnapshot?, step: Int): Permit {
        val r = g.request
        val pkg = screen?.packageName
        val reason = when {
            step - g.step > ORDER_STEPS -> "the approval for this order expired ($ORDER_STEPS steps without an order or payment step)"
            hit.action !in ORDER_ACTIONS -> "approved an order but this step is ${hit.action.name}"
            pkg == null || (pkg != r.app && !payApp(pkg)) -> "approved in ${r.app} but the screen shows ${pkg ?: "unknown"}"
            !orderAmountShown(r.amount, screen) -> "the amount on the screen is not the approved ${r.amount ?: "(none)"}"
            !payeeMatches(r.target, screen) -> "the payee on the screen is not ${r.target}"
            else -> {
                g.step = step
                g.used = true
                return Permit.Allowed
            }
        }
        grant = null
        return Permit.Mismatch(reason)
    }

    /** 收银台、银行 App:下单的 App 拉起它们付这一笔。 */
    private fun payApp(pkg: String) = ai.xianhuang.agent.core.action.PayApps.cashierOrBank(pkg)

    /** 屏上带币种的金额(或支付宝那种单独一行的「598.00」)里有申报的那个数;屏上没有金额(选卡面板)不算对不上。 */
    private fun orderAmountShown(amount: String?, s: ScreenSnapshot): Boolean {
        val declared = amount?.let { PaymentResult.amountOf(it) } ?: return false
        val shown = s.elements.filter { !it.editable && !it.hint }.flatMap { amounts(it.name) + PaymentResult.amountsIn(Hant.fold(it.name)) }
        return shown.isEmpty() || shown.any { it.compareTo(declared) == 0 }
    }

    /** 屏上写着收款方(收款方、支付给、付款给、商户)时,它和申报的对象对得上。 */
    private fun payeeMatches(target: String, s: ScreenSnapshot): Boolean {
        val payees = s.elements.mapNotNull { e -> PAYEE.find(Hant.fold(e.name))?.groupValues?.get(2) }.filter { norm(it).length >= 2 }
        return payees.isEmpty() || payees.any { samePayee(it, target) }
    }

    /** 去掉「有限公司」「科技」一类通用字样后,两边至少有连着的几个字一样(太短就要求包含)。 */
    private fun samePayee(a: String, b: String): Boolean {
        val x = core(a); val y = core(b)
        if (x.length < 2 || y.length < 2) {
            val na = norm(Hant.fold(a)); val nb = norm(Hant.fold(b))
            return na.isNotEmpty() && nb.isNotEmpty() && (na in nb || nb in na)
        }
        return commonRun(x, y) >= minOf(PAYEE_MATCH, x.length, y.length)
    }

    private fun core(s: String) = norm(Hant.fold(s)).replace(GENERIC_NAME, "")

    private fun commonRun(a: String, b: String): Int {
        var best = 0
        for (i in a.indices) for (j in b.indices) {
            var k = 0
            while (i + k < a.length && j + k < b.length && a[i + k] == b[j + k]) k++
            if (k > best) best = k
        }
        return best
    }

    /**
     * [screen] 是此刻的一屏;[typing] 是这一步要输入并回车的文字(type_text 时)。
     * [seen] 是看图找到的点复看确认过的所见文字:读屏里没有文字(自绘界面)时,对象可以对它核,
     * 要发的字读不到也就不核(画面上的字核不了)。有同意时不论结果都用掉它。付款永远不放行。
     */
    @Synchronized fun permits(hit: Irreversible, screen: ScreenSnapshot?, step: Int, typing: String? = null, seen: List<String> = emptyList()): Permit {
        if (grant == null && followsAgreedDelete(hit, screen, step)) return Permit.Allowed
        val g = grant ?: return if (taskAllows(hit, screen, seen)) Permit.Allowed else Permit.NoGrant
        if (IrreversibleDetector.isCancelHit(hit)) return cancelPermits(g, hit, screen, step)
        if (g.order) return orderPermits(g, hit, screen, step)
        grant = null
        val r = g.request
        val reason = when {
            hit.action == IrrevAction.pay -> "payment is never approved here"
            step - g.step > g.maxSteps -> "the approval expired (${g.maxSteps} steps)"
            hit.action != r.action -> "approved ${r.action.name} but this step is ${hit.action.name}"
            screen?.packageName == null || screen.packageName != r.app -> "approved in ${r.app} but the screen shows ${screen?.packageName ?: "unknown"}"
            !targetShown(r, screen, hit) && !(textless(screen) && seenShows(r, seen)) && !sameClockAlarm(r, screen, hit) && !deleteContentShown(r, screen, hit) ->
                "the target \"${r.target}\" is not shown " + (if (r.action == IrrevAction.send) "in the title area" else "on the screen")
            r.action == IrrevAction.send && !contentMatches(r.content, screen, typing) && !(textless(screen) && seenShows(r, seen)) -> "the text to send is not exactly what was approved"
            amountBinds(hit, screen) && !(hit.action == IrrevAction.delete && r.action == IrrevAction.delete && r.amount == null) && !amountShown(r.amount, screen, hit.matched) -> "the approved amount ${r.amount ?: "(none)"} is not on the screen"
            else -> {
                if (r.action == IrrevAction.delete && hit.action == IrrevAction.delete) agreedDelete = AgreedDelete(r, step, screen.snapshotId)
                return Permit.Allowed
            }
        }
        // 一次性同意对不上这一步,但这一步属于用户选过「本次任务内都允许」的那类:放行(一次性同意已作废)
        if (taskAllows(hit, screen, seen)) return Permit.Allowed
        // 删除的同意因「对象不在屏上」作废:记下用户同意删的是什么,模型如实重报同一个对象时不再问用户(见 [declare])
        if (r.action == IrrevAction.delete && hit.action == IrrevAction.delete && reason.startsWith("the target")) {
            voidedDelete = r
            voidedDeleteStep = step
        }
        return Permit.Mismatch(reason)
    }

    /**
     * 这一步属于用户选过「本次任务内都允许」的那类:是删除(不是取消订单、关闭服务 / 解约)、同一 App、
     * 屏上没有应付金额,当时申报的对象在屏上(自绘界面对复看确认过的所见文字核)。
     */
    private fun taskAllows(hit: Irreversible, screen: ScreenSnapshot?, seen: List<String>): Boolean {
        if (taskGrants.isEmpty() || hit.action != IrrevAction.delete) return false
        if (IrreversibleDetector.isCancelHit(hit) || IrreversibleDetector.isRevokeServiceHit(hit)) return false
        val s = screen ?: return false
        val pkg = s.packageName ?: return false
        if (IrreversibleDetector.hasPayableAmount(s)) return false
        return taskGrants.values.any { r ->
            r.app == pkg && (targetShown(r, s, hit) || (textless(s) && seenShows(r, seen)) || sameClockAlarm(r, s, hit))
        }
    }

    /**
     * 0.7.2.9 r2 A6(4 台机都复现):删一个闹钟,卡上对象写成「时钟 App 闹钟列表」,要删的那个写在内容里
     * (「删除 08:49「拿衣服」（只响一次）这条闹钟」),多选模式下点底部「删除」判对象不在屏上、同意作废又弹一张。
     * 删除时内容里点名的东西都在屏上也算对得上:写到的时刻(「08:49」)和引号里的名字(「拿衣服」)每一个都要在屏上不可编辑的字里,
     * 至少点名一样;只有泛泛的一句(「删除这条闹钟」)不算。不用宽松比对(「只响一次」人人都有)。只管删除,发送、下单照旧只认对象。
     */
    private fun deleteContentShown(r: ConfirmationRequest, s: ScreenSnapshot, hit: Irreversible): Boolean {
        if (r.action != IrrevAction.delete || hit.action != IrrevAction.delete || r.content.isBlank()) return false
        val times = ClockAlarm.timesIn(r.content)
        val names = QUOTED.findAll(r.content).map { norm(Hant.fold(it.groupValues[1])) }.filter { it.length >= 2 }.toList()
        if (times.isEmpty() && names.isEmpty()) return false
        val shown = s.elements.filter { !it.editable && !it.hint }.map { it.name }
        val shownTimes = shown.flatMap { ClockAlarm.timesIn(it) }.toSet()
        val shownText = shown.map { norm(Hant.fold(it)) }
        return times.all { it in shownTimes } && names.all { n -> shownText.any { n in it } }
    }

    /**
     * 同一个删除对象的后续步骤:同一 App、还是删除、离上次放行不超过 [DELETE_FOLLOW_STEPS] 步,
     * 且对象还在屏上,或这一步就是紧跟着的确认(弹窗里常只写「删除」「确定」,不带对象名)。
     */
    private fun followsAgreedDelete(hit: Irreversible, screen: ScreenSnapshot?, step: Int): Boolean {
        val a = agreedDelete ?: return false
        val r = a.request
        // 同一次读屏上再点一次删除不算后续步骤(那是又删一次,单次同意照旧只管一次)
        val ok = hit.action == IrrevAction.delete && screen?.packageName == r.app && screen.snapshotId != a.screenId &&
            step - a.step in 0..DELETE_FOLLOW_STEPS &&
            (targetShown(r, screen, hit) || sameClockAlarm(r, screen, hit) || (step - a.step <= 1 && CONFIRM_ONLY.matches(norm(hit.matched)) &&
                screen.elements.any { CONFIRM_PROMPT.containsMatchIn(it.name) }))
        if (!ok) return false
        a.step = step
        a.screenId = screen.snapshotId
        return true
    }

    /**
     * 0.7.2.2 荣耀回归 P1-1:卡上的对象常写成「闹钟列表」「编辑闹钟页面」,屏上对不上;用户同意删的是哪个闹钟,写在对象或内容里
     * (「删除 09:00「交电费 | 只响一次」这个闹钟」)。这一步是时钟 App 单个闹钟编辑页上的「删除闹钟」(或时钟自己的确认),
     * 正在编辑的闹钟名在申报的对象或内容里,申报里写了时刻时编辑页的时刻(读得出时)也要是它:就是同意过的那一个闹钟。
     * 列表页(一屏几个闹钟)、别的闹钟、别的 App、不是删除都不算。
     */
    private fun sameClockAlarm(r: ConfirmationRequest, s: ScreenSnapshot, hit: Irreversible): Boolean {
        if (r.action != IrrevAction.delete || hit.action != IrrevAction.delete) return false
        if (!ClockAlarm.isClock(r.app) || s.packageName != r.app || !ClockAlarm.deleteButton(hit.matched)) return false
        val label = ClockAlarm.editingLabel(s) ?: return false
        val said = r.target + " " + r.content
        if (norm(label) !in norm(said)) return false
        val asked = ClockAlarm.timesIn(said)
        val shown = ClockAlarm.editingTime(s)
        return asked.isEmpty() || shown == null || shown in asked
    }

    /** 读屏里一个带字的元素都没有(自绘界面、画布)。 */
    private fun textless(s: ScreenSnapshot) = s.elements.none { it.name.isNotBlank() }

    /** 申报的对象出现在复看确认过的所见文字里(至少两个字)。 */
    private fun seenShows(r: ConfirmationRequest, seen: List<String>): Boolean {
        val t = norm(r.target).take(MATCH_CHARS)
        return t.length >= 2 && seen.any { t in norm(it) }
    }

    /** 有一次已同意、还没用掉的操作(整笔订单的同意放行过第一步之后不算:后面的步骤照常做,不必单独先做)。 */
    val hasGrant: Boolean @Synchronized get() = grant?.let { !(it.order && it.used) } == true

    /** 用户同意了、还没被用掉的那次操作;没有为 null。 */
    val granted: ConfirmationRequest? @Synchronized get() = grant?.takeIf { !(it.order && it.used) }?.request

    /**
     * 执行了一个写操作:打字和清空输入框不影响同意,其余(点别处、滑动、返回、打开 App)让它作废。
     * 整笔订单的同意不受影响(选卡、返回、拉起付款 App 都是这笔订单里的事)。
     */
    @Synchronized fun noteWrite(verb: Verb?) {
        if (grant?.order == true) return
        // 同意删时钟里的某个闹钟后,从列表点进它的编辑页是去删它的路(0.7.2.2 P1-1):不作废,仍按 MAX_STEPS 过期,
        // 删的时候照样核对是不是同一个闹钟(见 sameClockAlarm)
        if (verb in NAVIGATES && grant?.request?.let { it.action == IrrevAction.delete && ClockAlarm.isClock(it.app) } == true) return
        // 用户是回到闲晃里答的卡:回到原处的那几步不算「做了别的」(见 [awayOnOwnScreen])
        if (grant?.away == true) return
        if (verb !in KEEPS_GRANT) grant = null
    }

    /**
     * 同意之后紧接着的那一步没做成,因为屏上是闲晃自己(桌面编辑复验 13r_c4b:没有悬浮窗权限时确认卡只能回闲晃里答,
     * 答完主屏停在闲晃;回桌面后长按菜单已经没了,要重新长按再点「移除」,而回桌面、长按都让同意作废,于是同一件事问了 3 次)。
     * 这不是模型去做了别的,是它还没法做:记下来,回到原处的导航不作废这次同意,期限按 [AWAY_STEPS] 算。
     * 核对一样不少:同一 App、同类动作、对象在屏上、金额和要发的字;仍然只放行一次。整笔订单的同意本来就不受导航影响,不用记。
     */
    @Synchronized fun awayOnOwnScreen() {
        grant?.takeIf { !it.order }?.away = true
    }

    @Synchronized fun reset() {
        pending = null
        grant = null
        agreedDelete = null
        voidedDelete = null
        declined.clear()
        declinedReq.clear()
        expired.clear()
        pendingTaskWide = false
        taskGrants.clear()
    }

    /**
     * 对象要在屏上不可编辑的文字里(输入框里打的不算),至少两个字;
     * 发送时只认屏幕顶部的标题栏(聊天对象的名字在那里),其余动作屏上任何地方都行。
     */
    private fun targetShown(r: ConfirmationRequest, s: ScreenSnapshot, hit: Irreversible? = null): Boolean {
        if (r.action != IrrevAction.send && looseShown(r.target, s)) return true
        if (r.action != IrrevAction.send && homeItemNamed(r.target, s, hit)) return true
        val t = norm(r.target).take(MATCH_CHARS)
        // 模型常把对象写成一句话、屏上的字放在引号里(「闲鱼订单里的「雅迪电动车」」):发送以外的动作,引号里的字在屏上也算
        val quoted = if (r.action == IrrevAction.send) emptyList()
        else QUOTED.findAll(r.target).map { norm(it.groupValues[1]).take(MATCH_CHARS) }.filter { it.length >= 2 }.toList()
        if (t.length < 2 && quoted.isEmpty()) return false
        return s.elements.any { e ->
            !e.editable && ((t.length >= 2 && t in norm(e.name)) || quoted.any { it in norm(e.name) }) &&
                (r.action != IrrevAction.send || (e.bounds.size == 4 && e.bounds[1] <= TITLE_BAND))
        }
    }

    /**
     * 要发的就是同意的那段话:点发送时某个输入框里的字和它相等,type_text 回车时要输入的字和它相等。
     * 申报被截短(以 … 结尾)时比前缀。
     */
    private fun contentMatches(content: String, s: ScreenSnapshot, typing: String?): Boolean {
        val capped = content.endsWith("…")
        val c = norm(content.removeSuffix("…"))
        fun same(x: String) = norm(x).let { if (capped) it.startsWith(c) else it == c }
        if (typing != null) return same(typing)
        return s.elements.any { it.editable && !it.hint && same(it.name) }
    }

    /**
     * 金额是否参与这次核对,和风险分类使用同一个应付上下文。明确下单、工具声明的金额动作始终要金额;
     * 普通提交、删除只有屏上有合计或付款面板时才要,避免把页面里的区间或待遇当成付款并反复要权。
     */
    private fun amountBinds(hit: Irreversible, s: ScreenSnapshot): Boolean = when (hit.action) {
        IrrevAction.order, IrrevAction.pay, IrrevAction.other -> true
        IrrevAction.send -> false
        IrrevAction.submit, IrrevAction.delete -> IrreversibleDetector.hasPayableAmount(s)
    }

    /**
     * 申报的金额只和屏上带币种(¥/￥、元、$)的数比:「已售25件」「满25减3」不算;输入框和提示语里的不算;
     * 紧挨着优惠、减、抵扣、运费、券、红包、已省(或带负号)的金额不算。
     * 有合计/实付/应付/总计时:可滚动区外的每个合计都要等于申报的金额;都在滚动区里时看离按钮最近的那个;
     * 合计字样在、金额读不出(同一行后面几段拼起来也读不出)时不放行。
     * 没有合计时要等于可滚动区之外最大的那个金额。申报里没有数字不放行。
     */
    private fun amountShown(amount: String?, s: ScreenSnapshot, button: String): Boolean {
        val declared = amount?.let { currencyFree(it) }?.let { NUMBER.find(it)?.value }?.toBigDecimalOrNull() ?: return false
        fun same(x: BigDecimal) = x.compareTo(declared) == 0
        val shown = s.elements.filter { !it.editable && !it.hint }
        val scrollables = s.elements.filter { it.scrollable }
        fun outside(e: UiElement) = scrollables.none { inside(e, it) }
        val labels = shown.filter { e -> TOTAL_LABELS.any { it in Hant.fold(e.name) } }
        if (labels.isNotEmpty()) {
            val totals = labels.map { it to totalOf(it, shown) }
            if (totals.any { it.second == null }) return false
            val out = totals.filter { outside(it.first) }
            if (out.isNotEmpty()) return out.all { same(it.second!!) }
            val b = shown.firstOrNull { it.name.trim() == button }
            val near = totals.minByOrNull { (e, _) -> if (b == null) -top(e) else abs(centerY(e) - centerY(b)) }!!
            return same(near.second!!)
        }
        val largest = shown.filter(::outside).flatMap { amounts(it.name) }.maxOrNull() ?: return false
        return same(largest)
    }

    /** 合计标签后面的金额:先看它自己,再把同一行右边的几段按横向顺序拼上去看。 */
    private fun totalOf(label: UiElement, shown: List<UiElement>): BigDecimal? {
        fun after(text: String) = TOTAL_LABELS.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 }?.let { text.substring(it + w.length) } }
            .firstNotNullOfOrNull { amounts(it).firstOrNull() }
        return after(Hant.fold(label.name)) ?: after(Hant.fold(IrreversibleDetector.rowText(label, shown)))
    }

    private fun currencyFree(t: String) = t.replace(THOUSANDS, "")

    /** 带币种的金额,去掉紧挨着优惠一类字样或带负号的。 */
    private fun amounts(name: String): List<BigDecimal> {
        val t = currencyFree(Hant.fold(name))
        return CURRENCY.findAll(t).filter { m ->
            val before = t.substring(maxOf(0, m.range.first - DISCOUNT_WINDOW), m.range.first)
            DISCOUNTS.none { it in before } && !before.trimEnd().endsWith("-")
        }.mapNotNull { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.toBigDecimalOrNull() }.toList()
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0
    private fun centerY(e: UiElement) = if (e.bounds.size == 4) (e.bounds[1] + e.bounds[3]) / 2 else 0

    private fun inside(c: UiElement, p: UiElement): Boolean {
        val a = c.bounds; val b = p.bounds
        return a.size == 4 && b.size == 4 && a[0] >= b[0] && a[1] >= b[1] && a[2] <= b[2] && a[3] <= b[3]
    }


    /**
     * 比对用的归一化(修法 D 第 1 项,r2 M5-03/M5-04):去空白(含全角空格)、全角字母数字标点转半角(全角冒号「：」→「:」)、小写。
     * 申报写「16：01」、屏上是「16:01」,申报内容「明天10点 老地方见」、输入框里是「明天10点老地方见」都算一样。
     */
    internal fun norm(s: String) = buildString {
        for (c in s) {
            if (c.isWhitespace()) continue
            val h = if (c in '\uFF01'..'\uFF5E') (c - 0xFEE0) else c
            append(h.lowercaseChar())
        }
    }

    /** 拒绝过的那次和这次申报的对象或内容不一样(按 [norm] 比)。 */
    private fun changedRequest(a: ConfirmationRequest, b: ConfirmationRequest): Boolean =
        norm(a.target) != norm(b.target) || norm(a.content) != norm(b.content) || norm(a.amount.orEmpty()) != norm(b.amount.orEmpty())

    /**
     * 删除等非发送动作的对象宽松比对(0.7.2.8 8b93:同一个删除被问 3 遍,对象「16:01 闹钟」屏上是「16：01」「下午4:01」):
     * 去掉标点、全角半角归一后,对象里至少 4 个字的一段出现在屏上某个元素里;多选模式下认已选中的那一项。
     */
    private fun looseShown(target: String, s: ScreenSnapshot): Boolean {
        val t = loose(target)
        if (t.length < 4) return false
        return s.elements.any { e ->
            val n = loose(e.name)
            !e.editable && n.length >= 2 && (t in n || n in t && n.length >= 4 || commonRun(t, n) >= LOOSE_RUN)
        }
    }

    /**
     * 桌面上的东西名字常常只有两个字(小米的「时钟」小部件),模型把对象写成一句话(「桌面第 3 页上的时钟小组件」)时
     * 宽松比对要 4 个字、对不上(修复3 实测 13r:批准之后点「移除」报对象不在屏上,同一件事又问一遍)。
     * 前台是桌面程序时:屏上某样东西的名字(至少两个字)出现在对象里就算;正要点的那个按钮自己的字(「移除」)不算。
     */
    private fun homeItemNamed(target: String, s: ScreenSnapshot, hit: Irreversible?): Boolean {
        if (!s.launcher) return false
        val t = loose(target)
        val button = hit?.matched?.let(::loose).orEmpty()
        return s.elements.any { e ->
            val n = loose(e.name)
            !e.editable && n.length >= 2 && n in t && (button.isEmpty() || (n !in button && button !in n))
        }
    }

    private fun loose(s: String) = buildString {
        for (c in Hant.fold(s)) {
            val h = if (c in '\uFF01'..'\uFF5E') (c - 0xFEE0) else c
            if (h.isLetterOrDigit()) append(h.lowercaseChar())
        }
    }

    /** 「同类」:同一种动作、同一个 App、同一个对象(去空白、不分大小写);内容不算(每次删的那一条可以不同)。 */
    data class SameKind(val action: IrrevAction, val app: String, val target: String)

    companion object {
        fun sameKind(r: ConfirmationRequest) = SameKind(r.action, r.app, r.target.filterNot { it.isWhitespace() }.lowercase())

        /**
         * 这次确认能不能给「本次任务内都允许」:只有不花钱的删除(没写金额、不是取消订单 / 订座 / 预约、不是关闭服务 / 解约)。
         * 下单、提交、发送、付款这些花钱的,先用后付 / 免密,和取消订单、解约这类涉及订单与扣款协议的,一律每次都问
         * (AGENTS.md「合规与防滥用」、payment-handoff 合同、ADR 0057 / 0059;见 ADR 0062)。
         */
        fun taskWide(r: ConfirmationRequest): Boolean =
            r.action == IrrevAction.delete && r.amount?.any(Char::isDigit) != true &&
                !NOT_TASK_WIDE.containsMatchIn(Hant.fold(r.target + " " + r.content))

        /** 不给「本次任务内都允许」的删除:取消订单 / 订座 / 预约、退款、关闭服务 / 解约、免密 / 自动扣款。 */
        private val NOT_TASK_WIDE = Regex("取消|撤销|退款|退订|解约|签约|关闭服务|免密|扣款|订单|cancel|refund", RegexOption.IGNORE_CASE)

        /** 同意后过了这么多步还没用就作废。 */
        const val MAX_STEPS = 3
        /** 同意时人在闲晃自己的界面上(见 [awayOnOwnScreen]):回到原处、重新走到那个按钮最多这么多步。 */
        const val AWAY_STEPS = 8
        /** 同意删除的对象:上次放行后这么多步内,同一对象的删除步骤不再问。 */
        const val DELETE_FOLLOW_STEPS = 4
        /** 确认弹窗上只写动作、不带对象的按钮(桌面删小组件的确认框写「移除」,复验3 honor_c4b)。 */
        private val CONFIRM_ONLY = Regex("(?:确认|确定)?(?:删除|移除)|确定|确认|删除闹钟|是")
        /** 确认弹窗的问句:「是否删除此闹钟?」「确定要删除吗」。 */
        private val CONFIRM_PROMPT = Regex("是否|确定要|确认要|删除此|删除该|删除这|吗[？?]")
        /** 整笔订单的同意:隔这么多步都没有下单、付款一类的步骤就作废。 */
        const val ORDER_STEPS = 15
        private val ORDER_ACTIONS = setOf(IrrevAction.order, IrrevAction.pay, IrrevAction.submit, IrrevAction.other)
        private val CANCEL_KINDS = setOf(IrrevAction.other, IrrevAction.order, IrrevAction.delete, IrrevAction.submit)
        private val PAYEE = Regex("(收款方|收款人|收款单位|商户名称|商户|支付给|付款给|付给)[:：\\s]*(\\S{2,})")
        private const val PAYEE_MATCH = 3
        /** 公司名里人人都有的字样:比收款方时先去掉。 */
        private val GENERIC_NAME = Regex("股份有限公司|有限责任公司|有限公司|公司|集团|科技|网络|信息|技术|贸易|商贸|电子商务|旗舰店|专营店|官方|[()（）]")
        const val MATCH_CHARS = 20
        /** 宽松比对时对象与屏上文字至少连续相同这么多个字。 */
        const val LOOSE_RUN = 4
        /** 发送对象要在这条线(0–999)以上:屏幕顶部约 15% 的标题栏。 */
        const val TITLE_BAND = 150
        private val NUMBER = Regex("\\d+(\\.\\d+)?")
        private val QUOTED = Regex("[「“『\"]([^」”』\"]{2,})[」”』\"]")
        private val CURRENCY = Regex("[¥￥$＄]\\s*(\\d+(?:\\.\\d+)?)|(\\d+(?:\\.\\d+)?)\\s*元")
        private val THOUSANDS = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
        private val TOTAL_LABELS = IrreversibleDetector.TOTAL_LABELS
        private val DISCOUNTS = listOf("优惠", "减", "抵扣", "运费", "券", "红包", "已省")
        private const val DISCOUNT_WINDOW = 4
        private val KEEPS_GRANT = setOf(Verb.TypeText, Verb.ClearText)
        /** 只是换页、不改东西的点按和滑动(删闹钟时从列表进编辑页)。 */
        private val NAVIGATES = setOf(Verb.Tap, Verb.Swipe, Verb.Scroll)
    }
}
