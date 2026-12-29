package ai.xianhuang.agent.core.uistate

/**
 * 收尾时拿「相对任务开始的变动」和模型的结束语对一遍(ADR 0081 第四轮)。
 * 复验三轮都有同一种事:工具结果里的变动清单列对了(谁被挤走、谁被带去了别的页),模型没写进回答——S23 挪走「三星生活助手」没报,
 * 荣耀把图库带去第 3 页没提,荣耀加小组件挤开 6 个图标却说「没有挪动其他东西」。三轮提示词都没管住,所以不靠模型自觉:
 * 结束语里没提到名字的变动,第一次退回给模型一次([notice]:改回去,或者写进回答);再结束时还有没提到的,
 * 由程序在结束语后面补一句事实清单([appendix])。
 *
 * 哪一处是用户要的不在这里猜:结束语(或用户的原话)里提到了名字的就算说过了,其余全列。只说读到的事实,纯函数。
 */
object HomeAudit {
    /** [pages]:页数变了(「4 -> 5」),没变为 null。 */
    class Found(val changes: List<HomeLedger.Change>, val pages: String?) {
        val none get() = changes.isEmpty() && pages == null
    }

    private val SEPARATORS = Regex("""[\s,，。.;；:：、|/()（）\[\]【】「」『』"'“”‘’\-—_]+""")
    private val PAGES_SAID = Regex("""空白页|新的一页|多[了出]一页|少了一页|多[了出]一屏|页数|共\s*\d+\s*[页屏]|\d+\s*[页屏]变|pages?\b""", RegexOption.IGNORE_CASE)

    private fun squash(s: String) = HomeNames.squash(s).lowercase()

    /** [text] 里提没提到 [name]:整个名字;文件夹按它的名字;很长的名字(小组件的说明)按开头那一段。 */
    internal fun mentions(text: String, name: String): Boolean {
        val t = squash(text)
        val full = squash(name)
        if (full.isEmpty()) return true
        if (full in t) return true
        val title = squash(HomeNames.title(name))
        if (title.length >= 2 && title in t) return true
        val head = SEPARATORS.split(name.trim()).firstOrNull { it.isNotEmpty() }?.let(::squash).orEmpty()
        return full.length > LONG_NAME && head.length >= 2 && head in t
    }

    /** [answer](和用户的原话 [task])里都没提到名字的变动。 */
    fun unmentioned(changes: List<HomeLedger.Change>, pages: String?, answer: String, task: String): Found {
        val said = answer + "\n" + task
        return Found(
            changes.filter { c -> !mentions(said, c.name) },
            pages?.takeIf { !PAGES_SAID.containsMatchIn(answer) },
        )
    }

    /** 退回给模型的那一段(英文,同别的提醒)。 */
    fun notice(f: Found): String = buildString {
        append("闲晃 re-read every home page before letting this answer out. Compared with the start of the task, these changes are not in your answer:\n")
        f.changes.take(LISTED).forEach { c -> append("- ").append(english(c)).append('\n') }
        if (f.changes.size > LISTED) append("- and ${f.changes.size - LISTED} more\n")
        f.pages?.let { append("- page count: ").append(it).append('\n') }
        append("The user only sees your answer. For each line: put it back if the user did not ask for it (then read the page again), ")
        append("or say it in the answer (what, from where, to where). Do not write that nothing else changed. Then give the answer again.")
    }

    private fun english(c: HomeLedger.Change): String = when (c.kind) {
        HomeLedger.Kind.Moved -> "「${c.name}」 moved: ${c.fromShown} -> ${c.toShown}"
        HomeLedger.Kind.Filed -> "「${c.name}」 went into folder 「${c.folder}」 (was at ${c.fromShown})"
        HomeLedger.Kind.Gone -> "「${c.name}」 is no longer where it was (${c.fromShown}) and was not seen on any page"
        HomeLedger.Kind.New -> "「${c.name}」 is new at ${c.toShown}"
    }

    /** 接在结束语后面的事实清单(给用户看,中文;同写操作账本的「这一步没能确认」)。没有为 null。 */
    fun appendix(f: Found): String? {
        if (f.none) return null
        val lines = f.changes.take(LISTED).map { "- " + chinese(it) } +
            listOfNotNull("- 还有 ${f.changes.size - LISTED} 处".takeIf { f.changes.size > LISTED }) +
            listOfNotNull(f.pages?.let { "- 桌面页数:${it.replace("->", "→")}" })
        return HEAD + "\n" + lines.joinToString("\n")
    }

    private fun chinese(c: HomeLedger.Change): String = when (c.kind) {
        HomeLedger.Kind.Moved -> "「${c.name}」从${place(c.fromShown)}到了${place(c.toShown)}"
        HomeLedger.Kind.Filed -> "「${c.name}」进了文件夹「${c.folder}」(原来在${place(c.fromShown)})"
        HomeLedger.Kind.Gone -> "「${c.name}」不在原来的${place(c.fromShown)}了,各页都没再读到"
        HomeLedger.Kind.New -> "${place(c.toShown)}多了「${c.name}」"
    }

    private val SPOT = Regex("""^(.*?)\s*r(\d+)c(\d+)$""")
    private val PAGE_NO = Regex("""^p(\d+)$""")
    private val PAGE_BY_CONTENT = Regex("""^page «(.*)»$""")

    /** 「p3 r4c1」→「第 3 页第 4 排第 1 格」;读不到页码的「page «甲, 乙»」→「有「甲、乙」的那一页」;底栏照说。 */
    internal fun place(shown: String?): String {
        val s = shown?.trim().orEmpty()
        if (s.isEmpty()) return "原处"
        if (s == HomeLedger.DOCK) return "底栏"
        val m = SPOT.matchEntire(s)
        val page = (m?.groupValues?.get(1) ?: s).trim()
        val spot = m?.let { "第 ${it.groupValues[2]} 排第 ${it.groupValues[3]} 格" }.orEmpty()
        val where = PAGE_NO.matchEntire(page)?.let { "第 ${it.groupValues[1]} 页" }
            ?: PAGE_BY_CONTENT.matchEntire(page)?.let { "有「${it.groupValues[1].replace(", ", "、")}」的那一页" }
            ?: page
        return where + spot
    }

    const val HEAD = "另外,桌面上还有这几处变动(闲晃逐页读屏核对到的):"
    private const val LISTED = 12
    private const val LONG_NAME = 8
}
