package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.vision.ImageOps
import ai.xianhuang.agent.core.visual.Recall

/**
 * 订单卡小图取哪张截图、裁哪一块(真机 11-20 问题报告第 2 条):
 * - 模型给的框只是大概位置,读屏时知道页面上每张真实图片的边界([Recall.images]),框就吸附到重叠最多的那张图上再裁;
 * - 取图顺序:订单详情页的商品图 → 商品页主图;规格面板、促销页的图不用(规格不是实际买的那份、带促销字);
 * - 页面读不出图片边界时照模型的框裁,但框明显越界或裁出来大半是空白时不出图。
 * 坐标一律是 0–999 网格,和读屏元素位置同一口径。
 */
internal object OrderThumb {

    enum class Page { ORDER, ITEM, OTHER, SPEC, PROMO }

    /** 选中的结果:从哪张截图、裁哪个框;[snapped] 为 true 表示框来自页面上的真实图片控件。 */
    data class Pick(val recall: Recall, val box: IntArray, val snapped: Boolean)

    /** 不出图的原因(作为 imageNote 回给模型)。 */
    const val NOTE_PAGE_REJECTED = "image_page_rejected"
    const val NOTE_BLANK = "image_mostly_blank"

    private val SPEC = Regex("已选[:：]|请选择(规格|颜色|尺码|口味|套餐|款式)|选择规格|规格选择|选择(颜色|尺码|套餐|款式)")
    private val ORDER = Regex("订单编号|订单号|下单时间|订单详情|实付|券码|交易快照|复制订单|订单信息")
    /** 确认订单页、收银台也有「实付」字样,不算订单详情页。 */
    private val CHECKOUT = Regex("提交订单|去支付|立即支付|确认支付|确认订单")
    private val PROMO = Regex("活动规则|领券中心|会场|限时秒杀|天天领现金|百亿补贴频道|新人专享")
    private val ITEM = Regex("加入购物车|立即购买|单独购买|发起拼单|商品详情|宝贝详情|领券购买|立即抢购|已售|月售|半年售|图文详情")

    /** 按这一屏读到的文字判页面类型:规格面板先认(它盖在商品页上,商品页的字也在),再认订单页、促销页、商品页。 */
    fun page(text: String): Page = when {
        SPEC.containsMatchIn(text) -> Page.SPEC
        CHECKOUT.containsMatchIn(text) -> Page.OTHER
        ORDER.containsMatchIn(text) -> Page.ORDER
        PROMO.containsMatchIn(text) -> Page.PROMO
        ITEM.containsMatchIn(text) -> Page.ITEM
        else -> Page.OTHER
    }

    private fun area(b: IntArray) = (b[2] - b[0]).coerceAtLeast(0).toLong() * (b[3] - b[1]).coerceAtLeast(0)

    private fun inter(a: IntArray, b: IntArray): Long {
        val w = minOf(a[2], b[2]) - maxOf(a[0], b[0])
        val h = minOf(a[3], b[3]) - maxOf(a[1], b[1])
        return if (w <= 0 || h <= 0) 0 else w.toLong() * h
    }

    /**
     * 把模型的框吸附到最近的真实图片:只考虑和框有实在重叠的图(重叠占两者中较小那块的三分之一以上),
     * 取交并比最大的那张;都不沾边时为 null(照模型的框裁)。
     */
    fun snap(box: IntArray, images: List<IntArray>): IntArray? = images
        .filter { val i = inter(box, it); i > 0 && i * 3 >= minOf(area(box), area(it)) }
        .maxByOrNull { val i = inter(box, it).toDouble(); i / (area(box) + area(it) - i) }

    /**
     * 没有可用的模型框时,按页面类型自己挑一张图:订单页挑最上面那张商品小图(宽占屏 10%–40%、按像素接近方形,
     * 排除状态图标和下面「猜你喜欢」的两列大图);商品页挑上半屏最大的主图(宽占屏 60% 以上)。
     * [aspect] 是截图的高/宽(网格两个方向的像素长度不同,判方不方要换算回像素)。
     */
    fun autoPick(page: Page, images: List<IntArray>, aspect: Double): IntArray? {
        fun ratio(b: IntArray) = (b[3] - b[1]) * aspect / (b[2] - b[0])
        return when (page) {
            Page.ORDER -> images.filter { b -> b[2] - b[0] in 100..400 && ratio(b) in 0.6..1.6 }.minByOrNull { it[1] }
            Page.ITEM -> images.filter { b -> b[2] - b[0] >= 600 && b[1] <= 500 && ratio(b) >= 0.5 }.maxByOrNull(::area)
            else -> null
        }
    }

    /**
     * 挑截图和框。[requested] 是模型指定的截图(没指定或没留着为 null),[box] 是模型的框(已校验在 0–999 内,可为 null)。
     * 返回 null 时 [rejected] 说明是不是因为模型挑了规格面板/促销页。
     */
    fun choose(recalls: List<Recall>, requested: Recall?, box: IntArray?, app: String?, ops: ImageOps): Choice {
        val sameApp = recalls.filter { it.png != null && (app == null || it.app == app) }
        fun latestAuto(p: Page) = sameApp.asReversed().firstNotNullOfOrNull { r ->
            if (r.images.isEmpty() || page(r.elementsText) != p) return@firstNotNullOfOrNull null
            val (w, h) = runCatching { ops.size(r.png!!) }.getOrNull() ?: return@firstNotNullOfOrNull null
            autoPick(p, r.images, h.toDouble() / w)?.let { Pick(r, it, true) }
        }
        val reqPage = requested?.let { page(it.elementsText) }
        val rejected = reqPage == Page.SPEC || reqPage == Page.PROMO
        if (requested != null && box != null && !rejected) {
            // 订单详情页优先:模型挑的不是订单页、而本任务这个 App 的订单页上能认出商品小图时,用订单页的
            if (reqPage != Page.ORDER) latestAuto(Page.ORDER)?.let { return Choice(it, false) }
            val snapped = snap(box, requested.images)
            return Choice(Pick(requested, snapped ?: box, snapped != null), false)
        }
        val auto = latestAuto(Page.ORDER) ?: latestAuto(Page.ITEM)
        return Choice(auto, rejected)
    }

    data class Choice(val pick: Pick?, val rejected: Boolean)

    /**
     * 裁出来的图大半是空白:从上下左右某一边起,连续的单色行(或列)占到一半以上。
     * 美团那次就是上面一大片空白、下面半截饮品。只查照模型框裁的图,吸附到真实图片的不查;
     * 白底商品图(瓶子居中、两边留白)两边各占不到一半,不会误判。
     */
    fun mostlyBlank(ops: ImageOps, img: ByteArray): Boolean {
        val (w, h) = runCatching { ops.size(img) }.getOrNull() ?: return false
        if (w < 4 || h < 4) return true
        val px = runCatching { ops.pixels(img) }.getOrNull() ?: return false
        fun lum(i: Int): Int { val c = px[i]; return ((c shr 16 and 0xFF) * 3 + (c shr 8 and 0xFF) * 6 + (c and 0xFF)) / 10 }
        fun flat(n: Int, len: Int, step: Int, at: (Int, Int) -> Int) = BooleanArray(n) { i ->
            var lo = 255; var hi = 0; var j = 0
            while (j < len) { val v = lum(at(i, j)); if (v < lo) lo = v; if (v > hi) hi = v; j += step }
            hi - lo <= FLAT_RANGE
        }
        val rows = flat(h, w, maxOf(1, w / 64)) { y, x -> y * w + x }
        val cols = flat(w, h, maxOf(1, h / 64)) { x, y -> y * w + x }
        fun edgeRun(a: BooleanArray): Int {
            val head = a.indexOfFirst { !it }.let { if (it < 0) a.size else it }
            val tail = a.indexOfLast { !it }.let { if (it < 0) a.size else a.size - 1 - it }
            return maxOf(head, tail)
        }
        return edgeRun(rows) * 2 > h || edgeRun(cols) * 2 > w
    }

    private const val FLAT_RANGE = 24
}
