package ai.xianhuang.agent.core.agent

import java.text.Normalizer

/**
 * 多选一的追问,回答能不能对上某个选项(0.6.13 OPPO 回归 P6):问「你自己发还是等我」,用户语音说「是」,
 * 任务就当成选了一个、往发送走了。规则:问的是多选一(给了 2 个以上选项,或没给选项但问话是「A 还是 B」),
 * 回答只是一句不指向任何选项的应答(是/好/嗯/对/行/可以/随便/听你的……),就算含糊,不当成任何一个选项。
 * 语音和打字的回答走同一条路(都经 [UserExchange.answerInput]),一样处理。
 *
 * 只认这类光秃秃的应答;别的说法(「就第一个吧」「都不要,改发给李四」)照旧原话交给模型去理解,不在这里猜。
 * 回答本身就是某个选项(「是」「否」这样的选项)或能唯一对上一个选项时不算含糊。
 */
internal object AnswerMatch {
    /** 光秃秃的应答(去掉标点、空白和句尾语气词之后整句就是它)。 */
    private val BARE = setOf(
        "是", "是的", "对", "对的", "嗯", "恩", "唔", "好", "好的", "行", "行的", "可以", "可以的", "没问题", "没错", "当然", "要", "要的",
        "不", "不是", "不要", "不行", "否", "不对", "算了",
        "随便", "都行", "都可以", "随你", "听你的", "你定", "你看着办", "你决定",
        "ok", "okay", "yes", "yeah", "yep", "sure", "no", "nope", "fine",
    )
    private val TAIL = Regex("[啊呀吧呢哈嘛啦呗哦噢喔]+$")
    private val NOISE = Regex("[\\p{P}\\p{S}\\s]+")

    private fun norm(s: String) = NOISE.replace(Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(), "")

    /** 应答本体:「嗯嗯」→「嗯」,「好的呀」→「好的」,「是是是」→「是」。 */
    private fun core(answer: String): String {
        var a = norm(answer)
        while (true) { val b = TAIL.replace(a, ""); if (b == a || b.isEmpty()) break; a = b }
        // 叠字(嗯嗯、好好好、是是):只剩一个字重复时缩成一个
        if (a.length > 1 && a.all { it == a[0] }) a = a.substring(0, 1)
        return a
    }

    /** 回答能唯一对上的选项;对不上或对上不止一个为 null。 */
    fun matchedOption(answer: String, options: List<String>?): String? {
        if (options.isNullOrEmpty()) return null
        val a = norm(answer)
        if (a.isEmpty()) return null
        options.firstOrNull { norm(it) == a }?.let { return it }
        // 回答里说到了恰好一个选项(「等我吧」→「等我」),或回答是恰好一个选项里的一段且不止一个字(「自己发」→「我自己发」)
        val said = options.filter { norm(it).isNotEmpty() && norm(it) in a }
        if (said.size == 1) return said.single()
        if (said.isEmpty() && a.length >= 2) options.filter { a in norm(it) }.singleOrNull()?.let { return it }
        return null
    }

    /** 这是不是一道多选一的题:给了 2 个以上选项,或问话是「A 还是 B」/「A or B」。 */
    fun isChoice(prompt: String, options: List<String>?): Boolean =
        (options != null && options.size >= 2) || "还是" in prompt || Regex("\\bor\\b", RegexOption.IGNORE_CASE).containsMatchIn(prompt)

    /** 多选一的题,回答却是一句对不上任何选项的应答:不能当成任何一个选项。 */
    fun vague(prompt: String, options: List<String>?, answer: String): Boolean =
        isChoice(prompt, options) && core(answer) in BARE && matchedOption(answer, options) == null
}
