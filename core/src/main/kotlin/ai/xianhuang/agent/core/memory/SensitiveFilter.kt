package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.privacy.Pii
import java.text.Normalizer

/**
 * 记忆与技能草稿的敏感信息关卡:命中就不存。规则在 [Pii](默认类别 [Pii.GATE]),这里只把类别换成老的名字。
 * 手机号、地址、生日、家人称呼不在此列——它们是办事常用的事实。发票税号(纳税人识别号、统一社会信用代码)也不在此列:
 * 开发票要用,前面写着「税号」的那串字不当卡号、证件号。
 */
object SensitiveFilter {
    /** 命中的类别名(`api_key`|`id_number`|`card_number`|`password`);未命中 null。 */
    fun hit(text: String): String? {
        // 全角数字字母、兼容字符(①、上标数字)先统一
        val c = Pii.hit(normalize(text)) ?: return null
        return when (c) {
            Pii.Category.API_KEY, Pii.Category.BEARER -> "api_key"
            Pii.Category.ID_CN -> "id_number"
            Pii.Category.BANK_CARD -> "card_number"
            else -> "password" // 密码、CVV
        }
    }

    /** 一处命中:[category] 见 [find];[value] 是命中的那串值(证件号、卡号去掉空格和连字符),只交给密码箱卡片预填,不记、不打日志。 */
    class Hit(val category: String, val value: String) {
        override fun toString() = "Hit($category)"
    }

    /** 能转存密码箱的类别;[OTP]、[CVV] 直接丢弃不提示。 */
    val VAULTABLE = setOf("password", "id_number", "card_number", "api_key")
    const val OTP = "otp"
    const val CVV = "cvv"

    // 0.6.19 起把密码规则命中的那一处再按紧挨着的关键词分成密码 / 一次性验证码 / 卡背安全码(规则本身在 [Pii])
    private val OTP_WORDS = Regex("验证码|校验码|动态码|verification code|one-time code|(?<![A-Za-z])otp(?![A-Za-z])", RegexOption.IGNORE_CASE)
    private val CVV_WORDS = Regex("安全码|(?<![A-Za-z])(?:cvv|cvc)(?![A-Za-z])|security code", RegexOption.IGNORE_CASE)
    private val ANY_WORD = Regex(
        "支付密码|密码|口令|验证码|校验码|动态码|安全码|安全问题|" +
            "(?<![A-Za-z])(?:password|passcode|passwd|cvv|cvc|verification code|security code|security question|one-time code|pin|otp)(?![A-Za-z])",
        RegexOption.IGNORE_CASE,
    )
    private val VALUE_END = Regex("[\\s,，。;；、)）」』\"']")
    private const val WINDOW = 16
    private val FIND_CATEGORIES = setOf(
        Pii.Category.API_KEY, Pii.Category.BEARER, Pii.Category.ID_CN, Pii.Category.BANK_CARD,
        Pii.Category.CVV, Pii.Category.PASSWORD, Pii.Category.OTP,
    )

    private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

    private fun wordCategory(word: String): String = when {
        OTP_WORDS.matches(word) -> OTP
        CVV_WORDS.matches(word) -> CVV
        else -> "password"
    }

    /** 密码规则的一处命中归哪类:先看紧挨在前面的关键词(「验证码 1234」),没有再看后面的(「1234 是我的密码」)。 */
    private fun keywordCategory(t: String, range: IntRange): String {
        val before = ANY_WORD.findAll(t.substring(maxOf(0, range.first - WINDOW), range.first)).lastOrNull()
        val word = before ?: ANY_WORD.find(t.substring(range.last + 1, minOf(t.length, range.last + 1 + WINDOW)))
        return word?.let { wordCategory(it.value) } ?: "password"
    }

    /**
     * 命中的分类(六类):`api_key`|`id_number`|`card_number`|`password` 可转存密码箱,`otp`(验证码、动态码)|`cvv`(卡背安全码)丢弃。
     * 同一段话命中多类时先报可存的;未命中 null。命中与否和 [hit] 完全一致(`hit(t) == null` ⇔ `category(t) == null`)。
     */
    fun category(text: String): String? {
        val h = hit(text) ?: return null
        if (h != "password") return h
        val found = find(text).map { it.category }
        return found.firstOrNull { it in VAULTABLE } ?: found.firstOrNull() ?: compactCategory(text)
    }

    /** 只在去掉空白的文字里才对上规则(「验证码 1 2 3 4」):截不出值,只给类别。 */
    private fun compactCategory(text: String): String {
        val compact = normalize(text).replace(Regex("\\s+"), "")
        val w = ANY_WORD.find(compact) ?: return "password"
        return wordCategory(w.value)
    }

    /**
     * 逐处列出命中和值(同一段话可能命中多处,同一个值只列一次):给「存进密码箱?」卡片预填用。
     * 值都取自规范化(全角转半角)后的文本,和用户原话里的写法可能差在全半角上。
     */
    fun find(text: String): List<Hit> {
        val t = normalize(text)
        val out = LinkedHashMap<String, Hit>()
        fun add(c: String, v: String) { if (v.isNotEmpty()) out.putIfAbsent(v, Hit(c, v)) }
        for (h in Pii.find(t, FIND_CATEGORIES)) {
            val v = h.value(t)
            when (h.category) {
                Pii.Category.API_KEY, Pii.Category.BEARER -> add("api_key", v)
                Pii.Category.ID_CN -> add("id_number", v.uppercase())
                Pii.Category.BANK_CARD -> add("card_number", v.filter(Char::isDigit))
                Pii.Category.CVV -> add(CVV, v)
                Pii.Category.OTP -> add(OTP, v)
                else -> {
                    // 值往后延到空白或标点为止(「hunter2!」整串)
                    val end = VALUE_END.find(t, h.range.first)?.range?.first ?: t.length
                    add(keywordCategory(t, h.range), t.substring(h.range.first, maxOf(end, h.range.last + 1)))
                }
            }
        }
        return out.values.toList()
    }
}
