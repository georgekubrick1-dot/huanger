package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.TOOLS
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回放认页(开关 pageScore):打分本身、录制多记的整屏文字、回放开和关两种行为。 */
class PageScoreTest {
    private fun text(i: Int, name: String) = ui("@t$i", "text", name, listOf(0, i * 40, 999, i * 40 + 30), clickable = false)
    private fun screen(pkg: String?, vararg names: String, extra: List<UiElement> = emptyList()) =
        ScreenSnapshot("s", pkg, names.mapIndexed { i, n -> text(i, n) } + extra, 1000, 1000)

    private fun step(pkg: String?, frame: List<String>, texts: List<String> = frame.take(RouteAnchors.MAX), page: String? = null) =
        RouteStep("phone_tap", "{}", null, Anchors(pkg, texts, frame = frame), Anchors(pkg, emptyList()), page = page)

    private val shelf = listOf("书架", "听书", "分类", "排行", "书城", "签到")
    private val detail = listOf("加入书架", "开始阅读", "目录", "简介", "书评")

    // ---- 打分 ----

    @Test fun framesTakeFixedTextResourceNamesAndSelectedTabs() {
        val list = ui("@l", "list", "", listOf(0, 300, 999, 900), rid = "com.book:id/shelf_list", clickable = false)
        val row = ui("@r", "text", "三体", listOf(0, 320, 999, 380), rid = "com.book:id/row_title")
        val edit = ui("@e", "edit", "搜过的字", listOf(0, 250, 999, 290), editable = true)
        val s = screen("com.book", "书架", "新建", "余额 12.5 元", "听书", extra = listOf(list, row, edit))
        // 文字:列表里的内容、输入框里的字、带数字的字不算。资源名:只取最后一段,`#` 开头(列表里的也算,那是结构不是内容)
        assertEquals(listOf("书架", "新建", "听书", "#shelf_list", "#row_title"), PageScore.frame(s))
        assertEquals(emptyList<String>(), PageScore.frame(null))
        val many = screen("com.book", *(1..40).map { "栏目" + ('a' + it % 26) + ('A' + it / 26) }.toTypedArray())
        assertEquals(PageScore.FRAME_TEXTS, PageScore.frame(many).size)
        // 选中的标签:界面树里标了「选中」的那个,只记最外面一层,`*` 开头
        val tab = UiTreeNode("Button", listOf(0, 900, 300, 999), selected = true, children = listOf(UiTreeNode("TextView", listOf(0, 950, 300, 999), text = "书架", selected = true)))
        val other = UiTreeNode("Button", listOf(300, 900, 600, 999), text = "书城")
        val tabbed = s.copy(windows = listOf(UiWindowTree(1, "application", 0, null, "com.book", true, true, listOf(tab, other))))
        assertEquals("*书架", PageScore.frame(tabbed).last())
        assertEquals(1, PageScore.frame(tabbed).count { it.startsWith(PageScore.SELECTED) })
    }

    @Test fun oldRoutesWithoutFramesAreNotJudged() {
        val steps = listOf(RouteStep("phone_tap", "{}", null, Anchors("com.book", listOf("书架", "听书")), Anchors("com.book", emptyList())))
        assertNull(PageScore.judge(steps, 0, screen("com.book", "书架", "听书")))
        assertNull(PageScore.judge(steps, 5, screen("com.book", "书架")))
    }

    @Test fun samePageMatchesAndAnotherPageDoesNot() {
        val steps = listOf(step("com.book", shelf), step("com.book", detail))
        val onShelf = PageScore.judge(steps, 0, screen("com.book", *shelf.toTypedArray()))!!
        assertEquals(PageScore.Verdict.Match, onShelf.verdict)
        assertEquals(1.0, onShelf.score, 1e-9); assertEquals(0.0, onShelf.second, 1e-9)
        // 这一屏是详情页:书架那一步不对,详情那一步对
        val onDetail = screen("com.book", *detail.toTypedArray())
        assertEquals(PageScore.Verdict.Mismatch, PageScore.judge(steps, 0, onDetail)!!.verdict)
        assertEquals(PageScore.Verdict.Match, PageScore.judge(steps, 1, onDetail)!!.verdict)
        // 换了个 App:不管字对不对都不是
        assertEquals(PageScore.Verdict.Mismatch, PageScore.judge(steps, 0, screen("com.other", *shelf.toTypedArray()))!!.verdict)
    }

    @Test fun partialCoverageIsUnknownNotAGuess() {
        val steps = listOf(step("com.book", shelf))
        // 6 段里只见到 3 段:老办法(3 段锚点中 2 段)会认,新办法答不知道
        val r = PageScore.judge(steps, 0, screen("com.book", "书架", "听书", "分类"))!!
        assertEquals(PageScore.Verdict.Unknown, r.verdict)
        assertEquals(0.5, r.score, 1e-9)
        // 5 段:过门槛
        assertEquals(PageScore.Verdict.Match, PageScore.judge(steps, 0, screen("com.book", "书架", "听书", "分类", "排行", "书城"))!!.verdict)
        // 1 段:低于下限,明确不是
        assertEquals(PageScore.Verdict.Mismatch, PageScore.judge(steps, 0, screen("com.book", "书架"))!!.verdict)
    }

    @Test fun aBiggerPageThatContainsTheRecordedOneIsNotAMatch() {
        // 录下的那页记号少,当前屏把它们全盖住了,但自己还多出一大堆:两头都算,取小的,不认
        val steps = listOf(step("com.book", listOf("书架", "听书", "分类")))
        val big = screen("com.book", "书架", "听书", "分类", "排行", "书城", "签到", "会员", "福利", "活动", "游戏")
        val r = PageScore.judge(steps, 0, big)!!
        assertEquals(0.3, r.score, 1e-9)
        assertEquals(PageScore.Verdict.Unknown, r.verdict)
    }

    @Test fun commonWordsAloneNeverMatch() {
        // 这一页只记到哪页都有的字:全对上分量也不够,不认
        val steps = listOf(step("com.book", listOf("确定", "取消", "返回")))
        val r = PageScore.judge(steps, 0, screen("com.book", "确定", "取消", "返回"))!!
        assertEquals(1.0, r.score, 1e-9)
        assertEquals(PageScore.Verdict.Unknown, r.verdict)
        // 加一段这页独有的字就够了
        val named = listOf(step("com.book", listOf("确定", "取消", "清除缓存")))
        assertEquals(PageScore.Verdict.Match, PageScore.judge(named, 0, screen("com.book", "确定", "取消", "清除缓存"))!!.verdict)
    }

    @Test fun pagesThatCannotBeToldApartAreUnknown() {
        // 两页的固定文字大半一样(同一个底栏),各有两段自己的字
        val bar = listOf("书架", "书城", "听书")
        val a = bar + listOf("最近阅读", "导入本地书")
        val b = bar + listOf("男生", "女生")
        val steps = listOf(step("com.book", a), step("com.book", b))
        // 屏上只有底栏:两页都盖到一部分,而且一样多,分不开
        val onlyBar = PageScore.judge(steps, 0, screen("com.book", *bar.toTypedArray()))!!
        assertEquals(PageScore.Verdict.Unknown, onlyBar.verdict)
        // 自己的字出来了:独有的字分量大,明确是 a
        val onA = PageScore.judge(steps, 0, screen("com.book", *a.toTypedArray()))!!
        assertEquals(PageScore.Verdict.Match, onA.verdict)
        assertTrue(onA.second < 0.5)
        // 屏在 b 上问是不是 a:别的页明显更像,明确不是
        assertEquals(PageScore.Verdict.Mismatch, PageScore.judge(steps, 0, screen("com.book", *b.toTypedArray()))!!.verdict)
    }

    @Test fun sameWidgetsWithAnotherTabSelectedIsNotAMatch() {
        // 同一个界面上的两个分页:字和资源名一模一样,只有选中的标签不一样
        fun tabs(sel: String) = listOf("日历", "周期").map { UiTreeNode("Button", listOf(0, 0, 500, 60), text = it, selected = it == sel) }
        fun page(sel: String) = screen("com.health", "日历", "周期", "生理周期", "所有记录")
            .copy(windows = listOf(UiWindowTree(1, "application", 0, null, "com.health", true, true, tabs(sel))))
        val frame = PageScore.frame(page("日历"))
        assertTrue("*日历" in frame)
        val steps = listOf(step("com.health", frame))
        assertEquals(PageScore.Verdict.Match, PageScore.judge(steps, 0, page("日历"))!!.verdict)
        assertEquals(PageScore.Verdict.Unknown, PageScore.judge(steps, 0, page("周期"))!!.verdict)
    }

    @Test fun stepsOnTheSamePageDoNotCompeteWithEachOther() {
        // 同一页上连着两步(固定文字几乎一样):不算「别的页」,不会互相拉成分不开
        val steps = listOf(step("com.book", shelf), step("com.book", shelf - "签到" + "已签到"), step("com.book", detail))
        val r = PageScore.judge(steps, 0, screen("com.book", *shelf.toTypedArray()))!!
        assertEquals(PageScore.Verdict.Match, r.verdict)
        assertEquals(0.0, r.second, 1e-9)
        // 有卡片 id 的两步按 id 算同一页
        val carded = listOf(step("com.book", shelf, page = "shelf"), step("com.book", listOf("书架", "听书", "更多"), page = "shelf"))
        assertEquals(0.0, PageScore.judge(carded, 0, screen("com.book", *shelf.toTypedArray()))!!.second, 1e-9)
    }

    // ---- 路线编码:没记整屏文字时和以前一字不差 ----

    @Test fun routesWithoutFramesEncodeExactlyAsBefore() {
        val plain = RouteCodec.encode(Notes.route())
        assertFalse(plain, "frame" in plain)
        val withFrame = Notes.route(Notes.steps.map { it.copy(before = it.before.copy(frame = listOf("备忘录"))) })
        val json = RouteCodec.encode(withFrame)
        assertTrue(json, "\"frame\":[\"备忘录\"]" in json)
        assertEquals(withFrame, RouteCodec.decode(json))
        // 老版本存的路线(没有这个字段)照常读
        assertEquals(Notes.route(), RouteCodec.decode(plain))
    }

    // ---- 录制 ----

    private fun dispatcher(s: PagedScreen, frames: Boolean) = toolDispatcher(s).also { it.captureTargets = true; it.ctx.routeFrames = frames }

    private fun replayerOn(d: ToolDispatcher, sink: RunSink, score: Boolean) =
        Replayer(d, ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), gate = {}, sink = sink, score = { score })

    @Test fun recordingKeepsFramesOnlyWhenOn() = runTest {
        for (on in listOf(false, true)) {
            val s = Notes.screen(); val sink = Events()
            assertEquals(ReplayOutcome.Completed(3), replayerOn(dispatcher(s, on), sink, score = false).run(RouteChoice(Notes.route(), listOf("今天天气不错"))))
            val targets = sink.all.filterIsInstance<RunEvent.ActionTarget>()
            assertEquals(3, targets.size)
            if (!on) {
                assertTrue(targets.all { it.before.frame.isEmpty() && it.after.frame.isEmpty() })
            } else {
                // 打开 App 那一步之前没读过屏,没有;点「新建」那一步是首页的固定文字和资源名(有资源名的字排前面,目标自己也留着)
                assertEquals(emptyList<String>(), targets[0].before.frame)
                assertEquals(listOf("新建", "备忘录", "全部笔记", "#new"), targets[1].before.frame)
                assertEquals(listOf("新笔记", "完成", "#body"), targets[2].before.frame)
                assertTrue(targets.all { it.after.frame.isEmpty() })
            }
            // 开和关读屏次数一样:整屏文字取自已经读到的那一屏(还没打开 App 时读到空屏,多一次空树重读,Mika #810)
            assertEquals(4, s.log.count { it == "read" })
        }
    }

    @Test fun recorderCleansFramesAndCapsThem() {
        val goal = "在备忘录里写今天天气不错"
        val home = Anchors("com.notes", listOf("备忘录", "全部笔记"), frame = listOf("备忘录", "全部笔记", "新建", "今天天气不错的草稿", "共 12 条", "文件夹", "#new", "#a_very_long_resource_name_2", "*全部笔记"))
        val editor = Anchors("com.notes", listOf("新笔记", "完成"), frame = listOf("新笔记", "完成"))
        fun target(step: Int, tool: String, args: String, sel: Selector?, before: Anchors, after: Anchors) =
            RunEvent.ActionTarget(step.toLong(), step, tool, args, sel, before, after, true, "c$step")
        fun events(home: Anchors) = listOf(
            RunEvent.TaskStarted(0, goal, "m"),
            RunEvent.Criteria(1, listOf("写了"), emptyList()),
            target(1, "phone_launch_app", """{"package":"com.notes"}""", null, Anchors(null, emptyList()), Anchors("com.notes", listOf("备忘录", "全部笔记"))),
            RunEvent.ToolResult(1, 1, "phone_launch_app", """{"ok":true}""", true, null, callId = "c1"),
            target(3, "phone_tap", """{"ref":"@e2","snapshotId":"s1"}""", Selector("button", "新建", "n:id/new", listOf(800, 900, 999, 999), 0), home, editor),
            RunEvent.ToolResult(3, 3, "phone_tap", """{"ok":true,"changed":true}""", true, null, callId = "c3"),
            target(4, "phone_type_text", """{"ref":"@e9","snapshotId":"s2","text":"今天天气不错"}""", Selector("edit", "", "n:id/body", listOf(0, 120, 999, 900), 0), editor, Anchors("com.notes", listOf("保存"))),
            RunEvent.ToolResult(4, 4, "phone_type_text", """{"ok":true,"typed":6,"secret":false,"verification":"match"}""", true, null, callId = "c4"),
            RunEvent.Verifier(5, "pass", "{}"),
            RunEvent.TaskEnded(6, "succeeded", "写好了"),
        )
        val r = RouteRecorder.record(goal, events(home), nowMs = 1, tools = TOOLS)!!
        // 带本次参数的字、带数字的字不留;目标自己的名字留着;资源名和选中的标签不按文字的规矩筛
        assertEquals(listOf("备忘录", "全部笔记", "新建", "文件夹", "#new", "#a_very_long_resource_name_2", "*全部笔记"), r.steps[1].before.frame)
        assertEquals(listOf("新笔记", "完成"), r.steps[2].before.frame)
        assertTrue(r.steps.all { it.after.frame.isEmpty() })
        // 最多留 FRAME_MAX 段
        val wide = home.copy(frame = (1..60).map { "栏目" + ('a' + it % 26) + ('A' + it / 26) })
        assertEquals(PageScore.FRAME_MAX, RouteRecorder.record(goal, events(wide), nowMs = 1, tools = TOOLS)!!.steps[1].before.frame.size)
    }

    @Test fun framesAreDroppedRatherThanLosingALongRoute() {
        // 50 步、每步 36 段长资源名:带着整屏记号超过路线大小上限,去掉以后放得下——路线照记,只是不带整屏记号
        val goal = "把设置逐项看一遍"
        val ids = (1..PageScore.FRAME_MAX).map { "#" + "resource_name_that_is_quite_long_indeed_".padEnd(44, 'x') + it }
        val events = buildList {
            add(RunEvent.TaskStarted(0, goal, "m"))
            add(RunEvent.Criteria(1, listOf("看了"), emptyList()))
            for (i in 1..50) {
                val before = Anchors("com.settings", listOf("设置页$i".replace(Regex("\\d"), ""), "栏目"), frame = ids)
                add(RunEvent.ActionTarget(i.toLong(), i, "phone_tap", """{"ref":"@e$i","snapshotId":"s$i"}""",
                    Selector("button", "下一项", "s:id/next", listOf(0, i, 999, i + 10), 0), before, Anchors("com.settings", listOf("栏目")), true, "c$i"))
                add(RunEvent.ToolResult(i.toLong(), i, "phone_tap", """{"ok":true,"changed":true}""", true, null, callId = "c$i"))
            }
            add(RunEvent.Verifier(98, "pass", "{}"))
            add(RunEvent.TaskEnded(99, "succeeded", "看完了"))
        }
        val r = RouteRecorder.record(goal, events, nowMs = 1, tools = TOOLS)
        assertNotNull(r)
        assertEquals(50, r!!.steps.size)
        assertTrue(r.steps.all { it.before.frame.isEmpty() })
        assertTrue(RouteCodec.encode(r).toByteArray().size <= MAX_ROUTE_BYTES)
        // 短一些的同样路线:放得下,整屏记号留着
        val short = RouteRecorder.record(goal, events.filter { it !is RunEvent.ActionTarget || it.step <= 5 }.filter { it !is RunEvent.ToolResult || it.step <= 5 }, nowMs = 1, tools = TOOLS)!!
        assertEquals(PageScore.FRAME_MAX, short.steps[0].before.frame.size)
    }

    // ---- 回放 ----

    /** 首页多了一排栏目;「回收站」页留着同样的标题和「全部笔记」,也有一个同样的「新建」。 */
    private val homeFrame = listOf("新建", "备忘录", "全部笔记", "文件夹", "待办", "标签", "#new")
    private val home = Notes.home + listOf(
        ui("@e4", "text", "文件夹", listOf(0, 120, 300, 180), clickable = false),
        ui("@e5", "text", "待办", listOf(300, 120, 600, 180), clickable = false),
        ui("@e6", "text", "标签", listOf(600, 120, 999, 180), clickable = false),
    )
    private val trash = Notes.home + ui("@e4", "text", "最近删除", listOf(0, 120, 999, 180), clickable = false)
    private fun framed() = Notes.route(listOf(
        Notes.steps[0],
        Notes.steps[1].copy(before = Notes.homeA.copy(frame = homeFrame)),
        Notes.steps[2].copy(before = Notes.editorA.copy(frame = listOf("新笔记", "完成", "#body"))),
    ))
    private fun paged(start: List<UiElement> = home) = PagedScreen(mapOf("home" to start, "editor" to Notes.editor)).apply { links["home" to "新建"] = "editor" }

    @Test fun replayReportsScoreAndHowThePageWasRecognised() = runTest {
        val s = paged(); val sink = Events()
        assertEquals(ReplayOutcome.Completed(3), replayerOn(dispatcher(s, false), sink, score = true).run(RouteChoice(framed(), listOf("今天天气不错"))))
        val details = sink.all.filterIsInstance<RunEvent.Replay>().map { it.detail }
        assertEquals(3, details.size)
        // 打开 App 那一步没有整屏文字,走老办法;后两步按整屏文字认
        assertTrue(details[0], details[0].endsWith(" score=1.00 by=anchors"))
        assertTrue(details[1], details[1].endsWith(" score=1.00 by=frame"))
        assertTrue(details[2], details[2].endsWith(" score=1.00 by=frame"))
        assertTrue(sink.all.none { it is RunEvent.State && it.name == "replay_page_unknown" })
    }

    @Test fun offBehavesAsBeforeEvenWhenTheRouteHasFrames() = runTest {
        // 同一条带整屏文字的路线,开关关着:事件和不带整屏文字的老路线一样,没有分数
        fun details(route: Route): List<String> {
            val sink = Events()
            kotlinx.coroutines.runBlocking {
                assertEquals(ReplayOutcome.Completed(3), replayerOn(dispatcher(paged(), false), sink, score = false).run(RouteChoice(route, listOf("今天天气不错"))))
            }
            assertTrue(sink.all.none { it is RunEvent.State && it.name == "replay_page_unknown" })
            return sink.all.filterIsInstance<RunEvent.Replay>().map { "${it.step}/${it.total} ${it.matched} ${it.detail}" }
        }
        val old = details(Notes.route())
        assertEquals(old, details(framed()))
        assertTrue(old.none { "score=" in it || "by=" in it })
    }

    @Test fun lookalikePageIsHandedBackInsteadOfTapped() = runTest {
        // 屏停在「回收站」:录制时的 2 段锚点都在,同样的「新建」也在。老办法照点;新办法只盖到 7 段里的 4 段,答不知道,不点
        val off = paged(trash); val offSink = Events()
        val before = replayerOn(dispatcher(off, false), offSink, score = false).run(RouteChoice(framed(), listOf("今天天气不错")))
        assertEquals(listOf("新建"), off.taps)
        assertEquals(ReplayOutcome.Completed(3), before)

        val on = paged(trash); val sink = Events()
        val out = replayerOn(dispatcher(on, false), sink, score = true).run(RouteChoice(framed(), listOf("今天天气不错")))
        out as ReplayOutcome.Diverged
        assertEquals(1, out.done); assertFalse(out.executed)
        assertTrue(out.expected, "the page before the action does not match" in out.expected)
        assertTrue(on.taps.isEmpty()); assertTrue(on.typed.isEmpty())
        // 等过开屏的那几次之后只记一条
        val unknown = sink.all.filterIsInstance<RunEvent.State>().filter { it.name == "replay_page_unknown" }
        assertEquals(listOf("step 2 score=0.57 second=0.00"), unknown.map { it.detail })
        assertEquals(1, sink.all.filterIsInstance<RunEvent.Replay>().count { !it.matched })
    }

    @Test fun clearlyAnotherPageIsAMismatchWithoutTheUnknownEvent() = runTest {
        val other = listOf(Notes.home[1], ui("@e4", "text", "登录", listOf(0, 0, 999, 60), clickable = false))
        val s = paged(other); val sink = Events()
        val out = replayerOn(dispatcher(s, false), sink, score = true).run(RouteChoice(framed(), listOf("x天气")))
        assertTrue(out is ReplayOutcome.Diverged); assertEquals(1, out.done)
        assertTrue(s.taps.isEmpty())
        assertTrue(sink.all.none { it is RunEvent.State && it.name == "replay_page_unknown" })
    }

    @Test fun midRouteEntryNeedsAClearMatchToo() = runTest {
        // 打开 App 后直接落在编辑页:第 2 步(首页)对不上,往后找到第 3 步(编辑页)明确对上,从那里接着走
        val s = paged().apply { pagesAfterLaunch = "editor" }; val sink = Events()
        // 第 2、3 步之间没有打字,可以跳
        val out = replayerOn(dispatcher(s, false), sink, score = true).run(RouteChoice(framed(), listOf("今天天气不错")))
        assertEquals(ReplayOutcome.Completed(3), out)
        assertTrue(s.taps.isEmpty()); assertEquals(listOf("今天天气不错"), s.typed)
        assertNotNull(sink.all.filterIsInstance<RunEvent.Replay>().firstOrNull { "resumed at step 3" in it.detail })

        // 编辑页上「新笔记」的标题没了,只剩一个到处都有的「完成」:锚点和打分都不够,不接,交还
        val bare = listOf(Notes.editor[1], Notes.editor[2].copy(resourceId = null))
        val t = PagedScreen(mapOf("home" to home, "editor" to bare)).apply { pagesAfterLaunch = "editor" }
        val handed = replayerOn(dispatcher(t, false), Events(), score = true).run(RouteChoice(framed(), listOf("今天天气不错")))
        assertTrue(handed is ReplayOutcome.Diverged); assertEquals(1, handed.done)
        assertTrue(t.typed.isEmpty())
    }
}
