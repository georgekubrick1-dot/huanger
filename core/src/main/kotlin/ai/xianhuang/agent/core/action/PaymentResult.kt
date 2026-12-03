package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import java.math.BigDecimal

/**
 * 付款交给用户之后,看 Agent 屏上的字判断这一笔是不是已经付成功了(纯判定,只读不动屏幕)。
 *
 * 判成功要同时满足三条,只靠一个词不算:
 * 1. 有一行**整行**就是付款成功的说法(支付成功、付款成功、交易成功、已支付、支付完成、订单已支付……);
 *    「支付成功后发货」「付款成功后 48 小时内发货」这类说明文字整行对不上,不算。
 * 2. 屏上有一个金额等于申报的金额(hand_to_user 的 amount,也就是付款卡片上那个);没申报金额、屏上没金额、金额对不上都不算。
 * 3. 页面属于付款 App(支付宝、微信、云闪付、银行 App)或这次任务的商家 App。
 * 屏上有付款失败、余额不足、已取消一类的行,或者还停在输密码 / 验指纹那一步,判失败或未定,绝不自动往下走。
 */
object PaymentResult {
    sealed interface Verdict {
        /** 看到付款成功;[amount] 是屏上那个对上的金额(写给用户看,如「¥418.00」),[phrase] 是成功那一行。 */
        data class Paid(val amount: String, val phrase: String) : Verdict
        /** 看到付款没成([phrase] 是那一行):不自动恢复,卡片保持原样。 */
        data class Failed(val phrase: String) : Verdict
        /** 看不出(还没付、在验身份、金额对不上、不是付款页):接着等。 */
        data class Unknown(val why: String) : Verdict
    }

    /** 收银台 App:支付宝、微信、云闪付和常见银行。包名里带 bank 的也算银行 App。 */
    val PAY_APPS = setOf(
        "com.eg.android.AlipayGphone", "com.tencent.mm", "com.unionpay",
        "com.android.bankabc", "com.chinamworld.main", "cmb.pb", "com.icbc", "com.chinamworld.bocmbci",
        "com.bankcomm.Bankcomm", "com.ecitic.bank.mobile", "com.cebbank.mobilebank", "cn.com.spdb.mobilebank.per",
        "com.cib.cibmb", "com.pingan.paces.ccms", "com.yitong.mbank.psbc", "com.jd.jrapp", "com.huawei.wallet",
    )

    /** 整行就是付款成功(去掉首尾标点、空白之后)。 */
    private val SUCCESS_LINE = Regex(
        "(恭喜(你|您)?[,，!！]?\\s*)?((订单|本次|您的)?(已)?(支付|付款|交易|缴费|充值|买单)(已)?(成功|完成)(啦|了)?|已(支付|付款)|订单已(支付|付款)|(你|您)已(成功)?(支付|付款))" +
            "|(?i)(payment (successful|succeeded|complete(d)?)|paid( successfully)?)",
    )

    /** 付款没成的说法:出现在屏上任一行里就不自动恢复(宁可多等,不把没付的当付了)。 */
    private val FAILED = Regex(
        "(支付|付款|交易|扣款)(失败|未成功|未完成|超时|异常|被拒|已关闭)|余额不足|额度不足|(订单|支付|付款|交易)?已取消|订单(已)?关闭|交易关闭|" +
            "重新支付|(?i)payment (failed|declined|cancel(l)?ed)|insufficient",
    )

    /** 还在验身份(输密码、验指纹 / 面容):这时屏上就算有「支付」也还没付完。 */
    private val STILL_AUTH = Regex("支付密码|请输入(支付)?密码|输入(6|六)位|验证指纹|指纹(支付|验证|识别)|请(按压|验证)指纹|面容|刷脸|人脸(验证|识别|支付)|短信验证码|输入验证码")

    /** 屏上的金额:带 ¥ / ￥ / 元 / RMB 的,或整行就是一个带两位小数的数(支付宝把 ¥ 和数字分成两个元素)。 */
    private val MONEY_MARKED = Regex("(?:[¥￥]|RMB|CNY)\\s*(\\d{1,3}(?:,\\d{3})+|\\d+)(\\.\\d{1,2})?|(\\d{1,3}(?:,\\d{3})+|\\d+)(\\.\\d{1,2})?\\s*元")
    private val MONEY_BARE = Regex("^[-−]?\\s*(\\d{1,3}(?:,\\d{3})+|\\d+)\\.(\\d{2})$")
    private val TRIM = Regex("^[\\s,，.。!！:：~～·]+|[\\s,，.。!！:：~～·]+$")

    /**
     * [texts] 是屏上的字,一个元素(或 OCR 一行)一条;[packageName] 是屏上最上面的 App;
     * [declaredAmount] 是交给用户付款时申报的金额;[merchantPackage] 是这次任务打开的商家 App。
     */
    fun judge(texts: List<String>, packageName: String?, declaredAmount: String?, merchantPackage: String?): Verdict {
        val lines = texts.map { Hant.fold(it).trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return Verdict.Unknown("no_text")
        lines.firstNotNullOfOrNull { FAILED.find(it)?.let { _ -> it } }?.let { return Verdict.Failed(it.take(40)) }
        if (lines.any { STILL_AUTH.containsMatchIn(it) }) return Verdict.Unknown("still_authenticating")
        val phrase = lines.firstOrNull { SUCCESS_LINE.matches(TRIM.replace(it, "")) } ?: return Verdict.Unknown("no_success_line")
        if (!payPage(packageName, merchantPackage)) return Verdict.Unknown("not_payment_app")
        val want = declaredAmount?.let(::amountOf) ?: return Verdict.Unknown("no_declared_amount")
        val seen = lines.flatMap(::amountsIn)
        if (seen.isEmpty()) return Verdict.Unknown("no_amount_on_screen")
        if (seen.none { it.compareTo(want) == 0 }) return Verdict.Unknown("amount_mismatch")
        return Verdict.Paid("¥" + want.setScale(2).toPlainString(), TRIM.replace(phrase, ""))
    }

    /** 屏上的字里已经有付款成功(整行)或付款失败的说法:有就不必再认字。 */
    fun mentionsOutcome(texts: List<String>): Boolean = texts.map { Hant.fold(it).trim() }.any { l ->
        FAILED.containsMatchIn(l) || SUCCESS_LINE.matches(TRIM.replace(l, ""))
    }

    /** 收银台或付款验证页的说法:选付款方式、确认付款、输密码、验指纹一类。 */
    private val CASHIER = Regex("收银台|确认(付款|支付)|立即(付款|支付)|(选择)?(付款|支付)方式|支付密码|请输入(支付)?密码|输入(6|六)位|指纹|面容|刷脸|人脸|免密支付|付款码|需付款|待支付金额|(?i)checkout|pay now")

    /** 这一屏是收银台或付款验证页(用户要在这里付款);付款 App 本身的页面也算,看到成功或失败页时不算。 */
    fun cashierPage(texts: List<String>, packageName: String?): Boolean {
        val lines = texts.map { Hant.fold(it).trim() }.filter { it.isNotEmpty() }
        if (mentionsOutcome(lines)) return false
        return lines.any { CASHIER.containsMatchIn(it) } || packageName in PAY_APPS
    }

    /**
     * 给用户看的「现在在哪一页」:屏上最靠前、像标题的那一行(短、不是按钮动作);没有为 null。
     * 以冒号结尾的是表单里的字段名(「短信通知：」「收票邮箱:」),紧跟着它的是字段的值或选项(「短信发送」),都不是页面标题,跳过。
     */
    fun pageLabel(texts: List<String>): String? {
        val lines = texts.map { it.trim() }.filter { it.isNotEmpty() }
        return lines.filterIndexed { i, t -> t.last() !in FIELD_COLONS && lines.getOrNull(i - 1)?.last()?.let { it in FIELD_COLONS } != true }
            .firstOrNull { it.length in 2..16 && !it.all { c -> c.isDigit() || c in ".,:¥￥ " } }
    }

    private const val FIELD_COLONS = ":："

    private fun payPage(pkg: String?, merchant: String?): Boolean {
        pkg ?: return false
        return pkg in PAY_APPS || pkg == merchant || pkg.contains("bank", ignoreCase = true)
    }

    /** 申报金额里的那个数(「¥418.00」「418 元」「418.00」);写不出数为 null。 */
    internal fun amountOf(declared: String): BigDecimal? {
        val m = Regex("(\\d{1,3}(?:,\\d{3})+|\\d+)(\\.\\d{1,2})?").find(Hant.fold(declared)) ?: return null
        return runCatching { BigDecimal(m.value.replace(",", "")) }.getOrNull()
    }

    /** 一行里的金额。 */
    internal fun amountsIn(line: String): List<BigDecimal> {
        val marked = MONEY_MARKED.findAll(line).mapNotNull { m ->
            val int = m.groupValues[1].ifEmpty { m.groupValues[3] }
            val frac = m.groupValues[2].ifEmpty { m.groupValues[4] }
            runCatching { BigDecimal((int + frac).replace(",", "")) }.getOrNull()
        }.toList()
        if (marked.isNotEmpty()) return marked
        val bare = MONEY_BARE.find(line.trim()) ?: return emptyList()
        return listOfNotNull(runCatching { BigDecimal(bare.groupValues[1].replace(",", "") + "." + bare.groupValues[2]) }.getOrNull())
    }
}
