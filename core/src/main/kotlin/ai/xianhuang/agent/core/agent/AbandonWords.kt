package ai.xianhuang.agent.core.agent

import java.text.Normalizer

/**
 * 用户在决策卡「其他」里、或卡后接着说的话是不是「这件事不做了」(0.7.2.1 魅族回归问题 3:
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

    fun abandons(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val t = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
        if (t.length > 40) return false
        val clauses = SPLIT.split(t).map { c -> TAIL.replace(LEAD.replace(c, ""), "") }.filter { it.isNotEmpty() }
        if (clauses.isEmpty()) return false
        var strong = false
        for (c in clauses) {
            when {
                STRONG.matches(c) -> strong = true
                SOFT.matches(c) && !NEW_TASK.containsMatchIn(c) -> Unit
                else -> return false
            }
        }
        return strong
    }

    /** 开局整句就是放弃时,只在上一轮没做完(失败、停下、暂停)时当放弃收尾;别的时候照常交给模型(「算了」也可能是在聊天)。 */
    fun afterUnfinished(lastStatus: String?): Boolean = lastStatus == "failed" || lastStatus == "cancelled" || lastStatus == "paused"

    /** 否定句里带着要办的新事(「不要这个，换一个」「别买贵的」):不算放弃。 */
    private val NEW_TASK = Regex("换|改|买|选|要.{0,2}(?:别的|另)|而是")
}
