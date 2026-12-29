package ai.xianhuang.agent.core.trigger

/**
 * 用户的话有没有要「重复」:按钟点重复(schedule_task 的 repeatAt/repeatTimes)只在用户说了每天、每周一、工作日、以后这类话时才建。
 * 0.6.14 Note 13R S4:「明天早上8点和晚上9点提醒我吃药」被建成每天 08:00、21:00 重复——用户只说了明天。
 *
 * 只拦「点名了某一天、却没说重复」的:明天、后天、今晚、周五、15号……;连日子都没说的(「早上8点和晚上9点提醒我吃药」)
 * 不拦,交给模型按上下文定。纯函数,只认用户原话。
 */
object RepeatRequest {
    /** [words] 是用户本次说的话:点名了某一天、又没说重复。 */
    fun oneDayOnly(words: List<String>): Boolean {
        val text = words.joinToString("\n")
        return DAY.containsMatchIn(text) && !REPEAT.containsMatchIn(text)
    }

    private const val CN = "[零〇一二两三四五六七八九十\\d]"

    /** 说要重复的话。「每」开头的都算(每天、每周一、每晚、每隔两天),还有天天、工作日、以后、一直、从明天开始/明天起、这三天都、连续一周。 */
    private val REPEAT = Regex(
        "每|天天|日日|工作日|以后|往后|今后|之后都|从此|一直|长期|坚持|定期|连续|开始|(?<!一|对不)起(?!床|来)|" +
            "(?:周|星期|礼拜)[一二三四五六日天]\\s*(?:到|至|-|－|~|～)\\s*(?:周|星期|礼拜)?[一二三四五六日天]|" +
            "${CN}+(?:天|周|个?星期|个?月)(?:内|里|都|之内)|" +
            "(?i)\\b(?:every|each|daily|weekly|monthly|weekdays|from now on|always|routinely)\\b",
    )

    /** 点名某一天:今天、明天、后天、今晚、明早、周五、下周一、15号、11月14日。 */
    private val DAY = Regex(
        "今天|今晚|今早|今夜|明天|明早|明晚|明日|后天|大后天|(?:下|这|本)?(?:周|星期|礼拜)[一二三四五六日天]|" +
            "${CN}{1,2}月${CN}{1,3}[号日]|(?<![每\\d零〇一二两三四五六七八九十])${CN}{1,3}[号](?!码)|" +
            "(?i)\\b(?:today|tonight|tomorrow|on (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))\\b",
    )
}
