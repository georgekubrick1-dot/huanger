package ai.xianhuang.agent.core.uistate

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 活的拖动里的那只手(桌面上的 phone_drag,ADR 0081 第三轮):按下之后一步步走,中途可以读屏,读到什么再决定下一步往哪走。
 * 坐标是像素。端口实现(安卓:经内置助手逐个注入触摸事件);[up] 之前端口保证最后一定抬手。
 */
interface DragHand {
    suspend fun down(x: Int, y: Int)
    /** 从此刻的位置匀速移到 ([x],[y]),用时 [ms]。 */
    suspend fun moveTo(x: Int, y: Int, ms: Long)
    /** 原地按住 [ms]。 */
    suspend fun rest(ms: Long)
    suspend fun up()
    /** 此刻的一屏(不登记编号);读不到为 null。 */
    suspend fun look(): ScreenSnapshot?
    /** 此刻的时刻(毫秒,只用来算过了多久):读屏要花几百毫秒,那段时间手指一直停在原处,要算进停留里。 */
    fun clock(): Long = System.nanoTime() / 1_000_000
    /** 排查用的一行记录(真机上进系统日志);默认不记。 */
    fun note(text: String) {}
}

/**
 * 拖动开始后整页挪了位置(小米桌面一拿起图标整页缩小,格子跟着变,落点给的是没缩小时的坐标就会落高一排,
 * 复验 13r:24 次里 15 次高一排)。这里从拿起前后两屏里同名的块推出一条换算(每条轴:新 = [ax]·旧 + [bx]),
 * 落点、悬停处按它换成拿起之后的位置。两屏没变(三星、vivo、荣耀实测都不缩)时推出来就是不换算([identity])。纯函数,坐标千分位。
 */
object GridShift {
    data class Map(val ax: Double, val bx: Double, val ay: Double, val by: Double) {
        fun x(v: Int) = (ax * v + bx).roundToInt().coerceIn(0, 999)
        fun y(v: Int) = (ay * v + by).roundToInt().coerceIn(0, 999)
        /** 反过来:缩小后的位置对应正常铺开时的哪一点。 */
        fun backX(v: Int) = ((v - bx) / ax).roundToInt().coerceIn(0, 999)
        fun backY(v: Int) = ((v - by) / ay).roundToInt().coerceIn(0, 999)
        val identity get() = abs(ax - 1) < SAME_SCALE && abs(ay - 1) < SAME_SCALE && abs(bx) < SAME_OFFSET && abs(by) < SAME_OFFSET
    }

    val NONE = Map(1.0, 0.0, 1.0, 0.0)
    private const val SAME_SCALE = 0.02
    private const val SAME_OFFSET = 6.0
    /** 认得出的缩放范围;出了这个范围多半是两屏根本不是同一页,不换算。 */
    private val SCALE = 0.6..1.15
    private const val MIN_PAIRS = 2

    private fun median(v: List<Double>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

    /**
     * [before] / [during]:拿起前、拿起后这一页格子区里带名字的块(底栏不缩,不要给进来);[skip] 是被拿起的那一块的名字。
     * 同名的块两屏里各只有一个的才配对;配得上的不足 [MIN_PAIRS] 对、或推出的缩放不像话,返回 null(不知道,调用方不换算)。
     */
    fun fit(before: List<ScreenBoxes.Box>, during: List<ScreenBoxes.Box>, skip: String? = null): Map? {
        fun unique(l: List<ScreenBoxes.Box>) = l.filter { it.name.isNotEmpty() && it.name != skip }.groupBy { it.name }.filterValues { it.size == 1 }.mapValues { it.value[0] }
        val a = unique(before); val b = unique(during)
        val pairs = a.keys.filter { it in b }.map { a.getValue(it) to b.getValue(it) }.filter { it.first.width > 0 && it.first.height > 0 }
        if (pairs.size < MIN_PAIRS) return null
        val ax = median(pairs.map { it.second.width.toDouble() / it.first.width })
        val ay = median(pairs.map { it.second.height.toDouble() / it.first.height })
        if (ax !in SCALE || ay !in SCALE) return null
        fun mid(l: Int, r: Int) = (l + r) / 2.0
        val bx = median(pairs.map { mid(it.second.left, it.second.right) - ax * mid(it.first.left, it.first.right) })
        val by = median(pairs.map { mid(it.second.top, it.second.bottom) - ay * mid(it.first.top, it.first.bottom) })
        val m = Map(ax, bx, ay, by)
        // 大多数块得对得上这条换算,否则是两屏内容不同(翻了页、开了别的面板),不是整页挪了位置
        val fits = pairs.count { (p, q) -> abs(m.x(p.centerX) - q.centerX) <= FIT_TOL && abs(m.y(p.centerY) - q.centerY) <= FIT_TOL }
        return m.takeIf { fits * 3 >= pairs.size * 2 }
    }

    /**
     * 从打开的文件夹里拿出来的:拿起前后不是同一页,没有可比的一屏。看这一页的图标此刻对得上格子的哪一种铺法([candidates]:上次推出的、这家量过的),
     * 比没缩小时对上的多才算;都不比它多为 null(没缩)。这一页一个图标都没有就按量过的算。
     */
    fun among(now: List<ScreenBoxes.Box>, grid: HomeGrid.Grid, candidates: List<Map>): Map? {
        fun score(m: Map) = now.count { b -> grid.cells.any { abs(m.x(it.x) - b.centerX) <= FIT_TOL && abs(m.y(it.y) - b.centerY) <= FIT_TOL } }
        val plain = score(NONE)
        return candidates.maxByOrNull(::score)?.takeIf { now.isEmpty() || score(it) > plain }
    }

    private const val FIT_TOL = 14
}

/**
 * 各家桌面拖动时要按实测来的几个数(同一份数字也写在桌面知识里给模型看)。
 * 没实测过的桌面用 [DEFAULT]。按包名认:这些是各家桌面程序自己的脾气,不是哪台手机的。
 */
data class LauncherProfile(
    /** 边缘翻页时手指离屏幕左右边多远(千分位)。 */
    val edgeInset: Int = 15,
    /** 贴边一次最多停多久(没翻就逐次加长,加到这里为止)。 */
    val turnTimeoutMs: Long = 2_000,
    /** 贴边一次先停多久:要比这家桌面翻第一页的等待长一点,比连翻两页短。没量过的从短的试起。 */
    val edgeDwellMs: Long = 300,
    /** 落在别的图标 / 文件夹上时松手前悬停多久(模型没给 hoverMs 时)。小米不悬停不建文件夹,反而把一排图标各挤一格。 */
    val ontoHoverMs: Long = 600,
    /**
     * 手指拿着东西停在已有的文件夹上,从到位算起多久它自己打开;没量过的为 null,按 [ontoHoverMs] 停。到位那一刻文件夹就收东西了,不用等;
     * 等到它打开,松手就松在面板上:手指底下碰巧是面板里的格子才放得进,是标题、空处就回原处。
     * 13r 桌面自己的日志(0.7.3.20 f7-13r-desk,18 次):到位后 870–888 毫秒 onFolderOpenOrClose;102、513 毫秒松手的都进了,
     * 973–984 毫秒松手的(原来定的停 950 毫秒,正好晚 100 毫秒)一次没进。
     */
    val folderOpensMs: Long? = null,
    /** 落在空格上松手前停多久。 */
    val dropHoverMs: Long = 350,
    /**
     * 翻页时手指走在两排图标之间,翻完退到两列之间等着读屏,不压在图标上。荣耀拿着东西停在图标上不到一秒就把两样合成新文件夹、还自己打开
     * (原来退到离边缘 170 处,正压着边上那一列;m5-honor-desk n0:「荣耀运动健康」翻到第 3 页,和「米家」合成了「生活与健康」)。
     * 停在图标之间那一排会让位,读到的空格可能临时被占,落点那里再看一眼([run])。也不能退到最后一排下面的页码点那里等:
     * 桌面还当东西在上一页,松手落进了上一页的同一格(m8-honor-desk n8,四次里三次)。别家没量过,不改。
     */
    val turnClearOfIcons: Boolean = false,
    /** 打开的文件夹里,名字要长按才出输入框(小米、vivo 实测);别家点一下或直接可写。 */
    val titleHold: Boolean = false,
    /**
     * 拿起东西后整页缩成什么样(量到的,千分位);不缩的、没量过的为 null。知道它,拿起来就先把手指带到自己那一格缩小后的正中再停下读屏:
     * 整页一缩,原来按着的那一点常常落在别的格上(13r 第 4 排的图标落到上一排的文件夹边上,停着读屏的工夫桌面当成要放进那个文件夹,
     * 复验4 归类从那一格拿起的 5 次全没放对)。落点仍按读到的一屏现推换算,这里的数只管先停在哪。
     */
    val heldShift: GridShift.Map? = null,
    /** 文件夹改名在长按桌面图标出的菜单里(小米 HyperOS:「编辑」→ 编辑页 → 右上角「确定」);打开的面板里长按、点名字都不出输入框。 */
    val renameInMenu: Boolean = false,
) {
    companion object {
        val DEFAULT = LauncherProfile()
        private val KNOWN = mapOf(
            "com.sec.android.app.launcher" to LauncherProfile(edgeInset = 14),
            "com.miui.home" to LauncherProfile(edgeInset = 10, ontoHoverMs = 1_600, folderOpensMs = 870, titleHold = true,
                heldShift = GridShift.Map(0.878, 60.8, 0.884, 100.3), renameInMenu = true),
            "com.bbk.launcher2" to LauncherProfile(edgeInset = 10, titleHold = true),
            "com.hihonor.android.launcher" to LauncherProfile(edgeInset = 50, edgeDwellMs = 550, turnClearOfIcons = true),
        )
        fun of(packageName: String?): LauncherProfile = KNOWN[packageName] ?: DEFAULT
    }
}

/**
 * 桌面上一次活的拖动怎么走(纯逻辑;手和眼由 [DragHand] 给):
 * 1. 按住把东西拿起来,轻轻挪一下,读一屏:整页挪了位置就推出换算([GridShift]);量到过会缩小的桌面([LauncherProfile.heldShift])
 *    拿起来就先到自己那一格缩小后的正中停着读;
 * 2. 是从打开的文件夹里往外拿:先移到面板外等它收起(读到桌面网格为止);
 * 3. 要去别的页:贴到屏幕边缘停一小会儿就离开,离开后读屏看翻没翻,没翻下一次停久一点(各家停多久翻几页不一样,停久了连翻几页
 *    还会新建空白页——复验里 S23、13r、荣耀跨页都败在让模型手排毫秒;也不能贴着边读屏,读一次屏的工夫已经连翻两页),
 *    一页一页数到目标页,翻过了就往回翻;
 * 4. 到了再定落点:格子按拿起之后的位置换算,`empty` 取此刻读到的第一个空格;落在别的图标上按这家桌面要的时长悬停;松手。
 * 哪一步办不成(文件夹不收、页不翻)就把东西带回原处放下,不把它丢在半路。
 */
internal object HomeDrag {
    sealed interface Target {
        /** 千分位的点(模型给的坐标、控件中心)。 */
        data class Point(val x: Int, val y: Int) : Target
        data class Cell(val row: Int, val column: Int) : Target
        data object Empty : Target
        /** 叫这个名字的那样东西(在目标页上,到了再找;文件夹按它的名字认):落在它上面。 */
        data class Named(val name: String) : Target
    }

    class Via(val x: Int, val y: Int, val pauseMs: Long)

    class Plan(
        /** 动手前的一屏。 */
        val before: ScreenSnapshot,
        val from: Pair<Int, Int>,
        val via: List<Via>,
        val to: Target,
        val toPage: DragArgs.Page?,
        val holdMs: Long,
        val moveMs: Long,
        /** 模型给的松手前悬停;没给为 null(按落在什么上取 [LauncherProfile] 里的)。 */
        val hoverMs: Long?,
        val profile: LauncherProfile,
        /** 这家桌面正常铺开时的格子(列、行、每格中心);此刻这一屏推不出来时(开着文件夹)用会话里记着的那一份,都没有为 null。 */
        val grid: HomeGrid.Grid?,
        /** 上一次拖动推出的换算:从文件夹里往外拿时,拿起前后不是同一页,这一次推不出来,用它。 */
        val knownShift: GridShift.Map? = null,
        /** 落点是模型点名的那样东西(名字、引用):就是要落在它上面(建文件夹、放进文件夹)。 */
        val ontoNamed: Boolean = false,
        /**
         * 各页上有哪些东西(按页序;任务开始时逐页读全了才给):读不到页码的桌面(荣耀)靠它认翻到了第几页。
         * 没有它只能数「内容换了几回」,一下连翻两页也只算一页(r11 荣耀:从第 1 页带去第 3 页,两次都落在了别的页上)。
         */
        val pageNames: List<Set<String>> = emptyList(),
        /** 不赶在文件夹打开之前松手,而是停到它打开、到面板里的格子上再松手(前一次没放进去,再来一次时用)。 */
        val throughPanel: Boolean = false,
    )

    class Outcome(
        /** 放下了(true),还是没办成、带回原处松手了(false)。 */
        val dropped: Boolean,
        /** 松手的点(千分位),按正常铺开的页面说(整页缩小着时手指实际在换算后的位置,这里是换算前的:和读屏给的格子对得上)。 */
        val releasedAt: Pair<Int, Int>,
        /** 松手处此刻(松手前最后读到的一屏)是什么;空白为 null。 */
        val releasedOn: String?,
        val cell: HomeGrid.Cell?,
        val pageBefore: HomeGrid.Page?,
        val pageArrived: HomeGrid.Page?,
        val turns: Int,
        /** 这次推出的换算(不是不换算时);会话记着留给下一次。 */
        val shift: GridShift.Map?,
        /** 没办成的原因(给模型看的英文),办成为 null。 */
        val problem: String?,
        /** 手指实际松开的点(千分位;整页缩小着时是换算后的)。 */
        val dropPoint: Pair<Int, Int>? = null,
        /** [releasedOn] 是个原来就有的文件夹(认得出时)。 */
        val ontoFolder: Boolean = false,
    )

    private const val NUDGE = 14
    private const val NUDGE_MS = 120L
    private const val AFTER_NUDGE_MS = 280L
    private const val LEAVE_EDGE_MS = 120L
    private const val AFTER_TURN_MS = 380L
    private const val POLL_MS = 90L
    private const val SETTLE_MS = 200L
    private const val SETTLE_LOOKS = 3
    private const val SHRINK_SETTLE_MS = 350L
    private const val PROBE_STEP = 36
    private const val HELD_LOOKS = 2
    private const val ON_CELL = 8
    private const val PROBE_MOVE_MS = 220L
    private const val EDGE_MOVE_MS = 450L
    private const val DWELL_STEP_MS = 250L
    private const val MIN_DWELL_MS = 100L
    private const val MAX_MISSES = 7
    private const val FOLDER_CLOSE_MS = 2_600L
    private const val RETREAT = 170
    private const val CLEAR_OF_BAR = 130
    private const val KNOWN_PAGE = 0.6
    private const val ONTO_MOVE_MS = 120L
    private const val REAIMS = 2
    private const val MIN_ONTO_MS = 100L
    private const val REAIM_MS = 300L
    /** 放进已有的文件夹(停久了会自己打开的桌面)松手前停多久:只要手指停稳。 */
    private const val INTO_FOLDER_MS = 250L
    private const val PANEL_LOOKS = 6
    private const val PANEL_MOVE_MS = 200L
    private const val PANEL_REST_MS = 400L
    private const val MAX_TURNS = 8
    private const val BACK_HOME_MS = 500L
    /** 没名字的块多大以内算桌面上的一样东西(千分位);再大是容器。 */
    private const val UNNAMED_MAX = 600
    private const val UNNAMED = "an item with no readable name (a large folder or widget)"
    private val EDGE_Y = 260..740

    private fun px(v: Int, size: Int) = toPx(v, size)

    /**
     * 打开着的文件夹面板(里面带名字的块 [named])外面的几处,先试上面。不高过 [CLEAR_OF_BAR]:小米拿着东西时屏幕顶上有一条「卸载」
     * (13r 实测占 71–111),先停到那上面,文件夹就一直不收(m9-13r-desk w3:「热门」面板高,第一站是 y=95,「小游戏」四次都没拿出来)。
     */
    internal fun outside(named: List<ScreenBoxes.Box>): List<Pair<Int, Int>> {
        val top = named.minOfOrNull { it.top } ?: 300
        val bottom = named.maxOfOrNull { it.bottom } ?: 700
        return listOfNotNull((500 to (top - 70).coerceAtLeast(CLEAR_OF_BAR)).takeIf { it.second < top }, (500 to (bottom + 70)).takeIf { bottom + 70 <= 900 }, 500 to CLEAR_OF_BAR).distinct()
    }

    /** 格子区里带名字的块(底栏、页码以下的不算):整页缩小时底栏不跟着缩。 */
    private fun gridBoxes(s: ScreenSnapshot, grid: HomeGrid.Grid?): List<ScreenBoxes.Box> {
        val boxes = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
        val dock = grid?.dock?.map { it.name }?.toSet().orEmpty()
        val floor = grid?.dock?.minOfOrNull { it.top } ?: 999
        return boxes.filter { it.name !in dock && it.centerY < floor }
    }

    /** 两屏是不是同一页:读得到页码比页码;读不到比格子区的名字(一大半不一样就是换了页,荣耀只能这样认)。 */
    internal fun turned(was: ScreenSnapshot, now: ScreenSnapshot, skip: String?, grid: HomeGrid.Grid?): Boolean {
        val a = HomeGrid.page(was); val b = HomeGrid.page(now)
        if (a != null && b != null) return a.number != b.number
        val x = gridBoxes(was, grid).map { it.name }.filter { it != skip }.toSet()
        val y = gridBoxes(now, grid).map { it.name }.filter { it != skip }.toSet()
        if (x.isEmpty() && y.isEmpty()) return false
        val same = x.intersect(y).size
        return same * 2 < maxOf(x.size, y.size)
    }

    suspend fun run(hand: DragHand, plan: Plan): Outcome {
        val w = plan.before.width; val h = plan.before.height
        val boxesBefore = ScreenBoxes.of(plan.before)
        val pressed = ScreenBoxes.at(boxesBefore, plan.from.first, plan.from.second)?.name?.takeIf { it.isNotEmpty() }
        /**
         * 动手前开着的文件夹面板上名字那一块。荣耀的面板最下面有一排推荐的 App,看着像底栏,读成「缩小着的桌面页」(m3-honor-desk n2、n6);
         * 还没拿起东西时整页不会缩,缩着又认得出名字的是面板。不是这种为 null(别的面板按 [homePage] 的底栏认)。
         */
        val panelName = HomeFolder.panelTitle(plan.before, pressed.orEmpty())?.takeIf { plan.before.launcher && HomeGrid.of(plan.before)?.shrunk == true }
            ?.let { t -> boxesBefore.filter { HomeNames.title(it.name) == t }.minByOrNull { it.width * it.height } }
        /**
         * 这一屏的网格是不是桌面页的:记着的桌面页有底栏而这一屏没有,是打开着的文件夹(vivo 的文件夹自己有页码和一格格的图标);
         * 面板的名字还在原处的也是。
         */
        fun homePage(g: HomeGrid.Grid?, s: ScreenSnapshot) = g != null && (g.dock.isNotEmpty() || plan.grid?.dock.isNullOrEmpty()) &&
            (panelName == null || ScreenBoxes.of(s).none { it == panelName })
        val gridBefore = HomeGrid.of(plan.before)?.takeIf { homePage(it, plan.before) }
        val grid = gridBefore?.takeIf { !it.shrunk } ?: plan.grid
        var at = plan.from
        suspend fun go(x: Int, y: Int, ms: Long) { hand.moveTo(px(x, w), px(y, h), ms); at = x to y }
        var seen: ScreenSnapshot? = null
        /** 拿起后整页缩小的换算(小米);推出来之前为 null。 */
        var shift: GridShift.Map? = null
        /** 从打开的文件夹里拿出来、文件夹已经收起。 */
        var leftFolder = false
        /** 从哪个文件夹里拿的;不是从文件夹里拿的为 null。 */
        val outOf = if (gridBefore == null && plan.before.launcher) HomeFolder.panelTitle(plan.before, pressed.orEmpty()) else null
        suspend fun putBack(problem: String, pageBefore: HomeGrid.Page?, page: HomeGrid.Page?, turns: Int): Outcome {
            // 从文件夹里拿出来的,原处是那个文件夹:面板已经收起,照面板上的坐标放就落在了桌面随便一格上、还挤开那里的图标
            // (S23 m4-s23-back:「提醒」落在 r4c4,「淘宝闪购」被挤走)
            val folder = outOf?.takeIf { leftFolder }?.let { name -> seen?.let { s -> ScreenBoxes.of(s).filter { HomeNames.same(it.name, name) }.maxByOrNull { it.width * it.height } } }
            if (folder != null) {
                go(folder.centerX, folder.centerY, ONTO_MOVE_MS)
                hand.rest(if (plan.profile.folderOpensMs != null) INTO_FOLDER_MS else plan.profile.ontoHoverMs)
                hand.up()
                return Outcome(false, plan.from, null, null, pageBefore, page, turns, null, problem)
            }
            // 原处也要按缩小后的页面换算:不换算就落在了别的格上(r12 13r 实测:「高德地图」放回 r3c4,手指按没缩小的坐标走,
            // 那一点在缩小的页面上是上一排的文件夹,图标被放进了文件夹)
            val back = shift?.takeIf { !it.identity }
            go(back?.x(plan.from.first) ?: plan.from.first, back?.y(plan.from.second) ?: plan.from.second, BACK_HOME_MS)
            hand.rest(300)
            hand.up()
            return Outcome(false, plan.from, null, null, pageBefore, page, turns, null, problem)
        }

        hand.down(px(at.first, w), px(at.second, h))
        hand.rest(plan.holdMs)
        var pageBefore = HomeGrid.page(plan.before)
        /** 自己那一格缩小后的正中(这家桌面拿起东西整页会缩、又是从桌面页上拿的才有)。 */
        val ownSpot = plan.profile.heldShift?.takeIf { gridBefore != null }?.let { held ->
            // 动手前这一页已经缩着(编辑态没退)的不算;图标少的页只看这一屏分不清,看按下的那样东西是不是正在正常铺开的格子中间
            val c = grid?.cellAt(at.first, at.second)?.takeIf { gridBefore?.shrunk == false || (abs(it.x - at.first) <= ON_CELL && abs(it.y - at.second) <= ON_CELL) }
            c?.let { (plan.knownShift?.takeIf { !it.identity } ?: held).let { m -> m.x(c.x) to m.y(c.y) } }
        }
        if (ownSpot != null) {
            // 手指要挪开一小段才进入拖动、整页才缩:离自己那一格的新位置太近(缩小中心附近的几格)就先横着挪开再过去
            if (kotlin.math.hypot((ownSpot.first - at.first).toDouble(), (ownSpot.second - at.second).toDouble()) < PROBE_STEP)
                go(at.first + if (at.first > 500) -PROBE_STEP else PROBE_STEP, at.second, NUDGE_MS)
            go(ownSpot.first, ownSpot.second, PROBE_MOVE_MS)
            seen = null
            // 第一眼没推出来(没读到、页面还在缩):原地再看一眼
            for (i in 0 until HELD_LOOKS) {
                hand.rest(SHRINK_SETTLE_MS)
                val s = hand.look() ?: continue
                seen = s
                shift = GridShift.fit(gridBoxes(plan.before, grid), gridBoxes(s, grid), pressed) ?: continue
                break
            }
        } else {
            // 轻轻挪一下:多数桌面要手指动了才算开始拖
            hand.moveTo(px(at.first, w) + NUDGE, px(at.second, h) + NUDGE, NUDGE_MS)
            hand.rest(AFTER_NUDGE_MS)
            seen = hand.look()
            shift = seen?.let { GridShift.fit(gridBoxes(plan.before, grid), gridBoxes(it, grid), pressed) }
        }
        // 有的桌面要手指挪开一小段才进入拖动、整页才缩小(13r 实测:只轻挪十几个像素时读到的还是原样,走到落点才缩,第 3 排落到第 2 排):
        // 第一眼没看出挪动就朝要去的方向再挪一点,停一下再看一眼。只在自己这一格里挪:停在别的格子边上桌面会当成要插进去,
        // 把那一排图标挤开(13r 实测:往相邻的图标上放,先在两格之间停了一秒,目标图标被挤到了上一排)
        if (ownSpot == null && shift.let { it == null || it.identity }) {
            val toward = plan.via.firstOrNull()?.let { it.x to it.y } ?: when (val t = plan.to) {
                is Target.Point -> t.x to t.y
                is Target.Cell -> grid?.cells?.firstOrNull { it.row == t.row && it.column == t.column }?.let { it.x to it.y }
                Target.Empty, is Target.Named -> null
            } ?: (500 to 450)
            val dx = toward.first - at.first; val dy = toward.second - at.second
            val far = kotlin.math.hypot(dx.toDouble(), dy.toDouble())
            val (qx, qy) = if (far >= PROBE_STEP) (at.first + dx * PROBE_STEP / far).roundToInt() to (at.second + dy * PROBE_STEP / far).roundToInt()
                else at.first to (at.second + if (at.second > 500) -PROBE_STEP else PROBE_STEP)
            go(qx, qy, PROBE_MOVE_MS)
            hand.rest(SHRINK_SETTLE_MS)
            hand.look()?.let { s2 -> seen = s2; GridShift.fit(gridBoxes(plan.before, grid), gridBoxes(s2, grid), pressed)?.let { shift = it } }
        }
        var fitted = shift?.takeIf { !it.identity }
        hand.note("held $pressed page=${seen?.let(HomeGrid::page)} read=${seen != null} boxes=${seen?.let { gridBoxes(it, grid).size }} shift=$shift")

        for (v in plan.via) { go(v.x, v.y, plan.moveMs); hand.rest(v.pauseMs) }

        // 从打开的文件夹里往外拿(这一屏是桌面程序、却推不出网格,而落点不是这一屏上的哪个东西):先到面板外等它收起
        val target = plan.to
        val ontoHere = (target as? Target.Point)?.let { ScreenBoxes.at(boxesBefore.filter { b -> b.name.isNotEmpty() && b.name != pressed }, it.x, it.y) } != null
        if (gridBefore == null && plan.before.launcher && (!ontoHere || plan.toPage != null)) {
            val named = boxesBefore.filter { it.name.isNotEmpty() }
            val top = named.minOfOrNull { it.top } ?: 300
            val bottom = named.maxOfOrNull { it.bottom } ?: 700
            val aim = (target as? Target.Point)?.takeIf { it.y < top - 20 || it.y > bottom + 20 }?.let { it.x to it.y }
            for ((x, y) in listOfNotNull(aim) + outside(named)) {
                go(x, y, plan.moveMs)
                var waited = 0L
                while (waited < FOLDER_CLOSE_MS) {
                    hand.rest(POLL_MS); waited += POLL_MS
                    val s = hand.look() ?: continue
                    val g = HomeGrid.of(s)
                    if (if (g != null) homePage(g, s) else HomeGrid.page(s) != null) { seen = s; leftFolder = true; break }
                }
                if (leftFolder) break
            }
            if (!leftFolder) return putBack("the folder did not close while the item was held outside it; the item was put back", pageBefore, pageBefore, 0)
        }
        /** 从文件夹里出来的:这一页此刻缩没缩小(13r m7b-13r-desk b06:整页缩小着,照没缩小的坐标松手,r3c3 落到了 r2c3)。 */
        fun shiftAfterFolder(): GridShift.Map? = seen?.let { s -> grid?.let { GridShift.among(gridBoxes(s, it).filter { b -> b.name != pressed }, it, listOfNotNull(plan.knownShift, plan.profile.heldShift).filterNot { m -> m.identity }) } }
        if (leftFolder) { shift = shiftAfterFolder(); fitted = shift }
        var map = shift ?: GridShift.NONE

        // 翻页
        // 从文件夹里出来的:文件夹面板上的页码(vivo「1/1」)不是桌面的
        if (leftFolder) pageBefore = seen?.let(HomeGrid::page)
        var page = seen?.let(HomeGrid::page) ?: pageBefore
        var turns = 0
        /** 净翻了几页(往后为正):办不成时照这个数翻回去。 */
        var net = 0
        val clear = grid?.takeIf { plan.profile.turnClearOfIcons }
        /** 两排图标正中间的那些高度(千分位);不用避开图标的桌面、推不出格子时为空。 */
        val rowGaps = clear?.cells?.map { it.y }.orEmpty().distinct().sorted().zipWithNext { p, q -> map.y((p + q) / 2) }.filter { it in EDGE_Y }
        val columnGaps = clear?.cells?.map { it.x }.orEmpty().distinct().sorted().zipWithNext { p, q -> map.x((p + q) / 2) }
        val edgeY = map.y(at.second).let { y -> rowGaps.minByOrNull { abs(it - y) } ?: y.coerceIn(EDGE_Y.first, EDGE_Y.last) }
        /** 贴边停多久:从这家桌面的起步值开始,没翻就加长;翻了就记住这个时长接着用。 */
        var dwell = plan.profile.edgeDwellMs
        /**
         * 往一个方向翻一页:贴到边缘停 [dwell],马上离开,离开之后再读屏看翻没翻。翻了为 true。
         * 读屏要几百毫秒(S23 实测贴边时 600–700),比桌面连翻的间隔还长:贴着边读,读完已经翻过两页了(S23、13r 实测来回翻了 8 次)。
         */
        /** 这一屏是记着的第几页(从 1 起):格子区的名字和哪一页的最像、又像得够;认不出为 null。 */
        fun known(s: ScreenSnapshot?): Int? {
            if (s == null || plan.pageNames.size < 2) return null
            val names = gridBoxes(s, grid).map { HomeNames.ident(it.name) }.filter { it != pressed }.toSet()
            if (names.isEmpty()) return null
            val scored = plan.pageNames.map { p -> names.intersect(p).size.toDouble() / maxOf(names.size, p.count { it != pressed }, 1) }
            val best = scored.indices.maxByOrNull { scored[it] } ?: return null
            return (best + 1).takeIf { scored[best] >= KNOWN_PAGE && scored.count { it >= KNOWN_PAGE } == 1 }
        }
        /**
         * 离开边缘等着读屏时,手指底下碰巧是个文件夹、读得又慢,它会自己打开,读到的就是面板不是这一页:移到面板外等它收起,再读这一页。
         * 荣耀的大文件夹占好几格,碰上的机会更多(m4b-honor-desk n6:翻到第 2 页,面板被当成桌面页,往回翻时页数算错,东西丢在了第 2 页)。
         */
        suspend fun outOfPanel(s: ScreenSnapshot?): ScreenSnapshot? {
            if (s == null || !HomeFolder.panelOpen(s, pressed.orEmpty(), grid?.dock.orEmpty().map { it.name }.toSet())) return s
            hand.note("a folder opened under the finger; leaving its panel")
            outside(ScreenBoxes.of(s).filter { it.name.isNotEmpty() }).first().let { (x, y) -> go(x, y, ONTO_MOVE_MS) }
            var waited = 0L
            while (waited < FOLDER_CLOSE_MS) {
                hand.rest(SETTLE_MS); waited += SETTLE_MS
                hand.look()?.takeIf { HomeGrid.page(it) != null || HomeGrid.of(it)?.shrunk == false }?.let { return it }
            }
            return s
        }
        suspend fun turnOnce(forward: Boolean): Boolean {
            val edge = if (forward) 999 - plan.profile.edgeInset else plan.profile.edgeInset
            val was = seen ?: plan.before
            go(edge, edgeY, plan.moveMs.coerceAtMost(EDGE_MOVE_MS))
            hand.rest(dwell)
            go((if (forward) columnGaps.lastOrNull() else columnGaps.firstOrNull()) ?: if (forward) edge - RETREAT else edge + RETREAT, edgeY, LEAVE_EDGE_MS)
            hand.rest(AFTER_TURN_MS)
            val settled = outOfPanel(hand.look())
            val before = page; val now = settled?.let(HomeGrid::page)
            // 读不到页码:按记着的各页内容认前后各是第几页
            val wasAt = if (now == null) known(was) else null
            val nowAt = if (now == null) known(settled) else null
            hand.note("edge ${if (forward) "fwd" else "back"} dwell=$dwell was=${before ?: wasAt} now=${now ?: nowAt}")
            val moved = if (wasAt != null && nowAt != null) wasAt != nowAt else settled != null && turned(was, settled, pressed, grid)
            if (settled == null || !moved) {
                dwell = (dwell + DWELL_STEP_MS).coerceAtMost(plan.profile.turnTimeoutMs)
                return false
            }
            seen = settled
            turns++
            // 一下翻了不止一页:停久了,下一次停短些
            val step = if (before != null && now != null) now.number - before.number else if (wasAt != null && nowAt != null) nowAt - wasAt else if (forward) 1 else -1
            if (kotlin.math.abs(step) > 1) dwell = (dwell / 2).coerceAtLeast(MIN_DWELL_MS)
            net += step
            page = now ?: page
            return true
        }
        /** 办不成:翻回动手的那一页,放回原处。 */
        suspend fun carryBack(problem: String): Outcome {
            var tries = 0
            while (net != 0 && tries++ < MAX_TURNS + MAX_MISSES) turnOnce(net < 0)
            return putBack(if (net == 0) problem else "$problem (it could not be carried back to its page; check where it is)", pageBefore, page, turns)
        }
        val toPage = plan.toPage
        var furthest: HomeGrid.Page? = null
        if (toPage != null) {
            val start = page
            val wanted = when (toPage) {
                is DragArgs.Page.Relative -> toPage.delta
                is DragArgs.Page.Absolute -> start?.let { toPage.number - it.number }
                    ?: return putBack("this launcher does not expose page numbers; use toPage \"next\" or \"previous\"", pageBefore, page, 0)
            }
            var misses = 0
            while (net != wanted && turns < MAX_TURNS && misses < MAX_MISSES) {
                if (turnOnce(wanted > net)) misses = 0 else misses++
            }
            furthest = page
            if (net != wanted) return carryBack(
                if (turns == 0) "the page did not turn while the item was held at the screen edge; the item was put back"
                else "could not reach the target page (got to ${furthest?.let { "page ${it.number}/${it.total}" } ?: "$net page(s) away"}); the item was put back")
        }

        // 落点:按此刻读到的一屏定。刚翻过页、刚出文件夹时页面可能还在滑:再看一眼,两眼一样才算停稳(13r、vivo 实测:
        // 翻页后马上读到的块还偏着,把空格认成了旁边的图标)
        if (turns > 0 || leftFolder) {
            // 停久了文件夹会自己打开的桌面:翻完页手指正好压着一个文件夹,就先挪到最近的一格不是文件夹的地方再等
            val s = seen
            if (plan.profile.folderOpensMs != null && s != null && grid != null) {
                val boxes = gridBoxes(s, grid)
                fun folder(x: Int, y: Int) = ScreenBoxes.at(boxes, x, y)?.let { HomeFolder.isFolder(s, it.name) } == true
                if (folder(at.first, at.second)) grid.cells.map { map.x(it.x) to map.y(it.y) }.filterNot { (x, y) -> folder(x, y) }
                    .minByOrNull { (x, y) -> abs(x - at.first) + abs(y - at.second) }?.let { (x, y) -> go(x, y, ONTO_MOVE_MS) }
            }
            var tries = 0
            while (tries++ < SETTLE_LOOKS) {
                hand.rest(SETTLE_MS)
                val again = outOfPanel(hand.look()) ?: break
                val same = seen?.let { gridBoxes(it, grid) == gridBoxes(again, grid) } == true
                seen = again
                if (same) break
            }
        }
        // 停稳了再认一次:文件夹刚收起时页面可能还在缩
        if (leftFolder) { shift = shiftAfterFolder(); fitted = shift; map = shift ?: GridShift.NONE }
        // 手指停在桌面上等的时候,桌面给它让位,旁边的图标被挤开一格:说的那一格有东西,可能只是挤过来的
        // (S23 m4-s23-back:从文件夹出来,r4c2 的「健康」被挤到 r5c2;荣耀 m7-honor-desk n9:翻完页,「红果免费短剧」被挤到空着的 r6c4)。
        // 先挪到别的空格上等它们回去,没有别的空格就到那一格上,再看一眼才算数
        val wanted = (target as? Target.Cell)?.takeIf { leftFolder || turns > 0 }?.let { t -> grid?.cells?.firstOrNull { it.row == t.row && it.column == t.column } }
        fun taken(s: ScreenSnapshot, c: HomeGrid.Cell) = ScreenBoxes.at(gridBoxes(s, grid).filter { it.name != pressed }, map.x(c.x), map.y(c.y)) != null
        if (wanted != null && grid != null) seen?.takeIf { taken(it, wanted) }?.let { s ->
            val under = grid.cells.filter { abs(map.x(it.x) - at.first) <= grid.cellWidth && abs(map.y(it.y) - at.second) <= grid.cellHeight }
            (grid.cells.lastOrNull { it != wanted && it !in under && !taken(s, it) } ?: wanted).let { go(map.x(it.x), map.y(it.y), ONTO_MOVE_MS) }
            hand.rest(SETTLE_MS)
            hand.look()?.let { seen = it }
        }
        val here = seen
        // 没名字的块也占着格子(荣耀的大文件夹读不到名字,读屏的网格里算占用;这里原来只看有名字的,把它占的格当成了空格)
        val boxesNow = here?.let { s -> ScreenBoxes.of(s).filter { if (it.name.isEmpty()) it.width <= UNNAMED_MAX && it.height <= UNNAMED_MAX else it.name != pressed } }
        fun occupant(x: Int, y: Int) = boxesNow?.let { ScreenBoxes.at(it, x, y) }
        fun mapped(x: Int, y: Int): Pair<Int, Int> = if (grid?.cellAt(x, y) != null) map.x(x) to map.y(y) else x to y
        var cell: HomeGrid.Cell? = null
        var aimed: Pair<Int, Int>
        var named: String? = null
        val drop: Pair<Int, Int> = when (target) {
            is Target.Point -> {
                cell = grid?.cellAt(target.x, target.y)
                // 点在一个空格里:落在格子正中。模型目测的坐标常贴着格子边,最左最右一列贴边就是屏幕边缘——
                // 复验3 vivo:落点 x=61(第 1 列的左边缘)松手前翻回了上一页,图标落在了别的页
                val c = cell?.takeIf { !plan.ontoNamed && occupant(map.x(it.x), map.y(it.y)) == null }
                aimed = c?.let { it.x to it.y } ?: (target.x to target.y)
                mapped(aimed.first, aimed.second)
            }
            is Target.Named -> {
                val b = boxesNow?.filter { HomeNames.same(it.name, target.name) }?.minByOrNull { it.width * it.height }
                    ?: return carryBack("「${target.name.take(40)}」 is not on ${page?.let { "page ${it.number}" } ?: "the page reached"}, so the item was put back; read the home screen and try again")
                named = b.name
                // 对外说的落点按正常铺开的页面说(松手后页面回到正常大小,文件夹在这里)
                aimed = map.backX(b.centerX) to map.backY(b.centerY)
                cell = grid?.cellAt(aimed.first, aimed.second)
                // 读到的块已经是此刻(可能缩小着)的位置,不再换算
                b.centerX to b.centerY
            }
            is Target.Cell -> {
                val c = grid?.cells?.firstOrNull { it.row == target.row && it.column == target.column }
                    ?: return carryBack("there is no cell r${target.row}c${target.column} in this home-screen grid; the item was put back")
                cell = c
                aimed = c.x to c.y
                map.x(c.x) to map.y(c.y)
            }
            Target.Empty -> {
                val g = grid ?: return carryBack("the home-screen grid is not known yet; read the home screen once, then drag again")
                if (boxesNow == null) return carryBack("the screen could not be read while dragging; the item was put back")
                // 手指此刻压着的那一格不算(被拖着的东西自己在那儿)
                val free = g.cells.firstOrNull { c -> occupant(map.x(c.x), map.y(c.y)) == null && !(turns == 0 && !leftFolder && c == g.cellAt(plan.from.first, plan.from.second)) }
                    ?: return carryBack("no empty cell on ${page?.let { "page ${it.number}" } ?: "that page"}; the item was put back")
                cell = free
                aimed = free.x to free.y
                map.x(free.x) to map.y(free.y)
            }
        }
        val onto = named ?: occupant(drop.first, drop.second)?.name?.ifEmpty { UNNAMED }
        // 没点名要落在哪样东西上(说的是格子、坐标),到了却发现那里有东西:模型定落点时没看到它(vivo 实测:给了第 4 页
        // 「第 3 排第 1 格空位」的坐标,那一格其实有图标,并成了文件夹;S23 同页挪动把「提示」丢到「应用商店」上并成了文件夹)。
        // 不替它并进去:放回原处,告诉它那里是什么
        if (onto != null && !plan.ontoNamed && named == null && (target is Target.Cell || target is Target.Point)) {
            val where = (cell?.let { "r${it.row}c${it.column}" } ?: "[${aimed.first},${aimed.second}]") + (page?.takeIf { turns > 0 }?.let { " on page ${it.number}" } ?: "")
            return carryBack("$where is taken by 「${onto.take(40)}」, so the item was put back. " +
                "For a free cell use to \"empty\" or a cell that homeGrid lists as empty. (Passing 「${onto.take(40)}」 as `to` would merge the two into a folder: only when a folder is what the user asked for.)")
        }
        hand.note("drop at=$drop hover=${plan.hoverMs} cell=${cell?.let { "r${it.row}c${it.column}" }} onto=$onto page=$page turns=$turns")
        // 要落在一样东西上:最后这一段快些走。慢慢蹭过去小米当成要插到它旁边(r17 13r 实测:同一页往文件夹上放,连着 4 次松手后
        // 图标回了原处;脚本一步跳到同一点就并进去了)
        go(drop.first, drop.second, if (named != null || plan.ontoNamed) plan.moveMs.coerceAtMost(ONTO_MOVE_MS) else plan.moveMs)
        // 点名要落在哪样东西上、又是翻过页来的:走到了再看一眼它是不是还在手指底下。翻页后手指在边上等的那一阵,
        // 桌面会把那一格附近的图标挤开让位,手指一走又挤回去(r11 13r 实测:「效率办公」在 r4c2,读到时被挤在 r4c3,
        // 照读到的位置松手,落在了旁边的图标上)。不在手指底下就按此刻的位置再走过去
        var release = drop
        var arrived = hand.clock()
        val ontoFolder = onto != null && (named != null || plan.ontoNamed) && here != null && HomeFolder.isFolder(here, onto)
        if (target is Target.Named && turns > 0) {
            var tries = 0
            while (tries++ < REAIMS) {
                hand.rest(REAIM_MS)
                val b = hand.look()?.let { s -> ScreenBoxes.of(s).filter { HomeNames.same(it.name, target.name) }.minByOrNull { it.width * it.height } } ?: break
                if (release.first in b.left..b.right && release.second in b.top..b.bottom) break
                hand.note("re-aim ${target.name} $release -> ${b.centerX},${b.centerY}")
                release = b.centerX to b.centerY
                aimed = map.backX(b.centerX) to map.backY(b.centerY)
                cell = grid?.cellAt(aimed.first, aimed.second)
                go(release.first, release.second, plan.moveMs)
                arrived = hand.clock()
            }
        }
        /**
         * 停在文件夹上等它打开,读到面板了就到里面第一样东西那一格上停稳。读到什么才走下一步,不猜它开没开。
         * 一直没打开(有的桌面不会)就还在文件夹图标上,照样松手。
         */
        suspend fun waitForPanel(): Boolean {
            repeat(PANEL_LOOKS) {
                val spot = hand.look()?.let { HomeFolder.panelSpot(it, onto!!, pressed) }
                if (spot != null) { go(spot.first, spot.second, PANEL_MOVE_MS); hand.rest(PANEL_REST_MS); return true }
                hand.rest(SETTLE_MS)
            }
            return false
        }
        val opens = plan.profile.folderOpensMs
        var panel = false
        when {
            !ontoFolder || (opens == null && !plan.throughPanel) ->
                hand.rest(plan.hoverMs ?: if (onto != null) plan.profile.ontoHoverMs else plan.profile.dropHoverMs)
            // 离它自己打开还早:停稳就松手,模型给得再长也不多停。跨页放进来的已经在它上面读过一屏,那段时间也算
            !plan.throughPanel && hand.clock() - arrived <= opens!! / 2 ->
                hand.rest((INTO_FOLDER_MS - (hand.clock() - arrived)).coerceAtLeast(MIN_ONTO_MS))
            else -> panel = waitForPanel()
        }
        hand.note("release after=${hand.clock() - arrived} folder=$ontoFolder panel=$panel")
        hand.up()
        return Outcome(true, aimed, onto, cell, pageBefore, page, turns, fitted, null, release, ontoFolder)
    }
}
