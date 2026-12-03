package ai.xianhuang.agent.core.agent

/**
 * 新提醒只给了日子或时段(明天、下午、每天)没说几点时,先问再建(0.6.12 F8「缺时间先问，不乱猜」;0.6.14 vivo 真机
 * 「明天下午提醒我取快递」被模型自己定成 15:00)。和 [AlarmTimeContract] 一样只认用户原话,模型、规格不能补默认钟点。
 *
 * 只拦「有日子或时段、却没有钟点」的新提醒:完全没提时间的(「降价了提醒我」这类条件提醒、「半小时后提醒我」这类相对时间)
 * 不问;改、删、查已有提醒不问;用户明说「你定」「几点都行」不问。
 */
internal object ReminderTimeContract {
    fun needsAnswer(words: String): Boolean = REMIND.containsMatchIn(words) && ANCHOR.containsMatchIn(words) &&
        !LIST.containsMatchIn(words) && !EDIT.containsMatchIn(words) && !DECLINE.containsMatchIn(words) &&
        !CONDITION.containsMatchIn(words) && !EXPLAIN.containsMatchIn(words) && !supplied(words)

    /** 用户的话(或对提问的回答)里有没有能直接用的钟点、相对时间,或明确把时间交给晃儿定。 */
    /** 用户对「几点」的回答是不是不要了:取消、算了、不用了。回答没被认出时间但也没取消,照样交给主模型。 */
    fun declined(answer: String): Boolean = DECLINE.containsMatchIn(answer) || RelativeTime.declined(answer)

    fun supplied(words: String): Boolean = !DECLINE.containsMatchIn(words) &&
        (TIME.containsMatchIn(words) || RelativeTime.matches(words) || RELATIVE.containsMatchIn(words) || DELEGATED.containsMatchIn(words))

    /** 是不是要晃儿提醒、叫人的说法(提醒我、叫醒我、remind me)。 */
    fun isReminder(words: String): Boolean = REMIND.containsMatchIn(words)

    /** 是不是改、删、查已有提醒,或条件提醒(这些不是「新提醒」)。 */
    fun notNew(words: String): Boolean = LIST.containsMatchIn(words) || EDIT.containsMatchIn(words) ||
        DECLINE.containsMatchIn(words) || CONDITION.containsMatchIn(words) || EXPLAIN.containsMatchIn(words)

    /** 话里点到的日子、时段(明天、下午、每天……),按出现先后。 */
    fun anchors(words: String): List<String> = ANCHOR.findAll(words).map { it.value }.distinct().toList()

    /** 有没有钟点(3点、15:00、7am);相对时间不算。 */
    fun hasClock(words: String): Boolean = TIME.containsMatchIn(words)

    private const val CN = "[零〇一二两三四五六七八九十\\d]"

    private val REMIND = Regex(
        "提醒(?:我|一下|下我|我们)|帮我提醒|记得提醒|提个醒|(?:设|建|加|定)(?:个|一个|一条)?提醒|到时(?:候)?提醒|" +
            "提醒(?:吃|喝|去|交|买|取|拿|带|给|打|还|收|寄|做|看|上|换|充|续)|(?:叫|喊)(?:我起床|醒我)|叫醒我|(?:叫|喊)我(?=$|[。！!，,]|一下|一声)|(?i)\\bremind me\\b",
    )
    private val ANCHOR = Regex(
        "今天|今晚|今早|明天|明早|明晚|后天|早上|早晨|上午|中午|下午|傍晚|晚上|夜里|半夜|凌晨|" +
            "(?:周|星期|礼拜)[一二三四五六日天末]|下周|下个?星期|下个?月|月底|月初|工作日|每天|每晚|每早|每周|每个?月|${CN}{1,3}[号日](?!子)|" +
            "(?i)\\b(?:today|tonight|tomorrow|morning|afternoon|evening|every day|daily|monday|tuesday|wednesday|thursday|friday|saturday|sunday|weekend)\\b",
    )
    private val LIST = Regex("(?:哪些|什么|几条|看看|看一下|查看|查一下|列出|列一下|有没有).{0,10}提醒|提醒(?:列表|有哪些|有几条)|(?i)\\b(?:list|show) (?:my )?reminders\\b")
    private val EDIT = Regex(
        "改(?:到|成|为|一下)|调(?:到|成)|推迟|提前到|延后|挪到|删(?:掉|除)?(?:这|那|个|条|$)|暂停|关掉|" +
            "(?:那个|这个|原来的?|现有的?|已有的?|刚才的?)提醒|(?i)\\b(?:change|move|reschedule|delete|cancel|pause)\\b",
    )
    private val DECLINE = Regex("取消|不用提醒|不要提醒|别提醒|不提醒|先别|(?i)\\b(?:don't|do not) remind\\b")
    // 条件提醒到点不看钟点:降价了、到货就、下雨的话……
    private val CONDITION = Regex("如果|要是|的话|一旦|只要|降价|到货|有票|有货|开售|下雨|(?:了|就)(?:再)?(?:提醒|叫|喊)|(?i)\\b(?:if|once|whenever)\\b")
    private val EXPLAIN = Regex("(?:怎么|如何).{0,6}(?:设|建|用|提醒)|(?i)\\bhow (?:do|can|to)\\b")

    private val TIME = Regex(
        "(?<!\\d)(?:[01]?\\d|2[0-3])[:：.．][0-5]\\d(?!\\d)|" +
            "(?:(?<!\\d)(?:[01]?\\d|2[0-3])|(?<![快慢多少有些早晚])一|[零〇一二两三四五六七八九十]{2,3}|[零〇二两三四五六七八九十])\\s*(?:点|时(?!候|间))(?:半|钟|\\s*[零〇一二三四五六七八九十\\d]+\\s*分?)?|" +
            "(?i)\\b(?:1[0-2]|0?[1-9])(?::[0-5]\\d)?\\s*(?:am|pm)\\b|\\bat (?:1[0-2]|0?[1-9]|1\\d|2[0-3])(?::[0-5]\\d)?\\b|\\b\\d{1,2}\\s*o'?clock\\b",
    )
    private val RELATIVE = Regex(
        // 「半小时后」「过10分钟」这类相对时间见 [RelativeTime];这里只留周期和「这个点」
        "每\\s*隔?\\s*(?:半|${CN}+)?\\s*(?:个)?(?:分钟|小时|钟头)|这个(?:时候|点)|同一(?:时间|个点)|" +
            "(?i)\\bevery \\d*\\s*(?:minutes?|hours?)\\b",
    )
    private val DELEGATED = Regex(
        "(?:你|晃儿)(?:来|帮我)?(?:选|定|决定|安排)(?:一?个)?(?:时间|几点)|(?:时间|几点).{0,8}(?:你定|你选|你来定|你看着办)|你看着办|" +
            "随便(?:几点|什么时候|哪个时间)|几点都(?:行|可以|好)|什么时候都(?:行|可以|好)|(?i)\\b(?:you (?:pick|choose|decide)|pick a time|any time is fine)\\b",
    )
}
