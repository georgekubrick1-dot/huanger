package ai.xianhuang.agent.core.agent

/**
 * 随工具调用写的哪段字是「给用户的回复」,不是进度说明:界面把回复作为正文全文显示(回答的样式),
 * 进度说明照旧进进度行、作为淡色的途中说明。
 *
 * 认作回复的:
 * - 和 ask_user 一起写的字:是问之前要先告诉用户的话(比如先答了他中途问的问题,再请他选);
 * - 用户插了话、或回答了提问之后,还没回应完时写的一段完整的话(分了行或较长):是对那句话的回答
 *   (常见的是先去查了一下再答)。之前那句「我去看一眼」这类短句仍是进度说明;
 * - 带 Markdown 表格,或较长且列了几项清单的字([structured]):比价、方案、确认前的汇总,不管有没有人刚问过,都是给用户看的结论;
 * - ask_user 发出时,上一次回复之后最近那段还没进正文的完整的话(分了行或较长,见 [Verdict.earlier]):
 *   模型常把结论写在前一步别的调用旁边,下一步才问「行不行」;不提上来,用户只看到问题看不到要他确认的内容。
 *   离提问超过 [CARRY_STEPS] 步的不算(那是早先的进度,不是这次要确认的)。
 * 回复过一次就算回应完了;不带调用的回复本来就是最终回答,也算回应完了。
 * 只看字的长短、格式和调用,不看内容;不碰界面,单测直接测。
 */
class ReplyToUser {
    /** 这一步的判断:[reply] 是这一步写的字是不是回复;[earlier] 是要在它之前一并作为回复发出的前面那段(没有为 null)。 */
    data class Verdict(val reply: Boolean, val earlier: String? = null)

    /** 用户说了话(插话、回答提问)还没被回应完。 */
    private var owed = false

    /** 上一次回复之后最近那段完整的话(只进了进度说明),和它之后又过了几步。 */
    private var pending: String? = null
    private var pendingAge = 0

    /** 用户插了话,或回答了提问:之前没进正文的那段是对旧情况说的,不再带着。 */
    fun userSpoke() { owed = true; pending = null }

    /**
     * 模型这一步写了 [text](已去掉首尾空白);[withCalls] 是带了工具调用,[asksUser] 是第一个调用是 ask_user。
     */
    fun classify(text: String, withCalls: Boolean, asksUser: Boolean): Verdict {
        if (!withCalls) { owed = false; pending = null; return Verdict(false) }
        if (asksUser) {
            // 提问时把前面还没进正文的结论一起提上来(这一步本身没写字也一样)
            val earlier = pending?.takeIf { pendingAge <= CARRY_STEPS }
            owed = false; pending = null
            return Verdict(text.isNotEmpty(), earlier)
        }
        if (text.isEmpty()) { pendingAge++; return Verdict(false) }
        val full = substantial(text)
        val reply = structured(text) || (owed && full)
        if (reply) { owed = false; pending = null; return Verdict(true) }
        if (full) { pending = text; pendingAge = 0 } else pendingAge++
        return Verdict(false)
    }

    companion object {
        /** 进度说明一般是一句话;到这么长(或分了行)的随调用文字算一段完整的话。 */
        const val LONG_CHARS = 80

        /** 列了几项的清单要到这么长才算给用户看的结论(短的「1. 打开 2. 搜索 3. 比价」是计划,仍是进度)。 */
        const val LIST_CHARS = 120

        /** 至少这么多项才算清单。 */
        const val LIST_ITEMS = 3

        /** 提问时往回带多少步之内的那段话(那段之后又过了几步不写字或只写短句)。 */
        const val CARRY_STEPS = 4

        fun substantial(text: String): Boolean = text.length >= LONG_CHARS || '\n' in text

        private val TABLE_RULE = Regex("""^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?$""")
        private val LIST_ITEM = Regex("""^\s*(?:[-*•]|\d{1,2}[.、)）])\s+\S""")

        /** 带 Markdown 表格(表头、分隔行、至少一行数据),或较长且至少 [LIST_ITEMS] 项的清单。 */
        fun structured(text: String): Boolean {
            val lines = text.lines()
            val rule = lines.indexOfFirst { TABLE_RULE.matches(it.trim()) }
            if (rule > 0 && lines[rule - 1].trim().startsWith("|") && lines.getOrNull(rule + 1)?.trim()?.startsWith("|") == true) return true
            return text.length >= LIST_CHARS && lines.count { LIST_ITEM.containsMatchIn(it) } >= LIST_ITEMS
        }
    }
}
