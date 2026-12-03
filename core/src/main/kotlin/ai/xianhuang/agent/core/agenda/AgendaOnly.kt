package ai.xianhuang.agent.core.agenda

/** Only explicit agenda-recording requests qualify; an item time does not request a notification. */
internal object AgendaOnly {
    private val ITEM = Regex("安排(?:里|中|列表|事项)|日程(?:里|中|页|上)?|(?:闲晃|晃儿|内置)(?:的)?安排|待办|\\bagenda(?: item)?\\b|\\bto-?do\\b", RegexOption.IGNORE_CASE)
    private val CHANGE = Regex("记录|记个|记一下|记下|记到|记在|记进|记入|写进|添加|加到|新增|新建|改到|改成|改为|修改|调整|移到|挪到|更改|移至|\\b(record|add|create|move|edit|update|reschedule)\\b", RegexOption.IGNORE_CASE)
    private val EXTERNAL = Regex("日历|(?:手机|系统|自带)(?:里|上)?(?:的)?日程|闹钟|闹铃|calendar|alarm", RegexOption.IGNORE_CASE)
    private val EXECUTE = Regex("提醒|叫我|喊我|叫醒|别让我忘|记得让我|通知|到时|到点|届时|定时|自动|每[天周月]|每隔|\\b(remind(?:er)?s?|notify|notification|automatically)\\b|scheduled? task", RegexOption.IGNORE_CASE)
    private val NO_REMINDER = Regex("(?:不|别)(?:要|用|必|需要)?(?:再)?(?:给我)?(?:定时)?(?:提醒|通知)(?:我)?|(?:do not|don't|without|no) (?:a )?(?:remind(?:er)?|notification)(?: me)?", RegexOption.IGNORE_CASE)

    fun hasExecution(text: String): Boolean = EXECUTE.containsMatchIn(text)

    private fun recordRequest(text: String) = ITEM.containsMatchIn(text) && CHANGE.containsMatchIn(text) && !EXTERNAL.containsMatchIn(text)

    fun requested(text: String): Boolean = requested(listOf(text))

    /** Inputs are this run's actual user words, never model summaries or earlier assistant promises. */
    fun requested(words: List<String>): Boolean {
        for (text in words.asReversed()) {
            val withoutDenial = NO_REMINDER.replace(text, "")
            if (hasExecution(withoutDenial) || EXTERNAL.containsMatchIn(text)) return false
            if (recordRequest(text)) return true
            if (NO_REMINDER.containsMatchIn(text) && words.any(::recordRequest)) return true
        }
        return false
    }
}
