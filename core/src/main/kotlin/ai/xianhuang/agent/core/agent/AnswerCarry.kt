package ai.xianhuang.agent.core.agent

/**
 * 回答被「补一件事」的提醒退回后,留住那份回答(0.7.3.3 对话 4e377dfc)。
 *
 * 补跟进、出结果卡、交回答前读回写操作([EffectGate])这几类退回不是说回答写错了,而是要模型先补做一件事;
 * 模型补完后的下一次回答常只回应那条提醒(「这次只是查价,没有下单」「搜索结果还在」),
 * 交出的结果就只剩这一句,完整的比价回答只留在过程气泡里(对话记录、分享、下一轮上下文看到的都是短的那句)。
 *
 * 做法(确定性,不调模型、不改提示词):
 * - 这几类退回时 [hold] 留住被退回的回答;已经留着一份时,新的这份覆盖了旧的([covers])才换成新的。
 * - 交出前 [merge]:交出的回答覆盖了留着的那份就照用;否则留着的那份在前、这次的回答接在后面,一起交出。
 *   合起来的整段照常过核对和写操作对账(核对、对账都在合并之后,不放宽)。
 * - 其他退回(要求整段改写:语言、措辞与事实不符、核对没对上……)[drop] 掉留着的那份,改写后的回答单独交出,
 *   不把被要求改掉的话再接回来。
 */
class AnswerCarry {
    /** 留着的那份回答;没有为 null。 */
    var held: String? = null
        private set

    /** 留过几次(调用方据此判断这一轮的退回是不是留回答的那类)。 */
    var holds: Int = 0
        private set

    fun reset() { held = null; holds = 0 }

    /** 留住被退回的 [answer];返回它是否成了留着的那份(是的话这份不再单独发成过程气泡,交出时随回答一起出)。 */
    fun hold(answer: String): Boolean {
        holds++
        val a = answer.trim().takeIf { it.isNotEmpty() } ?: return false
        val h = held
        if (h != null && !covers(a, h)) return false
        held = a
        return true
    }

    /** 合并后的回答已经交出:不再留。 */
    fun delivered() { held = null }

    /** 不再留:返回留着的那份(调用方把它照旧发成过程气泡),没有为 null。 */
    fun drop(): String? = held.also { held = null }

    /** 交出的回答:覆盖了留着的那份就照用,否则留着的那份在前、[answer] 接在后。不改留着的那份(交出后调 [delivered])。 */
    fun merge(answer: String): String {
        val h = held ?: return answer
        return if (covers(answer, h)) answer else h + "\n\n" + answer.trim()
    }

    companion object {
        /** 新回答的长度(去掉空白)至少是留着那份的这么多,算是整段重写了一遍。 */
        const val COVER_RATIO = 0.6
        /**
         * 整段重写还得说的是同一回事:留着那份的字的二元组至少这么多出现在新回答里(0.7.3.7 D1,R2-03:
         * 笑话写在旧稿里,下一条只说「笑话我先讲了一个」加别的话,按长度判成覆盖,用户始终没看到笑话)。
         * 近似重写(同样的事换个说法)一般在 0.45 以上,另说一件事的在 0.1 上下。
         */
        const val COVER_OVERLAP = 0.3
        private val WS = Regex("\\s+")
        private fun norm(s: String) = s.replace(WS, "")
        private fun grams(s: String) = s.filter { it.isLetterOrDigit() }.windowed(2).toSet()

        /** [answer] 覆盖了 [earlier]:原样包含它,或长度够得上整段重写、内容也和它大体相同。 */
        internal fun covers(answer: String, earlier: String): Boolean {
            val a = norm(answer)
            val e = norm(earlier)
            if (e in a) return true
            if (a.length < e.length * COVER_RATIO) return false
            val old = grams(e)
            if (old.isEmpty()) return true
            val new = grams(a)
            return old.count { it in new } >= old.size * COVER_OVERLAP
        }
    }
}
