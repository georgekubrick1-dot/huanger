package ai.xianhuang.agent.core.agent

/** The explicit model channel for body progress. Ordinary narration is not parsed here; text that was
 * streamed into the body is kept by AgentLoop.keepShown instead (ADR 0031).
 * Incomplete/malformed blocks are hidden as well (including streaming previews).
 */
internal object BodyMessageBlock {
    data class Item(val kind: String, val text: String)
    data class Parsed(val visible: String, val items: List<Item>)
    private val block = Regex("<body_message\\s+kind=\"(progress|plan_changed|blocked)\">(.*?)</body_message>", RegexOption.DOT_MATCHES_ALL)
    private val hidden = Regex("<body_message\\b[\\s\\S]*?(?:</body_message>|$)")
    fun extract(raw: String): Parsed {
        val matches = block.findAll(raw).toList()
        // Bounded output: one valid, nonempty short message, not arbitrary logs.
        val items = matches.singleOrNull()?.let { m ->
            val text = InternalMarkup.strip(m.groupValues[2].trim())
            Item(m.groupValues[1], text).takeIf { text.isNotBlank() && text.length <= 800 && '<' !in text }
        }?.let(::listOf).orEmpty()
        return Parsed(visible(raw), items)
    }
    fun visible(raw: String): String = raw.replace(hidden, "").trim()
}
