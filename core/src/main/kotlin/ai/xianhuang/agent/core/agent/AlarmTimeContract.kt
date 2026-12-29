package ai.xianhuang.agent.core.agent

/** 新闹钟的必填时间只认用户原话；模型规格、另一个闹钟和路书不能补默认时间。 */
internal object AlarmTimeContract {
    fun needsAnswer(words: String): Boolean = NEW_ALARM.containsMatchIn(words) &&
        !EXPLAIN.containsMatchIn(words) && !MODIFY.containsMatchIn(words) && !EXISTING.containsMatchIn(words) && !DECLINE.containsMatchIn(words) && !AbandonWords.abandons(words) && !supplied(words)

    /** 用户对「几点」的回答是不是不要了:取消、算了、不用了。回答没被认出时间但也没取消,照样交给主模型。 */
    fun declined(answer: String): Boolean = DECLINE.containsMatchIn(answer) || RelativeTime.declined(answer)

    fun supplied(words: String): Boolean = !DECLINE.containsMatchIn(words) &&
        (TIME.containsMatchIn(words) || RelativeTime.matches(words) || DELEGATED.containsMatchIn(words) ||
            (SHOWN_DEFAULT.containsMatchIn(words) && !REJECT_DEFAULT.containsMatchIn(words)))

    private val NEW_ALARM = Regex("(?:设|定|建|加).{0,35}闹钟|闹钟.{0,20}(?:设|定|建|加)|(?i)(?:set|create|add).{0,30}alarm")
    // 删、关、改既有闹钟不是新建,不问几点(0.7.2.8 8b93 第 10 轮:「更多设置…去调时间能删掉闹钟吗」被当成新建闹钟弹「几点几分」)
    private val MODIFY = Regex("删|关掉|关闭|关了|清掉|清除|去掉|改(?:成|到|为|一下|掉)?|调(?:时间|到|成)|多余|(?:更多|在)设置|(?i)\\b(?:delete|remove|turn off|disable|change|edit)\\b")
    private val EXPLAIN = Regex("(?:怎么|如何).{0,12}(?:设|定|建)|(?i)how (?:do|can|to)")
    private val EXISTING = Regex("(?:那个|这个|现有|已有|原来|原先).{0,8}闹钟|(?i)(?:existing|that|this) alarm")
    private val DECLINE = Regex("取消|不设|不要.{0,4}(?:设|建|定)|不用.{0,4}(?:设|建|定)|先别|(?i)cancel|don't set|do not set")
    // 相对时间(36分钟之后、半小时后、过10分钟)见 [RelativeTime]
    private val TIME = Regex("(?<!\\d)(?:[01]?\\d|2[0-3])[:：][0-5]\\d(?!\\d)|(?:[01]?\\d|2[0-3]|[零〇一二两三四五六七八九十]{1,3})[点时](?:半|[一二三四五六七八九十\\d]+分?)?|(?i)\\b(?:1[0-2]|0?[1-9])\\s*(?:am|pm)\\b")
    private val DELEGATED = Regex("(?:你|晃儿)(?:来)?(?:选|定|决定|安排).{0,8}(?:时间|几点)|(?:时间|几点).{0,8}(?:你定|你选)|(?i)(?:you (?:pick|choose|decide)|pick a time)")
    // 只认明确肯定的采用现场默认值;引用、假设或否定句不替新闹钟补时间。
    private val SHOWN_DEFAULT = Regex(
        "(?:^|[，,。；;\\n])\\s*(?:请)?(?:(?:允许|可以)(?:直接)?)?(?:保留|使用|沿用|采用|就用|用)" +
            "(?:(?:新建|创建)(?:闹钟)?(?:页|页面)(?:上|里)?(?:当前)?(?:显示的?|的)?|页面(?:上|里)?(?:当前)?(?:显示的?|的)?)?" +
            "默认(?:的)?(?:时间|时分|小时(?:和|与|、)分钟)(?=$|[，,。；;、\\n])|" +
            "(?:^|[.;\\n])\\s*(?:use|keep) the default time (?:shown|displayed) on the (?:creation|new alarm) (?:page|screen|form)(?=$|[.;\\n])",
        RegexOption.IGNORE_CASE,
    )
    private val REJECT_DEFAULT = Regex("(?:不要|不用|别|不想|不可|不允许).{0,20}默认|(?:don't|do not|not)\\s+(?:use|keep).{0,20}default", RegexOption.IGNORE_CASE)
}
