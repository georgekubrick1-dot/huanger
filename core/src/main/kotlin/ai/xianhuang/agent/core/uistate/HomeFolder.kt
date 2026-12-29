package ai.xianhuang.agent.core.uistate

/**
 * 核对、命名文件夹用的手和眼(端口实现;坐标千分位)。
 */
interface FolderHands {
    /** 等停稳后读一屏(登记编号:打字要用);读不到为 null。 */
    suspend fun look(): ScreenSnapshot?
    suspend fun tap(x: Int, y: Int)
    suspend fun longPress(x: Int, y: Int)
    /** 把这一点上的输入框里的字换成 [text];做成为 true。 */
    suspend fun type(x: Int, y: Int, text: String): Boolean
    /** 输入法的确认键(没有就什么都不做)。 */
    suspend fun enter()
    suspend fun back()
}

/**
 * 把一样东西放到另一样上之后的那几步(ADR 0081 第四轮):核对文件夹确实有了、里面有刚放进去的那一样,名字不对就改成要的名字,
 * 收起面板回到桌面页,再读一遍确认。模型只说「谁、进哪个文件夹(叫什么)」;这几步原来由它自己做(点开、找名字、长按、打字、返回两次),
 * 复验3 vivo 归类里没走到这一步就乱了。纯逻辑,手和眼由 [FolderHands] 给。
 *
 * 各家桌面的差别:
 * - 三星、荣耀:新建的文件夹自己打开着;三星的名字框直接可写,荣耀点一下名字出输入框。
 * - 小米、vivo:新文件夹关着(小米自动起名「实用工具」之类,vivo 叫「文件夹」);vivo 打开后长按名字才出输入框([LauncherProfile.titleHold]),
 *   小米在桌面上长按文件夹图标 →「编辑」→ 编辑页里点名字 → 右上角「确定」([LauncherProfile.renameInMenu])。
 * - 小米:往已有的文件夹里放,松手后那个文件夹自己打开着——打开的是哪一个就是进了哪一个([panelTitle])。
 * 做不成改名不硬来:收起面板,结果里照实说文件夹现在叫什么([Result.note]),模型再按这家桌面的知识自己改。
 */
object HomeFolder {
    class Result(
        /** 那一格上现在是不是文件夹、刚放的东西是不是进去了。 */
        val made: Boolean,
        /** 文件夹此刻的名字(读不到为 null)。 */
        val name: String?,
        /** 读到的里面的东西(打开面板或桌面直接读得到时);没读到为 null。 */
        val contains: List<String>?,
        /** 要改名时:改成了没有;不用改为 null。 */
        val renamed: Boolean?,
        /** 没办成、没核对上时给模型的一句(英文)。 */
        val note: String?,
    )

    private const val BACKS = 4
    private const val BLANK_ABOVE = 120
    private const val BLANK_TOP = 60
    private val RENAME = setOf("重命名", "重命名文件夹", "Rename")
    private val MENU_EDIT = setOf("编辑", "编辑文件夹", "Edit", "Edit folder") + RENAME
    private val SAVE = setOf("确定", "完成", "保存", "OK", "Done", "Save")
    private val ADD = setOf("添加", "添加按钮", "Add")
    private val NAME_HINTS = setOf("文件夹名称", "文件夹名", "未命名文件夹", "未命名", "文件夹", "输入文件夹名称", "Folder name", "Unnamed folder", "Folder")

    /**
     * [item]:刚拖的那一样;[onto]:落在上面的那一样拖之前读到的名字;[at]:它拖之前的中心(千分位);[wanted]:文件夹该叫什么。
     * [normal] 判一屏是不是正常铺开的桌面页;[known] 判一个名字是不是桌面上记过的图标(从面板里认出哪些是里面的东西);
     * [fresh] 判读到的一样东西是不是本任务里才出现的(任务开始时没有);[onPages] 判桌面各页上有没有叫这个名字的(带角标的也认)。
     */
    suspend fun settle(
        h: FolderHands, item: String, onto: String, at: Pair<Int, Int>, wanted: String, profile: LauncherProfile,
        normal: (ScreenSnapshot) -> Boolean, known: (String) -> Boolean, fresh: (String) -> Boolean = { false }, onPages: (String) -> Boolean = { false },
    ): Result {
        var s = h.look() ?: return Result(false, null, null, null, "The screen could not be read after the drop; read the home screen to see where things are.")
        var title: String? = null
        var contains: List<String>? = null
        var renamed: Boolean? = null
        var note: String? = null
        // 改名走过的几步(没改成时写进说明:模型接手时知道哪种手势已经试过)
        val tried = ArrayList<String>()
        if (!normal(s)) panelTitle(s, item)?.let { open ->
            // 打开着的是原来就有的文件夹,又不是要的那个:东西进了它(或者只是路过时开了它),不拿它改名,收起来照实说
            if (!HomeNames.same(open, wanted) && !fresh(open) && existing(s, open, onto, onPages)) return closed(h, s, item, open, wanted, normal)
            if (HomeNames.same(open, wanted)) title = open
            else if (profile.renameInMenu) {
                contains = insidePanel(s, open)
                s = backToPage(h, normal) ?: return Result(true, open, contains, false, "The folder panel may still be open; read the screen. The folder is called 「$open」.")
            }
        }
        if (normal(s)) {
            val named = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
            val box = ScreenBoxes.at(named, at.first, at.second) ?: named.firstOrNull { HomeNames.same(it.name, wanted) }
            val still = named.any { HomeNames.same(it.name, item) && it !== box }
            if (box == null || still) return Result(false, box?.name?.let(HomeNames::title), null, null,
                "「${item.take(40)}」 is ${if (still) "still on the page as its own icon" else "not in a folder at that cell"}: the drop did not make or join a folder. Read the page and try again.")
            title = HomeNames.title(box.name)
            // 读得到里面的东西时一定有刚放进去的那一样(vivo);没有的是文件夹自己的图标、名字(小米刚建好时图标读成「文件夹」,
            // 0.7.3.20 d05 报成了 contains ["文件夹"]),不算。落点那格换了名字就是新建的:里面是落点那样和刚放的这样
            contains = inside(s, box).takeIf { l -> l.any { HomeNames.same(it, item) } } ?: contains
                ?: listOf(HomeNames.title(onto), item).takeIf { HomeNames.ident(box.name) != HomeNames.ident(onto) && !HomeNames.same(onto, wanted) }
            // 落点那样东西读出来没变、名字又不是要的:它是个已有的别的文件夹(东西进去了,不替它改名),或者根本没并上——照实说,不改名
            // 例外:这个文件夹是本任务里才有的([fresh]),名字是桌面自己起的(r11 vivo 归类:第一下没说名字,vivo 起名「工具」,
            // 之后再说「放进音乐天气」时被当成别人的文件夹没改名)——它就是要的那个文件夹,接着改名
            if (HomeNames.ident(box.name) == HomeNames.ident(onto) && !HomeNames.same(box.name, wanted) && !fresh(box.name)) {
                val inIt = contains?.any { HomeNames.same(it, item) } == true || HomeNames.folderLike(box.name)
                return Result(inIt, title, contains, null,
                    if (inIt) "「${item.take(40)}」 went into the existing folder 「$title」, which keeps its name (it was not renamed to 「${wanted.take(40)}」)."
                    else "「${onto.take(40)}」 reads the same as before and 「${item.take(40)}」 is no longer on this page. If 「${onto.take(40)}」 is a folder the item is inside it (under that name, not 「${wanted.take(40)}」); otherwise read the pages to see where it went.")
            }
            // 名字已经对:不用打开(放进已有的文件夹;vivo 关着也读得到里面)
            if (title == wanted) return Result(true, title, contains, null, null)
            if (profile.renameInMenu) {
                val now = renameInMenu(h, box, title!!, wanted, normal, tried)?.let { p -> ScreenBoxes.at(ScreenBoxes.of(p).filter { it.name.isNotEmpty() }, at.first, at.second)?.name?.let(HomeNames::title) }
                if (now == wanted) return Result(true, now, contains, true, null)
                if (now != null) tried += "renamed it in the folder editor, but it reads 「$now」"
                backToPage(h, normal) ?: return Result(true, title, contains, false, "The folder was made but not renamed (${tried.joinToString("; ")}), and the launcher is not back on the home page; read the screen.")
            }
            h.tap(box.centerX, box.centerY)
            s = h.look() ?: return Result(true, title, contains, false, "The folder was made but could not be opened to rename it; it is still called 「$title」.")
            if (normal(s)) return Result(true, title, contains, false, "The folder was made but did not open on a tap; it is still called 「$title」. Rename it yourself.")
        }
        // 面板开着:读里面的东西,认名字那一行
        val panel = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
        // 文件夹自己的名字也是桌面上记过的(关着时读到的就是它):不算里面的东西,不然名字那一行就认不出来了(r13 13r 实测)
        val items = panel.map { it.name }.filter { n -> n != title && (known(n) || HomeNames.same(n, item) || HomeNames.same(n, onto)) }.distinct()
        // 认得出是哪个面板就按格子读(里面的东西不一定都在桌面上见过);认不出的才拿见过的名字对
        val cells = panelTitle(s, item)?.let { insidePanel(s, it) }?.takeIf { l -> l.any { HomeNames.same(it, item) } }
        (cells ?: items).takeIf { it.isNotEmpty() }?.let { contains = it }
        val edit = s.elements.firstOrNull { it.editable }
        // 面板上已经有一行就是要的名字(放进了已有的那个文件夹,松手后它自己开着):不用改
        val shownTitle = edit?.name?.trim()?.takeIf { it.isNotEmpty() && !edit.hint } ?: title ?: wanted.takeIf { w -> panel.any { it.name == w } }
        // 这一屏带着底栏:是桌面页(还在编辑态、缩小着),不是文件夹面板——不在上面找名字、不点(r18 vivo 实测:松手后页面停在编辑态,
        // 被当成面板,长按、点了最上面一块不相干的东西)。退出去再核对
        val homeLike = HomeGrid.of(s)?.dock?.isNotEmpty() == true
        if (homeLike) {
            if (shownTitle != wanted) { renamed = false; note = "After the drop the home page was still in edit mode, so the folder was not opened or renamed. Read the home screen to see where 「${item.take(40)}」 is." }
        } else if (shownTitle != wanted) {
            val line = edit?.let { toMilli(it, s) }
                ?: panel.filter { it.name !in items }.let { rest ->
                    // 同名的有几块时取最小的那块(小米:整屏的面板容器也叫文件夹的名字)
                    (rest.filter { title != null && it.name == title }.minByOrNull { it.width * it.height } ?: rest.firstOrNull { it.name in NAME_HINTS } ?: rest.minByOrNull { it.top })?.let { it.centerX to it.centerY }
                }
            var typed = false
            if (line != null) {
                var field = edit?.let { line }
                // 点一下出来、已经有焦点的输入框直接写:再点它一下,荣耀会弹出一个小窗口再收掉,打字对不上窗口、两次都发不出去(复验4 honor_c3a_1)
                var ready = edit != null
                if (field == null) {
                    // 名字不是直接可写的:点一下(荣耀)或长按(小米、vivo)出输入框;头一种没出来换另一种
                    for (hold in listOf(profile.titleHold, !profile.titleHold)) {
                        if (hold) h.longPress(line.first, line.second) else h.tap(line.first, line.second)
                        val how = if (hold) "long-pressed the title" else "tapped the title"
                        val after = h.look() ?: run { tried += "$how: screen unreadable"; null } ?: break
                        if (normal(after)) { s = after; tried += "$how: the folder closed"; break }
                        s = after
                        val box = after.elements.firstOrNull { it.editable }
                        field = box?.let { toMilli(it, after) ?: line }
                        if (field != null) { ready = !hold && box?.focused == true; break }
                        // 长按出的是一张小菜单(vivo 有时这样):点里面的「重命名」
                        val rename = ScreenBoxes.of(after).firstOrNull { it.name in RENAME }
                        if (rename != null) {
                            h.tap(rename.centerX, rename.centerY)
                            val menu = h.look()
                            if (menu != null) { s = menu; field = menu.elements.firstOrNull { it.editable }?.let { toMilli(it, menu) ?: line } }
                            if (field != null) break
                            tried += "$how, then tapped 「${rename.name}」: no input field"
                            continue
                        }
                        tried += "$how: no input field"
                    }
                } else if (line == null) tried += "no title line found in the open folder"
                if (field != null) {
                    // 长按出来的输入框不一定有焦点(vivo:字写进去了、收起后名字没变):先点它一下,再读一屏拿此刻的编号
                    if (!ready) { h.tap(field.first, field.second); h.look()?.let { now -> if (!normal(now)) now.elements.firstOrNull { it.editable }?.let { e -> toMilli(e, now)?.let { field = it } } } }
                    typed = h.type(field!!.first, field!!.second, wanted)
                    if (typed) {
                        h.enter()
                        // 面板还开着:点一下名字上方的空白结束输入。vivo 只按返回不收下新名字(r13 实测:字打进去了,收起后还叫「文件夹」;
                        // 模型自己改名时点了空白才生效);别家点面板外是收起文件夹,名字一样留下
                        val after = h.look()
                        if (after != null && !normal(after)) h.tap(field!!.first, (field!!.second - BLANK_ABOVE).coerceAtLeast(BLANK_TOP))
                    } else tried += "typing into the title field failed"
                }
            } else tried += "no title line found in the open folder"
            renamed = typed
            if (!typed) note = "The folder was made but not renamed (${tried.joinToString("; ")}). Rename it yourself (see this launcher's notes)."
        }
        // 收起键盘、面板,回到桌面页
        val now = backToPage(h, normal) ?: return Result(true, shownTitle, contains, renamed, (note?.let { "$it " } ?: "") + "The folder panel may still be open; read the screen.")
        val named = ScreenBoxes.of(now).filter { it.name.isNotEmpty() }
        val box = ScreenBoxes.at(named, at.first, at.second) ?: named.firstOrNull { HomeNames.same(it.name, wanted) }
        val finalTitle = box?.name?.let(HomeNames::title) ?: shownTitle
        if (box != null) inside(now, box).takeIf { l -> l.any { HomeNames.same(it, item) } }?.let { contains = it }
        if (renamed == true && finalTitle != wanted) { renamed = false; note = "The new name was typed but the folder still reads 「$finalTitle」; rename it yourself." }
        if (named.any { HomeNames.same(it.name, item) && box != null && it !== box })
            return Result(false, finalTitle, contains, renamed, "「${item.take(40)}」 is on the page as its own icon again: it is not in the folder.")
        return Result(true, finalTitle, contains, renamed, note)
    }

    /**
     * 点名落在一个已有的文件夹上、没说 `folder`:文件夹松手后自己打开着(小米)就读一读里面、收起来,报进了哪一个。原来面板就那么开着,
     * 模型每放一样都要自己想办法收(13r 复验4 归类:放 6 样多点了 9 下),桌面页的前后对比也对不上。没有打开的面板、
     * 或者打开的不是原来就有的文件夹(新建的,模型可能要接着起名)返回 null,什么都不动。
     */
    suspend fun tidy(h: FolderHands, item: String, onto: String, normal: (ScreenSnapshot) -> Boolean, onPages: (String) -> Boolean): Result? {
        val s = h.look()?.takeIf { !normal(it) } ?: return null
        val open = panelTitle(s, item)?.takeIf { existing(s, it, onto, onPages) } ?: return null
        return closed(h, s, item, open, null, normal, onto)
    }

    /** 打开着的面板 [open] 是原来就有的文件夹:就是落点那个,或者桌面上记着叫这个名字的、里面又没有落点那样东西(新建的文件夹里一定有它)。 */
    private fun existing(s: ScreenSnapshot, open: String, onto: String, onPages: (String) -> Boolean) =
        HomeNames.same(open, onto) || (onPages(open) && ScreenBoxes.of(s).none { HomeNames.same(it.name, onto) })

    /** 收起打开着的已有文件夹 [open],报里面有什么、[item] 在不在、是不是要的那个。 */
    private suspend fun closed(h: FolderHands, s: ScreenSnapshot, item: String, open: String, wanted: String?, normal: (ScreenSnapshot) -> Boolean, onto: String? = null): Result {
        val items = insidePanel(s, open)
        val inIt = items.any { HomeNames.same(it, item) }
        val stuck = backToPage(h, normal) == null
        val aimed = wanted ?: onto?.let(HomeNames::title)
        val note = listOfNotNull(
            when {
                !inIt -> "The folder 「$open」 opened, but 「${item.take(40)}」 is not in it: read the home screen to see where it is."
                aimed != null && !HomeNames.same(open, aimed) -> "「${item.take(40)}」 went into the existing folder 「$open」, not 「${aimed.take(40)}」 (「$open」 keeps its name). Take it out if that is not wanted."
                else -> null
            },
            "The folder panel may still be open; read the screen.".takeIf { stuck },
        ).joinToString(" ").ifEmpty { null }
        return Result(inIt, open, items, null, note)
    }

    /**
     * 打开着的文件夹面板上的名字:最上面那一块,别的都在它下面(小米 13r 实测:名字一行在上,图标一格格在下),或者是名字那一行里的小按钮
     * (荣耀实测:名字右边有个「设置」);带页码又带底栏的是桌面页,不是面板(只看底栏不行:「热门」面板最下面一排广告图标看着就像底栏)。认不出为 null。
     */
    internal fun panelTitle(s: ScreenSnapshot, item: String): String? {
        if (HomeGrid.page(s) != null && HomeGrid.of(s)?.dock?.isNotEmpty() == true) return null
        val boxes = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
        val top = boxes.minByOrNull { it.top } ?: return null
        return HomeNames.title(top.name).takeIf { boxes.size > 1 && !HomeNames.same(top.name, item) && boxes.all { it === top || it.top >= top.bottom || (it.top > top.top && it.bottom < top.bottom) } }
    }

    /**
     * 这一屏是不是打开着的文件夹面板([item] 是拿着的那样东西):读不到桌面的页码、推不出铺满屏宽的网格,又认得出名字。
     * [dock] 是这家桌面底栏上的名字:底栏都还看得见的是一张空白页,不是面板(m7-honor-desk n7:拿着东西翻到新的一页,
     * 页上只有「搜索」和底栏,被当成名叫「搜索」的文件夹,等它收起白等了四秒)。
     */
    internal fun panelOpen(s: ScreenSnapshot, item: String, dock: Set<String>): Boolean {
        if (!s.launcher || HomeGrid.page(s) != null || HomeGrid.of(s)?.shrunk == false || panelTitle(s, item) == null) return false
        return !dockShowing(s, dock)
    }

    /** 底栏([dock],记着的那几个名字)这会儿看得见。名字里带着通知条数,会变:过半的在就算。没记着的为 false。 */
    internal fun dockShowing(s: ScreenSnapshot, dock: Set<String>): Boolean {
        val shown = ScreenBoxes.of(s).map { HomeNames.ident(it.name) }.toSet()
        return dock.isNotEmpty() && dock.count { HomeNames.ident(it) in shown } * 2 > dock.size
    }

    /**
     * 从打开的文件夹 [before] 里拿出 [taken] 之后,里面只剩一样东西,桌面把文件夹解散了:文件夹的名字和剩下的那样;还在、认不出为 null。
     * 荣耀实测(m7-honor-desk n7):「生活与健康」里拿走一样,另一样「米家」回到了文件夹原来那一格;结果里没说,模型花了三十多步找这个文件夹。
     */
    internal fun dissolved(before: ScreenSnapshot, after: ScreenSnapshot, taken: String): Pair<String, ScreenBoxes.Box>? {
        val title = panelTitle(before, taken) ?: return null
        val rest = insidePanel(before, title).filter { !HomeNames.same(it, taken) }.singleOrNull() ?: return null
        if (HomeGrid.of(after)?.shrunk != false) return null
        val now = ScreenBoxes.of(after)
        if (now.any { HomeNames.title(it.name) == title } || now.none { HomeNames.same(it.name, taken) }) return null
        return now.firstOrNull { HomeNames.same(it.name, rest) }?.let { title to it }
    }

    private fun insidePanel(s: ScreenSnapshot, title: String): List<String> = panelCells(s, title).map { it.name }.distinct()

    private fun panelCells(s: ScreenSnapshot, title: String): List<ScreenBoxes.Box> {
        // 图标一格格一样大;底下「今日推荐」那类广告条不是里面的东西(13r「热门」实测),名字那一行的按钮、格子里的「添加」也不是(荣耀实测)
        val all = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
        val under = all.filter { HomeNames.title(it.name) == title }.minByOrNull { it.width * it.height }?.bottom ?: 0
        val boxes = all.filter { it.top >= under && HomeNames.title(it.name) != title && it.name !in ADD }
        val cell = boxes.minWithOrNull(compareBy({ it.top }, { it.left })) ?: return emptyList()
        return boxes.filter { it.width == cell.width && it.height == cell.height }
    }

    /**
     * 拿着 [item] 停在文件夹 [folder] 上,它打开了:面板里第一样东西那一格的正中(千分位),在那里松手就放进去了。
     * 打开的不是这个文件夹、还是桌面页时为 null。按文件夹的名字找标题那一行,不看它是不是最上面一块:拿着东西时小米在屏幕顶上多出一条「卸载」(13r 实测)。
     */
    internal fun panelSpot(s: ScreenSnapshot, folder: String, item: String?): Pair<Int, Int>? {
        if (!s.launcher || HomeGrid.page(s) != null || HomeGrid.of(s)?.shrunk == false) return null
        val title = ScreenBoxes.of(s).filter { HomeNames.same(it.name, folder) }.minByOrNull { it.width * it.height } ?: return null
        return panelCells(s, HomeNames.title(title.name)).firstOrNull { item == null || !HomeNames.same(it.name, item) }?.let { it.centerX to it.centerY }
    }

    private suspend fun backToPage(h: FolderHands, normal: (ScreenSnapshot) -> Boolean): ScreenSnapshot? {
        var backs = 0
        var now = h.look()
        while (now != null && !normal(now) && backs++ < BACKS) { h.back(); now = h.look() }
        return now?.takeIf(normal)
    }

    /**
     * 小米 HyperOS 的改名(13r 实测 3 次都是这条路):桌面上长按文件夹图标 → 菜单「编辑」→ 编辑页点名字那一行出输入框 → 写 → 右上角「确定」。
     * 走通了返回回到桌面页的那一屏;哪一步没有就记进 [tried]、返回 null。
     */
    private suspend fun renameInMenu(h: FolderHands, box: ScreenBoxes.Box, title: String, wanted: String, normal: (ScreenSnapshot) -> Boolean, tried: MutableList<String>): ScreenSnapshot? {
        fun boxes(s: ScreenSnapshot) = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
        fun field(s: ScreenSnapshot) = s.elements.firstOrNull { it.editable }?.let { toMilli(it, s) }
        h.longPress(box.centerX, box.centerY)
        val entry = h.look()?.let(::boxes)?.filter { it.name in MENU_EDIT }?.minByOrNull { it.width * it.height }
            ?: run { tried += "long-pressed the folder icon: no edit entry in its menu"; return null }
        h.tap(entry.centerX, entry.centerY)
        val editor = h.look()?.takeIf { !normal(it) } ?: run { tried += "tapped 「${entry.name}」: no folder editor opened"; return null }
        var at = field(editor)
        if (at == null) boxes(editor).firstOrNull { it.name == title }?.let { line ->
            h.tap(line.centerX, line.centerY)
            at = h.look()?.let(::field)
        }
        val (x, y) = at ?: run { tried += "the folder editor showed no input field for the name"; return null }
        if (!h.type(x, y, wanted)) { tried += "typing into the name field of the folder editor failed"; return null }
        val save = h.look()?.let(::boxes)?.firstOrNull { it.name in SAVE }
        if (save != null) h.tap(save.centerX, save.centerY) else h.enter()
        return h.look()?.takeIf(normal) ?: run { tried += "the folder editor did not close after 「${save?.name ?: "enter"}」"; null }
    }

    /**
     * 桌面页上叫 [name] 的是不是文件夹:vivo 的写法自己就说明了;小米的文件夹是一块带名字的,里面还有图标、名字各一块叫同一个名字
     * (App 图标只有一块)。看不出来的算不是。
     */
    internal fun isFolder(s: ScreenSnapshot, name: String): Boolean {
        if (HomeNames.folderLike(name)) return true
        val title = HomeNames.title(name)
        fun inner(n: UiTreeNode): Boolean = n.children.any { c -> ScreenBoxes.label(c)?.let(HomeNames::title) == title || inner(c) }
        fun visit(n: UiTreeNode): Boolean = if (ScreenBoxes.label(n) == name) inner(n) else n.children.any(::visit)
        return ScreenBoxes.appWindows(s).any { w -> w.nodes.any(::visit) }
    }

    /** 元素中心(千分位);没有边界为 null。 */
    private fun toMilli(e: UiElement, @Suppress("UNUSED_PARAMETER") s: ScreenSnapshot): Pair<Int, Int>? = e.midX?.let { x -> e.midY?.let { y -> x to y } }

    /** 关着的文件夹里读得到的名字(vivo:文件夹节点下面挂着每个 App);别家读不到为空。 */
    internal fun inside(s: ScreenSnapshot, box: ScreenBoxes.Box): List<String> {
        val out = ArrayList<String>()
        fun collect(n: UiTreeNode) { ScreenBoxes.label(n)?.let { out += it }; n.children.forEach(::collect) }
        fun visit(n: UiTreeNode) {
            val b = n.bounds
            if (ScreenBoxes.valid(b) && b[0] == box.left && b[1] == box.top && b[2] == box.right && b[3] == box.bottom && ScreenBoxes.label(n) == box.name) {
                n.children.forEach(::collect); return
            }
            n.children.forEach(::visit)
        }
        ScreenBoxes.appWindows(s).forEach { w -> w.nodes.forEach(::visit) }
        return out.filter { it != box.name && it != HomeNames.title(box.name) }.distinct()
    }
}
