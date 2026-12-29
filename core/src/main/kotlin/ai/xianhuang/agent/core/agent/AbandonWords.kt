package ai.xianhuang.agent.core.agent

import java.text.Normalizer

/**
 * 用户在决策卡上答的、或卡后接着说的话是不是「这件事不做了」(0.7.2.1 魅族回归问题 3:
 * 写「不用了，放弃这件事，也别定闹钟」又弹「闹钟设在几点」,再写「不定了，取消」又弹「这一轮没做完」,交了 3 张卡才收尾)。
 *
 * 只认整句都是放弃的话:按标点切成小句,每一小句都得是放弃/不要/别做的说法,且至少一句是明确的放弃词。
 * 「取消那个订单」「结束会员自动续费」这类带了别的对象的是新要求,不算(交给模型照常办)。
 */
internal object AbandonWords {
    private val SPLIT = Regex("[，,。.！!；;、\\s]+")
    private val TAIL = Regex("[啊呀吧呢哈嘛啦呗哦噢喔]+$")
    private val LEAD = Regex("^(?:那就|那|就|也|还是|嗯|好的|好|行)+")

    /** 明确放弃的小句。 */
    private val STRONG = Regex(
        "^(?:" +
            "不用了?|不需要了?|不要了|算了|不做了|不弄了|不办了|不搞了|不继续了?|别继续了?|不用继续了?|" +
            "放弃(?:了|掉)?(?:这件事|这个任务|任务|这事|它)?|" +
            "取消(?:了|掉)?(?:这件事|这个任务|任务|这事)?|" +
            "结束(?:了|掉)?(?:这个任务|这次任务|任务|这件事|这事|对话)?|" +
            "停(?:下|掉|止)?(?:了|吧)?|到此为止|就这样(?:吧)?|" +
            "(?:这件事|这个任务|这次任务|任务|这事)(?:就)?(?:放弃|取消|算了|不做了|结束)(?:了|吧)?" +
            ")$",
    )

    /** 跟在放弃后面补的一句「也别定闹钟」「不定了」「不设了」:否定 + 短短一个动作。 */
    private val SOFT = Regex("^(?:也)?(?:别|不要|不用|不)(?:再)?.{1,6}(?:了)?$")

    fun abandons(text: String?): Boolean = wholeDrop(text, card = false)

    /**
     * 决策卡上的回答(选中的选项,或「其他」里写的)整句是不是「这件事不做了」(0.7.3.5 小米 P6:选了晃儿自己拟的
     * 「算了，先不查了」,模型 end_not_done 收尾后仍记成没做完、又弹恢复卡)。规则和 [abandons] 一样——每一小句都是放弃的说法,
     * 至少一句是明确的放弃词——另外只多认两样:
     * - 小句开头的「先 / 暂时 / 这次」一类不算内容(「算了，先不查了」「这次不用了」);
     * - 「不买了」「不再换了」这种否定 + 光一个动作 + 了,是不再做那件事,不是新要求。
     * 带了新要求的照旧不算(「算了，换一家」「不装了，用浏览器查」「不要这个，换一个」「别买贵的」)。[abandons] 认的这里都认。
     */
    fun dropsOnCard(text: String?): Boolean = wholeDrop(text, card = true)

    /**
     * 用户在卡上答的是「不用了」,之后没有欠着没做的事,收尾的回答不必再催一次(见 AgentLoopAnswerGuards 的 followUp)。
     * 比 [dropsOnCard] 宽:「不用了，先这样」「不要，停在这里，也不登录」也算——这里只决定催不催,不改任务的结局。
     * 带着要换、要买、要选的(「不要这个，换一个」)是还有事要做,照催。
     */
    fun nothingOwed(text: String?): Boolean = dropsOnCard(text) ||
        text != null && ai.xianhuang.agent.core.record.BodyMessagePublisher.declines(text) && !NEW_TASK.containsMatchIn(text)

    private fun wholeDrop(text: String?, card: Boolean): Boolean {
        if (text.isNullOrBlank()) return false
        val t = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
        if (t.length > 40) return false
        val lead = if (card) CARD_LEAD else LEAD
        val clauses = SPLIT.split(t).map { c -> TAIL.replace(lead.replace(c, ""), "") }.filter { it.isNotEmpty() }
        if (clauses.isEmpty()) return false
        var strong = false
        for (c in clauses) {
            when {
                STRONG.matches(c) -> strong = true
                SOFT.matches(c) && (!NEW_TASK.containsMatchIn(c) || card && BARE_STOP.matches(c)) -> Unit
                else -> return false
            }
        }
        return strong
    }

    /** 开局整句就是放弃时,只在上一轮没做完(失败、停下、暂停)时当放弃收尾;别的时候照常交给模型(「算了」也可能是在聊天)。 */
    fun afterUnfinished(lastStatus: String?): Boolean = lastStatus == "failed" || lastStatus == "cancelled" || lastStatus == "paused"

    /** 否定句里带着要办的新事(「不要这个，换一个」「别买贵的」):不算放弃。 */
    private val NEW_TASK = Regex("换|改|买|选|要.{0,2}(?:别的|另)|而是")

    /** 卡上的回答:[LEAD] 之外,小句开头的「先 / 暂时 / 这次」也去掉。 */
    private val CARD_LEAD = Regex("^(?:那就|那|就|也|还是|嗯|好的|好|行|先|暂时|暂且|这次|这回)+")

    /** 卡上的回答:否定 + 光一个动作(一两个字) + 了(「不买了」「不再换了」「不想选了」)。「不买贵的了」带了对象,不在其中。 */
    private val BARE_STOP = Regex("^(?:也)?(?:别|不要|不用|不)(?:再)?[\\u4e00-\\u9fa5]{1,2}了$")
}
