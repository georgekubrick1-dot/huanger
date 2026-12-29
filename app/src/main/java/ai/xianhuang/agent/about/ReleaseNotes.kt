package ai.xianhuang.agent.about

/**
 * 版本更新浮层里的「更新内容」:把发布说明(Markdown,来自 GitHub 发布页或 `app.release` 推送的前几行)拆成
 * 一段段要点列表。纯函数,单测见 ReleaseNotesTest。
 *
 * - `## 新功能` 这类标题开一段;标题只是版本号(`v0.6.17`)或「What's Changed」的不当段名;
 * - `-`、`*`、`+`、`•`、`1.`、`1)`、`1、` 开头的行(含缩进的二级要点)是一条要点;不带符号的普通行也算一条;
 * - 去掉行内的粗体、行内代码、链接网址,只留文字;「Full Changelog」这类链接行不要;
 * - 最多 [MAX_ITEMS] 条,多出来的不显示(浮层里有限高滚动,太长没人看)。
 */
object ReleaseNotes {
    data class Section(val title: String?, val items: List<String>)

    const val MAX_ITEMS = 12

    private val HEADING = Regex("""^#{1,6}\s+(.*)$""")
    private val BULLET = Regex("""^(?:[-*+•·]|\d{1,2}[.)、])\s+(.*)$""")
    private val VERSION_TITLE = Regex("""^(?:v|V)?\d+(?:\.\d+){1,3}\b.*$""")
    private val LINK = Regex("""\[([^\]]*)]\([^)]*\)""")
    private val BOLD = Regex("""(\*\*|__)(.+?)\1""")
    private val CODE = Regex("""`([^`]*)`""")
    private val BARE_URL = Regex("""https?://\S+""")
    private val SKIP_TITLES = setOf("what's changed", "whats changed", "changelog", "更新内容", "更新说明")

    fun parse(notes: String, maxItems: Int = MAX_ITEMS): List<Section> {
        val sections = mutableListOf<Section>()
        var title: String? = null
        var items = mutableListOf<String>()
        var total = 0
        fun flush() {
            if (items.isNotEmpty()) sections += Section(title, items.toList())
            items = mutableListOf()
        }
        for (raw in notes.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.all { it == '-' || it == '=' || it == '*' || it == '_' }) continue
            if (line.contains("Full Changelog", ignoreCase = true)) continue
            val heading = HEADING.matchEntire(line)
            if (heading != null) {
                flush()
                val t = clean(heading.groupValues[1]).trimEnd(':', '：')
                title = t.takeUnless { it.isEmpty() || VERSION_TITLE.matches(it) || it.lowercase() in SKIP_TITLES }
                continue
            }
            if (total >= maxItems) continue
            val text = clean(BULLET.matchEntire(line)?.groupValues?.get(1) ?: line)
            if (text.isEmpty()) continue
            items += text
            total++
        }
        flush()
        return sections
    }

    /** 去掉行内 Markdown,只留文字。 */
    fun clean(s: String): String = s
        .replace(LINK) { it.groupValues[1] }
        .replace(BOLD) { it.groupValues[2] }
        .replace(CODE) { it.groupValues[1] }
        .replace(BARE_URL, "")
        .replace(Regex("""\s+"""), " ")
        .trim()
}
