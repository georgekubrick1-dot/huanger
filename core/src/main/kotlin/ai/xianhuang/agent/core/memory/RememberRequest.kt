package ai.xianhuang.agent.core.memory

/**
 * 用户这次明说要记住(「记住……」「帮我记一下」「以后都……」「我习惯……」),以及回答里说「记住了」。纯函数。
 *
 * 0.6.16.1:用户说「记住我打车会用高德为主……」,目标说明判成 discuss,模型提议的 memory_save 被换成只回答的一轮,
 * 回答写了「好的，我记住了这三点」,记忆里却什么也没有。
 * 主循环据此:开局就给 memory_save 全文、讨论意图下也放行它、收下回答前没存成就提醒一次,还没存成又说记住了就按原话补存或如实改口。
 */
object RememberRequest {
    /** 叫晃儿别记、忘掉的说法:不算要记。 */
    private val NEGATED = Regex("(?:别|不用|不要|不必|无需|不需要|别再)(?:帮我)?(?:记住|记下|记着|记一下)")
    private val BOOKKEEPING = Regex("(?:帮我|替我)?记(?:一下|一笔)?(?:账|帐|支出|开销|花销|消费)|记账|记(?:一下|下)?(?:今天|昨天|刚才)?(?:午饭|早饭|晚饭|早餐|午餐|晚餐|打车|买菜)?[^，,。]{0,4}\\d+(?:块|元)?$")
    private val ASKED = Regex(
        "记住|记下|记着|记一下|帮我记|替我记|别忘了我|以后都|今后都|往后都|以后(?:帮我|给我)?(?:一律|默认|每次|一直)|我习惯|我的习惯|" +
            "(?i)\\bremember\\b|\\bfrom now on\\b",
    )

    /** 用户这句话里明确要求记住、或讲了以后都这样的习惯。 */
    fun asked(words: String): Boolean {
        // 「帮我记账」「记一下今天午饭32」这类记账、记日程不是记忆(0.7.2.12 c-money M1-21)
        val w = BOOKKEEPING.replace(NEGATED.replace(words, ""), "")
        return ASKED.containsMatchIn(w)
    }

    private val FORGET_ASKED = Regex(
        "(?:忘掉|忘了|忘记|别再?记|不要再?记|不用再?记|删掉?|删除|清掉|去掉)[^。!?！？\\n]{0,12}(?:记忆|记住的|记下的)|" +
            "(?:记忆|记住的|记下的)[^。!?！？\\n]{0,12}(?:忘掉|忘了|忘记|删掉|删除|删了|清掉|去掉)|(?i)\\bforget\\b",
    )

    /** 用户这句话明说要晃儿忘掉、删掉记住的东西(开局就给 memory_forget 全文用;删不删还要过工具自己的引文核对)。 */
    fun forgetAsked(words: String): Boolean = FORGET_ASKED.containsMatchIn(words)

    private val CLAIMED = Regex(
        "记住了|记下了|记好了|记下来了|已记住|已经记住|已记下|已经记下|我会记得|我会记住|记在心里|" +
            "(?i)\\bI(?:'ll| will) remember\\b|\\bI(?:'ve| have) (?:noted|saved|remembered)\\b",
    )

    /** 回答里声称已经记住了(没存成时不能这样说)。 */
    fun claimed(answer: String): Boolean = CLAIMED.containsMatchIn(answer)

    /** 兜底补存时记忆内容的开头,后面接用户原话;连原话超过 [MemoryStore.MAX_CONTENT] 存不下时如实改口。 */
    const val FALLBACK_PREFIX = "用户说过:"
}
