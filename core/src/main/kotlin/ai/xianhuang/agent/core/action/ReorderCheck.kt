package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 再次购买(0.6.18.1 XIAN-438):用户说「再买一次 / 和上次一样 / 之前买过的」时,记下读到的上一单的规格(颜色、尺码、组合、数量),
 * 到提交订单那一下和确认订单页上的规格比;对不上、或根本没读到上一单的规格,就在付款先问卡上写出来,不让晃儿猜。
 *
 * 唐煜那次:上一单是「250ml;【热巴同款洗护套装】美白身体乳+磨砂膏」¥123.31,同一链接这次默认是单瓶身体乳,晃儿没比规格就提交了。
 * 一个链接里有多个组合、组合还会换,所以只认订单详情 / 确认订单页上那一行规格字样,不按商品标题认。
 */
class ReorderCheck {
    /** 一单里的一件:规格行和数量(读不到为 null)。 */
    data class Line(val spec: String, val qty: Int?)

    /** 读到的上一单(订单详情页上的商品行);没读到为空。 */
    @Volatile var previous: List<Line> = emptyList()
        private set
    private val seen = HashSet<String>()

    /** 看一屏:是订单详情就记下它的商品行(后读到的覆盖先读到的;确认订单页不算)。 */
    fun observe(s: ScreenSnapshot?) {
        s ?: return
        if (!seen.add(s.snapshotId)) return
        if (!orderDetail(s) || confirmPage(s)) return
        val lines = lines(s)
        if (lines.isNotEmpty()) previous = lines
    }

    /** 比这一单(确认订单页 [s])和上一单:一致为 null,否则是要写在卡上的几行说明。 */
    fun mismatch(s: ScreenSnapshot?): List<String>? {
        val now = s?.let(::lines).orEmpty()
        val before = previous
        if (before.isEmpty()) return listOf("没读到上次订单的规格,无法核对这次选的是不是同一款") + now.map { "这次:${show(it)}" }
        if (now.isEmpty()) return listOf("这一页读不到这次的规格") + before.map { "上次:${show(it)}" }
        val unmatched = before.filter { b -> now.none { n -> same(b, n) } } + now.filter { n -> before.none { b -> same(b, n) } }
        if (unmatched.isEmpty()) return null
        return listOf("这次的规格和上次不一样") + before.map { "上次:${show(it)}" } + now.map { "这次:${show(it)}" }
    }

    companion object {
        /** 用户这次要的是再买一次上一单(不是新买)。 */
        private val REORDER = Regex("再买|再次购买|再来一单|再下一单|重新买|再重新买|回购|复购|又买|和上次一样|跟上次一样|同上次|上次(买|购买|下单|那单|那个)|之前买(过|的)|以前买(过|的)|买过的")

        fun reorder(said: List<String>): Boolean = said.any { REORDER.containsMatchIn(Hant.fold(it)) }

        /** 订单详情页的字样(交易成功 / 关闭、订单编号、再买一单……)。 */
        private val ORDER_DETAIL = Regex("订单信息|订单编号|交易成功|交易关闭|已签收|待发货|待收货|再买一单|申请售后|实付款")
        /** 确认订单 / 填写订单页。 */
        private val CONFIRM = Regex("^(确认订单|填写订单|提交订单)$")
        /** 规格行:商品下面那一行灰字(「250ml;【热巴同款洗护套装】…」「颜色分类:黑色;尺码:XL」)。 */
        private val SPEC = Regex("[;；]|颜色分类|尺码|尺寸|规格|款式|套餐|组合|口味|容量|型号|版本|颜色[:：]")
        private val QTY = Regex("^[x×X*]\\s*(\\d{1,3})$|^共\\s*(\\d{1,3})\\s*件$|^数量[:：]?\\s*(\\d{1,3})$")
        private val MONEY = Regex("[¥￥]\\s*\\d")
        private val ELLIPSIS = Regex("(\\.{2,}|…+)$")

        private fun orderDetail(s: ScreenSnapshot) = s.elements.count { ORDER_DETAIL.containsMatchIn(it.name) } >= 1 &&
            s.elements.any { QTY.matches(it.name.trim()) }
        private fun confirmPage(s: ScreenSnapshot) = s.elements.any { CONFIRM.matches(it.name.trim()) && !it.clickable } ||
            s.windows.any { it.title?.trim()?.let(CONFIRM::matches) == true }

        /** 这一屏上的规格行(配上它下面、离它最近的数量)。 */
        fun lines(s: ScreenSnapshot): List<Line> {
            val els = s.elements
            val specs = els.filter { e ->
                val t = e.name.trim()
                t.length in 3..120 && !MONEY.containsMatchIn(t) && SPEC.containsMatchIn(t) && !ORDER_DETAIL.containsMatchIn(t)
            }
            val qtys = els.mapNotNull { e -> QTY.matchEntire(e.name.trim())?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull()?.let { e to it } }
            return specs.map { e ->
                val q = qtys.minByOrNull { (qe, _) -> kotlin.math.abs(qe.centerY - e.centerY) }?.takeIf { (qe, _) -> kotlin.math.abs(qe.centerY - e.centerY) < 120 }?.second
                Line(e.name.trim(), q)
            }.distinctBy { it.spec }
        }

        /** 这一屏的规格行(给卡片看)。 */
        fun specLines(s: ScreenSnapshot?): List<String> = s?.let(::lines).orEmpty().map(::show)

        private fun show(l: Line) = l.spec.take(40) + (l.qty?.let { " ×$it" } ?: "")

        private fun norm(t: String) = Hant.fold(t).replace(ELLIPSIS, "").filterNot { it.isWhitespace() }.lowercase()

        /** 同一款:规格行一个是另一个的前缀(读屏常把长规格截成「…」),且读得到的数量一样。 */
        fun same(a: Line, b: Line): Boolean {
            val x = norm(a.spec); val y = norm(b.spec)
            if (minOf(x.length, y.length) < 3) return false
            val spec = x.startsWith(y) || y.startsWith(x)
            val qty = a.qty == null || b.qty == null || a.qty == b.qty
            return spec && qty
        }
    }
}
