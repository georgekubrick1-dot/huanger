package ai.xianhuang.agent.core.privacy

import java.time.DateTimeException
import java.time.LocalDate

/**
 * 本机去隐私:固定格式的敏感信息(号码、证件、卡号、Key、一次性码……)用正则 + 校验位认出来,不调模型、不联网。
 * 运行记录脱敏([ai.xianhuang.agent.core.record.Redactor])、记忆关卡([ai.xianhuang.agent.core.memory.SensitiveFilter])、
 * 路书控件树上传前的预遮盖([ai.xianhuang.agent.core.routebook.RouteDraft])和本机敏感检查都经它。说明见 docs/dev/pii.md。
 *
 * - 全角数字、字母、符号先按位换成半角再认(长度不变,命中区间仍对应原文)。
 * - 数字类的前后不能紧挨数字(证件、卡号前后也不能挨字母),免得把更长的串里的一段当成号码。
 * - 发票税号(纳税人识别号、统一社会信用代码)前面写着「税号」一类词时,那串字不当证件号、卡号。
 */
object Pii {
    /** [wire]:写进日志、报告时用的名字。 */
    enum class Category(val wire: String) {
        PHONE_CN("phone"),
        ID_CN("id_number"),
        BANK_CARD("card_number"),
        EMAIL("email"),
        API_KEY("api_key"),
        BEARER("bearer"),
        JWT("jwt"),
        IPV4("ipv4"),
        PLATE_CN("plate"),
        OTP("otp"),
        CVV("cvv"),
        PASSWORD("password"),
    }

    /** 一处命中:[range] 是原文里的下标区间(含两端)。 */
    data class Hit(val category: Category, val range: IntRange) {
        fun value(text: String): String = text.substring(range.first, range.last + 1)
    }

    const val MASK = "▢"

    val ALL: Set<Category> = Category.entries.toSet()

    /** 与服务端路书拒收规则同一组类别。 */
    val SERVER: Set<Category> = setOf(Category.PHONE_CN, Category.ID_CN, Category.BANK_CARD, Category.EMAIL)

    // ---------- 规则 ----------

    /** 手机号:可带 +86 / 0086 / 86 前缀,可写成 3-4-4 分组。 */
    private val PHONE = Regex("""(?<![0-9])(?:(?:\+|00)86[ -]?|86[ -])?1[3-9][0-9](?:[0-9]{8}|[ -][0-9]{4}[ -][0-9]{4})(?![0-9])""")
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    /** 服务端的身份证、银行卡正则(逐字照抄,只看形状不算校验位)。 */
    private val ID_SHAPE = Regex("""(?<![0-9A-Za-z])\d{17}[\dXx](?![0-9A-Za-z])""")
    private val CARD_SHAPE = Regex("""(?<!\d)(?:\d[ -]?){15,18}\d(?!\d)""")

    private val ID18 = Regex("""(?<![0-9])[1-9][0-9]{16}[0-9Xx](?![0-9A-Za-z])""")
    private val ID15 = Regex("""(?<![0-9A-Za-z])[1-9][0-9]{14}(?![0-9A-Za-z])""")
    /** 13–19 位数字,中间可以隔单个空格或连字符(卡号常分组书写)。 */
    private val CARD = Regex("""(?<![0-9])[0-9](?:[ -]?[0-9]){12,18}(?![0-9])""")

    private val API_KEYS = listOf(
        Regex("""\bsk-[A-Za-z0-9_\-]{16,}"""), // OpenAI 一类
        Regex("""\bAIza[0-9A-Za-z_\-]{30,}"""), // Google
        Regex("""\bAQ\.[0-9A-Za-z_\-]{20,}"""), // Google 新格式认证 Key
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}"""), // GitHub
        Regex("""\bgithub_pat_[A-Za-z0-9_]{22,}"""), // GitHub 细粒度令牌
        Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"""), // AWS Access Key
        Regex("""\bxox[abprs]-[A-Za-z0-9\-]{10,}"""), // Slack
        Regex("""\bglpat-[A-Za-z0-9_\-]{20,}"""), // GitLab
    )
    /** 只遮令牌本身(组 1),「Bearer」这个词留着。 */
    private val BEARER = Regex("""\bBearer\s+([A-Za-z0-9._~+/=\-]{8,})""")
    private val JWT = Regex("""\beyJ[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}""")

    private const val OCTET = "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])"
    /** 前后不挨数字、字母、点(1.2.3.4.5 这种多段的版本号整串不认)。 */
    private val IPV4 = Regex("""(?<![0-9A-Za-z.])$OCTET(?:\.$OCTET){3}(?![0-9A-Za-z]|\.[0-9])""")
    /** 紧挨在前面的这些词说明是版本号。 */
    private val VERSION_BEFORE = Regex(
        """(?:\b(?:v|ver|version|build|android|ios|chrome|firefox|safari)|版本号?|更新到|升级到|更新至|升级至)[\s:=]*$""",
        RegexOption.IGNORE_CASE,
    )

    private const val PROVINCES = "京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼"
    private const val PLATE_CHAR = "A-HJ-NP-Z0-9"
    private val PLATE = Regex("""(?<![A-Za-z0-9])[$PROVINCES][A-HJ-NP-Z][·•・ ]?([$PLATE_CHAR]{4,6})([挂学警港澳])?(?![A-Za-z0-9])""")

    /** 一次性码一类的词。 */
    private val CODE_WORD = Regex("""验证|校验码|动态码|动态密码|确认码|安全码|短信|口令|(?i:\b(?:code|otp|passcode|pin|2fa)\b)""")
    /** 4–8 位数字,中间可以隔单个空格或连字符(「4 8 2 9 1 3」「482-913」);金额、带单位的量不算。 */
    private val CODE_DIGITS = Regex(
        """(?<![\d.¥$€£])(?<!\d,)(?<![¥$€£] )\d(?:[ \-]?\d){3,7}(?!\d)(?!\.\d)(?!,\d{3}(?!\d))""" +
            """(?!\s*(?:年|元|块|角|分钟|小时|秒|天|月|日|号|次|个|人|件|条|米|公里|千米|克|公斤|千克|斤|吨|度|℃|°|%|‰|[¥$€£]|(?i:km|kg|mb|gb|kb|ms|cm|mm|mah|rmb|usd|cny)\b))""",
    )
    /** 码和这类词之间至多隔几个字(哪一边都算)。 */
    const val CODE_WINDOW = 24

    private const val GAP = "[\\s:：=,，是为叫]{0,4}(?:(?:is|was|are)\\s+)?"
    private const val OWNER = "\\s*(?:就是|是|为)(?:我的|我|用户的)?\\s*"
    private const val PASSWORD_WORDS =
        "支付密码|密码|口令|验证码|校验码|动态码|安全码|安全问题|" +
            "(?<![A-Za-z])(?:password|passcode|passwd|cvv|cvc|verification code|security code|security question|one-time code)(?![A-Za-z])"
    // 这两个词太短,常见于普通英文(pinned、hotpot),只在后面跟数字时才算
    private const val DIGIT_WORDS = "(?<![A-Za-z])(?:pin|otp)(?![A-Za-z])"
    /** 关键词与 4 位以上数字/字母串之间只允许很短的连接;组 1 是密码本身。 */
    private val PASSWORD_RULES = listOf(
        Regex("(?:$PASSWORD_WORDS)$GAP([A-Za-z0-9]{4,})", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])([A-Za-z0-9]{4,})$OWNER(?:$PASSWORD_WORDS)", RegexOption.IGNORE_CASE),
        Regex("$DIGIT_WORDS$GAP([0-9]{4,})", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])([0-9]{4,})$OWNER$DIGIT_WORDS", RegexOption.IGNORE_CASE),
    )
    private val CVV = Regex(
        "(?:(?<![A-Za-z])(?:cvv2?|cvc2?|cvn2?|security code)(?![A-Za-z])|安全码|卡背面?(?:的)?(?:后)?三位(?:数字|码)?)$GAP([0-9]{3,4})(?![0-9])",
        RegexOption.IGNORE_CASE,
    )

    /** 前面写着这类词的 15–20 位串是发票税号,不当证件号、卡号、密码。 */
    private val TAX_ID = Regex("(?:税号|纳税人识别号|识别号|统一社会信用代码|信用代码|tax ?id)[\\s:=,，是为]{0,4}[0-9A-Za-z]{15,20}", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("\\s+")

    private val ID_WEIGHTS = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    private const val ID_CHECK = "10X98765432"
    /** 行政区划代码首位:1 华北 … 6 西北,7 台湾,8 港澳台居民居住证。 */
    private const val REGION_FIRST = "12345678"

    /**
     * 服务端路书拒收规则(手机号、身份证、银行卡、邮箱)。身份证、银行卡、邮箱与服务端逐字一致;手机号是服务端那条的超集
     * (另认 +86 前缀和 3-4-4 分组)。App 这边只要求「服务端会拒的 App 一定先拒」,更严没关系。
     */
    val SERVER_RULES: List<Regex> = listOf(PHONE, ID_SHAPE, CARD_SHAPE, EMAIL)

    // ---------- 对外 ----------

    /**
     * [text] 里所有命中,按起点排序;重叠的只留先出现的(同起点留更长的)。
     * [checksum] 为 false 时身份证、银行卡只看形状(和服务端一样),不算校验位和出生日期。
     * [id15]:也认 15 位老身份证(没有校验位,只看地区码首位和出生日期,误认率高,默认不认)。
     */
    fun find(text: String, categories: Set<Category> = ALL, checksum: Boolean = true, id15: Boolean = false): List<Hit> {
        val out = ArrayList<Hit>()
        for (h in raw(fold(text), categories, checksum, id15).sortedWith(compareBy<Hit> { it.range.first }.thenByDescending { it.range.last })) {
            if (out.isEmpty() || h.range.first > out.last().range.last) out += h
        }
        return out
    }

    /** 所有命中(未去重叠),已去掉发票税号上的。[t] 是 [fold] 过的文字。 */
    private fun raw(t: String, categories: Set<Category>, checksum: Boolean, id15: Boolean): List<Hit> {
        if (t.isEmpty() || categories.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        fun add(c: Category, r: IntRange) { if (!r.isEmpty()) hits += Hit(c, r) }
        fun scan(c: Category, re: Regex, group: Int = 0, ok: (MatchResult) -> Boolean = { true }) {
            if (c in categories) re.findAll(t).forEach { m -> if (ok(m)) add(c, m.groups[group]!!.range) }
        }
        API_KEYS.forEach { scan(Category.API_KEY, it) }
        scan(Category.BEARER, BEARER, 1)
        scan(Category.JWT, JWT)
        scan(Category.EMAIL, EMAIL)
        scan(Category.PHONE_CN, PHONE)
        if (checksum) {
            scan(Category.ID_CN, ID18) { validId18(it.value) }
            if (id15) scan(Category.ID_CN, ID15) { validId15(it.value) }
            scan(Category.BANK_CARD, CARD) { validCard(it.value.filter { c -> c.isAsciiDigit() }) }
        } else {
            scan(Category.ID_CN, ID_SHAPE)
            scan(Category.BANK_CARD, CARD_SHAPE)
        }
        scan(Category.IPV4, IPV4) { m -> !VERSION_BEFORE.containsMatchIn(t.substring(maxOf(0, m.range.first - 12), m.range.first)) }
        scan(Category.PLATE_CN, PLATE) { m -> validPlate(m.groupValues[1], m.groups[2] != null) }
        scan(Category.CVV, CVV, 1)
        PASSWORD_RULES.forEach { scan(Category.PASSWORD, it, 1) }
        if (Category.OTP in categories) otpRanges(t).forEach { add(Category.OTP, it) }
        if (hits.none { it.category in TAX_EXEMPT }) return hits
        val tax = TAX_ID.findAll(t).map { it.range }.toList()
        return hits.filter { h -> h.category !in TAX_EXEMPT || tax.none { overlaps(it, h.range) } }
    }

    /** 把命中的区间换成 [replacement](每处一个,不按长度重复)。 */
    fun mask(text: String, replacement: String = MASK, categories: Set<Category> = ALL, checksum: Boolean = true): String =
        mask(text, categories, checksum) { replacement }

    /**
     * 把文字里的大陆手机号(含 +86 / 0086 / 86 前缀、3-4-4 分组、全角数字)打码成 `185****5028`
     * (留前 3 位和后 4 位,中间 4 个星号)。给界面卡片、通知、MCP 状态、历史搜索与运行过程展示层用,不改用户自己输入的原话。
     */
    fun maskPhones(text: String): String = mask(text, setOf(Category.PHONE_CN)) { hit ->
        val digits = fold(hit.value(text)).filter { it in '0'..'9' }.takeLast(11)
        if (digits.length == 11) "${digits.take(3)}****${digits.takeLast(4)}" else MASK
    }

    /** 同上,换成什么由 [replace] 按命中决定。 */
    fun mask(text: String, categories: Set<Category>, checksum: Boolean = true, replace: (Hit) -> String): String {
        val hits = find(text, categories, checksum)
        if (hits.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var at = 0
        for (h in hits) {
            sb.append(text, at, h.range.first).append(replace(h))
            at = h.range.last + 1
        }
        return sb.append(text, at, text.length).toString()
    }

    /** [hit] 默认查的类别:Key、证件、卡号、CVV、密码。手机号、邮箱是办事常用的事实,不在默认里。 */
    val GATE: Set<Category> = setOf(Category.API_KEY, Category.BEARER, Category.ID_CN, Category.BANK_CARD, Category.CVV, Category.PASSWORD)

    /**
     * 有没有敏感信息(兼容 SensitiveFilter):按 Key → Bearer → JWT → 证件号 → 卡号 → CVV → 密码 → 其余的顺序,返回第一个命中的类别;
     * 未命中 null。密码、CVV 规则另对去掉空白的文字查一遍(「验证码 1 2 3 4」)。税号豁免照旧。
     */
    fun hit(text: String, categories: Set<Category> = GATE): Category? {
        val t = fold(text)
        val found = raw(t, categories, checksum = true, id15 = false).mapTo(HashSet()) { it.category }
        val compact by lazy { SPACES.replace(TAX_ID.replace(t, ""), "") }
        for (c in HIT_ORDER) {
            if (c !in categories) continue
            if (c in found) return c
            if (c == Category.PASSWORD && PASSWORD_RULES.any { it.containsMatchIn(compact) }) return c
            if (c == Category.CVV && CVV.containsMatchIn(compact)) return c
        }
        return null
    }

    /** 文字有没有服务端会拒收的号码、证件、卡号、邮箱(只看形状,和服务端一样)。 */
    fun serverRejects(text: String): Boolean = SERVER_RULES.any { it.containsMatchIn(text) }

    // ---------- 校验 ----------

    private val HIT_ORDER = listOf(
        Category.API_KEY, Category.BEARER, Category.JWT, Category.ID_CN, Category.BANK_CARD, Category.CVV, Category.PASSWORD,
        Category.OTP, Category.PHONE_CN, Category.EMAIL, Category.IPV4, Category.PLATE_CN,
    )
    /** 发票税号豁免只对这几类:运行记录里的一次性码照旧遮(和合并前的 Redactor 一样)。 */
    private val TAX_EXEMPT = setOf(Category.ID_CN, Category.BANK_CARD, Category.PASSWORD, Category.CVV)

    /** 18 位身份证:地区码首位合法、出生日期是 1900 年起的真实日期、末位符合 ISO 7064 MOD 11-2。 */
    fun validId18(id: String): Boolean {
        if (id.length != 18 || id[0] !in REGION_FIRST || (0 until 17).any { !id[it].isAsciiDigit() }) return false
        if (!validDate(id.substring(6, 10).toInt(), id.substring(10, 12).toInt(), id.substring(12, 14).toInt())) return false
        val sum = (0 until 17).sumOf { (id[it] - '0') * ID_WEIGHTS[it] }
        return ID_CHECK[sum % 11] == id[17].uppercaseChar()
    }

    /** 15 位老身份证(1999 年前发):地区码首位合法、出生日期 19YYMMDD 真实。没有校验位,误认率比 18 位高。 */
    fun validId15(id: String): Boolean {
        if (id.length != 15 || id[0] !in REGION_FIRST || !id.all { it.isAsciiDigit() }) return false
        return validDate(1900 + id.substring(6, 8).toInt(), id.substring(8, 10).toInt(), id.substring(10, 12).toInt())
    }

    private fun validDate(y: Int, m: Int, d: Int): Boolean {
        val birth = try { LocalDate.of(y, m, d) } catch (e: DateTimeException) { return false }
        return birth.year >= 1900 && !birth.isAfter(LocalDate.now())
    }

    fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19 || !digits.all { it.isAsciiDigit() }) return false
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }

    /**
     * 卡号:13–19 位、过 Luhn,首位是银行卡用的 2–6 或 9(ISO/IEC 7812 主行业号)。1 开头的毫秒时间戳、订单号,
     * 0、7、8 开头的编码即使碰巧过了 Luhn 也不算;同一个数字重复的(0000…)也不算。
     */
    fun validCard(digits: String): Boolean = luhn(digits) && digits[0] in "234569" && digits.any { it != digits[0] }

    private fun validPlate(tail: String, suffix: Boolean): Boolean {
        if (tail.count { it.isAsciiDigit() } < 3) return false
        return when (tail.length) {
            4 -> suffix
            5 -> !suffix
            // 新能源:小型车第一位是能源类型字母,大型车最后一位 D/F
            6 -> !suffix && ((tail[0] in "ABCDEFGHJK" && tail.substring(2).all { it.isAsciiDigit() }) ||
                (tail.substring(0, 5).all { it.isAsciiDigit() } && tail[5] in "DF"))
            else -> false
        }
    }

    private fun otpRanges(t: String): List<IntRange> {
        val words = CODE_WORD.findAll(t).map { it.range }.toList()
        if (words.isEmpty()) return emptyList()
        return CODE_DIGITS.findAll(t).map { it.range }.filter { r ->
            words.any { w -> r.first - w.last in 1..CODE_WINDOW + 1 || w.first - r.last in 1..CODE_WINDOW + 1 }
        }.toList()
    }

    private fun overlaps(a: IntRange, b: IntRange) = a.first <= b.last && b.first <= a.last

    private fun Char.isAsciiDigit() = this in '0'..'9'

    /** 全角 ASCII(FF01–FF5E)和全角空格按位换成半角:长度不变,下标与原文一一对应。 */
    internal fun fold(s: String): String {
        if (s.none { it in '\uFF01'..'\uFF5E' || it == '\u3000' }) return s
        val a = s.toCharArray()
        for (i in a.indices) {
            val c = a[i]
            if (c in '\uFF01'..'\uFF5E') a[i] = c - 0xFEE0 else if (c == '\u3000') a[i] = ' '
        }
        return String(a)
    }
}
