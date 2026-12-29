package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.StatusRead
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markNotOk
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.tool.SNAP
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.uistate.Resolved
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.DragArgs
import ai.xianhuang.agent.core.uistate.DragStroke
import ai.xianhuang.agent.core.uistate.FolderHands
import ai.xianhuang.agent.core.uistate.HomeDrag
import ai.xianhuang.agent.core.uistate.HomeFolder
import ai.xianhuang.agent.core.uistate.HomeNames
import ai.xianhuang.agent.core.uistate.ScreenCover
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.LauncherProfile
import ai.xianhuang.agent.core.uistate.LIVE_DRAG_UNSUPPORTED
import ai.xianhuang.agent.core.uistate.ScreenBoxes
import ai.xianhuang.agent.core.uistate.session
import ai.xianhuang.agent.core.uistate.HOME_HELPER_OUTDATED
import ai.xianhuang.agent.core.uistate.HOME_NEEDS_OWN_TASK
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.lastOrSnapshot
import ai.xianhuang.agent.core.uistate.screen
import ai.xianhuang.agent.core.uistate.screenAction
import ai.xianhuang.agent.core.uistate.toPx
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 编辑桌面的入口(ADR 0081):本任务接管用户的主屏并回到桌面,之后这次任务的手机操作都在主屏上做,任务结束交还。
 * 桌面程序只在主屏上有(后台虚拟屏上开不出用户的桌面),所以只有这一种做法;全局的「副屏隔离」开关不用动,只这一次任务切到主屏。
 * HOME 键只经这个工具走专用通道,press_key 照旧不放行。
 *
 * 只有主任务能用:只读(条件检查)、只看不办(外卖跟进)的任务不给;比价 / 同时办的子任务在各自的后台屏上,端口会报 [HOME_NEEDS_OWN_TASK]。
 * 沙箱里的 `huanger phone` 也不开放——接管主屏要模型自己明着调。
 */
internal object HomeScreen : PhoneTool {
    override val deferred = true
    override val verb = Verb.HomeScreen
    override val label = "回到桌面"
    override val risk = Risk.Write
    override val sandboxCallable = false
    override val showsScreenAfter = true
    override val logged = true
    /** 回桌面是导航,不进写操作账本(同打开 App)。 */
    override val ledgerFree = true
    override val def = ToolDef("phone_home_screen", Prompts.tool("phone_home_screen"))

    override fun available(ctx: ToolContext): Boolean = ctx.config.runSpec?.let { !it.readOnly && !it.lookOnly && !it.phoneComparison } ?: true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        // 离开了当前 App,之前被拒的付款申报就不是这次的了(同打开 App)
        ctx.refusedPay = null
        val r = ctx.action(ctx.phone.screen.homeScreen())
        if (!StatusRead.okTrue(r.content)) return r.markNotOk(REFUSED)
        ctx.appOpened = true
        // 第一次到桌面:闲晃自己逐页读一遍(回到这一页),各页有什么随结果给——模型不用翻页找东西,
        // 「相对任务开始的变动」有全桌面的基线,按名字拿别的页上的东西也靠这份(ADR 0081 第四轮)
        val pages = if (!ctx.session.homeSurveyed) {
            val survey = try { ctx.session.surveyHome() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            ctx.session.home.overview()?.let { o -> if (survey?.complete == true) o else JsonObject(o + ("note" to JsonPrimitive(PAGES_PARTIAL))) }
        } else null
        // 此刻显示的是哪一页只是 HOME 落在那儿;用户说的「这一页」不是它(复验3、第四轮试探:四次都被当成了此刻显示的第 1 页)
        val shown = pages?.let { ctx.session.home.thisPage }?.let { ctx.session.home.shownPage(it) }
        // 任务开始时不是前台模式的,系统提示词里没有那段须知:随结果给(同一段文字,见 capabilities/phone_foreground.md)
        return r.with(content = JsonObject(r.content + listOfNotNull(pages?.let { HOME_PAGES to it }, shown?.let { PAGE_SHOWN to JsonPrimitive(PAGE_SHOWN_NOTE.format(it)) }, MAIN_SCREEN_NOTE to JsonPrimitive(Prompts.capability("phone_foreground"))))).markDispatched(null)
    }

    /** 各页此刻有什么(页 → 「格子 名字, …」):第一次回桌面时随结果给一次。 */
    const val HOME_PAGES = ai.xianhuang.agent.core.uistate.HomeLedger.PAGES
    const val PAGE_SHOWN = "pageShown"
    private const val PAGE_SHOWN_NOTE = "%s, only because the HOME key lands there. The user typed the request in 闲晃 and is not looking at this page: \"this page\" (这一页) in the request is the page the item they named is on."
    private const val PAGES_PARTIAL = "Not every page could be read; page through the rest yourself if you need them."

    /** 没按 HOME 就拦下的(没有执行)。 */
    private val REFUSED = setOf(HOME_NEEDS_OWN_TASK, HOME_HELPER_OUTDATED, "main_screen_busy", "phone_unavailable", "phone_declined", "unsupported")
    const val MAIN_SCREEN_NOTE = "mainScreen"
}

/**
 * 按住拖动:在 [from] 按下停一会儿把东西拿起来,经 [via] 各点移到 [to],停一下再松手。所有坐标 0–999。
 * 桌面上挪图标、建文件夹、进出文件夹、边缘翻页用它;App 里长按后拖动排序的列表也能用。前台(主屏)和后台屏都走内置助手的整笔注入。
 *
 * 守卫:动词单列([Verb.PhoneDrag]),凡是管 phone_gesture 的地方(验证码 / 滑块屏、付款验证屏、付款保护、限速 App 的屏数上限)都一并管它,
 * 不可逆判定走同一个 [GateTarget.Gesture](见 IrreversibleDetector.singleGesturePath 对拖动参数的换算)。
 */
internal object PhoneDrag : PhoneTool {
    override val deferred = true
    override val verb = Verb.PhoneDrag
    override val risk = Risk.External
    override val gateTarget = GateTarget.Gesture
    override val label = "按住拖动"
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def = ToolDef("phone_drag", Prompts.tool("phone_drag"), mapOf(
        "from" to point("What to pick up: on the home screen the item's name (found on whatever page it is on); elsewhere an element ref like \"@e12\" or [x,y]."),
        DragArgs.ITEM to buildJsonObject { put("type", "string"); put("description", "Home screen, only when `from` is [x,y]: the name of the item at that point. The tool presses only if that item is there.") },
        "to" to point("Where to release: a homeGrid cell like \"r3c2\", \"empty\" (first free cell of the page), the name of an item or folder to drop onto (on any home page), an element ref, or [x,y] on a free spot. With toPage or folder it may be left out."),
        DragArgs.FOLDER to buildJsonObject { put("type", "string"); put("description", "Home screen: the name of the folder the item goes into. Dropping onto an app makes the folder and names it this; with no `to` the item goes into the existing folder of this name. The result reports the folder's name and contents.") },
        DragArgs.TO_PAGE to buildJsonObject { put("description", "Home screen only: the page to carry the item to before dropping, a page number or \"next\" / \"previous\". The tool turns the pages itself at the screen edge; do not add via points for that.") },
        "via" to buildJsonObject {
            put("type", "array"); put("maxItems", MAX_VIA)
            put("description", "Optional points to pass through in order before `to`, each [x,y] or [x,y,pauseMs] (pauseMs 0-$MAX_PAUSE_MS: how long to rest there).")
        },
        "snapshotId" to str(SNAP),
        "holdMs" to int("How long to hold still after pressing before moving, $MIN_HOLD_MS-$MAX_HOLD_MS ms (default $DEFAULT_HOLD_MS).", MIN_HOLD_MS, MAX_HOLD_MS),
        "moveMs" to int("Time for each leg of the move, $MIN_MOVE_MS-$MAX_MOVE_MS ms (default $DEFAULT_MOVE_MS).", MIN_MOVE_MS, MAX_MOVE_MS),
        "hoverMs" to int("How long to rest at `to` before releasing, 0-$MAX_PAUSE_MS ms (default $DEFAULT_HOVER_MS).", 0, MAX_PAUSE_MS),
    ), listOf("from"))

    /**
     * 各点的写法见 [DragArgs]。控件引用、控件名、格子在执行入口已经对着此刻的一屏换成了坐标(Interfaces.dragAims),
     * 落点是「空位」、要去别的页的也在那里认好交过来([DragIntent]);不经执行入口直接到这里的(没有那一步)只认坐标。
     *
     * 桌面上(前台是桌面程序、本任务占着主屏):走活的拖动([HomeDrag])——按住之后边走边读屏,翻页读到页变了就离开边缘,
     * 整页缩小了按缩小后的格子落,从文件夹里往外拿先等面板收起。别处(App 里拖动排序、后台屏):照旧排好时刻整笔注入([DragStroke])。
     */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val parsed = DragArgs.parse(a.o)
        parsed.all.firstOrNull { it.second !is DragArgs.Aim.Point }?.let { (key, _) ->
            throw ArgError(key, "could not be resolved to a point here; give [x,y]")
        }
        val hold = (a.int("holdMs", MIN_HOLD_MS, MAX_HOLD_MS) ?: DEFAULT_HOLD_MS).toLong()
        val move = (a.int("moveMs", MIN_MOVE_MS, MAX_MOVE_MS) ?: DEFAULT_MOVE_MS).toLong()
        val hoverGiven = a.int("hoverMs", 0, MAX_PAUSE_MS)?.toLong()
        val intent = ctx.session.takeDragIntent()
        val screen = intent?.before ?: ctx.lastOrSnapshot()
        // 目标页写在 to 里面的(执行入口把 to 改写成坐标之后这里看不到了):以执行入口认的为准
        val toPage = if (intent != null) intent.toPage else parsed.toPage
        fun at(p: DragArgs.Aim) = (p as DragArgs.Aim.Point).let { it.x to it.y }
        if (screen.launcher) {
            val plan = HomeDrag.Plan(
                before = screen, from = at(parsed.from),
                via = parsed.via.map { v -> at(v).let { (x, y) -> HomeDrag.Via(x, y, (v.pauseMs ?: 0).toLong()) } },
                to = intent?.to ?: at(parsed.to).let { (x, y) -> HomeDrag.Target.Point(x, y) },
                toPage = toPage, holdMs = hold, moveMs = move, hoverMs = hoverGiven,
                profile = LauncherProfile.of(screen.packageName), grid = ctx.session.homeGeometry, knownShift = ctx.session.homeShift,
                ontoNamed = intent?.ontoNamed ?: false,
                pageNames = ctx.session.home.pageNames(),
            )
            var outcome: HomeDrag.Outcome? = null
            var r = ctx.screen.liveDrag { hand -> outcome = HomeDrag.run(hand, plan) }
            var o = outcome
            if (!(r is ActionResult.Failed && r.reason == LIVE_DRAG_UNSUPPORTED)) {
                ctx.session.homeTouched = true
                if (o == null) return ctx.screenAction(r)
                o.shift?.let { ctx.session.homeShift = it }
                // 办不成、带回原处放下了:桌面没变,照实报没办成
                if (!o.dropped) return ctx.action(ActionResult.Failed(DRAG_NOT_DONE, o.problem))
                val item = intent?.item ?: ScreenBoxes.at(ScreenBoxes.of(screen), plan.from.first, plan.from.second)?.name?.takeIf { it.isNotEmpty() }
                // 放进已有的文件夹,松手后读一屏:图标和文件夹都还各自在这一页上就是没放进去,照此刻的位置再来(这回停到文件夹打开、放到里面)。
                // 原来只报「没进去」,模型换着时长一遍遍试(0.7.3.20 13r d07:连着 7 次)
                var tries = 1
                while (o!!.ontoFolder && item != null && tries < FOLDER_TRIES) {
                    val again = notIn(ctx, item, intent?.ontoName ?: o.releasedOn!!, plan) ?: break
                    tries++
                    outcome = null
                    val next = try { ctx.screen.liveDrag { hand -> outcome = HomeDrag.run(hand, again) } }
                        catch (e: ai.xianhuang.agent.core.action.DispatchStopped) { if (e.reason == "task_cancelled" || e.reason == "skipped_for_new_message") throw e; break }
                    val done = outcome?.takeIf { next is ActionResult.Ok && it.dropped } ?: break
                    r = next; o = done
                }
                ctx.session.lastDrop = o.releasedAt
                ctx.session.lastDropTurns = o.turns
                // 松手后那样东西不在落下的这一页上(没点名落在别的东西上的那几种):桌面没收下,弹回原处了
                // (复验3 荣耀 sd1:目标页满了,结果却说落在 r1c1 空位,图标其实没动)。照实说,不记成带走了
                val bounced = item != null && o.releasedOn == null && !landed(ctx, item)
                // 带去了别的页:原来那一页的现状里它已经不在了(那一页没重读,变动账本靠这一句)
                if (o.turns > 0 && !bounced) item?.let(ctx.session.home::carriedAway)
                // 说了放进哪个文件夹:核对文件夹有了、里面有它,名字不对就改,收起面板(见 HomeFolder);
                // 没说、只点名落在一个已有的文件夹上:它松手后自己打开着就读一读、收起来
                val folder = item?.takeIf { o.releasedOn != null }?.let { moved ->
                    val home = ctx.session.home
                    val onto = intent?.ontoName ?: o.releasedOn!!
                    val wanted = intent?.folder?.let(HomeNames::title)
                    fun onPages(name: String) = home.find(name).isNotEmpty()
                    (try {
                        if (wanted != null) HomeFolder.settle(folderHands(ctx), moved, onto, o.releasedAt, wanted, plan.profile,
                            normal = home::readable, known = home::knows, fresh = home::newThisTask, onPages = ::onPages)
                        else if (o.ontoFolder) HomeFolder.tidy(folderHands(ctx), moved, onto, home::readable, ::onPages)
                        else null
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e
                    } catch (e: Exception) {
                        if (e is ai.xianhuang.agent.core.action.DispatchStopped && (e.reason == "task_cancelled" || e.reason == "skipped_for_new_message")) throw e
                        // 拖动本身已经做成:核对、命名这几步出了岔子不把整次调用报成失败
                        HomeFolder.Result(true, null, null, null, "The drop was made, but the folder could not be checked or named (${e.message?.take(80) ?: e.javaClass.simpleName}). Read the screen and finish it yourself.")
                    })?.also { f ->
                        val name = f.name ?: wanted
                        if (f.made && name != null) {
                            home.filed(moved, name)
                            // 新建的文件夹:落点那样东西也进去了(落在已有的文件夹上时落点就是文件夹自己)
                            if (!o.ontoFolder && HomeNames.ident(onto) != HomeNames.ident(name) && !HomeNames.same(onto, name)) home.filed(onto, name)
                        }
                    }
                }
                val exec = ctx.screenAction(r)
                return exec.with(content = JsonObject(exec.content + listOfNotNull(
                    DROP to dropJson(o, bounced, tries), folder?.let { FOLDER_RESULT to folderJson(it, intent?.folder.orEmpty()) })))
            }
            if (toPage != null || intent?.to is HomeDrag.Target.Empty)
                return ctx.action(ActionResult.Failed(DRAG_NOT_DONE, "toPage and \"empty\" need the task to hold the main screen (phone_home_screen first)."))
        }
        if (toPage != null) throw ArgError(DragArgs.TO_PAGE, "only for the home screen (dragging an icon or widget to another home page)")
        val hover = hoverGiven ?: DEFAULT_HOVER_MS.toLong()
        fun px(p: DragArgs.Aim) = at(p).let { (x, y) -> toPx(x, screen.width) to toPx(y, screen.height) }
        val stops = parsed.via.map { v -> px(v).let { (x, y) -> DragStroke.Stop(x, y, (v.pauseMs ?: 0).toLong()) } } +
            px(parsed.to).let { (x, y) -> DragStroke.Stop(x, y, hover) }
        val points = try {
            DragStroke.plan(px(parsed.from), stops, hold, move)
        } catch (e: DragStroke.Invalid) {
            throw ArgError("moveMs", e.reason)
        }
        return ctx.screenAction(ctx.screen.drag(points))
    }

    /** 活的拖动实际在哪松的手:哪一页、哪一格、落在什么上;整页缩小过就说一声落点换算过。 */
    private fun dropJson(o: HomeDrag.Outcome, bounced: Boolean, tries: Int): JsonObject = buildJsonObject {
        if (bounced) put("notKept", BOUNCED_NOTE)
        val (x, y) = o.releasedAt
        put("at", (o.cell?.let { "r${it.row}c${it.column} " } ?: "") + "[$x,$y]")
        put("on", o.releasedOn?.let { "「${it.take(40)}」" } ?: "an empty spot")
        if (o.turns > 0) put("page", (o.pageBefore?.let { "${it.number}/${it.total}" } ?: "?") + " -> " + (o.pageArrived?.let { "${it.number}/${it.total}" } ?: "${o.turns} page turn(s)"))
        if (tries > 1) put("tries", tries)
        if (o.shift != null) put("note", SHIFT_NOTE)
    }

    /**
     * 往已有的文件夹 [folder] 里放 [item],松手后没进去(两样都还各自在这一页上):照此刻读到的位置再放一次该怎么走;
     * 进去了、文件夹开着、读不准、或两样不在同一页时为 null(不再试,交给后面的核对如实说)。
     */
    private suspend fun notIn(ctx: ToolContext, item: String, folder: String, was: HomeDrag.Plan): HomeDrag.Plan? {
        val s = folderHands(ctx).look()?.takeIf(ctx.session.home::readable) ?: return null
        val boxes = ScreenBoxes.of(s).filter { it.name.isNotEmpty() }
        // 文件夹读出来是几层同名的块(整格、图标、底下的字),取整格;同名的有两样时分不清,不试
        fun one(name: String) = boxes.filter { HomeNames.same(it.name, name) }.let { it.singleOrNull() ?: HomeNames.oneThing(it) }
        val icon = one(item) ?: return null
        val into = one(folder)?.takeIf { HomeFolder.isFolder(s, it.name) } ?: return null
        val from = ScreenCover.clear(s.covers, icon.left, icon.top, icon.right, icon.bottom) ?: return null
        return HomeDrag.Plan(before = s, from = from, via = emptyList(), to = HomeDrag.Target.Point(into.centerX, into.centerY), toPage = null,
            holdMs = was.holdMs, moveMs = was.moveMs, hoverMs = null, profile = was.profile, grid = ctx.session.homeGeometry,
            knownShift = ctx.session.homeShift, ontoNamed = true, throughPanel = true)
    }

    /** 松手之后 [item] 在不在此刻这一页上(读不准的屏不下结论,算在)。 */
    private suspend fun landed(ctx: ToolContext, item: String): Boolean {
        val s = ctx.session.homePager().look() ?: return true
        if (!ctx.session.home.readable(s)) return true
        return ScreenBoxes.of(s).any { HomeNames.same(it.name, item) }
    }

    private fun folderJson(f: HomeFolder.Result, wanted: String): JsonObject = buildJsonObject {
        put("made", f.made)
        f.name?.let { put("name", it) }
        f.contains?.let { put("contains", kotlinx.serialization.json.JsonArray(it.take(24).map(::JsonPrimitive))) }
        f.renamed?.let { put("renamedTo", if (it) wanted else "(not renamed)") }
        f.note?.let { put("note", it) }
    }

    /** 文件夹核对、命名用的手(主屏上的点按、长按、打字、返回);坐标千分位。 */
    private fun folderHands(ctx: ToolContext): FolderHands = object : FolderHands {
        private var w = 1080; private var h = 2400
        private fun px(x: Int, y: Int) = toPx(x, w) to toPx(y, h)
        /**
         * 一下没发出去(文件夹面板、输入法还在动画里,投递前的目标核对没过)等一等再发一次;还不行就当这一下没做,
         * 由 [HomeFolder] 照实说。任务被停、用户发了新消息的照旧往外抛。
         */
        private suspend fun sent(act: suspend () -> ActionResult): Boolean {
            repeat(2) { i ->
                try { if (act() is ActionResult.Ok) return true }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: ai.xianhuang.agent.core.action.DispatchStopped) { if (e.reason == "task_cancelled" || e.reason == "skipped_for_new_message") throw e }
                catch (e: Exception) { }
                if (i == 0) kotlinx.coroutines.delay(FOLDER_RETRY_MS)
            }
            return false
        }
        private var last: ScreenSnapshot? = null
        override suspend fun look(): ScreenSnapshot? {
            runCatching { ctx.screen.waitStable(FOLDER_SETTLE_MS) }
            return try { ctx.session.snapshot(internal = true).also { w = it.width; h = it.height; last = it } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
        }
        override suspend fun tap(x: Int, y: Int) { sent { px(x, y).let { (a, b) -> ctx.screen.tapXY(a, b) } }; kotlinx.coroutines.delay(FOLDER_STEP_MS) }
        override suspend fun longPress(x: Int, y: Int) { sent { px(x, y).let { (a, b) -> ctx.screen.swipe(a, b, a, b, FOLDER_HOLD_MS) } }; kotlinx.coroutines.delay(FOLDER_STEP_MS) }
        /** 先按刚读到的那一屏里的输入框(引用)清空再写——和模型自己打字走同一条路;没有可用的引用再按坐标。 */
        override suspend fun type(x: Int, y: Int, text: String): Boolean {
            val s = last
            val field = s?.elements?.filter { it.editable }?.let { l -> l.firstOrNull { e -> e.bounds.size == 4 && x in e.bounds[0]..e.bounds[2] && y in e.bounds[1]..e.bounds[3] } ?: l.singleOrNull() }
            if (s != null && field != null) {
                // 这一屏的编号是给模型看的那一套(稳定编号开着时):交给端口前先翻译成端口自己的编号。
                // r9–r11 vivo 实测:没翻译就交了,端口不认,改名每次都「打字失败」
                val st = ctx.session.stabilizer
                val port = if (st == null) field.ref to s.snapshotId
                    else (st.resolve(field.ref, s.snapshotId) as? Resolved.Current)?.let { it.portRef to it.portSnapshotId }
                if (port != null && sent { ctx.screen.typeText(port.first, port.second, text) }) return true
            }
            return sent { px(x, y).let { (a, b) -> ctx.screen.typeAt(a, b, text, replace = true) } }
        }
        /** 回车键——和模型自己打字带 pressEnter 走的是同一条路(vivo 实测那样改名收得下);键没发出去再试输入法的确认。 */
        override suspend fun enter() {
            if (!sent { ctx.screen.pressKey(KEYCODE_ENTER) }) sent { ctx.screen.imeEnter() ?: ActionResult.Ok() }
            kotlinx.coroutines.delay(FOLDER_STEP_MS)
        }
        override suspend fun back() { sent { ctx.screen.back() }; kotlinx.coroutines.delay(FOLDER_STEP_MS) }
    }

    private const val KEYCODE_ENTER = 66
    private const val FOLDER_RETRY_MS = 900L
    private const val FOLDER_SETTLE_MS = 800L
    private const val FOLDER_STEP_MS = 450L
    private const val FOLDER_HOLD_MS = 900L
    private const val FOLDER_RESULT = "folder"
    private const val BOUNCED_NOTE = "After release the item is not on this page: the launcher did not keep it here (no room, or the spot was taken) and sent it back to where it was. Nothing moved."
    private const val DROP = "drop"
    /** 往已有的文件夹里放,一次调用里最多放几回(没进去才再来)。 */
    private const val FOLDER_TRIES = 3
    /** 活的拖动没办成(页没翻、文件夹没收、没有空格),东西已带回原处放下。 */
    const val DRAG_NOT_DONE = "drag_not_completed"
    private const val SHIFT_NOTE = "This launcher shrinks the page while an item is held; the drop point was converted to the shrunk grid."

    /** 不写死类型:坐标数组、控件引用、`"x,y"`、`{"x":..,"y":..}` 都收(见 [DragArgs])。 */
    private fun point(d: String) = buildJsonObject { put("description", d) }

    /** 按下后停多久再动:系统认长按约 0.4–0.5 秒,留些余量;下限以下就成了普通滑动(那是 phone_swipe 的事)。 */
    const val DEFAULT_HOLD_MS = 700
    const val MIN_HOLD_MS = 400
    const val MAX_HOLD_MS = 3_000
    /** 每段移动用时:600–1000 毫秒在四家桌面上都拖得动(摸底报告);各家的上下限写在桌面知识里。 */
    const val DEFAULT_MOVE_MS = 700
    const val MIN_MOVE_MS = 100
    const val MAX_MOVE_MS = 3_000
    const val DEFAULT_HOVER_MS = 300
    const val MAX_PAUSE_MS = DragArgs.MAX_PAUSE_MS
    const val MAX_VIA = DragArgs.MAX_VIA
}
