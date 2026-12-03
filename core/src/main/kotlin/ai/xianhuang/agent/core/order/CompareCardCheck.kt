package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.uistate.Hant

/**
 * 比价结果卡兜底(0.7.0.3 比价卡按钮修复;照 [OrderCardCheck] 的做法):
 * - 开局:选中的技能里有 [SKILL] 时,price_compare_card 开局就给全文,不用模型先 load_tools;
 * - 收尾:这次是比价任务,回答里给出了两个及以上平台的价格对比,本任务却没出过比价卡,收下回答前提醒一次去出卡。
 *   没比成(回答说没找到、都没读到价)不提醒。
 * 纯函数,不调模型。
 */
object CompareCardCheck {
    /** 写了「收尾前调 price_compare_card」的比价技能。 */
    const val SKILL = "price-compare"

    /** 比价任务的话。 */
    val COMPARE_TASK = Regex("比价|比比价|比比|比一下|比一比|比下价|(?:哪|谁)(?:家|里|个|边)(?:的)?(?:更|最)?便宜|最便宜|价格对比|对比.{0,6}价")

    /** 回答里能认出的购物平台。 */
    private val PLATFORM = Regex("淘宝|天猫|京东|拼多多|闲鱼|抖音|得物|小米商城|唯品会|苏宁|1688|美团|饿了么|盒马|叮咚|山姆|快手")
    /** 价格:¥29.9、￥29.9、29.9 元。 */
    private val PRICE = Regex("[¥￥]\\s?\\d|\\d(?:\\.\\d+)?\\s?元")
    /** 平台名后面多远之内出现的价格算这家的(同一行、同一表格行)。 */
    private const val NEAR = 40

    /** 回答里说整体没比成:不提醒。 */
    private val NOT_COMPARED = Regex("都没(有)?(找到|读到|搜到)|没(能|有)?比成|没法比价|无法比价|不能比价|未能比价|没能比价|比不了价|都读不到")

    /** 回答里给出价格的平台(去重)。 */
    internal fun pricedPlatforms(answer: String): Set<String> {
        val a = Hant.fold(answer)
        val out = linkedSetOf<String>()
        val hits = PLATFORM.findAll(a).toList()
        hits.forEachIndexed { i, m ->
            // 到下一个平台名、换行或 NEAR 个字为止:后一家的价不算到前一家头上
            val end = minOf(a.length, m.range.last + 1 + NEAR, hits.getOrNull(i + 1)?.range?.first ?: a.length)
            val tail = a.substring(m.range.last + 1, end).substringBefore('\n')
            if (PRICE.containsMatchIn(tail)) out += m.value
        }
        return out
    }

    /**
     * 收下回答前要不要提醒出比价卡:[task] 是这次的话,[answer] 是回答,[cardShown] 本任务出过比价卡没有,[skills] 是选中的技能。
     * 「只提醒一次」由调用方记(和订单卡一样)。
     */
    fun shouldNudge(task: String, answer: String, cardShown: Boolean, skills: Collection<String> = emptyList()): Boolean {
        if (cardShown) return false
        if (SKILL !in skills && !COMPARE_TASK.containsMatchIn(Hant.fold(task))) return false
        if (NOT_COMPARED.containsMatchIn(Hant.fold(answer))) return false
        return pricedPlatforms(answer).size >= 2
    }

    /** 选中的技能里有比价:开局就给 price_compare_card。 */
    fun preload(skills: Collection<String>): Boolean = SKILL in skills
}
