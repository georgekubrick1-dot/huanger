package ai.xianhuang.agent.core.agent

/**
 * 回答里说某条日程、提醒「还在」,可它此刻已经不在了(0.7.2.1 正式服冒烟 58:用户先在日程页删了「交电费」,
 * 再放弃决策卡,晃儿凭对话里的旧印象答「『交电费』的日程提醒还在日程里」)。
 * 以此刻的日程页和提醒计划为准:说「还在」的那句里点了名(「」里的字)、名字对不上任何一条现存的;
 * 或者没点名、可本对话一条也没有了,就是说错了,退回一次让模型照实改。纯函数。
 */
internal object AgendaClaim {
    /** 说日程、提醒还在、没动。 */
    private val STILL = Regex(
        "(?:日程|提醒|安排|待办)[^。！!？?\\n]{0,16}(?:还在|仍在|依然在|保留着?|没有?(?:变动|变化|动|删)|照旧|不变)|" +
            "(?:还在|仍在|保留在|留在)[^。！!？?\\n]{0,6}(?:日程|提醒|安排)",
    )
    private val SENTENCE = Regex("[^。！!？?\\n]+")
    private val QUOTED = Regex("「([^」]{1,40})」|“([^”]{1,40})”")

    /** 「」里是页面或分区名,不是条目名(0.7.2.11 r1 7605:「还留在『日程』里」被当成名叫「日程」的条目已不在)。 */
    private val PAGES = setOf("日程", "日程页", "提醒", "安排", "待办", "计划", "我的日程", "日程列表")

    /**
     * [answer] 要交出的回答;[liveTitles] 此刻所有现存日程标题和提醒文字;[threadLive] 本对话现存的条数;
     * [threadHad] 本轮开始时本对话有过日程或提醒(没点名的「还在」只在原来有、现在没了时才算错)。
     * 说错了返回那句话,没说错为 null。
     */
    fun misstated(answer: String, liveTitles: Collection<String>, threadLive: Int, threadHad: Boolean): String? {
        val live = liveTitles.map(::norm).filter { it.isNotEmpty() }
        for (m in SENTENCE.findAll(answer)) {
            val s = m.value
            // 「还在」得是这句话自己说的:引号里的条目名(「每月还款提醒」)里的「提醒」不算(0.7.3.9 回归 S1);页面名照旧算
            if (!STILL.containsMatchIn(QUOTED.replace(s) { q -> if (norm(q.value) in PAGES) q.value else "「」" })) continue
            val names = QUOTED.findAll(s).map { (it.groupValues[1].ifEmpty { it.groupValues[2] }).let(::norm) }
                .filter { it.isNotEmpty() && it !in PAGES }.toList()
            if (names.isNotEmpty()) {
                if (names.any { n -> live.none { l -> l.contains(n) || n.contains(l) } }) return s.trim()
            } else if (threadHad && threadLive == 0) return s.trim()
        }
        return null
    }

    private fun norm(s: String) = s.filterNot { it.isWhitespace() || it in "，,。.!！:：「」“”\"'" }.lowercase()
}
