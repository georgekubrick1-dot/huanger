package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 这次任务里桌面相对「第一次读到时」变了什么(ADR 0081 第三轮;复验里报告说错 6 次:2 次说没改动实际改了,3 次漏报副作用,1 次对象说错)。
 * 每一页第一次读到时记下布局作基线,之后每读一次桌面就更新那一页的现状;[lines] 是全桌面的差:谁换了页 / 格、谁不见了、多了什么、
 * 页数变没变。随每次桌面读屏给模型(字段 [FIELD]),任务结束的核查也拿到同一份。只说读到的事实,纯逻辑。
 *
 * 认页:读得到页码按页码;读不到的(荣耀)按页面内容认——和哪一页记着的名字大半相同就是那一页,都不像是新的一页,
 * 像又不够像就不记这一屏并标上 [unsure](宁可少说,不给错的)。
 * 只记正常铺开的桌面页:开着的文件夹、编辑态 / 拖动中缩小的页、小组件列表推不出完整网格,不记。
 * 「正常铺开」按这家桌面第一次读到的那张网格认([Shape]:列数、格宽、第一列的位置):荣耀的编辑态把整页缩小、两边露出邻页,
 * 推出来是 6 列 9 排,没被 [HomeGrid.Grid.shrunk] 认出来,十几个没动的图标被记成「挪了」(复验3 honor_c4a)。对不上这张网格的屏不记。
 *
 * 页的顺序([order]):闲晃自己逐页翻过一遍([HomePages.survey])之后才有。读不到页码的桌面(荣耀)靠它知道「第几页」、
 * 从一页到另一页要翻几下;没翻全时不给页码,照旧用内容标签。
 *
 * 上一个任务改过什么这次任务看不到(「把刚才加的时钟小组件删掉」是另一条消息,复验 vivo 删错成原有的那个):
 * [HomeHistory] 把近一段时间里别的任务记下的变动带过来,列在 [EARLIER] 下。
 */
class HomeLedger(private val history: HomeHistory? = HomeHistory.shared, private val now: () -> Long = System::currentTimeMillis) {
    /** 一样东西在哪:[page] 是页的标签(「p2」、读不到页码时「page «甲, 乙»」、底栏「dock」),[spot] 是格子(「r3c2」)或坐标。 */
    data class Entry(val name: String, val page: String, val spot: String) {
        val where get() = if (page == DOCK) DOCK else "$page $spot"
    }

    private val baseline = LinkedHashMap<String, List<Entry>>()
    private val latest = LinkedHashMap<String, List<Entry>>()
    private var totalFirst: Int? = null
    private var totalLast: Int? = null
    private var lastKey: String? = null
    private var dockSeen = false
    /** 刚读的这一屏是哪一页(标签同 [Entry.page]);不是桌面页、认不准为 null。读不到页码的桌面上,模型靠它知道自己在读过的哪一页上。 */
    private var here: String? = null
    private val earlier: List<HomeHistory.Past> = history?.recent(this, now()).orEmpty()

    /** 这家桌面正常铺开时网格的样子;第一次读到带底栏的桌面页时记下,之后对不上的屏不记。 */
    private data class Shape(val columns: Int, val cellWidth: Int, val firstX: Int) {
        fun like(o: Shape) = columns == o.columns && kotlin.math.abs(cellWidth - o.cellWidth) * 12 <= cellWidth && kotlin.math.abs(firstX - o.firstX) <= SHAPE_TOL
    }
    private var shape: Shape? = null

    /** 各页从前到后的顺序(逐页翻过一遍之后才有);[orderComplete]:两头都翻到了,顺序里的第 N 个就是第 N 页。 */
    var order: List<String> = emptyList()
        private set
    var orderComplete = false
        private set
    /** 放进了哪个文件夹(名字 → 文件夹的说法):工具核对过才记([filed])。 */
    private val folders = HashMap<String, String>()

    /** 有读不准是哪一页的屏没记进来:清单可能不全。 */
    var unsure = false
        private set

    val started get() = baseline.isNotEmpty()

    /** 底栏上的名字(读到过才有)。 */
    val dock: Set<String> get() = latest[DOCK].orEmpty().map { it.name }.toSet()

    private fun names(entries: List<Entry>) = entries.map { it.name }.toSet()

    /** 这一屏的东西(格子区按格,底栏另算);不是正常铺开的桌面页为 null。 */
    private fun read(s: ScreenSnapshot): Pair<HomeGrid.Grid, List<Pair<String, String>>>? {
        if (!s.launcher) return null
        val grid = HomeGrid.of(s)?.takeIf { !it.shrunk } ?: return null
        // 见过带底栏的桌面页之后,没有底栏的网格不是桌面页(vivo 打开着的文件夹自己有页码「1/1」和一格格的图标)
        if (grid.dock.isNotEmpty()) dockSeen = true else if (dockSeen) return null
        val first = grid.cells.firstOrNull() ?: return null
        val sh = Shape(grid.columns, grid.cellWidth, first.x)
        val known = shape
        if (known == null) { if (grid.dock.isNotEmpty()) shape = sh } else if (!known.like(sh)) return null
        val seen = ArrayList<ScreenBoxes.Box>()
        val items = ArrayList<Pair<String, String>>()
        for (c in grid.cells) {
            val b = c.occupant ?: continue
            if (b.name.isEmpty() || seen.any { it === b || it == b }) continue
            seen += b
            items += b.name to "r${c.row}c${c.column}"
        }
        return grid to items
    }

    private fun pageKey(grid: HomeGrid.Grid, items: List<Pair<String, String>>): String? {
        grid.page?.let { return "p${it.number}" }
        // 读不到页码:按内容认
        val mine = items.map { it.first }.toSet()
        if (mine.isEmpty()) return null
        val scored = latest.filterKeys { it != DOCK }.map { (k, v) ->
            val theirs = names(v)
            k to (mine.intersect(theirs).size.toDouble() / mine.union(theirs).size.coerceAtLeast(1))
        }.sortedByDescending { it.second }
        val best = scored.firstOrNull()
        val second = scored.getOrNull(1)?.second ?: 0.0
        return when {
            best == null || best.second < UNLIKE -> "page «${items.take(2).joinToString(", ") { HomeGrid.shown(it.first) }}»"
            best.second >= ALIKE && best.second - second >= MARGIN -> best.first
            else -> null
        }
    }

    /** 读到一屏:是正常铺开的桌面页就记(第一次是基线,之后是现状)。 */
    fun note(s: ScreenSnapshot): String? {
        here = null
        val (grid, items) = read(s) ?: return emptyPage(s)
        val key = pageKey(grid, items)
        if (key == null) { unsure = true; return null }
        here = key
        grid.page?.let { if (totalFirst == null) totalFirst = it.total; totalLast = it.total }
        val entries = items.map { Entry(it.first, key, it.second) }
        if (key !in baseline) {
            // 这一页第一次读到之前已经动过手:别的页基线里有、现在不在原处的东西出现在这里,是挪过来的,不算这一页原有的
            val missing = HashMap<String, Int>()
            for ((k, base) in baseline) {
                val cur = latest[k].orEmpty().groupingBy { it.name }.eachCount()
                for ((name, n) in base.groupingBy { it.name }.eachCount()) {
                    val gone = n - (cur[name] ?: 0)
                    if (gone > 0) missing[name] = (missing[name] ?: 0) + gone
                }
            }
            baseline[key] = entries.filter { e -> (missing[e.name] ?: 0).let { left -> if (left > 0) { missing[e.name] = left - 1; false } else true } }
        }
        latest[key] = entries
        lastKey = key
        // 拖动中临时多出来、现在已经没有了的页不留
        grid.page?.let { p -> latest.keys.filter { k -> k.startsWith("p") && (k.drop(1).toIntOrNull() ?: 0) > p.total }.forEach(latest::remove) }
        val dock = grid.dock.mapIndexed { i, b -> Entry(b.name, DOCK, "#${i + 1}") }
        if (DOCK !in baseline) baseline[DOCK] = dock
        latest[DOCK] = dock
        if (key !in order) { if (order.isNotEmpty()) orderComplete = false }
        history?.put(this, diff().changes, now())
        return key
    }

    /**
     * 一个图标都没有的桌面页(三星的第 4 页):推不出网格,但页码读得到、底栏还是那么几样、格子区里没有带名字的东西,就是空页,照记
     * (不然逐页读到这儿就停了,往这一页挪东西也没有基线)。不满足的不认。
     */
    private fun emptyPage(s: ScreenSnapshot): String? {
        if (!s.launcher || shape == null) return null
        val page = HomeGrid.page(s) ?: return null
        val dock = latest[DOCK]?.takeIf { it.isNotEmpty() } ?: return null
        val boxes = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
        // 底栏还是那么几样(名字后面的通知数会变,按个数和位置认),它上面的格子区里没有带名字的东西。整页的容器(又宽又高)不算
        val low = boxes.filter { it.top >= EMPTY_DOCK_LINE && it.height >= 50 && it.width >= 100 }
        if (low.size != dock.size) return null
        if (boxes.any { it.centerY < low.minOf { d -> d.top } - EMPTY_PAGER_BAND && !(it.width > 900 && it.height > 500) }) return null
        val key = "p${page.number}"
        here = key
        if (totalFirst == null) totalFirst = page.total
        totalLast = page.total
        if (key !in baseline) baseline[key] = emptyList()
        latest[key] = emptyList()
        lastKey = key
        if (key !in order && order.isNotEmpty()) orderComplete = false
        return key
    }

    /** 这一屏是不是读得准的正常桌面页(不记账,只问)。 */
    fun readable(s: ScreenSnapshot): Boolean = read(s) != null

    /**
     * 闲晃自己逐页翻了一遍([HomePages.survey]):[keys] 是从前到后各页的标签;[complete] 为 true 时两头都到了——
     * 这一遍没读到的页已经不在了(拖动中临时多出来的、被删掉的),从现状里去掉。
     */
    fun swept(keys: List<String>, complete: Boolean) {
        order = keys.distinct()
        orderComplete = complete
        if (complete) latest.keys.filter { it != DOCK && it !in keys }.forEach(latest::remove)
        if (complete) unsure = false
    }

    /** 第几页:读得到页码的按页码;读不到的要逐页翻全过才知道。 */
    fun numberOf(key: String): Int? = NUMBERED.matchEntire(key)?.groupValues?.get(1)?.toIntOrNull()
        ?: order.indexOf(key).takeIf { it >= 0 && orderComplete }?.let { it + 1 }

    /** 从 [from] 页到 [to] 页要往后翻几页(负数往前);不知道为 null。 */
    fun steps(from: String, to: String): Int? {
        val a = numberOf(from); val b = numberOf(to)
        if (a != null && b != null) return b - a
        val i = order.indexOf(from); val j = order.indexOf(to)
        return if (i >= 0 && j >= 0) j - i else null
    }

    /** 给模型、给用户看的页的说法:知道是第几页写「p3」,不知道用内容标签。 */
    fun shownPage(key: String): String = if (key == DOCK) DOCK else numberOf(key)?.let { "p$it" } ?: key
    private fun shown(e: Entry): String = if (e.page == DOCK) DOCK else "${shownPage(e.page)} ${e.spot}"

    /** 刚读的这一屏是哪一页(标签);不是读得准的桌面页为 null。 */
    val thisPage: String? get() = here
    /** 最近一次读准的那一页;一页都没读过为 null。文件夹开着时它就是文件夹所在的页。 */
    val lastPage: String? get() = lastKey
    val pagesKnown: List<String> get() = (order + latest.keys.filter { it != DOCK && it !in order })

    /** 现状里叫 [name] 的东西在哪(见 [HomeNames.same]:文件夹按它的名字认);底栏上的也算。 */
    fun find(name: String): List<Entry> = latest.values.flatten().filter { HomeNames.same(it.name, name) }

    /** 这次任务在桌面上读到过叫这个名字的东西(图标、文件夹、小组件)。 */
    /** 各页此刻记着的东西(按页序,文件夹按名字认);没逐页读全时为空。给拖动认「翻到了第几页」用。 */
    fun pageNames(): List<Set<String>> = if (!orderComplete) emptyList() else order.map { k -> on(k).map { HomeNames.ident(it.name) }.toSet() }

    /** 这样东西(文件夹按名字认)任务开始时不在读过的各页上:是本任务里才出现的。还没记过基线时为 false。 */
    fun newThisTask(shown: String): Boolean = started && baseline.values.none { l -> l.any { HomeNames.ident(it.name) == HomeNames.ident(shown) } }

    fun knows(name: String): Boolean = baseline.values.any { l -> l.any { it.name == name } } || latest.values.any { l -> l.any { it.name == name } }

    /** 这一页现状里的东西(没读过为空)。 */
    fun on(key: String): List<Entry> = latest[key].orEmpty()

    /** 各页此刻有什么(逐页翻过之后随 phone_home_screen 给模型:不用它自己翻页找);没读过任何一页为 null。 */
    fun overview(): JsonObject? {
        if (!started) return null
        return buildJsonObject {
            for (key in pagesKnown) put(shownPage(key), on(key).joinToString(", ") { "${it.spot} ${HomeGrid.shown(it.name)}" }.ifEmpty { "(no icons)" })
            on(DOCK).takeIf { it.isNotEmpty() }?.let { d -> put(DOCK, d.joinToString(", ") { HomeGrid.shown(it.name) }) }
        }
    }

    /** 工具核对过 [name] 进了文件夹 [folder](名字):变动里写「进了哪个文件夹」,不写「不见了」。 */
    fun filed(name: String, folder: String) { folders[name] = folder }

    /**
     * 刚把 [name] 从最近读到的那一页带去了别的页(跨页拖动:原来那一页没重读):那一页的现状里去掉它,
     * 免得它既在原处又在新处。要在读到落下的那一页之前调。
     */
    fun carriedAway(name: String) {
        val key = lastKey ?: return
        val entries = latest[key] ?: return
        val i = entries.indexOfFirst { it.name == name }
        if (i >= 0) latest[key] = entries.filterIndexed { j, _ -> j != i }
    }

    enum class Kind { Moved, Filed, Gone, New }

    /** 一处变动:[from] 原来在哪、[to] 现在在哪(页是标签,[fromPage] / [toPage] 是给人看的说法);[folder] 是进了哪个文件夹。 */
    data class Change(val kind: Kind, val name: String, val from: Entry?, val to: Entry?, val fromShown: String?, val toShown: String?, val folder: String? = null)

    class Diff(val changes: List<Change>, val moved: List<String>, val gone: List<String>, val added: List<String>, val pages: String?) {
        val none get() = moved.isEmpty() && gone.isEmpty() && added.isEmpty() && pages == null
    }

    fun diff(): Diff {
        val was = baseline.values.flatten()
        val isNow = latest.values.flatten()
        val moved = ArrayList<String>(); val gone = ArrayList<Entry>(); val added = ArrayList<Entry>()
        val changes = ArrayList<Change>()
        // 同一个文件夹里面的个数变了,读出来的字也变(vivo「文件夹-测试2个应用」→「…3个应用」):按文件夹的名字认,不算换了一样东西
        for (id in (was.map { HomeNames.ident(it.name) } + isNow.map { HomeNames.ident(it.name) }).distinct()) {
            val a = was.filter { HomeNames.ident(it.name) == id }.toMutableList()
            val b = isNow.filter { HomeNames.ident(it.name) == id }.toMutableList()
            val name = (b.firstOrNull() ?: a.first()).name
            // 原处没动的先配掉
            a.toList().forEach { e -> b.firstOrNull { it.page == e.page && it.spot == e.spot }?.let { a.remove(e); b.remove(it) } }
            while (a.isNotEmpty() && b.isNotEmpty()) {
                val from = a.removeAt(0); val to = b.removeAt(0)
                if (from.page == to.page && from.spot == to.spot) continue
                moved += "${HomeGrid.shown(name)}: ${shown(from)} -> ${shown(to)}"
                changes += Change(Kind.Moved, name, from, to, shown(from), shown(to))
            }
            // 工具核对过进了文件夹的:不算「不见了」
            val folder = a.firstNotNullOfOrNull { folders[it.name] }
            if (folder != null) a.toList().forEach { e ->
                a.remove(e)
                moved += "${HomeGrid.shown(name)}: ${shown(e)} -> folder 「$folder」"
                changes += Change(Kind.Filed, name, e, null, shown(e), null, folder)
            }
            gone += a; added += b
        }
        val goneAt = gone.associateBy { it.where }
        gone.forEach { changes += Change(Kind.Gone, it.name, it, null, shown(it), null) }
        added.forEach { changes += Change(Kind.New, it.name, null, it, null, shown(it)) }
        return Diff(
            changes, moved,
            gone.map { "${HomeGrid.shown(it.name)} (was at ${shown(it)})" },
            added.map { e -> "${HomeGrid.shown(e.name)} at ${shown(e)}" + (goneAt[e.where]?.let { " (where ${HomeGrid.shown(it.name)} was)" } ?: "") },
            totalFirst?.let { f -> totalLast?.takeIf { it != f }?.let { "$f -> $it" } },
        )
    }

    /** 给核查、给下一个任务看的几行(没有变动为空)。 */
    fun lines(): List<String> = diff().let { d ->
        d.moved.map { "moved: $it" } + d.gone.map { "no longer seen: $it" } + d.added.map { "new: $it" } + listOfNotNull(d.pages?.let { "pages: $it" })
    }

    /** 给模型看的那一份;还没记过任何一页、也没有上一个任务留下的为 null。 */
    fun json(): JsonObject? {
        val past = earlierLines()
        if (!started && past.isEmpty()) return null
        val d = diff()
        fun list(l: List<String>) = JsonArray(l.take(LISTED).map(::JsonPrimitive) + listOfNotNull(JsonPrimitive("+${l.size - LISTED} more").takeIf { l.size > LISTED }))
        return buildJsonObject {
            if (started) {
                if (d.none) put(SINCE, NONE)
                else put(SINCE, buildJsonObject {
                    if (d.moved.isNotEmpty()) put("moved", list(d.moved))
                    if (d.gone.isNotEmpty()) put("noLongerSeen", list(d.gone))
                    if (d.added.isNotEmpty()) put("new", list(d.added))
                    d.pages?.let { put("pages", it) }
                })
                here?.let { put(PAGE_SHOWN, shownPage(it)) }
                put("pagesRead", JsonArray(pagesKnown.map { JsonPrimitive(shownPage(it)) }))
            }
            if (unsure) put("note", UNSURE_NOTE)
            if (past.isNotEmpty()) put(EARLIER, list(past))
        }
    }

    /**
     * 之前的任务留下的变动里,此刻读到的布局还对得上的那些(复验3:用 adb 还原过的挪动,后面的任务里仍被列出来)。
     * 「挪到 / 多了」:那样东西现在确实在那一页那一格;「不见了」:原来那一页读过了,而且哪一页都没再读到它。
     * 还没读到能核对的那一页时不列——读得准才给。
     */
    private fun earlierLines(): List<String> = earlier.filter { p ->
        val c = p.change
        when (c.kind) {
            Kind.Moved, Kind.New -> c.to?.let { t -> latest[t.page].orEmpty().any { it.name == c.name && it.spot == t.spot } } == true
            Kind.Filed -> c.from?.let { f -> f.page in latest && find(c.name).isEmpty() } == true
            Kind.Gone -> c.from?.let { f -> f.page in latest && find(c.name).isEmpty() } == true
        }
    }.map { p ->
        val c = p.change
        val min = ((now() - p.atMs) / 60_000).coerceAtLeast(0)
        "$min min ago, " + when (c.kind) {
            Kind.Moved -> "moved: ${HomeGrid.shown(c.name)}: ${c.fromShown} -> ${c.toShown}"
            Kind.Filed -> "moved: ${HomeGrid.shown(c.name)}: ${c.fromShown} -> folder 「${c.folder}」"
            Kind.Gone -> "no longer seen: ${HomeGrid.shown(c.name)} (was at ${c.fromShown})"
            Kind.New -> "new: ${HomeGrid.shown(c.name)} at ${c.toShown}"
        }
    }

    companion object {
        private val NUMBERED = Regex("^p(\\d+)$")
        private const val SHAPE_TOL = 18
        const val FIELD = "homeChanges"
        const val SINCE = "sinceTaskStart"
        const val PAGE_SHOWN = "pageShown"
        /** 回桌面时随结果给一次的「各页有什么」(见 [overview])。 */
        const val PAGES = "homePages"
        const val EARLIER = "byEarlierTasks"
        private const val EMPTY_PAGER_BAND = 60
        private const val EMPTY_DOCK_LINE = 800
        const val DOCK = "dock"
        const val NONE = "nothing changed on the pages read so far"
        private const val UNSURE_NOTE = "Some screens could not be matched to a page, so this list may be incomplete."
        private const val ALIKE = 0.6
        private const val UNLIKE = 0.3
        private const val MARGIN = 0.2
        private const val LISTED = 12
    }
}

/**
 * 近一段时间里各个任务在桌面上留下的变动([HomeLedger.Change]),留给之后的任务看:「把刚才加的小组件删掉」里的「刚才」是上一个任务。
 * 只在内存里、只留 [KEEP_MS] 之内的;按记下它的那本账([HomeLedger])区分是谁的,自己的不算「之前的任务」。
 * 给不给模型由后来那本账对着现状定(见 HomeLedger.earlierLines):这里只存。
 */
class HomeHistory {
    private class Rec(val owner: Any, var changes: List<HomeLedger.Change>, var atMs: Long)
    class Past(val change: HomeLedger.Change, val atMs: Long)
    private val recs = ArrayList<Rec>()

    @Synchronized fun put(owner: Any, changes: List<HomeLedger.Change>, nowMs: Long) {
        recs.removeAll { nowMs - it.atMs > KEEP_MS }
        val mine = recs.firstOrNull { it.owner === owner }
        when {
            mine != null -> { mine.changes = changes; mine.atMs = nowMs }
            changes.isNotEmpty() -> recs += Rec(owner, changes, nowMs)
        }
    }

    /** 别的任务留下的,新的在前。 */
    @Synchronized fun recent(asker: Any, nowMs: Long): List<Past> =
        recs.filter { it.owner !== asker && nowMs - it.atMs <= KEEP_MS && it.changes.isNotEmpty() }.sortedByDescending { it.atMs }.take(TASKS)
            .flatMap { r -> r.changes.map { Past(it, r.atMs) } }

    @Synchronized fun clear() = recs.clear()

    companion object {
        const val KEEP_MS = 45 * 60_000L
        private const val TASKS = 3
        val shared = HomeHistory()
    }
}

/**
 * 桌面上的东西按名字认:名字一样;或者那一块是文件夹、它的名字(去掉桌面加的说明)一样。
 * vivo 的文件夹读出来是「文件夹-工具10个应用」「文件夹-影音阅读7个应用，2…」,用户和模型说的是「工具」。纯函数。
 */
object HomeNames {
    private val VIVO_FOLDER = Regex("^文件夹-(.*?)\\d+个应用.*$")

    /** 文件夹的名字(不是这种写法的原样返回)。 */
    fun title(shown: String): String = (VIVO_FOLDER.matchEntire(shown.trim())?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: shown.trim()).let(::unbadged)

    /** 小米把角标读进名字里(「效率办公：3条消息未读」):去掉,数字变了还是它。 */
    private val BADGE = Regex("^(.+?)[：:]\\s*\\d+\\+?\\s*条(?:消息|通知)?未读$")
    internal fun unbadged(s: String): String = BADGE.matchEntire(s)?.groupValues?.get(1)?.trim() ?: s

    /** 读出来的写法明摆着是个文件夹。 */
    fun folderLike(shown: String): Boolean = VIVO_FOLDER.matches(shown.trim())

    fun same(shown: String, wanted: String): Boolean {
        val a = shown.trim(); val b = wanted.trim()
        if (b.isEmpty()) return false
        // 各页清单里的名字截短过(HomeGrid.shown):模型照抄截短的写法也认(r15 13r:「13500001111短信转」)
        return a == b || title(a) == b || title(a) == title(b) || squash(a) == squash(b) || HomeGrid.shown(a) == b || HomeGrid.shown(title(a)) == b
    }

    /** 认同一样东西用的标识:文件夹按名字(里面个数变了还是它),别的按读到的字。 */
    fun ident(shown: String): String = if (folderLike(shown)) "folder:" + title(shown) else unbadged(shown.trim())

    /** 同名的几块是不是同一样东西读出来的几层(整格、图标、底下的字):都在最大那块的范围里(字可以在它下面半格内)就是,给最大那块。 */
    fun oneThing(found: List<ScreenBoxes.Box>): ScreenBoxes.Box? {
        if (found.size < 2) return null
        val big = found.maxByOrNull { it.width * it.height } ?: return null
        return big.takeIf { found.all { it.centerX in big.left..big.right && it.centerY in big.top..(big.bottom + big.height / 2) } }
    }

    internal fun squash(s: String) = s.filterNot { it.isWhitespace() }
}
