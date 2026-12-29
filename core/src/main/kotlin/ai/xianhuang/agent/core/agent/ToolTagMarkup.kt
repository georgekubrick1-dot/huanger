package ai.xianhuang.agent.core.agent

/**
 * 模型把工具调用写成 XML 样子的正文:标签名就是这次登记的某个工具名,参数写成子标签,例如
 * `<end_not_done><message>…</message><subtype>blocked</subtype></end_not_done>`(0.7.3.8 回归 N6,honor_row32-hbk_r1)。
 * 没有 `<tool_call>` 这类标记,[LeakedToolCall] 的标记表认不出,原样进了过程正文、停止正文和结局。
 *
 * 只按结构认,不另写词表:开标签的名字整个等于工具表里的某个名字,而且这块是从行首起的,或者后面有同名的收尾标签
 * (句中提到 `<ask_user>` 又没有收尾的,是在讲它)。代码块、反引号里的是回答内容,不认。
 * [strip] 去掉这块里的标签和只有机器值(true、blocked、数字)的子标签,留下说明文字;[leaked] 只判断。
 */
internal object ToolTagMarkup {
    /** 开标签:名字后面紧跟空白、引号、斜杠或 `>`。 */
    private val OPEN = Regex("<\\s*([A-Za-z_][A-Za-z0-9_]*)(?=[\\s>\"'/])[^<>]*>")
    /** 只有机器值的子标签(`<subtype>blocked</subtype>`、`<recoverable>true</recoverable>`):整个去掉。 */
    private val SCALAR_CHILD = Regex("<\\s*([A-Za-z_][\\w-]*)[^<>]*>[ \\t]*[A-Za-z0-9_.:+-]*[ \\t]*<\\s*/\\s*\\1\\s*>")
    /** 这块里剩下的任何标签(开、收、自闭合,带不带属性和多出来的引号)。 */
    private val ANY_TAG = Regex("<\\s*/?\\s*[A-Za-z_][\\w-]*(?:[\\s\"'/][^<>]*)?>")
    /** 代码块(``` 起,到下一个 ``` 或文末)和行内反引号。 */
    private val CODE = Regex("```[\\s\\S]*?(?:```|$)|`[^`\\n]*`")
    private val BLANK_LINES = Regex("\\n{3,}")

    private class Block(val name: String, val range: IntRange)

    /** [text] 里第一块漏成文字的调用的工具名;没有为 null。 */
    fun leaked(text: String, toolNames: Collection<String>): String? = blocks(text, toolNames).firstOrNull()?.name

    /** 去掉 [text] 里漏成文字的调用的标签,只留说明文字;没有这样的块时原样返回。 */
    fun strip(text: String, toolNames: Collection<String>): String {
        val found = blocks(text, toolNames)
        if (found.isEmpty()) return text
        val out = StringBuilder()
        var at = 0
        for (b in found) {
            out.append(text, at, b.range.first)
            out.append(prose(text.substring(b.range)))
            at = b.range.last + 1
        }
        out.append(text, at, text.length)
        return out.toString().replace(BLANK_LINES, "\n\n").trim()
    }

    private fun prose(block: String): String =
        block.replace(SCALAR_CHILD, "").replace(ANY_TAG, "").lines().joinToString("\n") { it.trim() }.trim()

    private fun blocks(text: String, toolNames: Collection<String>): List<Block> {
        if ('<' !in text) return emptyList()
        val names = toolNames as? Set<String> ?: toolNames.toSet()
        val code = CODE.findAll(text).map { it.range }.toList()
        val out = mutableListOf<Block>()
        var from = 0
        while (from < text.length) {
            val open = OPEN.find(text, from) ?: break
            val name = open.groupValues[1]
            val start = open.range.first
            if (name !in names || code.any { start in it }) { from = open.range.last + 1; continue }
            val selfClosing = open.value.trimEnd('>').trimEnd().endsWith("/")
            val close = if (selfClosing) null else Regex("<\\s*/\\s*" + Regex.escape(name) + "\\s*>").find(text, open.range.last + 1)
            val lineStart = text.lastIndexOf('\n', start - 1).let { nl -> text.substring(nl + 1, start).isBlank() }
            if (close == null && !lineStart) { from = open.range.last + 1; continue }
            val end = when {
                selfClosing -> open.range.last
                close != null -> close.range.last
                else -> text.length - 1
            }
            out += Block(name, start..end)
            from = end + 1
        }
        return out
    }
}
