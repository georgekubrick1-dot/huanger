package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.PagedScreen
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.ui
import ai.xianhuang.agent.core.lushu.ReferenceBook
import ai.xianhuang.agent.core.lushu.LushuReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路书分段取接进主循环(假手机、假模型):每段挑书、切 App 换参考、段间只传结果、前一段失败就停、单 App 不变;
 * 以及同一句原话有几条路线时的选法。
 */
class SegmentHandoffLoopTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}", say: String = "") =
        ModelReply(listOfNotNull(say.takeIf { it.isNotEmpty() }?.let { Part.Text(it) }, Part.ToolCall("m${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun steps(vararg s: String) = JsonArray(s.map(::JsonPrimitive))

    private val ctrip = KnowledgeEntry("ctrip", "携程", Surface.Android, listOf("ctrip.android.view"), emptyList(), listOf("携程"), null, "", null)
    private val notes = KnowledgeEntry("notes", "备忘录", Surface.Android, listOf("com.notes"), emptyList(), listOf("备忘录"), null, "", null)
    private val knowledge = KnowledgeStore(listOf(ctrip, notes))
    private val train = ReferenceBook("b1", "在携程订{1}到{2}的火车票", 2, listOf("ctrip.android.view"),
        steps("打开携程", "点「火车票」", "在出发地输入 {1}"), contributors = 12)
    private val memo = ReferenceBook("b3", "在备忘录里写{1}", 1, listOf("com.notes"), steps("打开备忘录", "点「新建」", "输入 {1}"), contributors = 2)
    private val goal = "先在携程订北京到上海的火车票，然后在备忘录里写车次"

    private fun screen() = PagedScreen(mapOf("home" to listOf(ui("@e1", "text", "首页", listOf(0, 0, 999, 60), clickable = false))))

    private fun books(pkgs: List<String>) = listOf(train, memo).filter { b -> b.packages.any(pkgs::contains) }

    private class Run(val main: FakeModel, val sink: Events, val reports: List<Pair<String, Boolean>>, val picker: FakeModel, val screen: PagedScreen, val end: TaskState)

    private fun run(task: String, vararg replies: ModelReply, pick: List<String>): Run {
        val main = FakeModel(*replies)
        val picker = FakeModel(*pick.map(::text).toTypedArray())
        val reports = mutableListOf<Pair<String, Boolean>>()
        val ref = LushuReference(picker, knowledge, books = ::books, onReferenceOutcome = { id, _, ok, _ -> reports += id to ok })
        val sink = Events()
        val s = screen()
        val end = runBlocking {
            val loop = AgentLoop(main, toolDispatcher(s), "BASE", sink = sink, knowledge = knowledge, lushu = ref)
            loop.run(task).also { loop.finishReference(true) }
        }
        return Run(main, sink, reports, picker, s, end)
    }

    private fun refs(req: List<Message>) = req.filter { ContextBuilder.kindOf(it) == ContextKind.Lushu }.mapNotNull { ContextBuilder.bodyOf(it) }
    private fun all(req: List<Message>) = req.flatMap { it.parts }.joinToString("\n") { (it as? Part.Text)?.text ?: (it as? Part.ToolResult)?.content ?: "" }
    private fun states(r: Run, name: String) = r.sink.all.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }

    @Test fun eachSegmentGetsItsOwnBookAndOnlyResultsCarryOver() {
        val r = run(goal,
            call("phone_launch_app", """{"package":"ctrip.android.view"}"""),
            call("phone_launch_app", """{"package":"com.notes"}""", say = "<segment_done n=\"1\" ok=\"yes\">G1 次 08:00 北京南→上海虹桥 ¥553</segment_done>去备忘录"),
            text("<segment_done n=\"2\" ok=\"yes\">已写进备忘录</segment_done>订好了,车次 G1 也记进备忘录了"),
            pick = listOf("""{"book": 1, "slots": ["北京", "上海"]}""", """{"book": 1, "slots": ["车次"]}"""))
        // 开局:分段说明 + 第 1 段的路书(只挑携程那本,按第 1 段的原话)
        val first = r.main.requests.first()
        assertTrue(all(first).contains("one app per segment"))
        assertEquals(1, refs(first).size)
        assertTrue(refs(first).single().contains("在出发地输入 北京"))
        // 切到备忘录:携程那本撤掉,换上备忘录那本;上一段只带结果
        val third = r.main.requests[2]
        assertEquals(1, refs(third).size)
        assertTrue(refs(third).single(), refs(third).single().contains("输入 车次"))
        val t = all(third)
        assertTrue(t, t.contains("Now on segment 2 of 2"))
        assertTrue(t, t.contains("G1 次 08:00 北京南→上海虹桥 ¥553"))
        // 每段一次交接事件;两本路书各报各的
        assertEquals(2, states(r, "segment_handoff").size)
        assertTrue(states(r, "segment_handoff")[1], states(r, "segment_handoff")[1].startsWith("n=2 pkg=com.notes"))
        assertEquals(listOf("b1" to true, "b3" to true), r.reports)
        // 结果块不给用户看
        val answer = r.sink.all.filterIsInstance<RunEvent.TaskEnded>().single()
        assertFalse(answer.toString(), answer.toString().contains("segment_done"))
        // 过程卡:第几段
        assertTrue(r.sink.all.any { it is RunEvent.State && it.name == "task_segments" })
    }

    @Test fun failedSegmentStopsBeforeNextApp() {
        val r = run(goal,
            call("phone_launch_app", """{"package":"ctrip.android.view"}"""),
            call("phone_launch_app", """{"package":"com.notes"}""", say = "<segment_done n=\"1\" ok=\"no\">北京到上海今天没票了</segment_done>"),
            text("今天北京到上海没票,没有去写备忘录。"),
            pick = listOf("""{"book": 1, "slots": ["北京", "上海"]}"""))
        // 同一步里打开备忘录那个调用没有执行
        assertEquals("ctrip.android.view", r.screen.pkg)
        assertEquals(1, states(r, "segment_failed").size)
        assertTrue(all(r.main.requests.last()).contains("Segment 1 (携程) was not done"))
        assertEquals(listOf("b1" to false), r.reports)
        // P1:收尾回了一段文字也记受阻没办成(以前记成办完),文字照样给用户看;运行记录写停法
        val end = r.end as? TaskState.Failed ?: throw AssertionError("not failed: ${r.end}")
        assertEquals("今天北京到上海没票,没有去写备忘录。", end.reason)
        assertEquals(StopKind.SegmentFailed, end.stop)
        assertEquals("segment_failed", r.sink.all.filterIsInstance<RunEvent.TaskEnded>().last().stop)
    }

    @Test fun switchWithoutResultKeepsEarlierScreensSoTheModelCanWriteIt() {
        // 真机 aw-S1/S3:模型切 App 前没写段结果,旧屏已缩成摘要,读不到上一段的数,只好写 ok="no"
        val noResult = run(goal,
            call("phone_launch_app", """{"package":"ctrip.android.view"}"""),
            call("phone_observe"),
            call("phone_observe"),
            call("phone_launch_app", """{"package":"com.notes"}"""),
            text("<segment_done n=\"1\" ok=\"yes\">G1</segment_done><segment_done n=\"2\" ok=\"yes\">写好了</segment_done>好了"),
            pick = listOf("""{"book": 1, "slots": ["北京", "上海"]}""", """{"book": 1, "slots": ["车次"]}"""))
        val after = noResult.main.requests.last()
        assertTrue(all(after), all(after).contains("no result written"))
        val withResult = run(goal,
            call("phone_launch_app", """{"package":"ctrip.android.view"}"""),
            call("phone_observe"),
            call("phone_observe"),
            call("phone_launch_app", """{"package":"com.notes"}""", say = "<segment_done n=\"1\" ok=\"yes\">G1</segment_done>"),
            text("<segment_done n=\"2\" ok=\"yes\">写好了</segment_done>好了"),
            pick = listOf("""{"book": 1, "slots": ["北京", "上海"]}""", """{"book": 1, "slots": ["车次"]}"""))
        val elided = withResult.main.requests.last()
        // 没写结果时上一段读过的两屏都还是原样;写了结果的,切 App 之前的屏都缩成摘要
        val raw = "\"elements\":["
        assertEquals(2, all(after).split(raw).size - 1)
        assertEquals(0, all(elided).split(raw).size - 1)
        assertEquals(listOf("b1" to true, "b3" to true), noResult.reports)
    }

    @Test fun singleAppTaskUnchanged() {
        val r = run("在携程订北京到上海的火车票", text("好了"), pick = listOf("""{"book": 1, "slots": ["北京", "上海"]}"""))
        assertTrue(states(r, "task_segments").isEmpty())
        assertTrue(states(r, "segment_handoff").isEmpty())
        assertFalse(all(r.main.requests.first()).contains("segment"))
        assertEquals(1, refs(r.main.requests.first()).size)
        assertEquals(listOf("b1" to true), r.reports)
    }

    // ---- 同一句原话几条路线:直达链接、步数少、走通次数多的先 ----

    private fun route(id: String, first: String, n: Int, ok: Int, pkg: String = "com.sdu.didi.psnger") = Route(id, "用滴滴打车到{1}", 1, listOf(pkg), emptyMap(),
        List(n) { i -> RouteStep(if (i == 0) first else "phone_tap", "{}", null, Anchors(pkg, emptyList()), Anchors(pkg, emptyList())) },
        successes = ok, lastUsedMs = 0)

    @Test fun routePreferenceLinkThenShortThenSuccessful() {
        val viaHome = route("home", "phone_launch_app", 4, 9)
        val link = route("link", "phone_open_link", 6, 0)
        val short = route("short", "phone_launch_app", 3, 1)
        val shortOk = route("shortOk", "phone_launch_app", 3, 5)
        val m = RouteMatcher(FakeModel(), MemRoutes(viaHome, link, short, shortOk), null)
        assertEquals(listOf("link", "shortOk", "short", "home"), m.candidates("用滴滴打车到虹桥火车站").map { it.id })
        // 只要这一段 App 的路线
        val other = route("amap", "phone_open_link", 2, 9, pkg = "com.autonavi.minimap")
        val m2 = RouteMatcher(FakeModel(), MemRoutes(viaHome, other), null)
        assertEquals(listOf("home"), m2.candidates("用滴滴打车到虹桥火车站", packages = listOf("com.sdu.didi.psnger")).map { it.id })
        assertNull(m2.candidates("用滴滴打车到虹桥火车站", packages = listOf("com.tencent.mm")).firstOrNull())
    }

    /**
     * 0.7.2.2 q06ib3:用户说「同时用 A 和 B」时原话照样拆成两段,段计划写着「一段一个 App、按顺序」,模型就串着跑。
     * 开局给了 phone_parallel_run 时段计划后面补一句:先用并行工具,段只是兜底。没说同时的照旧。
     */
    @Test fun segmentPlanPointsToParallelRunWhenUserSaidAtTheSameTime() {
        val amap = KnowledgeEntry("amap", "高德地图", Surface.Android, listOf("com.autonavi.minimap"), emptyList(), listOf("高德地图", "高德"), null, "", null)
        val baidu = KnowledgeEntry("baidu-map", "百度地图", Surface.Android, listOf("com.baidu.BaiduMap"), emptyList(), listOf("百度地图"), null, "", null)
        val maps = KnowledgeStore(listOf(amap, baidu))
        val host = ai.xianhuang.agent.core.child.PhoneComparisonHost { _, _ -> emptyList() }
        val spec = ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("p"), "t", "conversation")
        fun first(task: String): String {
            val main = FakeModel(text("好的"))
            runBlocking {
                AgentLoop(main, toolDispatcher(screen(), runSpec = spec, phoneComparisonHost = host), "BASE", sink = Events(), knowledge = maps).run(task)
            }
            return all(main.requests.first())
        }
        val together = first("同时用高德地图和百度地图分别查一下从我这到南京南站开车要多久，比较一下")
        assertTrue(together, together.contains("one app per segment"))
        assertTrue(together, together.contains("first call phone_parallel_run"))
        val serial = first("先用高德地图查一下到南京南站开车要多久，然后用百度地图也查一下")
        assertTrue(serial, serial.contains("one app per segment"))
        assertFalse(serial, serial.contains("first call phone_parallel"))
    }

    /** 0732 修法 C 第 5 项(M4-06):段间除了一句结果,还带上代码从工具结果里读到的单号一类关键值。 */
    @Test fun keyValuesFromToolResultsCarryToTheNextSegment() {
        assertEquals(listOf("快递单号 SF1234567890", "订单号 DD-2026"),
            SegmentHandoff.keyValuesIn("""{"text":"快递单号：SF1234567890 已签收","order":"订单号 DD-2026"}"""))
        // 反例:没有标签的数字、太短的不算
        assertTrue(SegmentHandoff.keyValuesIn("合计 ¥553, 2 件, 车次 G").isEmpty())
    }
}
