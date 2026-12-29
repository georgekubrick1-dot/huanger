package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 常规外卖判定(0.7.0.3,用户 11-19;0.7.2.0 起没有开关、固定开启):送到常用地址、常点的店、金额在平常范围、页面上没有任何异常的外卖单。
 * 只给副屏提速引擎点「提交订单」用([ai.xianhuang.agent.core.cap.phone.pagerule.EngineGuard]);模型这一路付不付款归安全中心两个开关
 * ([PaySwitches]),付款身份验证页仍由 [PaymentAuth] 拦下交用户本人。
 *
 * 纯函数,不读文件、不调模型;任一条不满足都返回不放行的原因,照旧先问。规则(全部满足才放行):
 * 1. 外卖 App([FOOD_APPS]):美团、美团外卖、饿了么(淘宝闪购)。
 * 2. 用户这次的话明确要点外卖、要下单(见 [PurchaseIntent]),而且没说「先给我看 / 先问我 / 别直接付」一类。
 * 3. 收货地址命中:页面上出现了某次已完成外卖单的收货地址(常用地址)。
 * 4. 商家命中:页面上出现了点过的店名(常点商家);结算页没写店名时,至少一道点过的菜(常点菜品)出现在页面上。
 * 5. 金额在常规区间:页面读得出唯一实付 / 合计,不超过近期外卖单最高实付的 [MAX_RATIO] 倍,也不超过 [MAX_AMOUNT]。
 * 6. 没有新收货人 / 新地址:页面上没有「新增收货地址」「请选择收货地址」「代收」一类。
 * 7. 没有异常:页面上没有加价、调度费、恶劣天气、运力紧张、新客 / 首单、开通会员、押金、免密 / 先用后付 / 月付等字样。
 * 付款身份验证(指纹 / 密码 / 人脸 / 短信码)永远是用户本人做,这里只决定提交订单前要不要再弹一次卡。
 */
object RoutineOrder {
    /** 一次已完成的外卖单(从订单结果卡、任务摘要里来);字段原样照抄页面。 */
    data class PastOrder(
        val app: String?,
        val merchant: String?,
        val items: String?,
        val address: String?,
        val amount: String?,
    )

    /** [merchant] / [dishes] / [address] / [amount]:放行时页面上对上的店、菜、地址和实付(原样),交给用户刷指纹时写进卡里。 */
    data class Verdict(
        val routine: Boolean, val reasons: List<String>,
        val merchant: String? = null, val dishes: List<String> = emptyList(), val address: String? = null, val amount: String? = null,
    )

    /** 宿主一侧:以前完成的外卖单(订单结果卡出过的 food 单)。判定固定开启(0.7.2.0 起不再有开关)。 */
    interface Book {
        /** 以前完成的外卖单,新的在后。 */
        fun past(): List<PastOrder>
        /** 订单结果卡出了一张 food 卡:记下这一单(店、菜、地址、实付),以后判常规用。 */
        fun record(order: PastOrder)
    }

    val FOOD_APPS = setOf("com.sankuai.meituan", "com.sankuai.meituan.takeoutnew", "me.ele")

    /** 金额最多是以前最高实付的几倍。 */
    const val MAX_RATIO = 1.3
    /** 单笔绝对上限(元):超过一律先问。 */
    const val MAX_AMOUNT = 200.0

    /**
     * [screen] 是要点「提交订单 / 去支付」时的那一屏;[past] 是这个账号以前完成的外卖单;[said] 是用户这次说的话(一句一条)。
     */
    fun judge(screen: ScreenSnapshot?, past: List<PastOrder>, said: List<String>): Verdict {
        val reasons = mutableListOf<String>()
        val s = screen ?: return Verdict(false, listOf("no_screen"))
        if (s.packageName !in FOOD_APPS) reasons += "not_food_app"
        // 已经在身份验证页、或这一单用免密 / 先用后付:不归这里放行,照旧交给用户本人
        if (PaymentAuth.detect(s) != null) reasons += "auth_page"
        if (DeferredPay.detect(null, s) != null) reasons += "deferred_pay"
        if (!PurchaseIntent.requested(said)) reasons += "purchase_not_requested"
        if (said.any { ASK_ME.containsMatchIn(Hant.fold(it)) }) reasons += "user_wants_to_check"
        val lines = s.elements.map { norm(it.name) }.filter { it.isNotEmpty() } + s.windows.mapNotNull { it.title?.let(::norm) }
        val page = lines.joinToString("\n")
        val food = past.filter { it.app == null || it.app in FOOD_APPS }
        if (food.isEmpty()) reasons += "no_past_orders"
        val addressHit = food.mapNotNull { o -> o.address?.takeIf { norm(it).length >= MIN_KEY && addressIn(norm(it), page) } }.lastOrNull()
        if (addressHit == null) reasons += "address_not_usual"
        val shopHit = food.filter { it.merchant?.let(::norm)?.let { m -> m.length >= 2 && shopIn(m, page) } == true }
        // 常点商家:点过这家店;店名读不到(结算页常不写店名)时退回常点菜品:页面上有点过的菜
        val dishHits = food.flatMap { o -> dishes(o.items).filter { it in page } }.distinct()
        if (shopHit.isEmpty() && dishHits.isEmpty()) reasons += "merchant_not_usual"
        val amountText = CheckoutEvidence.from(s).amount
        val amount = amountText?.let(::yuan)
        val maxPast = food.mapNotNull { it.amount?.let(::yuan) }.maxOrNull()
        when {
            amount == null -> reasons += "amount_unreadable"
            maxPast == null -> reasons += "no_past_amount"
            amount > MAX_AMOUNT || amount > maxPast * MAX_RATIO -> reasons += "amount_unusual"
        }
        if (NEW_RECIPIENT.containsMatchIn(page)) reasons += "new_recipient"
        ANOMALY.find(page)?.let { reasons += "anomaly:${it.value}" }
        if (reasons.isNotEmpty()) return Verdict(false, reasons)
        return Verdict(true, emptyList(), shopHit.lastOrNull()?.merchant, dishHits, addressHit, amountText)
    }

    /** 用户说了要先看、先问、别直接付:照旧先问。 */
    private val ASK_ME = Regex("先(给我)?(看|确认|问)|问(一下)?我|我(来|自己)(确认|付|下单)|别(直接|自动)(付|下单|买)|不要(直接|自动)(付|下单)|等我确认")
    private val NEW_RECIPIENT = Regex("新增收货地址|添加收货地址|新增地址|请选择收货地址|请填写收货地址|请添加地址|代收|代他人下单|帮别人点|替他人")
    private val ANOMALY = Regex(
        "加价|调度费|恶劣天气|天气补贴|运力紧张|高峰溢价|特殊时段|夜间加收|新客|新人专享|首单|开通会员|开通超级|押金|" +
            "先用后付|先享后付|免密|极速支付|一键支付|月付|信用付|分期|白条|拼单|代付|预订单|预约单|" +
            "超出配送范围|不在配送范围|地址可能有误|距离较远",
    )

    private const val MIN_KEY = 4

    private fun norm(t: String) = Hant.fold(t).filterNot { it.isWhitespace() || it in "，,。·•、-—:：()（）[]【】" }

    /** 地址:整条出现,或去掉门牌后的前 [MIN_KEY]+ 个字出现(页面常把地址折成两行、省掉城市)。 */
    private fun addressIn(addr: String, page: String): Boolean {
        if (addr in page) return true
        val core = addr.take(maxOf(MIN_KEY, addr.length * 2 / 3))
        return core.length >= MIN_KEY && core in page
    }

    /** 店名:整个出现,或去掉括号里的分店名后出现。 */
    private fun shopIn(m: String, page: String): Boolean {
        if (m in page) return true
        val base = m.substringBefore("(").substringBefore("（")
        return base.length >= 2 && base in page
    }

    private fun dishes(items: String?): List<String> = items.orEmpty().split(Regex("[+＋,，、;；]|\\s+x\\d+|×\\d+"))
        .map { norm(it).replace(Regex("[x×]\\d+$"), "") }.filter { it.length >= 2 }

    private fun yuan(t: String): Double? = Regex("""\d+(?:,\d{3})*(?:\.\d{1,2})?""").find(t)?.value?.replace(",", "")?.toDoubleOrNull()
}
