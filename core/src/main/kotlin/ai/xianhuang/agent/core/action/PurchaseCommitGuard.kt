package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/** 本次执行任务的购买承诺；不随goal、压缩或batch重置。
 * 通用tap没有商家幂等凭证：一次派发后的歧义接续由本人处理，不从页面差异推导同单。
 * 生命周期是ActionExecutor的一次run；不宣称跨进程/新Run的商家幂等。
 */
internal class PurchaseCommitGuard {
    /** [Confirm]:弹窗、底部面板上的通用确认(「确认」「确定」),紧跟在提交订单后时是同一笔订单的核对(12306「请核对以下信息 → 确认」),不算再下一单。 */
    enum class Kind { Submit, Pay, Confirm }
    data class Attempt(val serial: Long, val kind: Kind)
    private var serial = 0L
    private var committed: Attempt? = null
    private var seenInput = 0L

    /** 可信事件只消费一次。未知已提交风险必须在本人新指令中明确承认；普通“再买”不清账本。 */
    @Synchronized fun observeUser(events: List<UserUtterances.Event>) {
        for (event in events.filter { it.id > seenInput }) {
            seenInput = event.id
            val text = Hant.fold(event.text).trim()
            if (committed != null && EXTRA_WITH_RISK.matches(text)) committed = null
        }
    }

    /** 原子检查+预留，随后异常/超时/取消不释放。screen不作商家同单证明。[amount] 是点时页面上的实付(记作这一笔的金额)。 */
    @Synchronized fun reserve(kind: Kind, amount: String? = null, atCashier: Boolean = false): Attempt? {
        // 已提交过一单后的通用确认:同一笔订单的核对弹窗,放行但不另占承诺(返回不登记的凭证)
        if (committed != null && kind == Kind.Confirm) return Attempt(0, kind)
        if (committed != null) {
            // 用户在「已经付过一笔」的确认卡上同意了:只放这一次(0.7.1.2 问题 4)
            if (!extraGranted) return null
            extraGranted = false
        }
        settled = false
        paidAfterSubmit = false
        reservedAtCashier = atCashier
        amount?.let { paidAmount = it }
        return Attempt(++serial, kind).also { committed = it }
    }

    /** 已记下的这一笔金额(「¥33.9」);取不到为 null。 */
    @Synchronized fun amount(): String? = paidAmount
    /** 只有看到付款成功事实才为 true；下单、进收银台、点付款按钮都不算。 */
    @Synchronized fun paid(): Boolean = confirmedPaid
    private var paidAmount: String? = null
    private var confirmedPaid = false
    /** 已占的这一笔按点完后的页面确认过真下了单(到了收银台、付款验证页、下单成功页、订单详情页)。 */
    private var settled = false
    private var extraGranted = false

    /** 这次任务里是不是已经真下过一单(或拿不准、按下过算)。先按此刻页面 [screen] 结算上一次预留。 */
    @Synchronized fun placed(screen: ScreenSnapshot?): Boolean {
        settle(screen)
        return committed != null
    }

    /**
     * 「是否已下单」由页面定,不看按钮字(0.7.1.2 问题 4):上一次占了名额的点击之后,
     * 此刻页面还停在商品页、规格面板、确认订单页(还有「提交订单」「去支付」等按钮、不是收银台)的,这一下没下单,退回名额;
     * 到了收银台、付款验证页(PaymentAuth)、下单成功页、订单详情页的,算真下过一单。看不出的照旧按下过算。
     */
    @Synchronized fun settle(screen: ScreenSnapshot?, ocr: List<String> = emptyList()) {
        val c = committed ?: return
        if (settled || screen == null) return
        when (stage(screen, ocr)) {
            Stage.Placed -> settled = true
            Stage.BeforeOrder -> if (c.serial > 0) { committed = null; paidAmount = null }
            null -> Unit
        }
    }

    /**
     * 已占着名额、还没按页面结算过(上一次点完的页面看不出下没下单):要不要再读一次屏上文字再判。
     * 无障碍树残缺的确认订单页(0.7.2.0 13R 淘宝闪购)只有 OCR 里才有「立即支付」。
     */
    @Synchronized fun unsettled(): Boolean = committed != null && !settled && committed!!.serial > 0

    /** 已占的这一笔按页面确认过真下了单(收银台、付款验证页、下单成功页、订单详情页,或用户接手付了款)。 */
    @Synchronized fun confirmed(): Boolean = committed != null && settled

    /** 用户在「这次已经付过一笔,确定再付一笔吗」的卡上同意:放行下一次下单或付款(只此一次)。 */
    @Synchronized fun grantExtra() { extraGranted = true }

    /** 用户接手自己付了款(交回时看到付款成功):按事实记成已付过一笔。 */
    @Synchronized fun notePaid(amount: String?) {
        if (committed == null) committed = Attempt(++serial, Kind.Pay)
        settled = true
        paidAfterSubmit = true
        confirmedPaid = true
        amount?.takeIf { it.isNotBlank() }?.let { paidAmount = it }
    }

    /**
     * 提交订单(或订单页上的「去支付 / 立即付款」,0.7.2.0)之后同一单在收银台上付款:已占的是提交或进收银台、页面是收银台、
     * 还没付过时给一次,不登记新承诺(不算再下一单)。
     */
    /** 同 [payAtCashier],只看不记。 */
    @Synchronized fun payAtCashierPeek(screen: ScreenSnapshot?): Unit? {
        val c = committed ?: return null
        if (c.kind == Kind.Confirm || reservedAtCashier || paidAfterSubmit || screen == null || PurchaseDispatchBoundary.cashier(screen) == null) return null
        return Unit
    }

    @Synchronized fun payAtCashier(screen: ScreenSnapshot?): Attempt? {
        val c = committed ?: return null
        if (c.kind == Kind.Confirm || reservedAtCashier || paidAfterSubmit || screen == null || PurchaseDispatchBoundary.cashier(screen) == null) return null
        paidAfterSubmit = true
        return Attempt(0, Kind.Pay)
    }
    private var paidAfterSubmit = false
    /** 占名额的那一下就是收银台上的付款:之后收银台上再付不算同一单(防重复扣款)。 */
    private var reservedAtCashier = false

    /** 仅内部执行层未派发证明可撤回该次预留。旧结果不能回滚新承诺。 */
    @Synchronized fun notExecuted(attempt: Attempt) {
        if (committed == attempt) committed = null
    }

    companion object {
        // 故意整句限定；不从引用、否定、比较或模型转述子串授予。
        private val EXTRA_WITH_RISK = Regex("(?:我知道|已知|明知|确认)(?:上一单|上次操作)(?:可能已提交|可能已下单|可能已付款|结果未知)[,，。]?\\s*(?:仍然|仍|还是)(?:要)?(?:再买|再下单|再订|再点)(?:一|1)(?:单|份|杯|个)[。！!]?")
        /**
         * 商品页、车次列表上进下单页的入口(立即购买、领券购买、直接购买、¥3.33 直接购买、预订):打开规格面板或填写订单页,
         * 还没提交,不占购买承诺(0.7.1.2 问题 4:淘宝「领券购买」、美团「直接购买」被当成下单)。
         */
        private val BOOKING_ENTRY = Regex("^(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?(?:去|立即|马上|直接|领券|用券|券后|优惠|单独|发起拼单|拼单)?(?:预订|预定|购买|抢购|购)(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?$")

        enum class Stage { BeforeOrder, Placed }
        /** 下单成功页、订单详情页的字样(不可点的字)。 */
        private val PLACED = Regex("下单成功|支付成功|付款成功|购买成功|拼单成功|订单已提交|订单提交成功|提交成功|订单详情|订单编号|订单号|待发货|待收货|待付款|等待付款|等待买家付款|交易成功|已下单|预订成功|出票成功|(?i)order (placed|confirmed|details)")
        /** 下单前的页面上还在的按钮:提交订单、去支付、领券购买、加入购物车…… */
        private val BEFORE = Regex("提交订单|去支付|立即支付|确认(并)?(支付|付款|下单|购买)|免密支付|立即下单|领券购买|立即购买|直接购买|立即抢购|加入购物车|选择规格|(?i)place\\s*order|buy\\s*now")

        /**
         * 此刻页面在下单前还是已下单;看不出为 null。收银台、付款验证页、下单成功页、订单详情页算已下单。
         * [ocr] 是这一屏无障碍树不够用时读到的屏上文字(同一屏的,别拿旧屏的字配新屏):树残缺的确认订单页
         * (0.7.2.0 13R 淘宝闪购只有「返回」「更多」两个节点)「立即支付 ¥28.4」只在这里。
         * 屏上文字分不出哪个能点,所以只在它像确认订单页(有地址、配送、合计一类)、又没有一点收银台、付款验证、下单成功的字样时才算下单前;
         * 带着这些字样的一律算已下单。
         */
        fun stage(screen: ScreenSnapshot, ocr: List<String> = emptyList()): Stage? {
            if (PaymentAuth.detect(screen) != null || PurchaseDispatchBoundary.cashier(screen, buttonsCount = false) != null) return Stage.Placed
            val texts = screen.elements.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
            if (screen.elements.any { !it.clickable && PLACED.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return Stage.Placed
            if (screen.packageName in PaymentResult.PAY_APPS) return Stage.Placed
            if (screen.elements.any { it.clickable && BEFORE.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) } ||
                texts.any { BEFORE.matches(it) }) return Stage.BeforeOrder
            return ocrStage(ocr.map { Hant.fold(it).filterNot(Char::isWhitespace) }.filter { it.isNotEmpty() })
        }

        /** 只看屏上文字(OCR)判阶段;见 [stage]。 */
        private fun ocrStage(lines: List<String>): Stage? {
            if (lines.isEmpty()) return null
            val all = lines.joinToString("\n")
            // 收银台、付款验证页、下单成功页、订单详情页的字样:看到就算已下单(付款安全优先,宁可多拦)
            if (lines.any { OCR_PLACED.containsMatchIn(it) || PLACED.containsMatchIn(it) }) return Stage.Placed
            if (PAY_AUTH_OCR.containsMatchIn(all)) return Stage.Placed
            // 单独一行付款方式(「支付宝」「花呗」):多半是收银台的付款方式列表,看不出就不判
            if (lines.any { PAY_METHOD_ROW.matches(it) }) return null
            if (lines.any { OCR_BEFORE_BUTTON.matches(it) } && lines.any { ORDER_FORM.containsMatchIn(it) }) return Stage.BeforeOrder
            return null
        }

        /** 收银台、付款页才有的字样(不含「立即支付」:确认订单页底部的按钮也叫这个)。 */
        private val OCR_PLACED = Regex("收银台|选择(支付|付款)方式|确认(支付|付款)|支付剩余时间|剩余支付时间|请在\\d+分钟?内(完成)?(支付|付款)|待支付金额|需付款|付款码|订单已创建|(?i)cashier")
        private val PAY_AUTH_OCR = Regex("支付密码|请输入(支付)?密码|输入(6|六)位|交易密码|验证指纹|指纹(支付|验证)|刷脸|人脸(验证|支付)|面容|身份验证|支付验证")
        private val PAY_METHOD_ROW = Regex("(支付宝|微信支付|花呗|云闪付|银行卡|余额|零钱|数字人民币|ApplePay)(支付|付款)?")
        /** 整行就是一个下单前按钮(可带金额):「立即支付¥28.4」「提交订单」「¥28.4去支付」。 */
        private val OCR_BEFORE_BUTTON = Regex("(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?(?:提交订单|立即支付|去支付|立即下单|确认下单|确认并支付|提交并支付)(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?")
        /** 确认订单页上的字样:地址、配送、合计、打包费一类。 */
        private val ORDER_FORM = Regex("确认订单|收货地址|配送|合计|打包费|运费|商品金额|小计|备注|送达|到店自取|预约")
        private val NOT_PURCHASE = Regex("取消订单|确认收货|退款|退货|(?i)cancel|refund")
        private val SUBMIT = Regex("提交订单|确认.{0,3}(下单|购买)|立即下单|place order|confirm purchase", RegexOption.IGNORE_CASE)

        fun kind(hit: Irreversible?, screen: ScreenSnapshot?): Kind? {
            hit ?: return null
            val name = Hant.fold(hit.matched).trim()
            // 进入结算类(去结算、结算(3)、去收银台):只是换页,不占购买承诺,照常做(ADR 0039)
            if (NOT_PURCHASE.containsMatchIn(name) || PurchaseDispatchBoundary.checkoutEntry(name)) return null
            // 收银台上选付款方式(「微信支付」「支付宝」一行)、商品页的「立即购买」、车次列表上的「预订」入口:都还没成交,不占购买承诺
            if (PurchaseDispatchBoundary.payMethodOnly(name) || BOOKING_ENTRY.matches(name.filterNot(Char::isWhitespace))) return null
            if (SUBMIT.containsMatchIn(name)) return Kind.Submit
            if ((hit.action == IrrevAction.order || hit.action == IrrevAction.pay) &&
                name.filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() } in ai.xianhuang.agent.core.gate.IrreversibleDetector.GENERIC) return Kind.Confirm
            return when (hit.action) {
                IrrevAction.pay -> Kind.Pay
                IrrevAction.order -> Kind.Submit
                IrrevAction.submit -> if (screen?.let(ai.xianhuang.agent.core.gate.IrreversibleDetector::hasPayableAmount) == true) Kind.Submit else null
                else -> null
            }
        }
    }
}
