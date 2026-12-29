package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject

/**
 * 付款边界(ADR 0039,取代 0032 的「进入结算先问」和「提交订单交本人」):整个代码库里「这一下要不要停下交给用户本人」只在这里判。
 *
 * 能代办的都由晃儿做完:选商品、规格、加购、去结算、选地址和配送方式、勾优惠、提交订单都不停、不弹卡。
 * 只有下面三种停下,交给用户本人(执行入口报 `payment_auth_required`,模型调 hand_to_user reason payment):
 * 1. **收银台 / 支付页上的付款动作**([cashier]):页面是支付宝、微信支付、云闪付、银行 App 的付款页,
 *    或屏上有收银台、选择支付方式、确认支付 / 立即支付、密码键盘、指纹人脸验证一类;在这页上点确认、付款一类按钮不派发。
 *    在收银台上选付款方式(点「支付宝」「微信支付」一行)不算付款,照常做。
 * 2. **付款按钮本身**([payButton]):去支付、立即支付、确认支付、确认付款、下单并支付、提交订单并付款、极速支付……(按钮上带支付 / 付款)。
 * 3. **点下去就扣钱、没有付款页的提交**([DeferredPay]):按钮本身是先用后付 / 免密支付,或同一屏上已选中免密、先用后付、月付一类时
 *    点提交订单、确认下单。这一步就是付款,也交本人。
 *
 * 不在这里、也不会变成默认拦截的:用户说了先别下单、只看看([PurchaseBan])按用户说的停;
 * 新费用、差价([FeeCheck])和超预算([PurchaseBudget])照它们各自的规则提醒。身份验证页的点按、输入另由 [PaymentAuth] 拦。
 */
internal object PurchaseDispatchBoundary {
    /** SDK / 拉端支付在离开商户前接管;不假设微信打开后还会出现密码确认。 */
    fun paymentLink(uri: String?): Boolean {
        val link = uri?.lowercase()?.substringBefore('?') ?: return false
        return link.startsWith("weixin://wap/pay") || link.startsWith("weixin://dl/pay") ||
            Regex("^wx[0-9a-z]+://pay(?:/|$)").containsMatchIn(link)
    }

    /** [ocr] 是 [screen] 那一屏的屏上文字(树不够用时读到的),落点元素没名字时按落点处的字认按钮([Landing])。 */
    fun blocks(tool: AgentTool, args: JsonObject, screen: ScreenSnapshot?, ocr: List<ai.xianhuang.agent.core.uistate.VisibleTextLine> = emptyList()): String? {
        val hit = ai.xianhuang.agent.core.gate.IrreversibleDetector.classify(tool.gateTarget, args, screen, screen, ocr)
        val target = screen?.let { ClassifiedRisk.target(tool.verb, args, it) }
        return blocks(hit, target, screen, tool.verb, Landing.text(target, screen, Landing.point(tool.verb, args, target), ocr))
    }

    /** 页面原文明说「提交后仍需手动付款」(旧判据,保留给 [DeferredPay] 排除这一行)。 */
    fun isManualPaymentDisclosure(text: String): Boolean = text.trim() in setOf(
        "订单提交后仍需手动付款，不会自动扣款",
        "提交订单不会扣款，请在下一步手动支付",
        "Placing this order will not charge you. Complete payment manually in the next step.",
    )

    /**
     * 这一下要停下交给用户本人时返回原因(给模型和运行记录看),否则 null。[hit] 是不可逆判定,[target] 是落点元素,[screen] 是此刻那一屏,
     * [landed] 是落点上的字([Landing.text],落点元素没名字或是整块容器时才有)。
     */
    fun blocks(hit: Irreversible?, target: UiElement?, screen: ScreenSnapshot?, verb: Verb? = null, landed: String? = null): String? {
        DeferredPay.detect(target, screen, verb, landed)?.let { return "$DEFERRED: $it" }
        hit ?: return null
        val name = Hant.fold(hit.matched).filterNot(Char::isWhitespace)
        if (notPurchase(hit.matched)) return null
        // 只是选付款方式(点「支付宝」「微信支付」一行):不是付款,照常做;付款那一下仍在本人手里
        if (payMethodOnly(name)) return null
        if (payButton(name, hit)) return "$PAY_BUTTON: ${hit.matched.trim().take(24)}"
        if (screen != null && hit.action in COMMIT_ACTIONS) cashier(screen, buttonsCount = hit.action != IrrevAction.order)?.let { return "$CASHIER: $it" }
        return null
    }

    /** 名字整个就是付款方式(「微信支付」「支付宝」「云闪付」):点它是选付款方式,不是付款。 */
    fun payMethodOnly(name: String): Boolean {
        val n = Hant.fold(name).filterNot(Char::isWhitespace)
        return n.isNotEmpty() && PAY_METHOD.replace(n, "").isEmpty()
    }

    /** 付款按钮:带支付 / 付款字样(「支付宝」「支付方式」一类付款方式的选项除外),或判定本身是付款。 */
    fun payButton(name: String, hit: Irreversible): Boolean {
        val n = PAY_METHOD.replace(name, "")
        if (PAY_WORDS.containsMatchIn(n)) return true
        return hit.action == IrrevAction.pay && !checkoutEntry(name)
    }

    /**
     * 这一屏是收银台或支付页时返回命中的依据,否则 null:
     * 付款 App(支付宝、微信支付页、云闪付、银行)里有付款语境,或屏上有收银台、选择支付方式、密码键盘、指纹人脸验证一类,
     * 或付款身份验证页([PaymentAuth.detect])。确认订单页上只写着「支付方式 微信支付」一行的不算(那是提交前的选择)。
     * [buttonsCount] 为 false 时(点的是「提交订单」一类下单按钮)不看可点按钮上的字:确认订单页旁边另有一个「立即支付」按钮,
     * 不说明这一页已是收银台;那个付款按钮本身仍由 [payButton] 拦。
     * [ignore] 是确认订单页上被点的那个付款字样按钮自己的那几段字([Landing.own],去掉空白,0.7.3.11 P2,ADR 0079):它自己的字不当收银台的依据
     * (美团外卖确认订单页的「立即支付」是可点容器里一段不可点的字,整页曾因此被当成收银台;淘宝的还多一个不可点的
     * 「立即支付¥12.8按钮」)。只给购买承诺用,付款边界不传。
     */
    fun cashier(screen: ScreenSnapshot, buttonsCount: Boolean = true, ignore: Set<String> = emptySet()): String? {
        PaymentAuth.detect(screen)?.let { return it }
        val texts = screen.elements.filter { buttonsCount || !it.clickable }.map { Hant.fold(it.name).filterNot(Char::isWhitespace) }
            .filter { it !in ignore } +
            screen.windows.mapNotNull { it.title?.let(Hant::fold) }
        if (PayApps.cashier(screen.packageName) && texts.any { PAY_CONTEXT.containsMatchIn(it) }) return "payment app ${screen.packageName}"
        texts.firstNotNullOfOrNull { CASHIER_WORDS.find(it)?.value }?.let { return it }
        return null
    }

    /**
     * 进入结算 / 确认订单页的按钮(去结算、结算(3)、合计¥35.8 去结算、去收银台、checkout):只是换页,照常做。
     * 模型的目标有时会包成“右下角红色「去结算」按钮”；除了整串，也检查引号里的短标签，不能因描述包装误判成下单。
     */
    fun checkoutEntry(name: String?): Boolean {
        val folded = Hant.fold(name.orEmpty()).lowercase()
        val candidates = buildList {
            add(folded)
            QUOTED_ENTRY.findAll(folded).mapTo(this) { it.groupValues[1] }
        }
        return candidates.any { raw ->
            val n = raw.filterNot(Char::isWhitespace)
            n.isNotEmpty() && n.length <= 28 && !NOT_ENTRY.containsMatchIn(n) && CHECKOUT_ENTRY.matches(n)
        }
    }

    const val DEFERRED = "charges at once without a payment page (password-free / pay later)"
    const val PAY_BUTTON = "payment button"
    const val CASHIER = "cashier / payment page"

    /** 判定为付款、下单、提交的动作:在收银台上这些就是确认付款。 */
    private val COMMIT_ACTIONS = setOf(IrrevAction.pay, IrrevAction.order, IrrevAction.submit)
    private val NOT_PURCHASE = Regex("取消订单|确认收货|退款|退货|(?i)cancel|refund")

    /**
     * 命中的字说的是取消订单、确认收货、退款退货:词表把它们归在下单一类(要先问),但不是买东西、不是付钱。
     * 付款边界、购买承诺([PurchaseCommitGuard])、禁购(ConfirmDecision)都按这一条认。
     */
    fun notPurchase(matched: String): Boolean = NOT_PURCHASE.containsMatchIn(Hant.fold(matched).filterNot(Char::isWhitespace))
    /** 付款方式的名字:选它不是付款。 */
    private val PAY_METHOD = Regex("支付宝|支付方式|付款方式|支付设置|微信支付(?!¥|￥)|云闪付|货到付款")
    private val PAY_WORDS = Regex("支付|付款|(?i)\\bpay(?:\\s+now)?\\b")
    /** 收银台、支付页才有的字样(确认订单页不会有的)。 */
    private val CASHIER_WORDS = Regex("收银台|选择(支付|付款)方式|确认(支付|付款)|立即(支付|付款)|支付剩余时间|剩余支付时间|请在\\d+分钟?内(完成)?支付|待支付金额|需付款|付款码|(?i)cashier|pay now")
    private val PAY_CONTEXT = Regex("支付|付款|收银台|确认付|实付|应付|待付|[¥￥]\\s*\\d|(?i)pay")

    private const val MONEY = """(?:(?:合计|总计|小计|共计|共)?[:：]?[¥￥]\d+(?:\.\d{1,2})?元?)"""
    private const val COUNT = """(?:[(（]\d{1,3}件?[)）])"""
    private val CHECKOUT_ENTRY = Regex(
        "^(?:点击|点)?$MONEY?(?:去|立即|马上|前往)?(?:结算|结账)$COUNT?$MONEY?(?:按钮)?$" +
            "|^(?:点击|点)?(?:去|查看|前往|进入)?收银台(?:按钮)?$" +
            "|^(?:goto|proceedto|continueto)?checkout(?:\\(\\d{1,3}\\))?$",
    )
    private val QUOTED_ENTRY = Regex("[「『“\"]([^」』”\"]{1,28})[」』”\"]")
    private val NOT_ENTRY = Regex("支付|付款|下单|提交|购买|pay|order|buy")
}
