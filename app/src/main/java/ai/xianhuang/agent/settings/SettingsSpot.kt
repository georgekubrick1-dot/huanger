package ai.xianhuang.agent.settings

import android.app.NotificationManager
import java.util.IdentityHashMap

/** 要点的那一项是什么样的控件。 */
enum class SpotKind {
    /** 开关、勾选框:这一行里有能切换的控件,目的是打开它。 */
    Toggle,
    /** 单选里的一项(如「仅在使用中允许」):这一行里有单选控件,目的是选中它。 */
    Choice,
    /** 普通一行(点进去、连点几下):版本号、无线调试。不管开没开,找到就指。 */
    Row,
}

/**
 * 跳过去的那一页长什么样(只对跳过去的那一页用;用户自己点进的下一页不按它猜,见 [SpotMatch.find] 的 home)。
 */
enum class SpotPageShape {
    /** 页上有好几个同类开关(频道页、权限页):不按位置猜,只认字。 */
    Any,
    /** 这一页本该只有这一个开关(「闹钟和提醒」、安装未知应用):页上只有一个开关,就是它,不管各家叫它什么。 */
    Single,
    /** 要点的是页首的总开关(应用通知页、被关掉的频道):页上最上面的那个开关。 */
    Main,
}

/**
 * 跳去系统设置时要用户点的那一项(0.7.3.8 用户:「每次进系统设置都要高亮显示引导要点击的选项」)。
 *
 * 认行先看结构(ADR 0065):这一行有没有自己的开关、是不是页上唯一 / 最上面的那个开关;字只作辅助。
 * - [labels]:最终要点的那一项在各家的叫法,只覆盖能确认的;对不上时靠 [shape] 和「共有的字」兜底,兜不住就不画。
 * - [via]:通往它的那几行(如「权限」「麦克风」「全部参数与信息」),只认整句。用户点进下一页后再按同一张表找,一页一页领过去。
 * - [key]:原版设置的高亮键(`:settings:fragment_args_key`),系统自己闪一下那一行;认不出的系统忽略它,不影响打开。
 * - [knownOff]:跳过来就是因为这一项没开(读得到的缺项)。按「共有的字」兜底时不认已经开着的行。读不到开没开(品牌开关)为 false。
 * - [grant]:这一项是闲晃自己的哪项授权;闲晃自己读得到开没开,开了就收框(有的系统不把这个开关交给无障碍,页上看不出开没开)。
 * - [appRow]:机型给的是应用列表页时,本应用那一行(按应用名认)。只在节点树里带开关的行里认:授权页页头也写着应用名,
 *   截图认字([SpotOcr])看不到开关,不认它。
 * - [thenVia]:[labels] 是得先开着的总开关(小米应用级「悬浮通知」关着时,频道页上根本没有那一行):跳过去的那一页上它没开就框它,
 *   已经开着就接着按 [via] 指下一步(那个频道),不当作「已经开着、什么都不画」。
 * - [mayHide]:这一项在有的系统上会整行不显示(上一级的同名总开关关着时)。跳过去的那一页读得到、却没有这一行时,
 *   说一句并记下这台手机要先去上一级([SpotHint.rowMissing]),不靠事先按品牌填表。
 *
 * 只描述「找哪一行」,怎么画见 [SettingsSpotlight];纯数据,单测见 SettingsSpotTest。
 */
data class SettingsSpot(
    val labels: List<String>,
    val via: List<String> = emptyList(),
    val key: String? = null,
    val kind: SpotKind = SpotKind.Toggle,
    val shape: SpotPageShape = SpotPageShape.Any,
    val knownOff: Boolean = kind != SpotKind.Row,
    val grant: SpotGrant? = null,
    val appRow: String? = null,
    val thenVia: Boolean = false,
    val mayHide: Boolean = false,
) {
    /** 要点的是开关或单选、目的是打开 / 选中它:已经开着的不画(画了会让人以为要去关),也不再往后找通往它的那一行。 */
    val turnOn: Boolean get() = kind != SpotKind.Row
}

/** 要用户打开的这一项是闲晃自己的哪项授权(闲晃自己读得到,见 [SettingsSpot.grant])。 */
sealed interface SpotGrant {
    data object Notifications : SpotGrant
    data object ExactAlarm : SpotGrant
    data object InstallPackages : SpotGrant
    /** 运行时权限,任一项给了就算。 */
    data class Permission(val names: List<String>) : SpotGrant
}

/** 屏幕坐标里的一块。 */
data class SpotRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val empty: Boolean get() = right <= left || bottom <= top
    val height: Int get() = bottom - top
}

/**
 * 读到的一页设置(无障碍节点树的纯数据副本):手机上由 [SettingsSpotlight] 从无障碍节点抄出来,单测从回归证据里的节点树读。
 * [text]、[desc] 是控件的文字和无障碍说明;[cls] 是控件类名(看是不是单选);[visible] 是对用户可见(滚出去的为 false);
 * [scrollable] 是这个控件此刻还能滚(内容比它露出来的多)。
 */
data class SpotNode(
    val text: String? = null,
    val desc: String? = null,
    val cls: String = "",
    val id: String? = null,
    val bounds: SpotRect,
    val clickable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val visible: Boolean = true,
    val children: List<SpotNode> = emptyList(),
    val scrollable: Boolean = false,
)

/**
 * 页上的一行。[text] 是这一行的标题(行里第一段字),[texts] 是行里所有的字(含开关自己的无障碍说明)。
 * [checked] 为 null 是这一行没有开关、单选;[radio] 是单选。[visible] 为 false 是这一行在树里但不在屏幕上(要滑一下才看得到)。
 */
data class SpotRow(
    val text: String,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val clickable: Boolean,
    val checked: Boolean? = null,
    val texts: List<String> = listOf(text),
    val radio: Boolean = false,
    val visible: Boolean = true,
) {
    val control: Boolean get() = checked != null
}

/**
 * 一页理出来的样子:[rows] 是行;[hidden] 是列表里空出来的、没交给无障碍的那几行的位置
 * (列表里上下两项之间空着一行高的地方。有的系统不把敏感的授权开关交给无障碍服务,节点树里没有这一行,见 ADR 0065)。
 */
data class SpotPage(
    val rows: List<SpotRow>, val hidden: List<SpotRect> = emptyList(),
    /** 这一页还能滚:有没露出来的部分(滑出去的行有的系统直接从节点树里拿掉),眼前读到的不是整页。 */
    val scrollable: Boolean = false,
)

/** 从一页的节点树里理出「行」:开关、单选和它旁边的字归成一行;其他能点的、带字的归成入口行。 */
object SpotRows {
    /** 字往上找几层能点的那一行;开关往上找几层它的字。 */
    private const val UP = 4
    private const val TEXT_MAX = 40
    /** 比屏幕高度的这一份还高的不算一行(往上找过头,找到了整页)。 */
    private const val ROW_MAX_SHARE = 0.45

    fun of(root: SpotNode, screenHeight: Int): List<SpotRow> {
        val parent = IdentityHashMap<SpotNode, SpotNode>()
        val order = ArrayList<SpotNode>()
        val controls = IdentityHashMap<SpotNode, Int>()
        fun walk(n: SpotNode): Int {
            order += n
            var count = if (n.checkable) 1 else 0
            for (c in n.children) { parent[c] = n; count += walk(c) }
            controls[n] = count
            return count
        }
        walk(root)
        fun only(n: SpotNode) = (controls[n] ?: 0) <= 1
        val maxHeight = (screenHeight * ROW_MAX_SHARE).toInt()
        val rows = ArrayList<Pair<Int, SpotRow>>()
        val taken = java.util.Collections.newSetFromMap(IdentityHashMap<SpotNode, Boolean>())

        // 开关、单选:往上找到除了它自己还有字、且只装着这一个控件的那一层(它的标题);再往上找到能点的那一行(仍只装着它)
        for (c in order.filter { it.checkable }) {
            var a = c
            var steps = 0
            var titled = otherText(c, c)
            while (!titled && steps++ < UP) {
                val p = parent[a] ?: break
                if (!only(p) || p.bounds.height > maxHeight) break
                a = p
                titled = otherText(a, c)
            }
            if (!titled) {
                if (label(c) == null) continue // 开关旁边、身上都没有字:说不清它是什么,不认
                a = c
            }
            var r = a
            steps = 0
            while (!r.clickable && steps++ < UP) {
                val p = parent[r] ?: break
                if (!only(p) || p.bounds.height > maxHeight) break
                r = p
            }
            val row = if (r.clickable) r else a
            if (row.bounds.height > maxHeight || !taken.add(row)) continue
            val texts = textsOf(row)
            rows += order.indexOf(row) to SpotRow(texts.first(), row.bounds.left, row.bounds.top, row.bounds.right, row.bounds.bottom,
                clickable = true, checked = c.checked, texts = texts, radio = radioLike(c), visible = c.visible && row.visible)
        }

        // 入口:带字的节点往上找最近的能点的那一层,里面没有开关
        for (n in order) {
            if (n.checkable || label(n) == null) continue
            var r: SpotNode? = n
            var steps = 0
            while (r != null && !r.clickable && steps++ < UP) r = parent[r]
            if (r == null || !r.clickable || (controls[r] ?: 0) > 0 || r.bounds.height > maxHeight || !taken.add(r)) continue
            val texts = textsOf(r)
            rows += order.indexOf(r) to SpotRow(texts.first(), r.bounds.left, r.bounds.top, r.bounds.right, r.bounds.bottom,
                clickable = true, texts = texts, visible = r.visible)
        }
        return rows.sortedBy { it.first }.map { it.second }
    }

    /** 理出行,再看列表里空出来的地方([SpotPage.hidden])。 */
    fun page(root: SpotNode, screenHeight: Int): SpotPage = SpotPage(of(root, screenHeight), hidden(root, screenHeight), scrollable(root))

    private fun scrollable(n: SpotNode): Boolean = n.scrollable || n.children.any(::scrollable)

    /** 空出来的一行:高度在屏幕高度的这两份之间(比上下留白高,比整块空白矮)。 */
    private const val GAP_MIN_SHARE = 0.035
    private const val GAP_MAX_SHARE = 0.12

    /**
     * 列表(RecyclerView、ListView)里各项是上下挨着排的;上下两项之间(或列表顶和第一项之间)空出一行高,那里就有一项没交给无障碍。
     * 只看占列表大半宽、不到半高的项(滚动条、索引条这类不算)。列表最后一项下面的空白不算。
     */
    fun hidden(root: SpotNode, screenHeight: Int): List<SpotRect> {
        val out = ArrayList<SpotRect>()
        val min = (screenHeight * GAP_MIN_SHARE).toInt()
        val max = (screenHeight * GAP_MAX_SHARE).toInt()
        fun walk(n: SpotNode) {
            if (n.cls.endsWith("RecyclerView") || n.cls.endsWith("ListView")) {
                val width = n.bounds.right - n.bounds.left
                val items = n.children.filter { (it.bounds.right - it.bounds.left) * 2 >= width && it.bounds.height * 2 < n.bounds.height }
                    .sortedBy { it.bounds.top }
                if (items.isNotEmpty()) {
                    val left = items.minOf { it.bounds.left }
                    val right = items.maxOf { it.bounds.right }
                    var cursor = n.bounds.top
                    for (item in items) {
                        val gap = item.bounds.top - cursor
                        if (gap in min..max) out += SpotRect(left, cursor, right, item.bounds.top)
                        cursor = maxOf(cursor, item.bounds.bottom)
                    }
                }
            }
            n.children.forEach(::walk)
        }
        walk(root)
        return out
    }

    /** [n] 里除了 [control] 自己以外有没有字。 */
    private fun otherText(n: SpotNode, control: SpotNode): Boolean =
        (n !== control && label(n) != null) || n.children.any { otherText(it, control) }

    /** 单选:类名带 RadioButton(勾选框、开关都算开关)。 */
    private fun radioLike(n: SpotNode) = n.cls.contains("RadioButton", ignoreCase = true)

    private fun label(n: SpotNode): String? =
        (n.text?.trim()?.takeIf { it.isNotEmpty() } ?: n.desc?.trim()?.takeIf { it.isNotEmpty() })?.takeIf { it.length <= TEXT_MAX }

    /** [n] 和它里面所有的字,按树的先后。 */
    private fun textsOf(n: SpotNode): List<String> {
        val out = ArrayList<String>()
        fun walk(x: SpotNode) {
            label(x)?.let { if (it !in out) out += it }
            x.children.forEach(::walk)
        }
        walk(n)
        return out
    }
}

/** 一页上找到的结果。 */
sealed interface SpotFind {
    /** 在这一行外面画框;[how] 是怎么认出来的(日志、单测用)。 */
    data class Frame(val row: SpotRow, val how: String) : SpotFind
    /** 那一行在树里、不在屏幕上:在屏幕边上提示往哪边滑([down] 为往下),滑进来再画框。 */
    data class Scroll(val row: SpotRow, val down: Boolean, val how: String) : SpotFind
    /** 要打开的那一项已经开着:什么都不画,也不往后指别的。 */
    data object AlreadyOn : SpotFind
    /** 这一页上没有认得准的那一行:不画。 */
    data object Nothing : SpotFind

    /** 要在屏幕上画东西(框或「往下滑」)。 */
    val draws: Boolean get() = this is Frame || this is Scroll
}

/** 画在哪一页(窗口号)上的哪个结果。 */
data class SpotShown(val window: Int, val found: SpotFind)

/**
 * 观察循环里「这一次读到了什么 → 屏上该画什么」的决定(ADR 0065)。[shown] 是此刻该画的,null 为什么都不画。
 * - 换了一页(窗口号变了)、页面滚动、最上面不是设置页:旧框马上撤,不留在原来的屏幕位置上;
 * - 画框要连着两次读到一样的才画(页面滑进来时读到的位置是动画中途的);不画的结果马上收;
 * - 还是刚才那一页、但系统不再让读(有的授权页打开一会儿后整页不交给无障碍):留着这一页上核对过的框,
 *   这项授权已经给了就收;还没核对过的不补画。
 */
class SpotTracker {
    /** 跳过去的那一页:第一个读到的设置窗口。 */
    var home: Int? = null
        private set
    var shown: SpotShown? = null
        private set
    /** 认出来、还等再读一次核对的。 */
    var pending: SpotShown? = null
        private set
    /** 这一页上核对过的结果(框因窗口事件撤下时还记着;页面滚动、换页、读到不一样的就作废)。 */
    private var confirmed: SpotShown? = null
    /** 上一次读到的是哪一页。 */
    private var readWindow: Int? = null

    /** 这一页是不是跳过去的那一页(第一次读到的设置窗口就是)。 */
    fun isHome(window: Int): Boolean {
        if (home == null) home = window
        return window == home
    }

    /**
     * 设置页有动静:旧框先撤,等重新读。[scrolled] 为页面滚动(核对过的位置作废);
     * 否则是窗口事件(有的页面打开后还会再发几次,页面不一定动了),核对过的先记着,下一次读到一样的马上画回来。
     * 还没核对的留着,下一次读到一样的照样算数。
     */
    fun moved(scrolled: Boolean) {
        shown = null
        if (scrolled) confirmed = null
    }

    /** 最上面不是设置页,或读不到最上面是谁。 */
    fun away() {
        shown = null
        pending = null
        confirmed = null
        readWindow = null
    }

    /** 读到 [window] 这一页,认出来 [found]。 */
    fun read(window: Int, found: SpotFind) {
        readWindow = window
        val now = SpotShown(window, found)
        if (shown != null && shown?.window != window) shown = null
        when {
            !found.draws -> { shown = null; pending = null; confirmed = null }
            shown == now -> pending = null
            pending == now || confirmed == now -> { shown = now; confirmed = now; pending = null }
            else -> { shown = null; confirmed = null; pending = now }
        }
    }

    /** 这一页上核对过的结果还作数(没滚动、没换页):这一页读不到了就照它画,不必再认字。 */
    fun keeps(window: Int): Boolean = readWindow == window && confirmed?.window == window

    /**
     * 最上面还是 [window],但读不到它的内容了:留着这一页上核对过的框(授权已给就收),还没核对的不补画。
     * 不是刚才读过的那一页时当作离开([away])。
     */
    fun unreadable(window: Int, granted: Boolean) {
        if (window != readWindow) return away()
        pending = null
        if (granted) confirmed = null
        shown = confirmed?.takeIf { it.window == window }
    }
}

/** 在一页读到的行里挑要画框的那一行:认不准就不画,不乱指。 */
object SpotMatch {
    /** 去掉空白、引号、书名号和末尾冒号再比,大小写不论:「USB 调试」「USB调试」、“闲晃”/「闲晃」算同一个。 */
    fun normalize(s: String): String = s.lowercase().filterNot { it.isWhitespace() || it in IGNORED }

    private const val IGNORED = "\"'“”‘’「」『』《》:："
    /** 共有的字:含汉字的至少两个字;纯字母数字的至少这么长。 */
    private const val SHARED_CJK = 2
    private const val SHARED_LATIN = 4

    /**
     * 在 [rows] 里找 [spot] 要点的那一行。[home] 是跳过去的那一页(不是用户自己又点进去的页):只在这一页按 [SettingsSpot.shape] 认。
     * [viewTop]、[viewBottom] 是这一页窗口在屏幕上的上下边,之外的行要滑一下才看得到。
     *
     * 顺序(ADR 0065):
     * 1. 要点的是开关 / 单选时,只在带开关的行里找:跳过去那一页只有一个开关([SpotPageShape.Single])就是它;
     *    这一页一个开关都没交给无障碍、列表里恰好空出一行([SpotPage.hidden]),就是空出的那一行;
     *    再按叫法整句对(连同 [SettingsSpot.appRow]);再看页首总开关([SpotPageShape.Main]);最后(只在跳过去的那一页)看「共有的字」:
     *    行的标题和各家叫法共有一段字,这段字页上别的开关行都没有,也不是各家叫法里大半都有的类别词(「通知」),
     *    且只有这一行这样。
     *    找到的这一项已经开着就什么也不画、也不往后找。
     * 2. 普通一行([SpotKind.Row]):按叫法整句对,开关行、入口行都算。
     * 3. 都没有:按 [SettingsSpot.via] 的先后找通往它的入口行(整句对上)。
     */
    fun find(page: SpotPage, spot: SettingsSpot, viewTop: Int, viewBottom: Int, home: Boolean): SpotFind {
        val usable = page.rows.filter { !SpotRect(it.left, it.top, it.right, it.bottom).empty }
        // 总开关已经开着([SettingsSpot.thenVia],只在跳过去的那一页):不停在这里,接着按 via 指下一步
        var gateOn = false
        fun result(row: SpotRow, how: String): SpotFind? = when {
            spot.turnOn && row.checked == true -> if (spot.thenVia && home) { gateOn = true; null } else SpotFind.AlreadyOn
            row.visible && row.bottom > viewTop && row.top < viewBottom -> SpotFind.Frame(row, how)
            else -> SpotFind.Scroll(row, down = (row.top + row.bottom) / 2 >= (viewTop + viewBottom) / 2, how)
        }
        fun exact(candidates: List<SpotRow>, labels: List<String>): SpotRow? {
            for (label in labels) {
                val want = normalize(label)
                if (want.isEmpty()) continue
                val hits = candidates.filter { r -> r.texts.any { normalize(it) == want } }
                // 同名几行:先看屏幕里的,再取最上面的
                hits.filter { it.visible }.minByOrNull { it.top }?.let { return it }
                hits.minByOrNull { it.top }?.let { return it }
            }
            return null
        }

        run {
            if (spot.kind == SpotKind.Row) {
                exact(usable, spot.labels)?.let { return result(it, "label") ?: return@run }
            } else {
                val controls = usable.filter { it.control }
                // 认位置、认共有的字时只看同一类控件:要开关就不看单选,要单选就只看单选
                val pool = controls.filter { if (spot.kind == SpotKind.Choice) it.radio else !it.radio }
                if (home && spot.shape == SpotPageShape.Single) {
                    pool.singleOrNull()?.let { return result(it, "single") ?: return@run }
                    // 这一页本该只有一个开关,树里却一个开关都没有、列表里恰好空出一行:系统没把这个开关交给无障碍,就是空出的那一行
                    val gap = page.hidden.singleOrNull()
                    if (controls.isEmpty() && spot.kind == SpotKind.Toggle && gap != null)
                        return result(SpotRow("", gap.left, gap.top, gap.right, gap.bottom, clickable = true, texts = emptyList()), "hidden") ?: return@run
                }
                exact(controls, spot.labels + listOfNotNull(spot.appRow))?.let { return result(it, "label") ?: return@run }
                if (home && spot.shape == SpotPageShape.Main) pool.minByOrNull { it.top }?.let { return result(it, "main") ?: return@run }
                // 「共有的字」证据弱(两个字就够),只在跳过去的那一页用:用户自己点进的别的页上本来就未必有这一项
                if (home) shared(controls, pool, spot)?.let { return result(it, "shared") ?: return@run }
            }
        }
        exact(usable.filter { !it.control }, spot.via)?.let { row -> return result(row, "via") ?: SpotFind.AlreadyOn }
        return if (gateOn) SpotFind.AlreadyOn else SpotFind.Nothing
    }

    /** 「共有的字」兜底(各家叫法对不上时):见 [find] 第 1 条。认不出唯一的一行就是 null。 */
    private fun shared(controls: List<SpotRow>, pool: List<SpotRow>, spot: SettingsSpot): SpotRow? {
        val labels = spot.labels.map(::normalize).filter { it.isNotEmpty() }
        val scored = pool.filter { !(spot.knownOff && it.checked == true) }.mapNotNull { row ->
            val title = normalize(row.text)
            val others = controls.filter { it !== row }.map { normalize(it.text) }
            val best = parts(title).filter { part ->
                labels.any { part in it } && others.none { part in it } && !categoryWord(part, labels)
            }.maxOfOrNull { it.length } ?: return@mapNotNull null
            row to best
        }
        val top = scored.maxOfOrNull { it.second } ?: return null
        return scored.filter { it.second == top }.singleOrNull()?.first
    }

    /** [s] 里够长的各段(含汉字的至少 [SHARED_CJK] 个字,否则至少 [SHARED_LATIN] 个)。 */
    private fun parts(s: String): Set<String> {
        val out = HashSet<String>()
        for (i in s.indices) for (j in i + 1..s.length) {
            val p = s.substring(i, j)
            if (p.length >= (if (p.any(::cjk)) SHARED_CJK else SHARED_LATIN)) out += p
        }
        return out
    }

    /** 同一种文字的叫法里过半都有这段字:它说的是类别(「通知」「允许」),不是这一项。 */
    private fun categoryWord(part: String, labels: List<String>): Boolean {
        val same = labels.filter { l -> l.any(::cjk) == part.any(::cjk) }
        return same.isNotEmpty() && same.count { part in it } * 2 > same.size
    }

    private fun cjk(c: Char) = c in '一'..'鿿' || c in '㐀'..'䶿'
}

/**
 * 画不了框时用一句话说要找哪一项(系统自己的高亮键照带):无障碍没开(精简商店包里本来就没有),
 * 或这一页整页读不到、又认不了字(精简商店包不带认字模型、安卓 13 及以下)。没有不带模型的认字办法,只能照实说。
 */
object SpotHint {
    /** 要不要说:看得到节点树、认得了字的页照常画框,不说。 */
    fun needed(accessibilityOn: Boolean, unreadablePage: Boolean, textReading: Boolean): Boolean =
        !accessibilityOn || (unreadablePage && !textReading)

    /**
     * 跳过去的那一页([home])读得到,却没有要找的那一行([SettingsSpot.mayHide] 的项,如频道里的「悬浮通知」):
     * 页上有别的开关(页面确实读出来了)、没有没交给无障碍的空行(三星把开关行藏起来,那是读不到,不是没有),
     * 找的结果是什么都没有([SpotFind.Nothing];已经开着、要滑一下才看到的都不算)。
     * 还要这一页是看全了的:页面还能滚([SpotPage.scrollable])就有没露出来的部分,那一行可能只是滑出去了
     * (vivo 把滑出屏幕的行从节点树里拿掉,0.7.3.11 回归里那一项开着、滑走后被说成没有),不下结论。
     * 这只看眼前这一次读到的;连着几次、之前见没见过、滑没滑过由 [MissingRow] 管。
     */
    fun rowMissing(page: SpotPage, spot: SettingsSpot, found: SpotFind, home: Boolean): Boolean =
        home && spot.mayHide && found == SpotFind.Nothing && page.hidden.isEmpty() && !page.scrollable && page.rows.any { it.control }

    /** 照设置界面的语言([chinese])挑这一项的叫法:各家叫法里第一个同一种文字的(本机品牌的排在前面);没有就为 null。 */
    fun label(spot: SettingsSpot, chinese: Boolean): String? =
        spot.labels.firstOrNull { l -> l.any { it in '一'..'鿿' } == chinese && l.isNotBlank() }
}

/**
 * 「跳过去的那一页上没有要找的那一行」要看全了才下结论(一趟跳转一个):
 * - 连着 [reads] 次读到 [SpotHint.rowMissing] 才算(页面常分几次刷出来);
 * - 这一趟里在跳过去的那一页上见到过那一行(画过框、读到它开着、提示过往哪边滑),之后不见了是滑走了,不是没有,这一趟不再下结论;
 * - 这一趟里用户滑过页面,同样不再下结论(有的系统不报页面还能不能滚)。
 * 宁可不说,也不说错话:说了还会记下这台手机以后换一条路走([AgendaHeadsUp.noteGate])。
 */
class MissingRow(private val reads: Int) {
    private var ruledOut = false
    private var count = 0

    /** 用户滑了页面。 */
    fun scrolled() { ruledOut = true; count = 0 }

    /** 读了一次页面;返回 true 是可以下结论了。 */
    fun read(page: SpotPage, spot: SettingsSpot, found: SpotFind, home: Boolean): Boolean {
        if (home && found != SpotFind.Nothing) ruledOut = true
        count = if (!ruledOut && SpotHint.rowMissing(page, spot, found, home)) count + 1 else 0
        return count >= reads
    }
}

/** 截图上认出来的一行字(屏幕坐标)。 */
data class SpotLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val height: Int get() = bottom - top
}

/**
 * 整页读不到节点树时按截图上认出来的字找那一行(ADR 0065 补记:小米 HyperOS 的「闹钟和提醒」授权页、应用通知页
 * 整页不交给无障碍服务,截这一页的窗口在本机认字)。只认字、不认结构(看不到开关):
 * - 先按 [SettingsSpot.labels]、再按 [SettingsSpot.via] 的先后,找和某个叫法一样的那一行字。认字会错一两个字
 *   (「允许逼知」「允许设置闹钟和提」),每 [CHARS_PER_ERROR] 个字容一个错,两三个字的叫法要一字不差;
 *   错得一样少的有不止一行就不认这个叫法(一字不差的同名几行照节点树那样取最上面的);
 * - 比页上各行标题的字高出一半的大字不认:那是页头(应用名、页名),画在页头上算错;
 * - 那一行的范围:这行字连同紧贴在它下面、左边对齐的小字(说明),上下各留到和邻近那行字间隔的一半
 *   (最多字高的 [PAD] 倍),左右占满这一页。
 * 屏上没有的行看不到,不提示滑动;开没开看不出,只靠 [SettingsSpot.grant] 收框。
 */
object SpotOcr {
    private const val CHARS_PER_ERROR = 4
    private const val TITLE_RATIO = 1.5
    private const val SUBTITLE_GAP = 0.6
    private const val PAD = 1.25
    /**
     * 画面的粗样子里一格的平均亮度差过这么多算这一格变了(滚动条淡出、按下时的浅灰底差得少,不算);
     * 变了的格子过这么多(千分比)算画面变了。
     */
    private const val CELL_DIFF = 16
    private const val CHANGED_PER_MILLE = 10
    /** 彩色:最亮和最暗的颜色分量差过这么多;开着的开关那一截里彩色的点至少占这么多(二十分之几)。 */
    private const val CHROMA = 96
    private const val ON_TWENTIETHS = 1

    /**
     * 截图上一行右边开关那一截(ARGB 像素)看着是不是开着:开着的开关是彩色的(系统的强调色),关着、不能点的是灰的,
     * 字是黑、灰的。截图认字的页上读不到开关开没开,只能这样看;看不出来(没有彩色)当没开。
     */
    fun looksOn(pixels: IntArray): Boolean {
        if (pixels.isEmpty()) return false
        val colored = pixels.count { p ->
            val r = p shr 16 and 0xff
            val g = p shr 8 and 0xff
            val b = p and 0xff
            maxOf(r, g, b) - minOf(r, g, b) >= CHROMA
        }
        return colored * 20 >= pixels.size * ON_TWENTIETHS
    }

    /**
     * 两张截图看上去是不是同一个画面(没滚动、没换内容)。[before]、[after] 是 [columns] 列的格子(每格的平均亮度),
     * 截图 [width]×[height]。格子中心在已经框住的那一行 [framed] 里的不算:那一行自己的变化(系统原版高亮的底色淡出、
     * 开关拨动)不是换了画面;滚动时那一行外面的字也跟着动。
     */
    fun sameScreen(before: IntArray, after: IntArray, columns: Int, width: Int, height: Int, framed: SpotRow?): Boolean {
        if (before.size != after.size || columns <= 0) return false
        val rowsOfCells = before.size / columns
        val changed = before.indices.count { i ->
            if (framed != null) {
                val x = (i % columns * 2 + 1) * width / (columns * 2)
                val y = (i / columns * 2 + 1) * height / (rowsOfCells * 2)
                if (x in framed.left..framed.right && y in framed.top..framed.bottom) return@count false
            }
            kotlin.math.abs(before[i] - after[i]) > CELL_DIFF
        }
        return changed * 1000 <= before.size * CHANGED_PER_MILLE
    }

    /** [viewLeft]、[viewRight] 是这一页窗口在屏幕上的左右边。开没开不看(当没开),见 [pick]。 */
    fun find(lines: List<SpotLine>, spot: SettingsSpot, viewLeft: Int, viewRight: Int): SpotFind =
        pick(lines, spot, viewLeft, viewRight, home = true) { false }

    /**
     * 先按 [SettingsSpot.labels] 找那一行:[on] 说它的开关已经开着时不画([SpotFind.AlreadyOn]);
     * 是得先开着的总开关([SettingsSpot.thenVia])、又在跳过去的那一页([home])时,接着按 [SettingsSpot.via] 指下一步。
     * 通往它的那几行([SettingsSpot.via],how 为 ocr-via)不看开没开。
     */
    fun pick(lines: List<SpotLine>, spot: SettingsSpot, viewLeft: Int, viewRight: Int, home: Boolean, on: (SpotRow) -> Boolean): SpotFind {
        val usable = lines.filter { it.bottom > it.top && clean(it.text).isNotEmpty() }
        if (usable.isEmpty()) return SpotFind.Nothing
        // 页上的说明小字常比各行标题多,拿高的那四分之一来比
        val heights = usable.map { it.height }.sorted()
        val usual = heights[heights.size * 3 / 4]
        val body = usable.filter { it.height <= usual * TITLE_RATIO }
        var gateOn = false
        for (label in spot.labels) {
            val hit = match(body, label) ?: continue
            val row = row(usable, hit, label, viewLeft, viewRight)
            if (!(spot.turnOn && on(row))) return SpotFind.Frame(row, "ocr")
            if (!(spot.thenVia && home)) return SpotFind.AlreadyOn
            gateOn = true
            break
        }
        for (label in spot.via) {
            val hit = match(body, label) ?: continue
            return SpotFind.Frame(row(usable, hit, label, viewLeft, viewRight), "ocr-via")
        }
        return if (gateOn) SpotFind.AlreadyOn else SpotFind.Nothing
    }

    /** 只留字母、数字和汉字再比(认字常把开关边、光标认成「|」),大小写不论。 */
    fun clean(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    /** 两段字差几个字(增、删、换各算一个)。 */
    fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    private fun match(lines: List<SpotLine>, label: String): SpotLine? {
        val want = clean(label)
        if (want.isEmpty()) return null
        val allowed = want.length / CHARS_PER_ERROR
        val scored = lines.map { it to distance(clean(it.text), want) }.filter { it.second <= allowed }
        val best = scored.minOfOrNull { it.second } ?: return null
        // 两套识别模型可能把同一行各认一遍:上下重叠的算同一行
        val hits = ArrayList<SpotLine>()
        for (l in scored.filter { it.second == best }.map { it.first }.sortedBy { it.top }) {
            if (hits.none { it.top < l.bottom && l.top < it.bottom }) hits += l
        }
        return if (best == 0) hits.first() else hits.singleOrNull()
    }

    /** 行的标题记成对上的那个叫法(认字每次可能错得不一样,记认出来的字会让前后两次对不上、核对不过)。 */
    private fun row(lines: List<SpotLine>, hit: SpotLine, label: String, viewLeft: Int, viewRight: Int): SpotRow {
        val h = hit.height
        var bottom = hit.bottom
        while (true) {
            val next = lines.filter {
                it !== hit && it.top >= bottom - h / 4 && it.bottom > bottom &&
                    it.top - bottom <= h * SUBTITLE_GAP && kotlin.math.abs(it.left - hit.left) <= h / 2
            }.minByOrNull { it.top } ?: break
            bottom = next.bottom
        }
        val above = lines.filter { it.bottom <= hit.top + h / 4 && it !== hit }.maxOfOrNull { it.bottom }
        val below = lines.filter { it.top >= bottom - h / 4 && it.bottom > bottom }.minOfOrNull { it.top }
        val cap = (h * PAD).toInt()
        val top = hit.top - (above?.let { minOf(cap, (hit.top - it) / 2) } ?: cap)
        val end = bottom + (below?.let { minOf(cap, (it - bottom) / 2) } ?: cap)
        return SpotRow(label, viewLeft, top, viewRight, end, clickable = true)
    }
}

/** 各个入口「缺哪一项 → 跳哪一页 → 高亮哪一行」。只放能确认要点什么的;拿不准的(Wi-Fi 页、受限制的设置)不给。 */
object SettingsSpots {
    /** 应用通知总页的总开关(页首那一个)。原版 13 起这一行叫「所有“<应用名>”通知」;小米、三星、荣耀等叫「允许通知」。 */
    fun appNotifications(appName: String) = SettingsSpot(listOf(
        "允许通知", "所有“$appName”通知", "显示通知", "Allow notifications", "All $appName notifications", "Show notifications",
    ), key = "block", shape = SpotPageShape.Main, grant = SpotGrant.Notifications)

    /** 频道页:频道被关([NotificationManager.IMPORTANCE_NONE])点页首的频道开关;调低了点会弹出的那个开关(各家叫法见 [HeadsUpSwitch])。 */
    fun channel(switch: HeadsUpSwitch, importance: Int?) =
        if (importance == NotificationManager.IMPORTANCE_NONE)
            SettingsSpot(listOf("允许通知", "显示通知", "Allow notifications", "Show notifications"), shape = SpotPageShape.Main)
        else SettingsSpot(popUpLabels(switch), key = "high_importance", mayHide = switch.hiddenSwitch)

    /**
     * 「去开启」要让频道弹出来时去哪一页、点哪一项。频道被关掉的,或这家频道里的弹出开关不受应用级总开关管的,直接去频道页;
     * 受管的([HeadsUpSwitch.appGate],小米:应用级「悬浮通知」关着时频道页上没有这一行)先去应用通知页:
     * 应用级的没开就框它,开着就框名为 [channelName] 的频道,用户点进去再框频道里的那一项。
     * [gateSeen]:这台手机上去过频道页、页上没有那一行(见 [SpotHint.rowMissing],[AgendaHeadsUp.gateSeen]),也照受管的走;
     * 这样没实机核对过的机型不用先填表。
     */
    fun channelRoute(switch: HeadsUpSwitch, importance: Int?, channelName: String, gateSeen: Boolean = false): ChannelRoute =
        if ((switch.appGate || gateSeen) && importance != NotificationManager.IMPORTANCE_NONE)
            ChannelRoute(viaAppPage = true, spot = SettingsSpot(popUpLabels(switch), via = listOf(channelName), knownOff = false, thenVia = true))
        else ChannelRoute(viaAppPage = false, spot = channel(switch, importance))

    /** [viaAppPage] 为 true 时打开应用通知页,否则打开频道页;[spot] 是那一页上点哪一项。 */
    data class ChannelRoute(val viaAppPage: Boolean, val spot: SettingsSpot)

    /** 只差读不到的品牌开关:应用通知页上那个开关(开着就不画)。开没开闲晃读不到。 */
    fun brandSwitch(switch: HeadsUpSwitch) = SettingsSpot(popUpLabels(switch), knownOff = false)

    /** 「闹钟和提醒」授权页的开关(这一页只有它一个开关);机型给的是应用列表页时,认本应用那一行的开关。 */
    fun exactAlarm(appName: String) = SettingsSpot(listOf(
        "允许设置闹钟和提醒", "设置闹钟和提醒", "允许设置闹钟和提醒事项", "Allow setting alarms and reminders",
    ), key = "alarms_and_reminders_switch", shape = SpotPageShape.Single, grant = SpotGrant.ExactAlarm, appRow = appName)

    /** 说明卡「去开启」那一步跳的页上点哪一项;系统权限框那一步不跳设置,为 null。频道那一步走 [channelRoute]。 */
    fun headsUp(step: HeadsUpStep, switch: HeadsUpSwitch, channelImportance: Int?, appName: String): SettingsSpot? = when (step) {
        HeadsUpStep.RequestPermission -> null
        HeadsUpStep.OpenAppNotifications -> appNotifications(appName)
        HeadsUpStep.OpenExactAlarm -> exactAlarm(appName)
        HeadsUpStep.OpenChannel -> channel(switch, channelImportance)
        HeadsUpStep.OpenBrandSwitch -> brandSwitch(switch)
    }

    /** 应用信息页 → 权限 → 某项权限 → 允许。[permission] 是这一项权限在各家的叫法,[allow] 是权限页上该选的那一项。 */
    fun appPermission(permission: List<String>, allow: List<String>, names: List<String>) = SettingsSpot(allow,
        via = permission + listOf("权限", "权限管理", "应用权限", "Permissions", "App permissions"),
        key = "permission_settings", kind = SpotKind.Choice, grant = SpotGrant.Permission(names))

    val calendar = appPermission(listOf("日历", "Calendar"), listOf("允许", "Allow"), listOf("android.permission.READ_CALENDAR"))
    val microphone = appPermission(listOf("麦克风", "录音", "Microphone"),
        listOf("仅在使用该应用时允许", "仅在使用中允许", "使用时允许", "Allow only while using the app"), listOf("android.permission.RECORD_AUDIO"))
    val photos = appPermission(listOf("照片和视频", "照片", "存储", "文件和媒体", "Photos and videos", "Photos", "Storage", "Files and media"),
        listOf("允许", "始终允许所有", "允许访问全部", "Allow", "Allow all"),
        listOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_EXTERNAL_STORAGE"))

    /** 安装未知应用的授权页(这一页只有它一个开关)。 */
    val unknownSources = SettingsSpot(listOf("允许来自此来源的应用", "允许安装未知应用", "允许安装应用", "Allow from this source"),
        shape = SpotPageShape.Single, grant = SpotGrant.InstallPackages)

    /** 关于手机:点版本号(小米在「全部参数与信息」里点 OS 版本,三星在「软件信息」里点编译编号)。不是开关。 */
    val aboutPhone = SettingsSpot(listOf("版本号", "OS版本", "MIUI 版本", "编译编号", "Build number"),
        via = listOf("全部参数与信息", "全部参数", "软件信息", "Software information"), key = "build_number", kind = SpotKind.Row)

    /** 开发者选项页上的 USB 调试、无线调试(无线调试那一行既是开关也是入口,开着时还要点进去配对,所以按普通一行处理)。 */
    val usbDebugging = SettingsSpot(listOf("USB 调试", "USB debugging"))
    val wirelessDebugging = SettingsSpot(listOf("无线调试", "Wireless debugging"), kind = SpotKind.Row)

    /** 各家「会弹出」开关在系统里的叫法(系统语言是中文或英文;和闲晃界面用的叫法 [HeadsUpSwitch.nameRes] 不是一回事)。 */
    private fun systemNames(switch: HeadsUpSwitch): List<String> = when (switch) {
        HeadsUpSwitch.Xiaomi, HeadsUpSwitch.Vivo -> listOf("悬浮通知", "Floating notifications")
        HeadsUpSwitch.HuaweiHonor, HeadsUpSwitch.Oppo -> listOf("横幅通知", "Banners", "Banner notifications")
        HeadsUpSwitch.Samsung -> listOf("显示为弹出窗口", "弹出式通知", "Show as pop-up")
        HeadsUpSwitch.Other -> listOf("在屏幕上弹出", "Pop on screen")
    }

    /** 本机品牌的叫法排前面,其余兜底(品牌认错了也能找到)。 */
    private fun popUpLabels(switch: HeadsUpSwitch): List<String> =
        (systemNames(switch) + HeadsUpSwitch.entries.flatMap(::systemNames)).distinct()
}
