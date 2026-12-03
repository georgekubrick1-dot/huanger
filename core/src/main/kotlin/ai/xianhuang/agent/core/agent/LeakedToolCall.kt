package ai.xianhuang.agent.core.agent

/**
 * 回复正文里漏出来的工具调用:有的推理服务偶尔没把模型的工具调用解析出来,调用原样当文字回来了。
 * 这样的回复不是回答,不能交给用户。另一种没调成的调用见 [announced]:嘴上说要做,却没调用。
 *
 * 只认常见的工具调用标记,而且标记后面要出现 Huanger 的某个工具名(整词):回答里讲这些格式本身不算。
 * 只判断,不解析也不执行文字里的调用。
 */
internal object LeakedToolCall {
    /** 模型写工具调用时常用的标记。 */
    private val MARKERS = listOf(
        "<tool_call>", "<function=",
        "<|python_tag|>",
        "[TOOL_CALLS]",
        "<｜tool▁calls▁begin｜>", "<｜tool▁call▁begin｜>",
        "<|tool_calls_section_begin|>", "<|tool_call_begin|>",
    )

    /**
     * [text] 里漏出了对 [toolNames] 中某个工具的调用时返回那个工具名;没有为 null。
     * 只看第一个调用标记之后出现的工具名,取最靠前的那个:标记前面的话里出现 wait、find 这类和工具同名的词不算。
     */
    fun find(text: String, toolNames: Collection<String>): String? {
        val start = MARKERS.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull() ?: return null
        return toolNames.filter { it.isNotEmpty() }
            .mapNotNull { name -> wholeWord(name).find(text, start)?.let { name to it.range.first } }
            .minByOrNull { it.second }?.first
    }

    private fun wholeWord(name: String) = Regex("(?<![A-Za-z0-9_])" + Regex.escape(name) + "(?![A-Za-z0-9_])")

    /** 同一个任务里「宣布要动手却没调用」最多退回几次;到了就放行,照常当回答核对(不结束任务,也不再追问)。 */
    const val ANNOUNCED_LIMIT = 2

    /**
     * 另一种没调成的调用:回复末尾那句进度说明宣布马上要动手(「我再点一下」「我来点开设置」「Let me tap…」),
     * 这一轮却没有工具调用。返回那句话;不像这样为 null。
     *
     * 规则保守,宁可漏掉:只看最后一句;要有「我/让我/接下来」这类主语或引导加上「再、来、先、这就、马上」这类
     * 表示马上要做的词,再接一个操作动词;问句、提议(「需要的话我可以帮你点开」)、条件句不算。
     */
    fun announced(text: String): String? {
        val last = lastSentence(text) ?: return null
        if (OFFER.containsMatchIn(last) || DONE.containsMatchIn(last)) return null
        return last.takeIf { ZH_ANNOUNCE.containsMatchIn(it) || EN_ANNOUNCE.containsMatchIn(it) }
    }

    /** 最后一句:去掉末尾的标点、省略号和冒号,按句末标点和换行切开取最后一段。 */
    private fun lastSentence(text: String): String? {
        val trimmed = text.trim().trimEnd { it in TRAILING || it.isWhitespace() }
        if (trimmed.isEmpty()) return null
        val cut = trimmed.indexOfLast { it in SENTENCE_END }
        return trimmed.substring(cut + 1).trim().takeIf { it.isNotEmpty() && it.length <= MAX_SENTENCE }
    }

    private const val MAX_SENTENCE = 80
    private const val TRAILING = "。.!！…:：~～)）"
    private const val SENTENCE_END = "。.!！?？\n;；"

    private const val ZH_VERBS = "点击|点开|点一下|点|打开|进入|切换|返回|退回|滑动|上滑|下滑|往下滑|往上滑|滚动|翻|输入|填|搜索|搜|选择|选|勾选|提交|发送|重试|试一下|试试|操作|查看|看一下|看看|找一下|找找|读一下|截图|长按"
    private val ZH_ANNOUNCE = Regex(
        "(?:(?:我|晃儿)(?:就|现在|这就|马上|立刻|先|再|来|去|接着|继续|重新)+|让我(?:先|再|来|重新)?)(?:$ZH_VERBS)",
    )
    private val EN_ANNOUNCE = Regex(
        "\\b(?:I'll|I will|I'm going to|I am going to|let me|now I'll|next,? I'll)\\s+(?:now\\s+|just\\s+|try to\\s+|go back and\\s+)?" +
            "(?:tap|click|open|press|scroll|swipe|type|enter|search|select|go back|retry|try again|check|look|read|submit|send)\\b",
        RegexOption.IGNORE_CASE,
    )
    /** 说的是做过的事(「我就选了第一个」「I've opened it」),不是要做的。 */
    private val DONE = Regex("已|了|过|\\b(?:I've|I have|I did|I already)\\b", RegexOption.IGNORE_CASE)
    /** 问句、提议、条件:是给用户的选择,不是这一轮要做的事。 */
    private val OFFER = Regex(
        "[吗?？]|可以|要不要|需要的话|需不需要|是否|如果|想让我|\\b(?:if|would you|do you want|want me|can I|shall I|should I)\\b",
        RegexOption.IGNORE_CASE,
    )
}
