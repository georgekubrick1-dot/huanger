package ai.xianhuang.agent.core.child

import ai.xianhuang.agent.core.action.PurchaseIntent

/**
 * 多副屏比价做到哪一步,按用户这次的原话定(主任务、子任务同一套规则和风控):
 * - [Compare]「比比看 / 哪家便宜」:比完,对符合要求的那一个商品(一般最便宜那家)在它的平台加入购物车,加不了就收藏,再给结论;
 * - [Order]「找最便宜的下单」:比完,在最便宜那家走到下单,支付留给用户;这一档不另外加购物车。
 *
 * 用户说过别下单(禁购)时「下单」降为 [Compare],[demoted] 为 true,结论里要说明这次没下单。
 * 子任务两档都一样:只读价格,不加购、不收藏、不下单;接着做的是父任务(在它自己的屏上接手选中的那个 App)。
 */
enum class ComparisonIntent(val wire: String) {
    Compare("compare"), Order("order");

    data class Decided(val intent: ComparisonIntent, val demoted: Boolean)

    companion object {
        /** [said]:用户这次说的话(一句一条);[banned]:此刻在禁购。 */
        fun of(said: List<String>, banned: Boolean): Decided {
            val wantsOrder = PurchaseIntent.requested(said)
            // 「找最便宜的下单」之后又说了「先别下单」:PurchaseIntent 已按最后一句判成不买;任何一句要过下单都算被禁购降档
            val everAsked = wantsOrder || said.any { PurchaseIntent.requested(listOf(it)) }
            return when {
                banned -> Decided(Compare, demoted = everAsked)
                wantsOrder -> Decided(Order, demoted = false)
                else -> Decided(Compare, demoted = false)
            }
        }
    }
}
