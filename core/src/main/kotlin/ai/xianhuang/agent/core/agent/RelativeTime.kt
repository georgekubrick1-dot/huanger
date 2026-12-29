package ai.xianhuang.agent.core.agent

/**
 * 「36 分钟之后」「三十六分钟后」「半小时后」「一个半小时后」「过 10 分钟」「一刻钟后」「in 10 minutes」这类相对时间:
 * 从现在起算,本身就是一个确定的时间,闹钟、提醒都不用再问几点。
 *
 * 只认「数量 + 单位 + 后/之后/以后/过后」「过 + 数量 + 单位」和英文 in / later / from now;
 * 「分钟前」「每隔 10 分钟」「超过半小时」「几分钟后」不算给了时间(0.6.14.1:「36分钟之后」被当成没给时间,
 * 追问后又被一票否决,闹钟没建成)。
 */
internal object RelativeTime {
    fun matches(words: String): Boolean = PATTERN.containsMatchIn(words)

    /** 去掉相对时间说法后剩下的话(判断前后两句是不是说同一件事时用)。 */
    fun strip(words: String): String = PATTERN.replace(words, " ")

    /** 第一个相对时间的原话片段(「1小时40分后」);没有为 null。 */
    fun quote(words: String): String? = PATTERN.find(words)?.value?.trim()

    /**
     * 第一个相对时间是从说话那一刻起多少分钟:「40分钟后」40、「一个半小时后」90、「一刻钟后」15、「in an hour」60。
     * 没有相对时间、或数不出来时为 null(只换算用户说的,不补默认值)。
     */
    fun minutes(words: String): Long? {
        val found = PATTERN.find(words) ?: return null
        val m = found.value
        // 0.7.2.12 c-money(M1-01/02):匹配必须覆盖整段说法,否则不给。
        // 「1天2小时后」先按天+小时(+分)整段算;前面还挨着别的数量/区间/事件(「一小时又十分钟后」以外的半截、
        // 「半小时到一小时后」「吃完饭半小时后」)或句里有「前10分钟」这种以别的事为锚的说法:宁可不注入,也不注入错的
        DAY_COMPOUND.find(words)?.takeIf { it.range.last >= found.range.first && it.range.first <= found.range.first }?.let { d ->
            val days = number(d.groupValues[1]) ?: return null
            val h = d.groupValues[2].takeIf { it.isNotEmpty() }?.let { number(it) ?: return null } ?: 0.0
            val mm = d.groupValues[3].takeIf { it.isNotEmpty() }?.let { number(it) ?: return null } ?: 0.0
            return Math.round(days * 1440 + h * 60 + mm).takeIf { it > 0 }
        }
        if (PARTIAL_BEFORE.containsMatchIn(words.substring(0, found.range.first))) return null
        if (ANCHORED.containsMatchIn(words)) return null
        // 复合时长「1小时40分后」「过两小时二十分钟」(0.7.2.8 8b93:只取到「40分后」,闹钟少算 1 小时)。
        // 认出是复合说法却换算不全时返回 null:宁可不注入时间,也不注入错的。
        if (CN_COMPOUND_HEAD.containsMatchIn(m)) {
            val c = CN_COMPOUND.find(m) ?: return null
            val h = number(c.groupValues[1]) ?: return null
            val min = number(c.groupValues[2]) ?: return null
            return Math.round(h * 60 + min).takeIf { it > 0 }
        }
        CN_AMOUNT.find(m)?.let { a ->
            val half = a.groupValues[1].isNotEmpty()
            val num = a.groupValues[2].takeIf { it.isNotEmpty() }?.let(::number)
            val extraHalf = a.groupValues[3].isNotEmpty()
            val amount = when {
                half -> 0.5
                num != null -> num + if (extraHalf) 0.5 else 0.0
                else -> return null
            }
            val perUnit = when (a.groupValues[4]) {
                "小时", "钟头" -> 60.0
                "刻钟", "刻" -> 15.0
                else -> 1.0
            }
            return Math.round(amount * perUnit).takeIf { it > 0 }
        }
        val en = m.lowercase()
        if ("half an hour" in en || "half a hour" in en) return 30
        EN_AMOUNT.find(en)?.let { a ->
            val raw = a.groupValues[1]
            val n = raw.toDoubleOrNull() ?: EN_NUMBERS[raw] ?: return null
            val amount = n + if (a.groupValues[2].isNotEmpty()) 0.5 else 0.0
            val per = if (a.groupValues[3].startsWith("h")) 60.0 else 1.0
            return Math.round(amount * per).takeIf { it > 0 }
        }
        return null
    }

    private val CN_COMPOUND_HEAD = Regex("(?:小时|钟头)\\s*(?:[零又]\\s*)?$NUM\\s*(?:分钟|分)")
    private val CN_COMPOUND = Regex("($NUM)\\s*(?:个\\s*)?(?:小时|钟头)\\s*(?:[零又]\\s*)?($NUM)\\s*(?:分钟|分)")
    /** 「1天2小时后」「一天零三个小时二十分钟后」「两天后」不算(那是日子,不是即时提醒)。 */
    private val DAY_COMPOUND = Regex("($NUM)\\s*(?:天|日)\\s*(?:[零又]\\s*)?($NUM)\\s*(?:个\\s*)?(?:小时|钟头)(?:\\s*(?:[零又]\\s*)?($NUM)\\s*(?:分钟|分))?\\s*(?:之后|以后|过后|后)")
    /** 匹配前面紧挨着的是另一段数量、区间或事件:这一段只是半截。 */
    private val PARTIAL_BEFORE = Regex("(?:$NUM\\s*(?:个\\s*)?(?:天|日|小时|钟头|分钟|分|刻钟)|[到至~～—\\-或]|完[^，,。；;\\s]{0,3}|(?:开始|结束|下班|到家|到了|起床)[了以]?)\\s*(?:[零又]\\s*)?$")
    /** 「会议开始前10分钟提醒我」:以别的事为锚,相对时间不是从现在起算。 */
    private val ANCHORED = Regex("前\\s*$NUM\\s*(?:个\\s*)?(?:分钟|分|小时|钟头|刻钟)")
    private val CN_AMOUNT = Regex(
        "(半)?\\s*(?:个\\s*)?(\\d+(?:\\.\\d+)?|[零〇一二两三四五六七八九十百]+)?\\s*(?:个\\s*)?(半\\s*(?:个\\s*)?)?(分钟|分|小时|钟头|刻钟|刻)",
    )
    private val EN_AMOUNT = Regex("(\\d+(?:\\.\\d+)?|an?|one|two|three|five|ten|fifteen|twenty|thirty|forty|forty-five|sixty)\\s*(and a half\\s+)?(minutes?|mins?|hours?|hrs?)")
    private val EN_NUMBERS = mapOf("a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "five" to 5.0, "ten" to 10.0,
        "fifteen" to 15.0, "twenty" to 20.0, "thirty" to 30.0, "forty" to 40.0, "forty-five" to 45.0, "sixty" to 60.0)
    private val CN_DIGITS = mapOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9)

    /** 「36」「三十六」「十」「二十」「一百二十」「两」。 */
    private fun number(s: String): Double? {
        s.toDoubleOrNull()?.let { return it }
        var total = 0; var current = 0
        for (c in s) {
            when (c) {
                '百' -> { total += (if (current == 0) 1 else current) * 100; current = 0 }
                '十' -> { total += (if (current == 0) 1 else current) * 10; current = 0 }
                else -> current = CN_DIGITS[c] ?: return null
            }
        }
        return (total + current).toDouble().takeIf { it > 0 }
    }

    /** 对「几点」的回答整句只是不要了(算了、不用了、不设了、没事了),闹钟和提醒共用。 */
    fun declined(answer: String): Boolean = ANSWER_DECLINE.matches(answer.trim())

    private val ANSWER_DECLINE = Regex(
        "(?:那就)?(?:算了|不用了?|不要了?|不设了?|不建了?|不需要了?|没事了?|先不(?:用|要|设|建)?了?|不了)(?:吧|啊|呀|哈)?[。.!！~～]*|" +
            "(?i)(?:never ?mind|no(?: thanks)?|forget it)[.!]*",
    )

    private const val NUM = "(?:\\d+(?:\\.\\d+)?|[零〇一二两三四五六七八九十百]+)"
    // 半小时、半个钟头、一个半小时、两个小时、1.5小时、36分钟、10分、一刻钟、三刻
    private const val AMOUNT = "(?:半\\s*(?:个\\s*)?|$NUM\\s*(?:个\\s*)?(?:半\\s*(?:个\\s*)?)?)"
    private const val UNIT = "(?:分钟|分(?![之钱])|小时|钟头|刻钟|刻)"

    // 复合时长:「1小时40分」「一小时四十分钟」「两个小时零五分」
    private const val COMPOUND = "$NUM\\s*(?:个\\s*)?(?:小时|钟头)\\s*(?:[零又]\\s*)?$NUM\\s*(?:分钟|分(?!之[零〇一二两三四五六七八九十百\\d]|钱))"

    private val PATTERN = Regex(
        // 复合时长放最前,整段匹配,不让下面的单一单位只吃到「40分后」
        "(?<![每隔\\d零〇一二两三四五六七八九十百半])$COMPOUND\\s*(?:之后|以后|过后|后)|" +
            "(?<![超不经越])过\\s*$COMPOUND|" +
            // 数量 + 单位 + 后:「每隔」「隔」开头的是周期,不算;前面紧挨「小时/钟头」的是复合说法的尾巴,也不算
            "(?<![每隔\\d零〇一二两三四五六七八九十百半时头])$AMOUNT$UNIT\\s*(?:之后|以后|过后|后)|" +
            // 过 + 数量 + 单位:「过10分钟叫我」「过半小时」;「超过」「不过」「经过」「过去」不算
            "(?<![超不经越])过\\s*$AMOUNT$UNIT|" +
            "(?i)\\bin\\s+(?:\\d+(?:\\.\\d+)?|an?|half an?|one|two|three|five|ten|fifteen|twenty|thirty|forty|forty-five|sixty)\\s*" +
            "(?:and a half\\s+)?(?:minutes?|mins?|hours?|hrs?)\\b|" +
            "\\b(?:in\\s+)?half an hour\\b|" +
            "\\b\\d+(?:\\.\\d+)?\\s*(?:minutes?|mins?|hours?|hrs?)\\s+(?:later|from now)\\b",
    )
}
