package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.Hant

/**
 * 确认卡的原因码和用户在卡上的选择统计(0732 追加,小明 拍板:等线上数据再定 M2-05/06/07 修不修)。
 *
 * 原因码只从不可逆检测的结果([Irreversible] 的 action + matched 的形状)推出来,不改 [IrreversibleDetector]
 * (g-gate 线程正在改那个文件、还在加电话类):新加的类别自动按 `action.name` 出码,不用两边同时改。
 *
 * 计数并进本次运行的 [RuleTally],键形如 `card.<原因码>.<事件>`,跟规则命中一起走 `POST /loop-rules/stats` 的 items(hits 列),
 * 后端不用改(键符合约定正则,后端不按白名单收键)。只有码和次数,不记卡片内容、账号、设备。
 */
object CardReasons {
    /** M2-05:带金额的页面上点「确定 / 确认 / 完成 / OK」被同屏上下文升级成下单、付款。 */
    const val CTX_AMOUNT_CONFIRM = "ctx_amount_confirm"
    /** M2-06:非搜索输入框里按回车(空格)被当成发送。 */
    const val ENTER_SEND = "enter_send"
    /** M2-07:列表行上横滑被当成删除。 */
    const val SWIPE_DELETE = "swipe_delete"
    /** 焦点在开关行上按回车 / 空格:当成改设置。 */
    const val KEY_TOGGLE = "key_toggle"
    /** 取消订单、取消预订(按删除一类单次确认)。 */
    const val CANCEL_ORDER = "cancel_order"
    /** 新出现的费用、风险确认点(Decision.NewFee)。 */
    const val FEE = "fee"
    /** 免密、先用后付、信用付这类点了就扣钱的付款卡(PayStep.Charge)。 */
    const val DEFERRED_PAY = "deferred_pay"
    /** 其余按类别:pay / order / send / delete / submit / other,以及以后新加的类别(如 phone),就是 IrrevAction 的名字。 */

    /** 卡上的事件:出卡、继续、取消、改用别的说法(等卡时用户发了新指令)、超时没答。 */
    enum class Choice(val wire: String) { Shown("shown"), Continue("continue"), Cancel("cancel"), Rephrase("rephrase"), Timeout("timeout") }

    private val CODE = Regex("^[a-z][a-z0-9_]{0,23}$")

    /** 检测结果 → 原因码。 */
    fun of(hit: Irreversible): String {
        val m = hit.matched.trim()
        if (hit.action == IrrevAction.delete && m.startsWith("swipe on ")) return SWIPE_DELETE
        if (m.startsWith("回车:") || m.startsWith("空格:")) {
            if (hit.action == IrrevAction.send) return ENTER_SEND
            if (hit.action == IrrevAction.other && m.drop(3).startsWith("改设置:")) return KEY_TOGGLE
        }
        if (hit.action == IrrevAction.order || hit.action == IrrevAction.pay) {
            val n = Hant.fold(m).filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() }
            if (n in IrreversibleDetector.GENERIC) return CTX_AMOUNT_CONFIRM
        }
        if (IrreversibleDetector.isCancelHit(hit)) return CANCEL_ORDER
        return clean(hit.action.name)
    }

    /** 不是合法码的(大写、空、太长)一律 other,保证键过约定正则。 */
    fun clean(code: String): String = code.lowercase().takeIf { CODE.matches(it) } ?: "other"

    fun key(code: String, choice: Choice) = "card.${clean(code)}.${choice.wire}"

    /** 出卡(拦下要用户同意的这一次):计 shown,并记下这张卡的码,等用户在确认卡上答时用。 */
    fun shown(code: String) {
        val t = RuleTally.current() ?: return
        t.hit(key(code, Choice.Shown))
        t.pendingCard = clean(code)
    }

    /** 用户在卡上的选择;[fallback] 是没有先出过卡(模型自己申报)时用的码。 */
    fun answered(choice: Choice, fallback: String) {
        val t = RuleTally.current() ?: return
        val code = t.pendingCard ?: clean(fallback)
        t.pendingCard = null
        t.hit(key(code, choice))
    }

    /** 付款先问卡(ActionExecutor.paymentAsk):[charge] 是免密 / 先用后付这一类;卡上没答记超时。 */
    fun payCard(charge: Boolean, choice: ai.xianhuang.agent.core.action.AskFirstChoice?) = card(
        if (charge) DEFERRED_PAY else IrrevAction.pay.name,
        when (choice) {
            ai.xianhuang.agent.core.action.AskFirstChoice.Once, ai.xianhuang.agent.core.action.AskFirstChoice.Always -> Choice.Continue
            ai.xianhuang.agent.core.action.AskFirstChoice.Deny -> Choice.Cancel
            ai.xianhuang.agent.core.action.AskFirstChoice.Expired, null -> Choice.Timeout
        },
    )

    /** 自带出卡和答复的卡(付款卡):一次记 shown + 选择。 */
    fun card(code: String, choice: Choice?) {
        val t = RuleTally.current() ?: return
        t.hit(key(code, Choice.Shown))
        if (choice != null) t.hit(key(code, choice))
    }
}
