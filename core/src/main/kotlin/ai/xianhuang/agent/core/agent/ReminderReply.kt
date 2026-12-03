package ai.xianhuang.agent.core.agent

/**
 * 新建提醒后的回答是不是写成了「核对了一条已有的」:我重新核对过了、仍在生效、已经存在……(0.6.14 Note 13R S4:
 * 三次新建提醒,答复都是「我重新核对过了，这个提醒还在正常生效」)。本次 schedule_task 真的新建了、又没查到已有的同一条时,
 * 这样写就是错的,退回一次改成「已经帮你建好，X 点提醒你」。查到的是已有的(duplicate_schedule)时不查。纯函数。
 */
internal object ReminderReply {
    private val EXISTING = Regex(
        "(?:重新|再次|再)?(?:核对|确认|检查|查看)(?:过|了)(?:一下|一遍)?[，,、]?.{0,12}(?:提醒|它|这条|这个).{0,6}(?:仍|还|依然|依旧|继续)|" +
            "(?:仍|还|依然|依旧)(?:在|然)?(?:正常)?(?:生效|有效|开着)|已经?存在|早就?(?:建|设)好|本来就有|原来就有|" +
            "(?i)\\bstill (?:active|on|in place|scheduled)\\b|\\balready (?:exists|existed|set up before)\\b",
    )

    /** [created] 本次新建的计划数,[existed] 本次是否查到过已有的同一条。 */
    fun misstated(answer: String, created: Int, existed: Boolean): Boolean =
        created > 0 && !existed && EXISTING.containsMatchIn(answer)
}
