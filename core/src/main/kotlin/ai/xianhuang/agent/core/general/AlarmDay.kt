package ai.xianhuang.agent.core.general

import java.time.LocalDate

/** 用户说的是哪天:最近一句提到「今天 / 明天 / 后天 / 大后天」的话算数;都没说为 null。 */
object AlarmDay {
    private val WORD = Regex("大后天|后天|明天|明早|明晚|今天|今早|今晚|今夜")
    /** 用户亲口要重复:每天、每周一、工作日、周末、天天、重复、以后都…… */
    private val REPEAT = Regex("每[天日周个晚早礼星]|天天|工作日|周末|重复|以后都|every|daily|weekdays", RegexOption.IGNORE_CASE)

    /** 用户的原话里要了重复闹钟。 */
    fun repeatAsked(utterances: List<String>): Boolean = utterances.any { REPEAT.containsMatchIn(it) }

    fun said(utterances: List<String>, today: LocalDate): LocalDate? {
        val last = utterances.asReversed().firstNotNullOfOrNull { u -> WORD.findAll(u).lastOrNull()?.value } ?: return null
        return when (last) {
            "大后天" -> today.plusDays(3)
            "后天" -> today.plusDays(2)
            "明天", "明早", "明晚" -> today.plusDays(1)
            else -> null
        }
    }
}
