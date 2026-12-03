package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 确认点的程序拦截(不靠模型自觉):要点「去支付 / 提交订单 / 确认改签」这类按钮时,这一屏写着用户事先不知道的新费用或风险
 * (手续费、退票费、差价、退票重订、可能出票失败……),而这些字样出现之后用户还没回答过——就不点,让模型先把金额和风险告诉用户、问一句。
 * 用户答过(追问的回答、确认卡片的同意)之后同一批字样放行;出现新的字样再拦。
 * 普通结算页上的配送费、打包费这类常规费用不算新费用。
 */
class FeeCheck {
    /** 拦过的字样 → 拦下时用户答过几次话。 */
    private val asked = HashMap<String, Int>()
    /** 用户已经答复过的字样(答复后放行)。 */
    private val cleared = mutableSetOf<String>()

    /**
     * [target] 是这一步点的元素名;[answers] 是本任务里用户答过几次话。要拦时返回命中的字样(给模型看),放行为 null。
     */
    @Synchronized fun blocks(target: String?, screen: ScreenSnapshot?, answers: Int, granted: Boolean): String? {
        val name = target?.let(Hant::fold)?.trim().orEmpty()
        if (name.isEmpty() || !COMMIT.containsMatchIn(name)) return null
        val s = screen ?: return null
        val all = s.elements.joinToString("\n") { Hant.fold(it.name) }
        val extras = s.elements.map { Hant.fold(it.name) }.filter { AMOUNT.containsMatchIn(it) }.flatMap { t -> EXTRA.findAll(t).map { it.value } }
        val hits = (FEE.findAll(all).map { it.value } + extras).distinct().toList()
        if (hits.isEmpty()) return null
        val fresh = hits.filter { it !in cleared }
        if (fresh.isEmpty()) return null
        if (granted) { cleared += fresh; return null }
        val key = fresh.sorted().joinToString("、")
        val at = asked[key]
        if (at != null && answers > at) { cleared += fresh; return null }
        if (at == null) asked[key] = answers
        val amounts = AMOUNT.findAll(all).map { it.value }.distinct().take(4).toList()
        return key + if (amounts.isEmpty()) "" else "(屏上金额:${amounts.joinToString("、")})"
    }

    @Synchronized fun reset() { asked.clear(); cleared.clear() }

    companion object {
        /** 提交、付款一类按钮。 */
        private val COMMIT = Regex("(去|立即|确认)?(支付|付款)|提交(订单|改签|退票)?|确认(改签|退票|订单|下单|购买|预订)|立即(改签|退票|预订|购买|下单)|^下单|去下单")
        /** 用户事先不知道、要先说清的费用和风险。 */
        private val FEE = Regex("手续费|退票费|改签费|退改费|违约金|补差价|差价|退票重订|先退后买|可能出票失败|出票失败|不可退|不可改|不退不改|拆分(为|成)两|需换乘|中转")
        /** 下单时另收的钱:押金、运费险、会员费一类,只在同一行写着金额时算(「免押金」「含运费险」的介绍不算)。 */
        private val EXTRA = Regex("(?<!免)押金|运费险|会员费|开通会员")
        private val AMOUNT = Regex("[¥￥]\\s*\\d+(\\.\\d+)?|\\d+(\\.\\d+)?\\s*元(/人)?")
    }
}
