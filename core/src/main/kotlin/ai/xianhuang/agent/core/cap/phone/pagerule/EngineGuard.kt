package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.PaymentAuth
import ai.xianhuang.agent.core.action.PurchaseDispatchBoundary
import ai.xianhuang.agent.core.action.RoutineOrder
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 副屏提速引擎(页面流、路书回接)执行每一下之前的安全闸(DESIGN §6,按 §6.1 修订)。写死在客户端,服务端下发的规则改不了:
 *
 * 1. 页面级禁区:认出的页面类型是收银台 / 付款 / 确认呼叫 / 编辑(见 [PageCard.FORBIDDEN_TYPES]),或屏上认得出身份验证页、
 *    收银台([PaymentAuth]、[PurchaseDispatchBoundary.cashier]):这一页上一下都不点。指纹、支付密码、确认支付、免密支付永远交给用户。
 * 2. 条件可点:「去结算 / 提交订单 / 确认下单」([ROUTINE_WORDS])和模型走同一套常规外卖判定([RoutineOrder.judge],同一个 Book,
 *    判定固定开启):判定通过才由引擎点;不通过、没给 Book(远程、条件检查、严格模式),停在它前面交给模型。
 * 3. 永不点词表([NEVER]):叫车、确认呼叫、去支付、立即购买、抢购、发送、发布、评论、确认收货、领取、开通……,连同
 *    [NeverTap.NEVER] 和 [IrreversibleDetector.matchName];前面带「暂不 / 不」的否定说法除外。「记经期 / 保存记录」不在其中(§6.1 第 2 条)。
 * 4. 控件风险:卡片上没标 reversible 的不点(没写按 commit 算);微信只认页不执行。
 *
 * 之后还有第 5 道:执行入口 [ai.xianhuang.agent.core.action.ActionExecutor] 自己的判定(付款先问、不可逆、PaymentAuth)照常生效。
 */
object EngineGuard {
    sealed interface Verdict {
        data class Allow(val routine: RoutineOrder.Verdict? = null) : Verdict
        /** [reason] 进运行记录(`rule_guard_stop`)和交还说明。 */
        data class Deny(val reason: String) : Verdict
    }

    /** 条件可点的下单类说法(§6.1 第 1 条)。 */
    val ROUTINE_WORDS: List<String> = listOf("去结算", "提交订单", "确认下单")

    /** 引擎永远不点(在 [ai.xianhuang.agent.core.cap.phone.pagerule.NeverTap.NEVER] 之外补的,DESIGN §6 第 2 条,去掉了 §6.1 移出的那些)。 */
    val NEVER: List<String> = listOf(
        "叫车", "呼叫", "确认呼叫", "立即呼叫", "一键叫车", "立即打车", "去支付", "立即支付", "确认支付", "免密支付",
        "立即购买", "立即抢购", "抢购", "马上抢", "立即拼单", "发送", "发布", "评论", "确认收货", "领取", "开通",
    )

    private val NEGATIONS = listOf("暂不", "不", "别", "取消")

    private fun norm(s: String) = Hant.fold(s).filterNot(Char::isWhitespace).lowercase()

    /** 词出现且前面不是否定说法。 */
    private fun has(label: String, word: String): Boolean {
        val n = norm(label); val w = norm(word)
        var i = n.indexOf(w)
        while (i >= 0) {
            if (NEGATIONS.none { n.substring(0, i).endsWith(it) }) return true
            i = n.indexOf(w, i + 1)
        }
        return false
    }

    /** 是不是条件可点的下单类按钮。 */
    fun routineWord(label: String): Boolean = ROUTINE_WORDS.any { has(label, it) }

    /** 永不点:命中返回原因。条件可点的下单类按钮不在这里判(先走 [check] 的第 2 道)。 */
    fun never(label: String): String? {
        if (label.isBlank()) return null
        NEVER.firstOrNull { has(label, it) }?.let { return "never:$it" }
        ai.xianhuang.agent.core.cap.phone.pagerule.NeverTap.NEVER.firstOrNull { has(label, it) }?.let { return "never:$it" }
        IrreversibleDetector.matchName(label)?.let { return "irreversible:${it.name}" }
        return null
    }

    /**
     * 判这一下:在 [card] 这一页([screen] 是此刻的读屏)上点控件 [control](对应元素 [el])。
     * [routine] 是宿主的历史外卖单(为空时不点),[said] 是用户这次说的话。
     */
    fun check(
        card: PageCard?, control: CardControl?, el: UiElement?, screen: ScreenSnapshot,
        routine: RoutineOrder.Book?, said: List<String>,
    ): Verdict {
        if (card != null && card.isForbidden) return Verdict.Deny("page:${card.type}")
        if (PaymentAuth.detect(screen) != null) return Verdict.Deny("page:payment_auth")
        if (PurchaseDispatchBoundary.cashier(screen) != null) return Verdict.Deny("page:cashier")
        if (screen.packageName in ai.xianhuang.agent.core.cap.phone.pagerule.NeverTap.NEVER_PACKAGES) return Verdict.Deny("app_recognize_only")
        // 没按真机控件树核对过的卡片只认页面,引擎不点
        if (card != null && !card.verified) return Verdict.Deny("card_unverified")
        val label = listOfNotNull(el?.name, control?.label).joinToString(" ")
        if (routineWord(label)) {
            val book = routine ?: return Verdict.Deny("routine:off")
            val v = RoutineOrder.judge(screen, book.past(), said)
            return if (v.routine) Verdict.Allow(v) else Verdict.Deny("routine:" + v.reasons.joinToString(",").take(120))
        }
        never(label)?.let { return Verdict.Deny(it) }
        if (control != null && control.risk != Risk.Reversible) return Verdict.Deny("risk:${control.risk.wire}")
        return Verdict.Allow()
    }
}
