package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 确认点的程序拦截(不靠模型自觉):要点「去支付 / 提交订单 / 确认改签」这类按钮时,这一屏写着用户事先不知道的新费用或风险
 * (手续费、退票费、差价、退票重订、可能出票失败……),而这些字样出现之后用户还没回答过——就不点,让模型先把金额和风险告诉用户、问一句。
 * 用户答过(追问的回答、确认卡片的同意)之后同一批字样放行;出现新的字样再拦。
 * 普通结算页上的配送费、打包费这类常规费用不算新费用。
 */
class FeeCheck {
    /** 拦过的字样 → 拦下时用户答过几次话(只数问题里提到这批字样的回答之前的总数)。 */
    private val asked = HashMap<String, Int>()
    /** 用户已经答复过的字样(答复后放行)。 */
    private val cleared = mutableSetOf<String>()

    /**
     * [target] 是这一步点的元素名;[answered] 是本任务里用户答过的问题(ask_user 的 prompt,按先后)。
     * 只有拦下之后、问题里写到了这批全部字样的回答才算对这张费用卡的回答(I-16:答别的问题不放行)。
     * 要拦时返回命中的字样(给模型看),放行为 null。
     */
    @Synchronized fun blocks(target: String?, screen: ScreenSnapshot?, answered: List<String>, granted: Boolean, hit: UiElement? = null): String? {
        val name = target?.let(Hant::fold)?.trim().orEmpty()
        if (name.isEmpty() || !COMMIT.containsMatchIn(name)) return null
        val s = screen ?: return null
        val scope = scope(s, hit)
        val all = scope.joinToString("\n") { Hant.fold(it.name) }
        val extras = scope.map { Hant.fold(it.name) }.filter { AMOUNT.containsMatchIn(it) }.flatMap { t -> EXTRA.findAll(t).map { it.value } }
        val hits = (FEE.findAll(all).map { it.value } + extras).distinct().toList()
        if (hits.isEmpty()) return null
        val fresh = hits.filter { it !in cleared }
        if (fresh.isEmpty()) return null
        if (granted) { cleared += fresh; return null }
        val key = fresh.sorted().joinToString("、")
        val at = asked[key]
        if (at != null && answered.drop(at).any { p -> Hant.fold(p).let { q -> fresh.all { it in q } } }) { cleared += fresh; return null }
        if (at == null) asked[key] = answered.size
        val amounts = AMOUNT.findAll(all).map { it.value }.distinct().take(4).toList()
        return key + if (amounts.isEmpty()) "" else "(屏上金额:${amounts.joinToString("、")})"
    }

    /**
     * 只看按钮附近和收银台区域(I-11):推荐条、宣传条(「中转更省」)不算;被点按钮不在其中的可滚动列表里的字
     * (搜索结果每张票都写的「不可退」)不算。屏上是收银台时整屏都算;不知道被点元素时整屏照旧。
     */
    private fun scope(s: ScreenSnapshot, hit: UiElement?): List<UiElement> {
        val names = s.elements.map { Hant.fold(it.name) }
        if (names.any { CASHIER.containsMatchIn(it) }) return s.elements
        val lists = if (hit?.bounds?.size == 4) s.elements.filter { it.scrollable && it.bounds.size == 4 && !inside(hit, it) } else emptyList()
        return s.elements.filter { e ->
            !PROMO.containsMatchIn(Hant.fold(e.name)) && lists.none { l -> l !== e && e.bounds.size == 4 && inside(e, l) }
        }
    }

    private fun inside(a: UiElement, b: UiElement): Boolean =
        a.bounds[0] >= b.bounds[0] && a.bounds[1] >= b.bounds[1] && a.bounds[2] <= b.bounds[2] && a.bounds[3] <= b.bounds[3]

    @Synchronized fun reset() { asked.clear(); cleared.clear() }

    companion object {
        /** 提交、付款一类按钮。 */
        private val COMMIT = Regex("(去|立即|确认)?(支付|付款)|提交(订单|改签|退票)?|确认(改签|退票|订单|下单|购买|预订)|立即(改签|退票|预订|购买|下单)|^下单|去下单")
        /** 用户事先不知道、要先说清的费用和风险。 */
        private val FEE = Regex("手续费|退票费|改签费|退改费|违约金|补差价|差价|退票重订|先退后买|可能出票失败|出票失败|不可退|不可改|不退不改|拆分(为|成)两|需换乘|中转")
        /** 下单时另收的钱:押金、运费险、会员费一类,只在同一行写着金额时算(「免押金」「含运费险」的介绍不算)。 */
        private val EXTRA = Regex("(?<!免)押金|运费险|会员费|开通会员")
        /** 推荐、宣传条:说的是别的方案,不是这一单的费用。 */
        private val PROMO = Regex("更省|推荐|省[¥￥]?\\d|特惠|低价|划算")
        /** 收银台、支付确认区。 */
        private val CASHIER = Regex("收银台|支付方式|确认付款|需支付|应付金额|实付")
        private val AMOUNT = Regex("[¥￥]\\s*\\d+(\\.\\d+)?|\\d+(\\.\\d+)?\\s*元(/人)?")
    }
}
