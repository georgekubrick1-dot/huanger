package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.prompt.Feedback
import java.math.BigDecimal

/** 用户原话里的支出上限。只接受用户输入更新，不接受模型、技能、路书或确认卡放宽。 */
class PurchaseBudget {
    data class Limit(val amount: BigDecimal, val currency: String, val perItem: Boolean, val quantity: Int?, val source: String)

    @Volatile var limit: Limit? = null
        private set
    @Volatile var unresolved = false
        private set

    /**
     * 用户说了预算、但没能完整读懂(中文数字、「人均」「一晚」、不认识的币种……)时的那句原话。
     * 只给模型一条提示,不拦下单(0.7.2.12 拍板第 3 项:取消「预算不明」拦截;解析不全就不设上限)。
     */
    @Volatile var unreadSource: String? = null
        private set

    /** 读不全:不新设上限;之前已经读懂的上限不因一句含糊的话被放宽(只有新的明确预算或明说取消才改)。 */
    private fun unread(words: String) { unresolved = true; unreadSource = words.trim().take(60) }

    fun update(userWords: String) {
        val matches = (BEFORE.findAll(userWords) + AFTER.findAll(userWords)).sortedBy { it.range.first }.toList()
        val match = matches.lastOrNull()
        CLEAR.findAll(userWords).lastOrNull()?.takeIf { it.range.first > (match?.range?.first ?: -1) }?.let { clear ->
            if (!negatedOrQuoted(userWords, clear.range)) { limit = null; unresolved = false; unreadSource = null }
            return
        }
        if (match == null) {
            // 说了预算却读不出确切数(「预算三百」「两百以内」):不设上限,只提示;没有钱的说法(「最高配」「最多三晚」)不管
            if (CUE.containsMatchIn(userWords) && NUMERAL.containsMatchIn(userWords) && UNREAD_CUE.containsMatchIn(userWords)) unread(userWords)
            return
        }
        if (NON_MONEY.matchAt(userWords.substring(match.range.last + 1).trimStart(), 0) != null &&
            !MONEY_CUE.containsMatchIn(match.value)) return
        // 引号里、否定的(「商家让我说"预算20元"」):不是用户的预算,不改
        if (negatedOrQuoted(userWords, match.range)) return
        val after = userWords.substring(match.range.last + 1)
        // 数字后面紧跟没读进来的量级(「3千」「1万」「1.5k」以外的「百」「亿」…)或不认识的币种:读不全,不设上限
        if (match.groups["mult"] == null && INCOMPLETE.containsMatchIn(after)) { unread(userWords); return }
        if (ADJACENT_UNKNOWN.find(after)?.let { currency(it.groupValues[1]) == null } == true) { unread(userWords); return }
        if (CURRENCY.findAll(match.value).mapNotNull { currency(it.value) }.distinct().count() > 1) { unread(userWords); return }
        val base = match.groups["amount"]?.value?.replace(",", "")?.toBigDecimalOrNull()
        val amount = base?.multiply(multiplier(match.groups["mult"]?.value))
        if (amount == null || amount.signum() < 0 || amount > MAX) { unread(userWords); return }
        val unit = match.groups["currency"]?.value.orEmpty().ifEmpty { match.groups["suffix"]?.value.orEmpty() }
        val context = userWords.substring((match.range.first - 6).coerceAtLeast(0), (match.range.last + 6).coerceAtMost(userWords.length))
        // 「人均不超过100」「500一晚」:不是总价,人数、晚数也不一定读得准:不设上限,只提示
        if (PER_PERSON_OR_NIGHT.containsMatchIn(context)) { unread(userWords); return }
        val perItem = UNIT.containsMatchIn(context)
        val quantity = QUANTITY.find(userWords)?.groupValues?.get(1)?.let { q ->
            q.toIntOrNull() ?: mapOf("一" to 1, "两" to 2, "二" to 2, "三" to 3, "四" to 4, "五" to 5).get(q)
        }
        limit = Limit(amount, currency(unit) ?: "CNY", perItem, quantity, match.value)
        unresolved = false
        unreadSource = null
    }

    /** 返回空表示满足预算，非空是必须阻止下单的原因；确认卡同意不会改变预算。 */
    fun check(amount: String?, quantity: Int? = null): String? {
        // 读不全的预算只提示、不拦(拍板第 3 项)
        val cap = limit ?: return null
        val text = amount?.trim()?.takeIf { it.isNotEmpty() } ?: return "budget_amount_unknown"
        val amounts = NUMBER.findAll(text).toList()
        if (amounts.size != 1) return "budget_amount_unknown"
        val value = amounts.single().value.replace(",", "").toBigDecimalOrNull() ?: return "budget_amount_unknown"
        if (value.signum() < 0 || value > MAX) return "budget_amount_unknown"
        if (unknownCurrency(text)) return "budget_currency_unknown"
        if (CURRENCY.findAll(text).mapNotNull { currency(it.value) }.distinct().count() > 1) return "budget_currency_mismatch"
        val declaredCurrency = CURRENCY.find(text)?.value?.let(::currency)
        if (declaredCurrency != null && declaredCurrency != cap.currency) return "budget_currency_mismatch"
        val allowed = if (cap.perItem) {
            val count = (quantity ?: cap.quantity)?.takeIf { it in 1..1000 } ?: return "budget_quantity_unknown"
            cap.amount.multiply(count.toBigDecimal())
        } else cap.amount
        return if (value > allowed) "budget_exceeded" else null
    }

    fun render(): String? {
        val note = if (unresolved) Feedback.format("purchase_budget_unknown", "quote" to unreadSource.orEmpty()) else null
        val cap = limit ?: return note
        return Feedback.format("purchase_budget", "amount" to cap.amount.toPlainString(), "currency" to cap.currency,
            "scope" to Feedback[if (cap.perItem) "purchase_budget_unit" else "purchase_budget_total"]).let { listOfNotNull(it, note).joinToString("\n") }
    }

    companion object {
        /** [check] 会给出的全部拒绝码(budget_limit_unknown 0.7.2.12 起不再给出,留着只为旧记录认得)。 */
        val CODES = setOf("budget_limit_unknown", "budget_amount_unknown", "budget_currency_unknown", "budget_currency_mismatch",
            "budget_quantity_unknown", "budget_exceeded")
        private val MAX = BigDecimal("10000000")
        private const val N = "(?<amount>\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)(?![\\d.])"
        private const val C = "(?<currency>人民币|元|块钱?|CNY|RMB|USD|US\\$|美元|EUR|欧元|[¥￥$€])"
        private const val SUFFIX = "(?<suffix>元|块钱?|人民币|CNY|RMB|USD|美元|EUR|欧元)"
        /** 数字后面的量级:「3千」「1万」「1.5k」「2w」。 */
        private const val M = "(?:\\s*(?<mult>千|万|[kKwW](?![a-zA-Z])))?"
        private val BEFORE = Regex("(?:预算(?:最多|上限|不超过|改为|改成|提高到|调整为|为|是|控制在)?|不(?:要)?超过|不能超(?:过)?|最多(?:花|付)?|限价|封顶|at most|up to|within|budget(?: of| is)?|no more than)\\s*[:：]?\\s*(?:$C\\s*)?$N$M(?:\\s*$SUFFIX)?", RegexOption.IGNORE_CASE)
        private val AFTER = Regex("(?:$C\\s*)?$N$M\\s*$SUFFIX\\s*(?:以内|以下|封顶|之内|为上限)", RegexOption.IGNORE_CASE)
        private fun multiplier(m: String?): BigDecimal = when (m?.lowercase()) {
            "千", "k" -> BigDecimal(1000)
            "万", "w" -> BigDecimal(10000)
            else -> BigDecimal.ONE
        }
        /** 数字后面还跟着没读进来的量级或中文数字:这个数只是半截。 */
        private val INCOMPLETE = Regex("^\\s*(?:[百千万亿佰仟萬零〇一二两三四五六七八九十]|[kKwW](?![a-zA-Z]))")
        /** 紧跟在数字后面的币种(「200 USB 线」里的 USB 隔着空格是商品名,不算;紧贴或只隔空格又是三个大写字母的才算)。 */
        private val ADJACENT_UNKNOWN = Regex("^\\s*(港币|港元|日元|英镑|加元|澳元|新加坡元|新台币|台币|韩元|卢布|[£₩₽₹]|[A-Z]{3}(?![A-Za-z]|\\s*[\\u4e00-\\u9fa5A-Za-z]))")
        /** 按人、按晚、按天的说法:不是总价。 */
        private val PER_PERSON_OR_NIGHT = Regex("人均|每人|每位|一个人|一位|一晚|每晚|/晚|一夜|每夜|一天|每天|/天|(?i)per (?:person|night|day)")
        /** 读不出数时仍算「说了预算」的说法(才给提示):钱、以内/以下。 */
        private val UNREAD_CUE = Regex("预算|价格|价钱|限价|花费|总价|单价|元|块|以内|以下|之内|[\\p{Sc}]|(?i)budget")
        private val CUE = Regex("预算|不(?:要)?超过|不能超(?:过)?|以内|以下|之内|最多|最高|限价|上限|封顶|(?i)budget|no more than|at most|up to")
        private val NUMERAL = Regex("[\\d零〇一二两三四五六七八九十百千万]")
        private val NON_MONEY = Regex("分钟|小时|秒|天|公里|米|个|件|杯|份|(?i)minutes?|hours?|days?")
        private val MONEY_CUE = Regex("预算|价格|价钱|限价|花费|支出|总价|单价|元|块|[\\p{Sc}]|(?i)budget|CNY|RMB|USD|EUR")
        private val UNIT = Regex("每(?:杯|份|件|个|人|瓶)|单价|(?i)per item|each")
        // 「两个人」是人数不是件数
        private val QUANTITY = Regex("(?:买|点|要|订|来)?\\s*([一两二三四五]|\\d{1,3})\\s*(?:杯|份|件|瓶|个(?!人))")
        private val NUMBER = Regex("(?<![\\d.])-?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?(?![\\d.])")
        private val CURRENCY = Regex("人民币|CNY|RMB|USD|US\\$|美元|EUR|欧元|[¥￥$€]|元|块钱?", RegexOption.IGNORE_CASE)
        private val CURRENCY_MARK = Regex("\\b[A-Z]{3}\\b|港币|港元|日元|英镑|加元|澳元|新加坡元|新台币|台币|韩元|卢布|[\\p{Sc}]", RegexOption.IGNORE_CASE)
        private val QUOTED = Regex("[\"“「『][^\"”」』]*[\"”」』]")
        private val NEGATION = Regex("不要|别|不能|不许|不是|无需|不用|(?i)(?:do not|don't|never)")
        private fun unknownCurrency(text: String) = CURRENCY_MARK.findAll(text).any { currency(it.value) == null }
        private fun negatedOrQuoted(text: String, range: IntRange): Boolean =
            QUOTED.findAll(text).any { range.first in it.range } ||
                NEGATION.containsMatchIn(text.substring((range.first - 10).coerceAtLeast(0), range.first))
        private val CLEAR = Regex("(?:取消|去掉|解除)预算(?:限制|上限)?|(?:预算|价格)(?:不设|没有|不限)(?:上限|限制)?|(?i)(?:remove|no) (?:the )?budget (?:limit|cap)")
        private fun currency(text: String): String? = when (text.uppercase()) {
            "人民币", "CNY", "RMB", "¥", "￥", "元", "块", "块钱" -> "CNY"
            "USD", "US$", "$", "美元" -> "USD"
            "EUR", "€", "欧元" -> "EUR"
            else -> null
        }
    }
}
