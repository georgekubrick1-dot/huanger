package ai.xianhuang.agent.core.agent

/**
 * 回复正文里漏出来的工具调用:有的推理服务偶尔没把模型的工具调用解析出来,调用原样当文字回来了。
 * 这样的回复不是回答,不能交给用户。另一种没调成的调用见 [announced]:嘴上说要做,却没调用。
 *
 * 只认常见的工具调用标记,而且标记后面要出现 Huanger 的某个工具名(整词):回答里讲这些格式本身不算。
 * 没有这类标记、标签名就是工具名的 XML 写法见 [ToolTagMarkup]。只判断,不解析也不执行文字里的调用。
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
        val start = MARKERS.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull()
            ?: return ToolTagMarkup.leaked(text, toolNames)
        return toolNames.filter { it.isNotEmpty() }
            .mapNotNull { name -> wholeWord(name).find(text, start)?.let { name to it.range.first } }
            .minByOrNull { it.second }?.first
            ?: ToolTagMarkup.leaked(text, toolNames)
    }

    private fun wholeWord(name: String) = Regex("(?<![A-Za-z0-9_])" + Regex.escape(name) + "(?![A-Za-z0-9_])")

    /** 同一个任务里「宣布要动手却没调用」最多退回几次;到了就放行,照常当回答核对(不结束任务,也不再追问)。 */
    const val ANNOUNCED_LIMIT = 2

    /**
     * 另一种没调成的调用:回复末尾那句进度说明宣布马上要动手(「我再点一下」「我来点开设置」「我接下来会直接搜索……」「Let me tap…」),
     * 这一轮却没有工具调用。返回那句话;不像这样为 null。
     *
     * 规则保守,宁可漏掉:只看最后一句;要有「我/让我」这类主语加上「再、来、先、这就、马上、接下来会」这类
     * 表示马上要做的词,再接一个操作动词;问句、提议(「需要的话我可以帮你点开」「你说一声我再点」)、条件句不算。
     * 说的是做过的事不算,但只看宣布的那个动作本身做没做过(动词后面紧跟「了、过」),不看句子里别处的字:
     * 「为了省事,我接下来会直接搜索……」里的「了」不是做完的意思(0.7.3.11)。漏掉的由交出前的目标核对兜着(见 [UnfinishedGuard])。
     */
    fun announced(text: String): String? {
        val last = lastSentence(text) ?: return null
        if (OFFER.containsMatchIn(last)) return null
        val zh = ZH_ANNOUNCE.findAll(last).any {
            !ZH_DONE_AFTER.containsMatchIn(last.substring(it.range.last + 1)) && !awaitsUser(last.substring(0, it.range.first))
        }
        return last.takeIf { zh || (EN_ANNOUNCE.containsMatchIn(it) && !EN_DONE.containsMatchIn(it)) }
    }

    /**
     * 「我再点」同一小句里前面先说了「你……」(「你说一声我再点进去看」「你说叫我再点」):那是等用户开口之后的事,不是这一轮要做的(0.7.3.20)。
     * 退回只会让模型把同一份回答重发一遍,或去做用户没要的下一步(vivo-dy-17-s3r30a3、pld-didi-4-s3r30a2)。[before] 是宣布之前的那段字。
     * 紧挨着的前一小句请用户开口的也一样(「等你需要时告诉我,我再打开卡片」,0.7.3.21:同一句话连发三遍);说用户已经讲过的(「你告诉我地址了,我来搜」)不算。
     */
    private fun awaitsUser(before: String): Boolean {
        val clauses = before.split(',', '，', '、')
        if (clauses.last().any { it == '你' || it == '您' }) return true
        val asks = clauses.dropLast(1).lastOrNull().orEmpty()
        return clauses.last().isBlank() && ASKS_USER.containsMatchIn(asks) && !TOLD.containsMatchIn(asks)
    }

    /** 请用户开口、等用户决定。 */
    private val ASKS_USER = Regex("告诉我|跟我说|和我说|说一声|叫我|喊我|回复我|回我|找我|[等待][^了]*[你您]")
    private val TOLD = Regex("(?:告诉我|[跟和]我说|叫我|喊我|回复?我|找我)[^,，]*[了过]|刚才|刚刚|已经")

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
    /** 马上要做的说法:「我再 / 我来 / 我先……」。 */
    private const val ZH_SOON = "就|现在|这就|马上|立刻|先|再|来|去|接着|继续|重新"
    /** 打算做的说法(「会、将、打算、准备」),单用时分不清是眼下要做还是泛泛一说,要和「先、再、马上、直接、接下来」这类眼下就做的词连用才算(「我会继续关注」这种承诺不算)。 */
    private const val ZH_WILL = "会|将会|将|要|打算|准备"
    private val ZH_ANNOUNCE = Regex(
        "(?:" +
            // 我再点、我先往下滑
            "(?:我|晃儿)(?:$ZH_SOON)+(?:直接)?" +
            // 我会先搜索、我打算直接打开
            "|(?:我|晃儿)(?:$ZH_WILL)(?:现在|这就|马上|立刻|先|再|重新|直接|接下来)+" +
            // 我接下来会直接搜索、接下来我要打开
            "|(?:(?:我|晃儿)(?:接下来|下一步)|(?:接下来|下一步)[,，]?(?:我|晃儿))(?:$ZH_WILL)?(?:$ZH_SOON|直接)*" +
            "|让我(?:先|再|来|重新)?" +
            ")(?:$ZH_VERBS)",
    )
    private val EN_ANNOUNCE = Regex(
        "\\b(?:I'll|I will|I'm going to|I am going to|let me|now I'll|next,? I'll)\\s+(?:now\\s+|just\\s+|try to\\s+|go back and\\s+)?" +
            "(?:tap|click|open|press|scroll|swipe|type|enter|search|select|go back|retry|try again|check|look|read|submit|send)\\b",
        RegexOption.IGNORE_CASE,
    )
    /** 宣布的那个动作后面紧跟「了、过」(「我就选了第一个」「我先搜过一遍」),或这半句以「了」收尾:说的是做过的事,不是要做的。 */
    private val ZH_DONE_AFTER = Regex("^(?:了|过|[^,，、]*了$)")
    /** 英文里说做过的事(「I've opened it」)。 */
    private val EN_DONE = Regex("\\b(?:I've|I have|I did|I already)\\b", RegexOption.IGNORE_CASE)
    /** 问句、提议、条件:是给用户的选择,不是这一轮要做的事。 */
    private val OFFER = Regex(
        "[吗?？]|可以|要不要|需要的话|需不需要|是否|如果|想让我|\\b(?:if|would you|do you want|want me|can I|shall I|should I)\\b",
        RegexOption.IGNORE_CASE,
    )
}
