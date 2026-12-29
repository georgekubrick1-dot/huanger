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

    /**
     * 原子检查+预留，随后异常/超时/取消不释放。screen不作商家同单证明。[amount] 是点时页面上的实付(记作这一笔的金额)。
     * [formButton]:这一下点的是确认订单页上付款字样的按钮(「立即支付」,见 [orderForm])时它的字;结算时它自己的字不当收银台的依据。
     * [own]:这个按钮在树里的另外几段字([Landing.own],淘宝的「立即支付¥12.8按钮」),一样不当依据。
     */
    @Synchronized fun reserve(
        kind: Kind, amount: String? = null, atCashier: Boolean = false, formButton: String? = null, own: Set<String> = emptySet(),
    ): Attempt? {
        // 已提交过一单后的通用确认:同一笔订单的核对弹窗,放行但不另占承诺(返回不登记的凭证)
        if (committed != null && kind == Kind.Confirm) return Attempt(0, kind)
        val was = state()
        if (committed != null) {
            // 模型按用户原话声明了这次要下几单(U-11,request_confirmation 的 orders):没到数就放下一单;每一单照常过确认卡
            if (placedOrders < allowedOrders) Unit
            // 用户在「已经付过一笔」的确认卡上同意了:只放这一次(0.7.1.2 问题 4)
            else if (!extraGranted) return null
            else extraGranted = false
        }
        placedOrders++
        settled = false
        paidAfterSubmit = false
        enteredPay = false
        reservedAtCashier = atCashier
        tapped = formButton?.let { ownWords(it, own) }.orEmpty()
        amount?.let { paidAmount = it }
        return Attempt(++serial, kind).also { committed = it; before = it to was }
    }

    /** 已记下的这一笔金额(「¥33.9」);取不到为 null。 */
    @Synchronized fun amount(): String? = paidAmount
    /** 只有看到付款成功事实才为 true；下单、进收银台、点付款按钮都不算。 */
    @Synchronized fun paid(): Boolean = confirmedPaid
    private var paidAmount: String? = null
    private var confirmedPaid = false
    /** 占名额的那一下点的确认订单页付款字样按钮自己的那几段字(去掉空白);不是这种按钮为空。见 [reserve]。 */
    private var tapped: Set<String> = emptySet()
    /** 已占的这一笔按点完后的页面确认过真下了单(到了收银台、付款验证页、下单成功页、订单详情页)。 */
    private var settled = false
    private var extraGranted = false
    /** 这次运行模型声明的单数(默认 1)和已占的单数(U-11)。 */
    private var allowedOrders = 1
    private var placedOrders = 0

    /** 模型按用户原话声明这次要下 [n] 单(只增不减,封顶 [MAX_ORDERS])。 */
    @Synchronized fun declareOrders(n: Int) { allowedOrders = maxOf(allowedOrders, n.coerceIn(1, MAX_ORDERS)) }
    /** 声明的单数和实际占过的单数,记进运行记录。 */
    @Synchronized fun orderCounts(): Pair<Int, Int> = allowedOrders to placedOrders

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
        when (stage(screen, ocr, own = tapped)) {
            Stage.Placed -> settled = true
            Stage.BeforeOrder -> if (c.serial > 0) { committed = null; paidAmount = null; if (placedOrders > 0) placedOrders-- }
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
        if (committed == null) { committed = Attempt(++serial, Kind.Pay); placedOrders++ }
        before = null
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
        val was = state()
        paidAfterSubmit = true
        return Attempt(0, Kind.Pay).also { before = it to was }
    }
    private var paidAfterSubmit = false

    /**
     * 提交订单之后没直接进收银台、停在这一单的待付款页(订单详情「等待买家付款 → 去支付」):点「去支付 / 立即付款」进收银台
     * 是同一单的付款入口,不算再下一单。只放一次、不登记新承诺;之后收银台上的确认支付仍走 [payAtCashier](同一单只付一次)。
     * 只认:上一笔是提交、已按页面确认真下了单、还没进过入口、没在收银台付过,此刻页面不是收银台 / 验密页,
     * 且屏上有「待付款」一类不可点的状态字(订单列表上可点的「待付款」筛选签不算)。
     * 这里只管「算不算第二单」;这一下点不点仍由付款保护开关和免密先问决定(0.7.3.10,移植 11-24 用户批的推进到付款)。
     */
    @Synchronized fun payEntryAfterSubmit(screen: ScreenSnapshot?): Attempt? {
        val c = committed ?: return null
        if (c.kind != Kind.Submit || !settled || enteredPay || reservedAtCashier || paidAfterSubmit || confirmedPaid || screen == null) return null
        if (PurchaseDispatchBoundary.cashier(screen) != null || PaymentAuth.detect(screen) != null) return null
        if (screen.elements.none { !it.clickable && UNPAID.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return null
        val was = state()
        enteredPay = true
        return Attempt(0, Kind.Pay).also { before = it to was }
    }
    private var enteredPay = false
    /** 占名额的那一下就是收银台上的付款:之后收银台上再付不算同一单(防重复扣款)。 */
    private var reservedAtCashier = false

    /** 一次预留之前账上的样子;这一下没点出去时照原样还回去(包括用户同意的「再付一笔」、收银台上那一次付款)。 */
    private data class State(
        val committed: Attempt?, val placedOrders: Int, val settled: Boolean, val paidAfterSubmit: Boolean, val enteredPay: Boolean,
        val reservedAtCashier: Boolean, val tapped: Set<String>, val paidAmount: String?, val extraGranted: Boolean,
    )
    private fun state() = State(committed, placedOrders, settled, paidAfterSubmit, enteredPay, reservedAtCashier, tapped, paidAmount, extraGranted)
    private var before: Pair<Attempt, State>? = null

    /**
     * 仅内部执行层未派发证明可撤回该次预留。旧结果不能回滚新承诺。
     * 提交后在收银台上的付款、待付款页上的「去支付」([payAtCashier]、[payEntryAfterSubmit])不另占名额,但各只放一次,没点出去的也要还(0.7.3.20)。
     */
    @Synchronized fun notExecuted(attempt: Attempt) {
        val (last, was) = before ?: return
        if (last !== attempt) return
        if (attempt.serial > 0 && committed !== attempt) return
        before = null
        committed = was.committed; placedOrders = was.placedOrders; settled = was.settled
        paidAfterSubmit = was.paidAfterSubmit; enteredPay = was.enteredPay; reservedAtCashier = was.reservedAtCashier
        tapped = was.tapped; paidAmount = was.paidAmount; extraGranted = was.extraGranted
    }

    companion object {
        /** 一次运行最多声明几单。 */
        const val MAX_ORDERS = 5
        // 故意整句限定；不从引用、否定、比较或模型转述子串授予。
        private val EXTRA_WITH_RISK = Regex("(?:我知道|已知|明知|确认)(?:上一单|上次操作)(?:可能已提交|可能已下单|可能已付款|结果未知)[,，。]?\\s*(?:仍然|仍|还是)(?:要)?(?:再买|再下单|再订|再点)(?:一|1)(?:单|份|杯|个)[。！!]?")
        /**
         * 商品页、车次列表上进下单页的入口(立即购买、领券购买、直接购买、¥3.33 直接购买、预订):打开规格面板或填写订单页,
         * 还没提交,不占购买承诺(0.7.1.2 问题 4:淘宝「领券购买」、美团「直接购买」被当成下单)。
         */
        private val BOOKING_ENTRY = Regex("^(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?(?:去|立即|马上|直接|领券|用券|券后|优惠|单独|发起拼单|拼单)?(?:预订|预定|购买|抢购|购)(?:[¥￥]?\\d+(?:\\.\\d{1,2})?元?)?$")

        enum class Stage { BeforeOrder, Placed }
        /** 这一单已生成、还没付:订单详情、待付款页上的状态字(不可点的字)。 */
        private val UNPAID = Regex("待付款|待支付|等待付款|等待支付|等待买家付款|未支付|未付款|(?i)awaiting\\s*payment|unpaid")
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
        fun stage(screen: ScreenSnapshot, ocr: List<String> = emptyList(), formButton: String? = null, own: Set<String> = emptySet()): Stage? {
            if (PaymentAuth.detect(screen) != null ||
                PurchaseDispatchBoundary.cashier(screen, buttonsCount = false, ignore = ownWords(formButton, own)) != null) return Stage.Placed
            val texts = screen.elements.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
            if (screen.elements.any { !it.clickable && PLACED.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return Stage.Placed
            if (PayApps.cashier(screen.packageName)) return Stage.Placed
            if (screen.elements.any { it.clickable && BEFORE.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) } ||
                texts.any { BEFORE.matches(it) }) return Stage.BeforeOrder
            return ocrStage(ocr.map { Hant.fold(it).filterNot(Char::isWhitespace) }.filter { it.isNotEmpty() })
        }

        private fun norm(text: String) = Hant.fold(text).filterNot(Char::isWhitespace)

        /** 被点的按钮自己的那几段字:[formButton] 加上 [own]([Landing.own]),都去掉空白;空的不要。 */
        fun ownWords(formButton: String?, own: Set<String> = emptySet()): Set<String> =
            (listOfNotNull(formButton) + own).map(::norm).filterTo(mutableSetOf()) { it.isNotEmpty() }

        /**
         * 这一屏是确认订单页(这一单还没生成,0.7.3.11 P2 / P6,ADR 0079):屏上有订单表单的字(收货地址、配送、备注、小计一类;
         * 树残缺时看 [ocr]),又没有收银台、付款验证、已下单、待付款的字样。这种页上付款字样的按钮(淘宝、美团外卖的「立即支付」)
         * 是生成订单的那一下:付款分层归「帮你下单」([PayStep.of]),购买承诺按提交记。
         * [button] 是被点的那个按钮的字:它自己不可点的那段字(「立即支付」)不当收银台的依据;[own] 是它在树里的另外几段字
         * ([Landing.own]:淘宝确认订单页的按钮旁边还并排着一个不可点的「立即支付¥12.8按钮」,0.7.3.11 真机上整页因它被当成收银台)。
         * [ref] 是被点的元素:屏上不止一个窗口时,订单表单的字要和它在同一个窗口里才算——盖在确认订单页上面的另一个窗口
         * (付款面板、弹窗)上的按钮,不能拿底下那张确认订单页的字当依据。只有一个窗口、或找不到它在哪个窗口时看整屏。
         */
        fun orderForm(
            screen: ScreenSnapshot, ocr: List<String> = emptyList(), button: String? = null, own: Set<String> = emptySet(), ref: String? = null,
        ): Boolean {
            if (stage(screen, ocr, button, own) == Stage.Placed) return false
            if (screen.elements.any { !it.clickable && UNPAID.containsMatchIn(norm(it.name)) } || ocr.any { UNPAID.containsMatchIn(norm(it)) }) return false
            val around = sameWindow(screen, ref)
            return screen.elements.any { (around == null || it.ref in around) && ORDER_FORM.containsMatchIn(norm(it.name)) } ||
                ocr.any { ORDER_FORM.containsMatchIn(norm(it)) }
        }

        /** [ref] 所在窗口里的元素编号;屏上只有一个窗口、或哪个窗口里都找不到它时为 null(看整屏)。 */
        private fun sameWindow(screen: ScreenSnapshot, ref: String?): Set<String>? {
            if (ref == null || screen.windows.size < 2) return null
            fun refs(n: ai.xianhuang.agent.core.uistate.UiTreeNode, into: MutableSet<String>) { n.ref?.let(into::add); n.children.forEach { refs(it, into) } }
            return screen.windows.map { w -> mutableSetOf<String>().also { s -> w.nodes.forEach { refs(it, s) } } }.firstOrNull { ref in it }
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
        private val SUBMIT = Regex("提交订单|确认.{0,3}(下单|购买)|立即下单|place order|confirm purchase", RegexOption.IGNORE_CASE)

        /**
         * 命中的字是还没成交的入口:进入结算(去结算、结算(3))、收银台上选付款方式、商品页进下单页的入口(立即购买、领券购买)。
         * 点它只是换页或选一项,不生成订单、不扣钱:不占购买承诺,效果账本也不按「下单」记(0.7.3.10 N2)。
         */
        fun entryOnly(matched: String): Boolean {
            val name = Hant.fold(matched).trim()
            return PurchaseDispatchBoundary.checkoutEntry(name) || PurchaseDispatchBoundary.payMethodOnly(name) ||
                BOOKING_ENTRY.matches(name.filterNot(Char::isWhitespace))
        }

        fun kind(hit: Irreversible?, screen: ScreenSnapshot?): Kind? {
            hit ?: return null
            val name = Hant.fold(hit.matched).trim()
            // 进入结算类(去结算、结算(3)、去收银台):只是换页,不占购买承诺,照常做(ADR 0039)
            if (PurchaseDispatchBoundary.notPurchase(name) || PurchaseDispatchBoundary.checkoutEntry(name)) return null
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
