package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.cap.phone.pagerule.RoutePages
import ai.xianhuang.agent.core.cap.phone.pagerule.S1PeriodTreeReplayTest
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.PagedScreen
import ai.xianhuang.agent.core.replay.Replayer
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.Selector
import ai.xianhuang.agent.core.replay.ui
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回放交还时多说两件事(开关 replayBrief):对不上时在哪一页、能去哪、还剩哪几步;填过值时先核对。开和关都测。 */
class ReplayBriefTest {
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val goal = "在备忘录里写今天天气不错"
    private val pick = """{"route": 1, "slots": ["今天天气不错"]}"""

    private class Run(val prompt: String, val sink: Events)

    private fun run(screen: PagedScreen, brief: Boolean): Run {
        val sink = Events()
        val main = FakeModel(text("写好了"))
        runBlocking {
            AgentLoop(main, toolDispatcher(screen), "BASE", sink = sink, flags = SpeedFlags(replay = true, replayBrief = brief),
                routes = RouteMatcher(FakeModel(text(pick)), MemRoutes(Notes.route()), null)).run(goal)
        }
        val prompt = main.requests.first().drop(1).flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        return Run(prompt, sink)
    }

    private fun states(r: Run, name: String) = r.sink.all.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }

    private fun loggedOut() = Notes.screen().apply {
        pages["home"] = listOf(ui("@e4", "text", "请先登录", listOf(0, 0, 999, 60), clickable = false))
    }

    /** 关着时只多说现在在哪一页(P2:交还总带进度和所在页),去向、没走的步、核对填过的值都不说。 */
    @Test fun offSaysOnlyWhereItIs() {
        val r = run(loggedOut(), brief = false)
        assertTrue(r.prompt, "Where you are now: com.notes, on a page the engine does not recognise." in r.prompt)
        assertFalse(r.prompt, "were not run (for reference" in r.prompt)
        assertFalse(r.prompt, "filled in these values" in r.prompt)
        assertEquals(listOf("page=unknown exits=0 ahead=0"), states(r, "replay_where")); assertTrue(states(r, "replay_verify").isEmpty())
        // 走完的不说在哪
        val done = run(Notes.screen(), brief = false)
        assertFalse(done.prompt, "Where you are now" in done.prompt)
        assertTrue(states(done, "replay_where").isEmpty()); assertTrue(states(done, "replay_verify").isEmpty())
    }

    @Test fun divergedTellsWhereAndWhatIsLeft() {
        val off = run(loggedOut(), brief = false)
        val on = run(loggedOut(), brief = true)
        // 原来的说明一字不少,新的一段接在后面
        val base = off.prompt.substringBefore("\n\nCurrent screen")
        assertTrue(on.prompt, on.prompt.startsWith(base))
        assertTrue(on.prompt, "Where you are now: com.notes, on a page the engine does not recognise." in on.prompt)
        assertTrue(on.prompt, "Steps of the earlier way that were not run (for reference; they fit the screen as it was last time, which may differ from now):\n2. phone_tap 「新建」\n3. phone_type_text type 「今天天气不错」" in on.prompt)
        // 只走了打开 App 一步,还没填过值:不要求核对
        assertFalse(on.prompt, "filled in these values" in on.prompt)
        assertEquals(listOf("page=unknown exits=0 ahead=2"), states(on, "replay_where"))
        assertTrue(states(on, "replay_verify").isEmpty())
        // 没多读屏、没多点:工具结果和关着时一样多
        assertEquals(off.sink.all.count { it is RunEvent.ToolResult }, on.sink.all.count { it is RunEvent.ToolResult })
    }

    @Test fun completedAsksToCheckTheFilledValuesFirst() {
        val on = run(Notes.screen(), brief = true)
        assertTrue(on.prompt, "All steps of the earlier way of doing this were run" in on.prompt)
        assertTrue(on.prompt, "The earlier way filled in these values from the user's request: 「今天天气不错」 (typed)." in on.prompt)
        assertTrue(on.prompt, "Before answering, check on screen" in on.prompt)
        // 走完了:不说在哪一页、还剩哪几步
        assertFalse(on.prompt, "Where you are now" in on.prompt)
        assertEquals(listOf("slots=1"), states(on, "replay_verify"))
        assertTrue(states(on, "replay_where").isEmpty())
    }

    /** 假手机上的销量榜:点「销量,未选中」到榜单第一屏,下滑到第二屏(前两名滚出去了,排序栏也不在屏上)。 */
    private class Ranked(val base: PagedScreen) : ai.xianhuang.agent.core.uistate.ScreenPort by base {
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ai.xianhuang.agent.core.uistate.ActionResult {
            if (base.page != "top") return ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = false)
            base.page = "more"
            return ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true)
        }
    }

    private fun rankedRun(): Run {
        val home = listOf(
            ui("@e1", "text", "托特包", listOf(0, 0, 700, 60), clickable = false),
            ui("@e2", "button", "销量,未选中", listOf(200, 100, 300, 140)),
            ui("@e3", "text", "综合", listOf(0, 100, 100, 140), clickable = false),
        )
        val top = listOf(
            ui("@e1", "text", "托特包", listOf(0, 0, 700, 60), clickable = false),
            ui("@e2", "button", "销量,已选中", listOf(200, 100, 300, 140)),
            ui("@e3", "text", "甲店托特包 321.00元 7000+人收货", listOf(0, 200, 999, 400), clickable = false),
            ui("@e4", "text", "乙店托特包 286.00元 4000+人收货", listOf(0, 400, 999, 600), clickable = false),
            ui("@e5", "text", "丙店托特包 159.00元 3000+人收货", listOf(0, 600, 999, 800), clickable = false),
        )
        val more = listOf(
            ui("@e1", "text", "托特包", listOf(0, 0, 700, 60), clickable = false),
            ui("@e5", "text", "丙店托特包 159.00元 3000+人收货", listOf(0, 100, 999, 300), clickable = false),
            ui("@e6", "text", "丁店托特包 39.90元 2000+人收货", listOf(0, 300, 999, 500), clickable = false),
        )
        val homeA = Anchors("com.shop", listOf("托特包", "综合"))
        val topA = Anchors("com.shop", listOf("托特包", "销量,已选中"))
        val steps = listOf(
            RouteStep("phone_launch_app", """{"package":"com.shop"}""", null, Anchors(null, emptyList()), homeA),
            RouteStep("phone_tap", "{}", Selector("button", "销量,未选中", null, listOf(200, 100, 300, 140), 0, true), homeA, topA),
            RouteStep("phone_scroll", """{"direction":"down"}""", null, topA, Anchors("com.shop", listOf("托特包"))),
        )
        val screen = PagedScreen(mapOf("home" to home, "top" to top, "more" to more)).apply { links["home" to "销量,未选中"] = "top" }
        val sink = Events()
        val main = FakeModel(text("查到了"))
        runBlocking {
            AgentLoop(main, toolDispatcher(Ranked(screen)), "BASE", sink = sink, flags = SpeedFlags(replay = true),
                routes = RouteMatcher(FakeModel(text("""{"route": 1, "slots": []}""")), MemRoutes(Notes.route(steps).copy(template = "搜托特包看销量前三", slots = 0, packages = listOf("com.shop"))), null))
                .run("搜托特包看销量前三")
        }
        return Run(main.requests.first().drop(1).flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }, sink)
    }

    /** 0.7.2.2 S23 淘宝托特包:路线最后一步是下滑,榜首滚出了屏,模型又筛选、回顶、重排了一遍(8 次模型调用对 4 次)。 */
    @Test fun completedSaysNotToRedoAndCopiesWhatScrolledAway() {
        val r = rankedRun()
        assertTrue(r.prompt, "each one took effect" in r.prompt)
        assertTrue(r.prompt, "These steps are already executed and verified: their search, sort, filter and open are in effect on screen now." in r.prompt)
        assertTrue(r.prompt, "listed there as unselected (未选中) is selected now" in r.prompt)
        assertTrue(r.prompt, "answer the user in this turn" in r.prompt)
        // 滚出屏的两行(前两名和排序栏)抄给了模型,按屏上顺序;还在屏上的不重复抄
        val copied = r.prompt.substringAfter("out of view now").substringBefore("The app is now where that way ends")
        assertEquals(listOf("- 销量,已选中", "- 甲店托特包 321.00元 7000+人收货", "- 乙店托特包 286.00元 4000+人收货"),
            copied.lines().filter { it.startsWith("- ") })
        assertFalse(copied, "丙店" in copied); assertFalse(copied, "- 托特包" in copied)
        assertEquals(listOf("lines=3 chars=${"销量,已选中甲店托特包 321.00元 7000+人收货乙店托特包 286.00元 4000+人收货".length}"), states(r, "replay_passed"))
        // 只是多说,没多读屏、没多点:回放三步各一条结果
        assertEquals(3, r.sink.all.count { it is RunEvent.ToolResult })
    }

    @Test fun completedWithoutATrailingScrollCopiesNothing() {
        val r = run(Notes.screen(), brief = false)
        assertTrue(r.prompt, "These steps are already executed and verified" in r.prompt)
        assertFalse(r.prompt, "out of view now" in r.prompt)
        assertFalse(r.prompt, "\u0000" in r.prompt)
        assertTrue(states(r, "replay_passed").isEmpty())
    }

    @Test fun unreadableScreenStillListsTheRemainingSteps() {
        val on = run(Notes.screen().apply { failReads = true }, brief = true)
        assertTrue(on.prompt, "The current screen could not be read" in on.prompt)
        assertFalse(on.prompt, "Where you are now" in on.prompt)
        assertTrue(on.prompt, "Steps of the earlier way that were not run" in on.prompt)
        assertEquals(1, states(on, "replay_where").size)
    }

    @Test fun filledValuesComeOnlyFromStepsAlreadyRun() {
        val steps = listOf(
            RouteStep("phone_launch_app", """{"package":"com.shop"}""", null, Anchors(null, emptyList()), Anchors("com.shop", emptyList())),
            RouteStep("phone_type_text", """{"text":"{1}"}""", null, Anchors("com.shop", emptyList()), Anchors("com.shop", emptyList())),
            RouteStep("phone_tap", "{}", Selector("button", "{2}", null, listOf(0, 0, 10, 10), 0, true), Anchors("com.shop", emptyList()), Anchors("com.shop", emptyList())),
            RouteStep("phone_type_text", """{"text":"固定词 {1}"}""", null, Anchors("com.shop", emptyList()), Anchors("com.shop", emptyList())),
        )
        val slots = listOf("耳机", "销量")
        assertEquals(emptyList<Pair<String, String>>(), Replayer.filled(steps, 1, slots))
        assertEquals(listOf("耳机" to "typed"), Replayer.filled(steps, 2, slots))
        // 同一个值用过两次只列一次;按名字点中的记 picked
        assertEquals(listOf("耳机" to "typed", "销量" to "picked"), Replayer.filled(steps, 4, slots))
        // 槽号超出范围、空值:不列
        assertEquals(emptyList<Pair<String, String>>(), Replayer.filled(steps, 4, listOf("")))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun cardPagesNameThemselvesAndListOnlySafeExitsOnScreen() {
        val set = PageRuleSet.bundled()
        val lens = RoutePages.lens(set::cardsFor, set::flowsFor)
        val snap = S1PeriodTreeReplayTest.loadS1("tb-home", "route")
        val page = lens.match(snap)
        assertNotNull(page)
        assertEquals("tb.home", page!!.id)
        assertEquals("淘宝·首页", page.name)
        // 卡片上写了去向的只有搜索框(→ search),它此刻在屏上
        assertEquals(listOf("搜索框" to "search"), page.exits.map { it.label to it.to })
        // 每条去向都对应卡片上一个可逆、不禁点的控件
        val card = set.cardsFor(snap.packageName!!).single { it.id == "tb.home" }
        assertTrue(page.exits.all { e -> card.controls.any { c -> c.to == e.to && !RoutePages.unsafe(c) } })
    }
}
