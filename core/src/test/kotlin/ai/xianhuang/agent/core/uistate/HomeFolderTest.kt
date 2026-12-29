package ai.xianhuang.agent.core.uistate

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * 一个假文件夹:桌面页第 2 排第 1 格上的 [shown];[open] 时读到的是面板(名字一行 + 里面的图标)。
 * [autoOpen]:建成后自己开着(三星、荣耀);[editable]:名字框直接可写(三星);[hold]:长按名字才出输入框(小米、vivo),否则点一下出(荣耀)。
 */
private class FakeFolder(
    var title: String, val items: MutableList<String>, autoOpen: Boolean, private val editable: Boolean, private val hold: Boolean,
    private val vivoStyle: Boolean = false, private val renameWorks: Boolean = true, private val extraOnPage: List<String> = emptyList(),
    /** 长按名字先出一张小菜单,点里面的「重命名」才出输入框。 */
    private val menu: Boolean = false,
    /** 打开后整屏的面板容器也读成文件夹的名字(小米)。 */
    private val wholePanelNamed: Boolean = false,
    /** 打进去的名字要点一下面板里的空白才收下,直接按返回就丢了(vivo)。 */
    private val commitOnBlankTap: Boolean = false,
    /** 输入框已经有焦点时再点它一下,桌面多弹一个小窗口、马上又收掉:接着的打字对不上窗口,发不出去(荣耀)。 */
    private val popupOnRetap: Boolean = false,
) : FolderHands {
    private var popup = false
    private var pending: String? = null
    private var menuShown = false
    var open = autoOpen
    var editing = false
    var keyboard = false
    val log = ArrayList<String>()
    private val at = SimLauncher.cx(1) to SimLauncher.cy(2)
    private val titleAt = 500 to 320

    private fun node(name: String, l: Int, t: Int, r: Int, b: Int, kids: List<UiTreeNode> = emptyList()) = UiTreeNode("View", listOf(l, t, r, b), text = name, clickable = true, children = kids)
    private fun shownName() = if (vivoStyle) "文件夹-$title${items.size}个应用" else title

    override suspend fun look(): ScreenSnapshot {
        val nodes = ArrayList<UiTreeNode>()
        val elements = ArrayList<UiElement>()
        if (open) {
            if (wholePanelNamed) nodes += UiTreeNode("View", listOf(0, 0, 999, 999), text = title)
            nodes += node(title, 400, 300, 600, 340)
            items.forEachIndexed { i, n -> nodes += node(n, 150 + i * 200, 400, 270 + i * 200, 500) }
            if (menuShown) nodes += node("重命名", 420, 360, 580, 390)
            if (editable || editing) elements += UiElement("@e1", "EditText", title, 500, 320, listOf(400, 300, 600, 340), null, clickable = true, editable = true, scrollable = false, focused = editing && !hold)
        } else {
            val kids = if (vivoStyle) items.map { UiTreeNode("View", listOf(10, 190, 20, 200), text = it) } else emptyList()
            nodes += node(shownName(), 0, 180, 250, 290, kids)
            nodes += node("旁边", 250, 180, 500, 290)
            extraOnPage.forEachIndexed { i, n -> nodes += node(n, i * 250, 400, i * 250 + 250, 510) }
            nodes += UiTreeNode("SeekBar", listOf(0, 790, 999, 810), description = "第 1 页共 2 页")
            listOf("电话", "信息", "浏览器", "相机").forEachIndexed { i, n -> nodes += node(n, i * 250 + 25, 860, i * 250 + 225, 960) }
        }
        return ScreenSnapshot("s", "sim.launcher", elements, 1000, 1000, launcher = true,
            windows = listOf(UiWindowTree(0, "application", 0, null, "sim.launcher", active = true, focused = true, nodes = nodes)))
    }

    private fun onTitle(x: Int, y: Int) = open && kotlin.math.abs(x - titleAt.first) <= 100 && kotlin.math.abs(y - titleAt.second) <= 20
    override suspend fun tap(x: Int, y: Int) {
        log += "tap"
        if (!open) { if (kotlin.math.abs(x - at.first) <= 125 && kotlin.math.abs(y - at.second) <= 55) open = true; return }
        if (menuShown && x in 420..580 && y in 360..390) { menuShown = false; editing = true; return }
        if (open && editing && !onTitle(x, y) && pending != null) { title = pending!!; pending = null; editing = false; keyboard = false; return }
        if (onTitle(x, y) && editing && popupOnRetap) popup = true
        if (onTitle(x, y) && !hold) editing = true
        // vivo:点名字会把文件夹关掉
        else if (onTitle(x, y) && vivoStyle && !editing) open = false
    }
    override suspend fun longPress(x: Int, y: Int) { log += "hold"; if (onTitle(x, y) && hold) { if (menu) menuShown = true else editing = true } }
    override suspend fun type(x: Int, y: Int, text: String): Boolean {
        log += "type"
        if (popup || !onTitle(x, y) || !(editable || editing)) return false
        keyboard = true
        if (commitOnBlankTap) pending = text else if (renameWorks) title = text
        return true
    }
    override suspend fun enter() { log += "enter"; keyboard = false }
    override suspend fun back() { log += "back"; pending = null; if (keyboard) keyboard = false else if (editing) editing = false else open = false }
}

/**
 * 小米 13r 实测到的样子(复验4 c3a_1、c7_1、c7_2 与修复4 的控件树,坐标换成千分位):桌面页上文件夹 [folders](名字 → 里面的)各占一格,
 * 长按出一张小菜单「编辑」,编辑页里名字那一行点一下才变成输入框,「确定」才收下;面板里长按、点名字都不出输入框。
 * [open]:松手后自己打开着的那个文件夹。
 */
private class MiuiHome(val folders: LinkedHashMap<String, MutableList<String>>, val apps: List<String>, var open: String? = null, private val hasEdit: Boolean = true,
    /** 刚建好的文件夹:它的图标读成「文件夹」,底下的字才是名字(0.7.3.20 13r d05)。 */
    private val fresh: String? = null) : FolderHands {
    private var menu: String? = null
    private var editor: String? = null
    private var field = false
    private var typed: String? = null
    val log = ArrayList<String>()
    fun spot(name: String): Pair<Int, Int> = (folders.keys + apps).indexOf(name).let { i -> (30 + (i % 4) * 235 + 117) to (72 + (i / 4) * 105 + 52) }

    private fun node(name: String, b: List<Int>, kids: List<UiTreeNode> = emptyList(), clickable: Boolean = true) = UiTreeNode("View", b, text = name, clickable = clickable, children = kids)

    private fun page(): List<UiTreeNode> {
        val nodes = ArrayList<UiTreeNode>()
        (folders.keys + apps).forEach { n ->
            val (x, y) = spot(n); val b = listOf(x - 117, y - 52, x + 118, y + 53)
            nodes += if (n in folders) node(if (n == "热门") "热门：10条消息未读" else n, b, listOf(node(if (n == fresh) "文件夹" else n, listOf(x - 77, y - 44, x + 76, y + 24), clickable = false), node(n, listOf(x - 117, y + 27, x + 118, y + 53), clickable = false))) else node(n, b)
        }
        nodes += UiTreeNode("SeekBar", listOf(0, 803, 999, 859), description = "第 2 页共 3 页")
        listOf("电话", "短信", "浏览器", "相机", "天气").forEachIndexed { i, n -> nodes += node(n, listOf(10 + i * 190, 859, 190 + i * 190, 964)) }
        return nodes
    }

    override suspend fun look(): ScreenSnapshot {
        val elements = ArrayList<UiElement>()
        val nodes = when {
            editor != null -> {
                if (field) elements += UiElement("@e9", "EditText", typed ?: editor!!, 500, 201, listOf(31, 171, 969, 232), "rename_edit", clickable = true, editable = true, scrollable = false)
                listOf(node("取消", listOf(51, 104, 154, 149)), node("编辑文件夹", listOf(373, 95, 628, 158), clickable = false), node("确定", listOf(856, 104, 959, 149)),
                    node(typed ?: editor!!, listOf(31, 171, 969, 232)), node("文件夹尺寸", listOf(71, 510, 252, 531), clickable = false), node("小文件夹", listOf(56, 540, 352, 697)),
                    node("九宫格", listOf(647, 540, 943, 697)), node("今日推荐", listOf(0, 809, 999, 872)))
            }
            open != null -> listOf(node(open!!, listOf(127, 178, 873, 251))) + folders.getValue(open!!).mapIndexed { i, n -> listOf(137, 381, 624)[i % 3].let { x -> node(n, listOf(x, 273 + i / 3 * 116, x + 235, 376 + i / 3 * 116)) } } +
                (if (open == "热门") listOf(node("今日推荐", listOf(183, 834, 770, 855)), node("唯品会", listOf(661, 869, 850, 959))) else emptyList())
            else -> page() + listOfNotNull(menu?.let { node("编辑", listOf(224, 541, 532, 565)) })
        }
        return ScreenSnapshot("s", "com.miui.home", elements, 1080, 2460, launcher = true,
            windows = listOf(UiWindowTree(0, "application", 0, null, "com.miui.home", active = true, focused = true, nodes = nodes)))
    }

    fun normal(s: ScreenSnapshot) = HomeGrid.of(s)?.let { !it.shrunk && it.dock.isNotEmpty() } == true && menu == null
    override suspend fun tap(x: Int, y: Int) {
        val e = editor
        when {
            e != null -> when {
                y in 171..232 -> { log += "点名字"; field = true }
                x in 856..959 && y in 104..149 -> {
                    log += "确定"
                    typed?.let { t -> val all = LinkedHashMap(folders); folders.clear(); all.forEach { (k, v) -> folders[if (k == e) t else k] = v } }
                    editor = null; field = false; typed = null
                }
            }
            menu != null -> { if (x in 224..532 && y in 541..565) { log += "编辑"; editor = menu }; menu = null }
            open == null -> folders.keys.firstOrNull { n -> spot(n).let { (a, b) -> kotlin.math.abs(a - x) <= 117 && kotlin.math.abs(b - y) <= 52 } }?.let { log += "打开$it"; open = it }
        }
    }
    override suspend fun longPress(x: Int, y: Int) {
        if (open != null || editor != null || !hasEdit) return
        folders.keys.firstOrNull { n -> spot(n).let { (a, b) -> kotlin.math.abs(a - x) <= 117 && kotlin.math.abs(b - y) <= 52 } }?.let { log += "长按$it"; menu = it }
    }
    override suspend fun type(x: Int, y: Int, text: String): Boolean { if (!field) return false; log += "打字"; typed = text; return true }
    override suspend fun enter() { log += "回车" }
    override suspend fun back() { log += "返回"; when { menu != null -> menu = null; editor != null -> { editor = null; field = false; typed = null }; else -> open = null } }
}

class HomeFolderTest {
    private val miui = LauncherProfile.of("com.miui.home")
    private fun folders(vararg f: Pair<String, List<String>>) = LinkedHashMap(f.associate { it.first to it.second.toMutableList() })
    private val other = listOf("文件管理", "万能遥控", "下载管理", "音乐", "网易邮箱", "高德地图", "滴滴", "京东", "携程旅行")

    /**
     * 小米新建的文件夹改名:桌面上长按它 →「编辑」→ 点名字 → 写 →「确定」。原来在面板里长按、点名字,13r 上 7 次一次没成,
     * 每次都留给模型自己走 5–9 步。
     */
    @Test fun onMiuiTheNewFolderIsRenamedThroughItsIconMenu() = runTest {
        val h = MiuiHome(folders("聊天社交" to listOf("小红书", "QQ"), "热门" to listOf("抖音")), other, fresh = "聊天社交")
        val r = HomeFolder.settle(h, "QQ", "小红书", h.spot("聊天社交"), "社交沟通", miui, h::normal, { it in setOf("QQ", "小红书", "聊天社交") })
        assertEquals("里面是两个图标的名字,不是文件夹图标自己的读法", listOf("小红书", "QQ"), r.contains)
        assertEquals(r.note, true, r.renamed); assertTrue(r.made); assertEquals("社交沟通", r.name); assertNull(r.note)
        assertEquals(listOf("长按聊天社交", "编辑", "点名字", "打字", "确定"), h.log)
        assertEquals(listOf("小红书", "QQ"), h.folders["社交沟通"])
    }

    /** 菜单里没有「编辑」(别的小米版本):退回原来的做法,还不成就照实说两条路都试过,停在桌面页上。 */
    @Test fun withoutTheMenuEntryTheOldWayIsTriedAndReported() = runTest {
        val h = MiuiHome(folders("聊天社交" to listOf("小红书", "QQ")), other, hasEdit = false)
        val r = HomeFolder.settle(h, "QQ", "小红书", h.spot("聊天社交"), "社交沟通", miui, h::normal, { it in setOf("QQ", "小红书", "聊天社交") })
        assertTrue(r.made); assertEquals(false, r.renamed); assertEquals("聊天社交", r.name)
        assertTrue(r.note, "no edit entry" in r.note!!)
        assertNull(h.open)
    }

    /**
     * 往「影音视听」放「快手」,进的却是旁边的「热门」(13r 复验4 c7_2 第 44 步,工具当时报的是落在「影音视听」):打开着的是哪个就报哪个,
     * 不把用户原有的「热门」改成要的名字。
     */
    @Test fun landingInAnotherExistingFolderIsSaidAndThatFolderKeepsItsName() = runTest {
        val h = MiuiHome(folders("影音视听" to listOf("音乐", "小米视频"), "热门" to listOf("快手", "百度", "今日头条", "番茄畅听", "抖音")), other - "音乐", open = "热门")
        val r = HomeFolder.settle(h, "快手", "影音视听", h.spot("影音视听"), "影音视听", miui, h::normal, { it in setOf("快手", "影音视听") }, onPages = { it in setOf("热门", "影音视听", "快手") })
        assertTrue(r.made); assertEquals("热门", r.name); assertNull(r.renamed)
        assertEquals(listOf("快手", "百度", "今日头条", "番茄畅听", "抖音"), r.contains)
        assertTrue(r.note, "not 「影音视听」" in r.note!!)
        assertNull(h.open); assertTrue("热门" in h.folders)
        // 没说 folder、只点名落在「影音视听」上也一样
        h.open = "热门"
        val t = HomeFolder.tidy(h, "快手", "影音视听", h::normal) { it in setOf("热门", "影音视听") }!!
        assertEquals("热门", t.name); assertTrue(t.note, "not 「影音视听」" in t.note!!); assertNull(h.open)
    }

    /** 点名放进已有的文件夹,它松手后自己打开着(13r):读出里面有什么、收起来。新建的文件夹开着就不动它。 */
    @Test fun anExistingFolderLeftOpenByTheDropIsReadAndClosed() = runTest {
        val h = MiuiHome(folders("系统工具" to listOf("日历", "手机管家", "笔记", "设置", "相册")), other, open = "系统工具")
        val r = HomeFolder.tidy(h, "相册", "系统工具：1条消息未读", h::normal) { it == "系统工具" }!!
        assertTrue(r.made); assertEquals("系统工具", r.name); assertNull(r.note)
        assertEquals(listOf("日历", "手机管家", "笔记", "设置", "相册"), r.contains)
        assertNull(h.open)
        // 关着:没什么要做
        assertNull(HomeFolder.tidy(h, "相册", "系统工具", h::normal) { true })
        val made = MiuiHome(folders("文件夹" to listOf("淘宝", "京东")), other - "京东", open = "文件夹")
        assertNull(HomeFolder.tidy(made, "京东", "淘宝", made::normal) { false })
        assertEquals("文件夹", made.open)
    }

    /** 带角标、打开着、名字已经是要的那个:收起来就行,不改名。 */
    @Test fun joiningTheRightFolderThatOpenedNeedsNoRename() = runTest {
        val h = MiuiHome(folders("社交沟通" to listOf("小红书", "QQ", "微信")), other, open = "社交沟通")
        val r = HomeFolder.settle(h, "微信", "社交沟通", h.spot("社交沟通"), "社交沟通", miui, h::normal, { it in setOf("QQ", "小红书", "微信", "社交沟通") }, onPages = { it == "社交沟通" })
        assertTrue(r.made); assertEquals("社交沟通", r.name); assertNull(r.renamed); assertNull(h.open)
        assertEquals(listOf("小红书", "QQ", "微信"), r.contains)
        assertEquals(listOf("返回"), h.log)
    }

    private val at = SimLauncher.cx(1) to SimLauncher.cy(2)
    private fun normal(s: ScreenSnapshot) = HomeGrid.of(s)?.let { !it.shrunk && it.dock.isNotEmpty() } == true
    private suspend fun settle(f: FakeFolder, profile: LauncherProfile = LauncherProfile.DEFAULT, wanted: String = "测试", onto: String = "炫影视频", fresh: Boolean = false) =
        HomeFolder.settle(f, "四季天气", onto, at, wanted, profile, ::normal, { it in setOf("四季天气", "炫影视频", "旁边") }, fresh = { fresh })

    /** 三星:建成后面板开着、名字框直接可写。写名字,收起,核对。 */
    @Test fun aFolderThatOpensWithAnEditableNameIsNamedAndClosed() = runTest {
        val f = FakeFolder("文件夹", mutableListOf("炫影视频", "四季天气"), autoOpen = true, editable = true, hold = false)
        val r = settle(f)
        assertTrue(r.note, r.made)
        assertEquals("测试", r.name); assertEquals(true, r.renamed)
        assertEquals(listOf("炫影视频", "四季天气"), r.contains)
        assertFalse(f.open)
    }

    /** 荣耀:面板开着,点一下名字才出输入框。 */
    @Test fun aNameThatNeedsATapFirst() = runTest {
        val f = FakeFolder("文件夹 1", mutableListOf("炫影视频", "四季天气"), autoOpen = true, editable = false, hold = false)
        val r = settle(f)
        assertEquals("测试", r.name); assertEquals(true, r.renamed)
        // 点名字出来的输入框已经有焦点,直接写
        assertEquals(listOf("tap", "type"), f.log.take(2))
    }

    /**
     * 荣耀 0.7.3.14 复验4 honor_c3a_1:点一下名字,输入框出来就有焦点;工具又点了它一下,桌面弹出一个小窗口再收掉
     * (窗口号 239958 → 240470 → 239958),打字两次都被投递前的目标核对拦下,报「typing into the title field failed」。模型自己只点一次就写成了。
     */
    @Test fun aFieldThatAlreadyHasFocusIsNotTappedAgain() = runTest {
        val f = FakeFolder("文件夹 1", mutableListOf("炫影视频", "四季天气"), autoOpen = true, editable = false, hold = false, popupOnRetap = true)
        val r = settle(f)
        assertEquals("测试", f.title)
        assertEquals(true, r.renamed)
        assertNull(r.note)
    }

    /** 13r 12-25 08:31 实测:从「热门」里拿出「小游戏」、文件夹收起后拿在外面时读到的第 2 页(整页缩小着,第 7 排挨着页码条)。 */
    internal fun miuiPageTwoHeld(): ScreenSnapshot {
        val cells = listOf("文件管理" to (1 to 1), "万能遥控" to (1 to 2), "下载管理" to (1 to 3), "主题商店" to (1 to 4), "音乐" to (2 to 1), "小米视频" to (2 to 2), "小米运动健康" to (2 to 3), "系统应用" to (2 to 4),
            "热门：13条消息未读" to (3 to 1), "推荐" to (3 to 3), "拼多多" to (3 to 4), "高德地图" to (4 to 3), "短信转发" to (4 to 4), "美团外卖" to (5 to 1), "中国联通" to (5 to 3), "QQ" to (5 to 4), "临时测试" to (6 to 1), "汽水音乐" to (7 to 2))
        val xs = listOf(87, 293, 500, 706, 912); val ys = listOf(167, 258, 350, 442, 534, 626, 717, 809)
        val nodes = cells.map { (n, c) -> UiTreeNode("TextView", listOf(xs[c.second - 1], ys[c.first - 1], xs[c.second], ys[c.first]), text = n, clickable = true) } +
            listOf("智能助理" to 390, "第1屏" to 434, "第2屏" to 477, "第3屏" to 521, "第4屏" to 564).map { (n, l) -> UiTreeNode("ImageView", listOf(l, 821, l + 43, 841), description = n) } +
            listOf("电话" to 10, "短信" to 190, "浏览器" to 382, "相机" to 574, "天气" to 765).map { (n, l) -> UiTreeNode("TextView", listOf(l, 859, l + 224, 964), text = n, clickable = true) } +
            UiTreeNode("SeekBar", listOf(0, 803, 999, 859), description = "第 2 页共 4 页") + UiTreeNode("Button", listOf(394, 71, 604, 111), description = "卸载", clickable = true)
        return ScreenSnapshot("s", "com.miui.home", emptyList(), 1080, 2460, launcher = true,
            windows = listOf(UiWindowTree(0, "application", 0, null, "com.miui.home", active = true, focused = true, nodes = nodes)))
    }

    @Test fun theHomePageUnderAClosedFolderShowsItsDock() {
        val dock = setOf("电话", "短信：92条消息未读", "浏览器：10条消息未读", "相机", "天气")
        assertTrue(HomeFolder.dockShowing(miuiPageTwoHeld(), dock))
        // 「热门」面板底下那排推荐不是底栏
        assertFalse(HomeFolder.dockShowing(honor(named("热门", 126, 165, 873, 239), named("百度", 137, 260, 372, 363), named("小游戏", 380, 260, 615, 363),
            named("得物", 150, 869, 338, 959), named("奇兵智工", 320, 869, 509, 959), named("闪电赚兼职", 490, 869, 679, 959)), dock))
    }

    private fun honor(vararg nodes: UiTreeNode) = ScreenSnapshot("s", "com.hihonor.android.launcher", emptyList(), 1200, 2664, launcher = true,
        windows = listOf(UiWindowTree(0, "application", 0, null, "com.hihonor.android.launcher", active = true, focused = true, nodes = nodes.toList())))
    private fun named(n: String, vararg b: Int) = UiTreeNode("TextView", b.toList(), text = n, clickable = true)
    private val honorDock = arrayOf(named("电话", 43, 876, 267, 972), named("信息", 267, 876, 500, 972), named("浏览器  37 条通知", 500, 876, 733, 972), named("相机", 733, 876, 957, 972))
    private val honorPanel = honor(named("生活与健康", 305, 343, 694, 397), named("米家", 155, 440, 385, 553), named("荣耀运动健康", 385, 440, 615, 553), named("添加", 615, 440, 845, 553))

    /** 荣耀 m7-honor-desk n7 第 37 步:拿着东西翻到新的空白页,只有「搜索」和底栏,被当成名叫「搜索」的文件夹。 */
    @Test fun anEmptyPageWithTheDockIsNotAnOpenFolder() {
        val dock = setOf("电话", "信息", "浏览器  36 条通知", "相机")
        assertFalse(HomeFolder.panelOpen(honor(named("搜索", 418, 829, 582, 859), *honorDock), "荣耀运动健康", dock))
        assertTrue(HomeFolder.panelOpen(honorPanel, "荣耀运动健康", dock))
    }

    /** 同一题第 4、6 步:从只有两样的文件夹里拿出一样,荣耀解散了文件夹,「米家」回到它原来那一格;结果里没说,模型找了三十多步。 */
    @Test fun aFolderTheLauncherDissolvedIsReported() {
        val icons = arrayOf(named("小红书", 40, 72, 270, 191), named("闲晃", 500, 72, 730, 191), named("美柚", 730, 72, 960, 191), named("原神", 40, 191, 270, 310), named("转转", 270, 191, 500, 310))
        val out = named("荣耀运动健康", 270, 72, 500, 191)
        val after = honor(*icons, out, named("米家", 730, 191, 960, 310), named("搜索", 418, 829, 582, 859), *honorDock)
        val pressed = ScreenBoxes.of(honorPanel).first { it.name == "荣耀运动健康" }
        val said = (LayoutChange.json(honorPanel, after, pressed)["folder"] as JsonPrimitive).content
        assertTrue(said, "「生活与健康」 had only 米家 left" in said && "r2c4" in said)
        // 文件夹还在:不说
        assertNull(LayoutChange.json(honorPanel, honor(*icons, out, named("生活与健康", 730, 191, 960, 310), *honorDock), pressed)["folder"])
    }

    /** 13r 12-25 07:23 实测:拿着「汽水音乐」停在「临时测试」上 870 毫秒后它打开了,这时读到的一屏;顶上的「卸载」不是文件夹的名字。 */
    @Test fun theSpotInsideAPanelIsFoundWhileTheUninstallBarIsShowing() {
        fun node(n: String, vararg b: Int) = UiTreeNode("TextView", b.toList(), text = n, clickable = true)
        fun screen(vararg nodes: UiTreeNode) = ScreenSnapshot("s", "com.miui.home", emptyList(), 1080, 2460, launcher = true,
            windows = listOf(UiWindowTree(0, "application", 0, null, "com.miui.home", active = true, focused = true, nodes = nodes.toList())))
        val held = arrayOf(node("临时测试", 126, 386, 873, 460), node("京东", 137, 481, 372, 584), node("小红书", 380, 481, 615, 584), node("哔哩哔哩", 624, 481, 859, 584),
            node("携程旅行", 137, 597, 372, 701), node("临时测试", 62, 76, 941, 954), node("卸载", 394, 71, 604, 111))
        assertEquals(254 to 532, HomeFolder.panelSpot(screen(*held), "临时测试", "汽水音乐"))
        assertNull(HomeFolder.panelSpot(screen(*held), "热门", "汽水音乐"))
        // 还是桌面页(读得到页码):没打开
        val page = arrayOf(node("临时测试", 520, 595, 740, 700), node("京东", 137, 481, 372, 584), UiTreeNode("SeekBar", listOf(0, 800, 999, 815), description = "第 2 页共 3 页"))
        assertNull(HomeFolder.panelSpot(screen(*page), "临时测试", "汽水音乐"))
    }

    /**
     * 荣耀 0.7.3.20 m2-honor-desk h01:往「热门推荐」里放「炫影视频」,松手后它自己开着。名字右边同一行有个「设置」,格子最后一个是「添加」,
     * 下面还有一排「更多推荐」。原来报 contains [热门推荐, 设置, 炫影视频](桌面上见过的名字),里面别的十几个 App 都没有。
     */
    @Test fun theHonorPanelIsReadByItsCellsNotByTheButtonBesideItsName() = runTest {
        fun node(n: String, vararg b: Int) = UiTreeNode("View", b.toList(), text = n, clickable = true)
        val apps = listOf("千问", "拼多多", "百度", "闲鱼", "安居客", "炫影视频", "添加")
        val panel = listOf(node("热门推荐", 294, 114, 705, 168), node("设置", 705, 117, 813, 165)) +
            apps.mapIndexed { i, n -> node(n, 155 + i % 3 * 230, 211 + i / 3 * 113, 385 + i % 3 * 230, 324 + i / 3 * 113) } +
            listOf(node("更多推荐", 65, 824, 238, 868), node("换一换", 881, 834, 935, 858), node("七猫漫剧", 43, 934, 195, 951), node("百度极速版", 256, 934, 407, 951))
        val page = listOf(node("热门推荐", 46, 392, 264, 429), node("设置", 270, 310, 500, 429), UiTreeNode("SeekBar", listOf(0, 790, 999, 810), description = "第 2 页共 3 页")) +
            listOf("电话", "信息", "浏览器", "相机").mapIndexed { i, n -> node(n, i * 250 + 25, 876, i * 250 + 225, 972) }
        var open = true
        val h = object : FolderHands {
            override suspend fun look() = ScreenSnapshot("s", "sim.launcher", emptyList(), 1200, 2664, launcher = true,
                windows = listOf(UiWindowTree(0, "application", 0, null, "sim.launcher", active = true, focused = true, nodes = if (open) panel else page)))
            override suspend fun tap(x: Int, y: Int) = Unit
            override suspend fun longPress(x: Int, y: Int) = Unit
            override suspend fun type(x: Int, y: Int, text: String) = false
            override suspend fun enter() = Unit
            override suspend fun back() { open = false }
        }
        val r = HomeFolder.settle(h, "炫影视频", "热门推荐", 155 to 369, "热门推荐", LauncherProfile.of("com.hihonor.android.launcher"),
            { !open }, { it in setOf("热门推荐", "设置", "炫影视频") }, onPages = { it == "热门推荐" })
        assertTrue(r.note, r.made)
        assertEquals("热门推荐", r.name)
        assertEquals(apps - "添加", r.contains)
    }

    /** 新文件夹关着、自动起了名(vivo):打开,长按名字,写名字,收起。 */
    @Test fun aClosedFolderIsOpenedAndItsNameLongPressed() = runTest {
        val f = FakeFolder("实用工具", mutableListOf("炫影视频", "四季天气"), autoOpen = false, editable = false, hold = true)
        val r = settle(f, LauncherProfile.of("com.bbk.launcher2"))
        assertEquals("测试", r.name); assertEquals(true, r.renamed)
        assertEquals(listOf("tap", "hold", "tap", "type"), f.log.take(4))
        assertFalse(f.open)
    }

    /** 不知道这家桌面要点还是要长按:头一种没出输入框就换另一种。 */
    @Test fun theOtherGestureIsTriedWhenTheFirstBringsNoField() = runTest {
        val f = FakeFolder("文件夹", mutableListOf("炫影视频", "四季天气"), autoOpen = true, editable = false, hold = true)
        val r = settle(f)
        assertEquals(true, r.renamed); assertEquals("测试", r.name)
    }

    /** 放进已有的同名文件夹(vivo:关着也读得到里面):名字已经对,不打开、不改。 */
    @Test fun joiningAFolderThatAlreadyHasTheNameNeedsNoOpening() = runTest {
        val f = FakeFolder("测试", mutableListOf("炫影视频", "别的", "四季天气"), autoOpen = false, editable = false, hold = true, vivoStyle = true)
        val r = settle(f, onto = "文件夹-测试2个应用")
        assertTrue(r.made); assertNull(r.renamed); assertEquals("测试", r.name)
        assertTrue(r.contains.toString(), "四季天气" in r.contains!!)
        assertTrue(f.log.isEmpty())
    }

    /** 落到了一个叫别的名字的已有文件夹里:进去了,但不替它改名,照实说。 */
    @Test fun anExistingFolderWithAnotherNameIsNotRenamed() = runTest {
        val f = FakeFolder("工具", mutableListOf("计算器", "四季天气"), autoOpen = false, editable = false, hold = true, vivoStyle = true)
        val r = settle(f, onto = "文件夹-工具1个应用")
        assertTrue(r.made); assertEquals("工具", r.name); assertNull(r.renamed)
        assertTrue(r.note, "keeps its name" in r.note!!)
        assertTrue(f.log.isEmpty())
    }

    /**
     * 那个叫别的名字的文件夹是本任务里才有的(头一下没说名字,桌面自己起了名;r11 vivo 归类实测):它就是要的那个,照样改名。
     */
    @Test fun aFolderMadeEarlierInThisTaskUnderTheLaunchersNameIsRenamed() = runTest {
        val f = FakeFolder("工具", mutableListOf("计算器", "四季天气"), autoOpen = false, editable = false, hold = true, vivoStyle = true)
        val r = settle(f, LauncherProfile.of("com.bbk.launcher2"), onto = "文件夹-工具1个应用", fresh = true)
        assertTrue(r.note, r.made); assertEquals("测试", r.name); assertEquals(true, r.renamed)
        assertFalse(f.open)
    }

    /**
     * 小米:自动起的名字桌面上已经记过(关着时读到的就是它),打开后整屏的容器也叫这个名字——名字那一行照样认得出、改得了
     * (r13 13r 实测:名字被当成了里面的东西,回了「找不到名字那一行」)。
     */
    @Test fun aTitleTheLedgerAlreadyKnowsIsStillTheTitleLine() = runTest {
        val f = FakeFolder("效率办公", mutableListOf("炫影视频", "四季天气"), autoOpen = false, editable = false, hold = true, wholePanelNamed = true)
        val r = HomeFolder.settle(f, "四季天气", "炫影视频", at, "测试", LauncherProfile.of("com.miui.home"), ::normal, { it in setOf("四季天气", "炫影视频", "旁边", "效率办公") })
        assertEquals(r.note, true, r.renamed); assertEquals("测试", r.name)
        assertEquals(listOf("炫影视频", "四季天气"), r.contains)
    }

    /** 松手后读到的是还在编辑态的桌面页(带着底栏),不是文件夹面板:不在上面找名字、什么都不点,照实说。 */
    @Test fun aHomePageStillInEditModeIsNotTakenForAFolderPanel() = runTest {
        val f = object : FolderHands {
            val log = ArrayList<String>()
            override suspend fun look(): ScreenSnapshot {
                val nodes = ArrayList<UiTreeNode>()
                listOf("别的", "四季天气").forEachIndexed { i, n -> nodes += UiTreeNode("View", listOf(i * 250, 180, i * 250 + 250, 290), text = n, clickable = true) }
                nodes += UiTreeNode("SeekBar", listOf(0, 790, 999, 810), description = "第 1 页共 2 页")
                listOf("电话", "信息", "浏览器", "相机").forEachIndexed { i, n -> nodes += UiTreeNode("View", listOf(i * 250 + 25, 860, i * 250 + 225, 960), text = n, clickable = true) }
                return ScreenSnapshot("s", "sim.launcher", emptyList(), 1000, 1000, launcher = true,
                    windows = listOf(UiWindowTree(0, "application", 0, null, "sim.launcher", active = true, focused = true, nodes = nodes)))
            }
            override suspend fun tap(x: Int, y: Int) { log += "tap" }
            override suspend fun longPress(x: Int, y: Int) { log += "hold" }
            override suspend fun type(x: Int, y: Int, text: String): Boolean { log += "type"; return true }
            override suspend fun enter() { log += "enter" }
            override suspend fun back() {}
        }
        val r = HomeFolder.settle(f, "四季天气", "炫影视频", at, "测试", LauncherProfile.of("com.bbk.launcher2"), { false }, { it in setOf("四季天气", "炫影视频") })
        assertTrue(f.log.toString(), f.log.isEmpty())
        assertEquals(false, r.renamed)
        assertTrue(r.note, "edit mode" in r.note!!)
    }

    /** vivo:打完名字点一下空白才收下(只按返回新名字就丢了)。 */
    @Test fun theNameIsCommittedByATapOnTheBlankAboveIt() = runTest {
        val f = FakeFolder("文件夹", mutableListOf("炫影视频", "四季天气"), autoOpen = false, editable = false, hold = true, vivoStyle = true, commitOnBlankTap = true)
        val r = settle(f, LauncherProfile.of("com.bbk.launcher2"))
        assertEquals(r.note, true, r.renamed); assertEquals("测试", r.name)
        assertFalse(f.open)
    }

    /** 长按名字出的是小菜单:点「重命名」再写。 */
    @Test fun aRenameMenuAfterTheLongPressIsTapped() = runTest {
        val f = FakeFolder("文件夹", mutableListOf("炫影视频", "四季天气"), autoOpen = false, editable = false, hold = true, vivoStyle = true, menu = true)
        val r = settle(f, LauncherProfile.of("com.bbk.launcher2"))
        assertEquals(r.note, true, r.renamed); assertEquals("测试", r.name)
        assertEquals(listOf("tap", "hold", "tap", "tap", "type"), f.log.take(5))
    }

    /** 没并上(东西还单独在页上):照实说没建成,不去点别人。 */
    @Test fun anItemStillOnThePageMeansNoFolder() = runTest {
        val f = FakeFolder("炫影视频", mutableListOf(), autoOpen = false, editable = false, hold = false, extraOnPage = listOf("四季天气"))
        val r = settle(f)
        assertFalse(r.made)
        assertTrue(r.note, "still on the page" in r.note!!)
        assertTrue(f.log.isEmpty())
    }

    /** 名字打了却没改成:照实说,面板照样收起。 */
    @Test fun aRenameThatDidNotStickIsReported() = runTest {
        val f = FakeFolder("文件夹", mutableListOf("炫影视频", "四季天气"), autoOpen = true, editable = true, hold = false, renameWorks = false)
        val r = settle(f)
        assertTrue(r.made); assertEquals(false, r.renamed); assertEquals("文件夹", r.name)
        assertFalse(f.open)
    }
}
