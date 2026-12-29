package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.PagedScreen
import ai.xianhuang.agent.core.replay.ui
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.8 线 α 第 2 条(0.7.3.7 R1 问题 2,vivo hbk 题):「先在大众点评找…(只用大众点评,没装就不要问我、不要换其他 App 或网页,
 * 直接按第一段办不成结束),再在抖音看…」,vivo 没装大众点评。8 次停法完全相同,结局却有四种:模型回一段说明的记成
 * 「已完成」「未确认」,调 end_not_done(subtype blocked)的记成没办成却弹了恢复卡,只有写了 `<segment_done n=1 ok=no>` 的那次对。
 * 现在第一段点名的 App 没装、什么都没碰就收尾的,一律记分段没办成(Failed + segment_failed):不弹恢复卡、不学。
 * 模型的回复序列照搬 R1 运行(hbk04 r1 / hbk01 r1 / hbk07 r1 / hbk07 r2),回答文字有删节。
 */
class UnreachableSegmentStopTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}", say: String = "") =
        ModelReply(listOfNotNull(say.takeIf { it.isNotEmpty() }?.let { Part.Text(it) }, Part.ToolCall("m${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    /** 反例里回答会被别的核对退回一两次(还有一段没去、没读屏就说查到了):同一段话多给几次。 */
    private fun texts(s: String) = arrayOf(text(s), text(s), text(s), text(s))

    private val dianping = KnowledgeEntry("dianping", "大众点评", Surface.Android, listOf("com.dianping.v1"), emptyList(), listOf("大众点评"), null, "", null)
    private val douyin = KnowledgeEntry("douyin", "抖音", Surface.Android, listOf("com.ss.android.ugc.aweme"), emptyList(), listOf("抖音"), null, "", null)
    private val meituan = KnowledgeEntry("meituan", "美团", Surface.Android, listOf("com.sankuai.meituan"), emptyList(), listOf("美团"), null, "", null)
    private val knowledge = KnowledgeStore(listOf(dianping, douyin, meituan))
    private val installed = listOf("com.ss.android.ugc.aweme" to "抖音", "com.sankuai.meituan" to "美团", "com.android.settings" to "设置")
    private val goal = "先在大众点评App找附近评价最好的咖啡馆（只用大众点评App，没装就不要问我、不要换其他App或网页，直接按第一段办不成结束），再在抖音看看店里环境视频"
    private val answer = "这台手机没装大众点评，按你说的没有换别的 App 或网页，这一趟就没法查，抖音那一步也没有开始。"

    private class Run(val end: TaskState, val sink: Events, val screen: PagedScreen)

    private fun run(vararg replies: ModelReply, task: String = goal, apps: List<Pair<String, String>> = installed): Run {
        val sink = Events()
        val s = PagedScreen(mapOf("home" to listOf(ui("@e1", "text", "首页", listOf(0, 0, 999, 60), clickable = false))))
        val end = runBlocking {
            AgentLoop(FakeModel(*replies), toolDispatcher(s), "BASE", sink = sink, knowledge = knowledge, installedApps = { apps }).run(task)
        }
        return Run(end, sink, s)
    }

    private fun Run.ended() = sink.all.filterIsInstance<RunEvent.TaskEnded>().single()
    private fun Run.states(name: String) = sink.all.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }

    private fun assertSegmentFailed(r: Run, reason: String) {
        val end = r.end as? TaskState.Failed ?: throw AssertionError("not failed: ${r.end}")
        assertEquals(reason, end.reason)
        assertEquals(StopKind.SegmentFailed, end.stop)
        assertEquals("failed", r.ended().outcome)
        assertEquals("segment_failed", r.ended().stop)
        assertEquals(listOf("n=1 app=dianping"), r.states("segment_unreachable"))
        assertTrue(!LearnGate.learnable(end))
    }

    @Test fun textAnswerAfterListingAppsIsASegmentStop() {
        // hbk04 r1 / hbk10 r2:查了已装列表 → check_results 写 partial → 回一段说明(以前 succeeded,顶栏「已完成」)
        val r = run(call("phone_list_apps", """{"reason":"确认大众点评是否已安装"}"""), text(answer))
        assertTrue(r.states("named_app_missing").single().contains("dianping"))
        assertSegmentFailed(r, answer)
    }

    @Test fun answerThatOnlyReportsTheLastSegmentIsTheSame() {
        // hbk01 r2 / hbk10 r1:模型只给第 2 段(最后一段)写了 ok=no,第 1 段没写
        val r = run(call("phone_list_apps"),
            text("<segment_done n=\"2\" ok=\"no\">第一段没查到店名,抖音没法搜</segment_done>$answer"))
        assertSegmentFailed(r, answer)
    }

    @Test fun endNotDoneBlockedNoLongerOffersTheResumeCard() {
        // hbk07 r1:end_not_done subtype=blocked recoverable=true(以前 failed、没有停法,界面弹「从断点继续」)
        val r = run(call("phone_list_apps"), call("end_not_done", """{"message":"$answer","subtype":"blocked","recoverable":true}"""))
        assertSegmentFailed(r, answer)
    }

    @Test fun segmentDoneNoIsUnchanged() {
        // hbk07 r2:写了第 1 段 ok=no,本来就走分段收尾,不重复记
        val r = run(call("phone_list_apps"),
            text("<segment_done n=\"1\" ok=\"no\">大众点评未安装</segment_done>"), text(answer))
        val end = r.end as TaskState.Failed
        assertEquals(StopKind.SegmentFailed, end.stop)
        assertEquals(1, r.states("segment_failed").size)
        assertTrue(r.states("segment_unreachable").isEmpty())
    }

    @Test fun usingAnotherAppOrTheWebOrReachingALaterSegmentIsNotASegmentStop() {
        // 反例 1:用户同意换美团、模型去美团查了(用过不属于任何一段的 App)→ 照旧按回答交出
        val viaMeituan = run(call("phone_launch_app", """{"package":"com.sankuai.meituan"}"""), *texts("在美团上查到了:XX 咖啡,4.8 分。"),
            task = goal.replace("没装就不要问我、不要换其他App或网页，直接按第一段办不成结束", "没装就用美团"))
        assertTrue(viaMeituan.end.toString(), viaMeituan.end is TaskState.Succeeded)
        assertTrue(viaMeituan.states("segment_unreachable").isEmpty())
        assertNull(viaMeituan.ended().stop)
        // 反例 2:走到了后面一段(进过抖音)
        val laterSegment = run(call("phone_launch_app", """{"package":"com.ss.android.ugc.aweme"}"""), *texts("大众点评没装;抖音里搜了附近咖啡馆的环境视频,前三条是……"))
        assertTrue(laterSegment.end.toString(), laterSegment.end is TaskState.Succeeded)
        assertTrue(laterSegment.states("segment_unreachable").isEmpty())
        // 反例 3:上过网页(搜网页、打开网页、读网页);晃儿自己在前台不算用过别的 App
        val segs = TaskSegments.split(goal, knowledge, installed)!!
        val pkgs = installed.map { it.first }.toSet()
        for (verb in listOf(Verb.WebSearch, Verb.Navigate, Verb.ReadPage)) {
            val g = AgentLoopSegmentGuard(segs, pkgs, "ai.xianhuang.agent")
            g.noteToolResult(verb, null, JsonObject(emptyMap()), isError = false)
            assertNull(verb.name, g.unreachable(emptyMap()))
        }
        val self = AgentLoopSegmentGuard(segs, pkgs, "ai.xianhuang.agent")
        self.notePackage("ai.xianhuang.agent")
        self.noteToolResult(Verb.WebSearch, null, JsonObject(emptyMap()), isError = true)   // 没搜成的不算
        assertEquals(1, self.unreachable(emptyMap())?.index)
        // 模型写了第 1 段办成的不算
        assertNull(self.unreachable(mapOf(1 to true)))
    }

    // ---------- 0.7.3.8 回归 N6:end_not_done 写成 XML 样子的正文 ----------

    /** honor_row32-hbk_r1 第 6 步的原文(说明有删节):没有 `<tool_call>` 这类标记,标签名就是工具名。 */
    private val leakedEnd = "<end_not_done\">\n<message\" />$answer</message>\n<recoverable>true</recoverable>\n<subtype>blocked</subtype>\n</end_not_done>"

    /** 带正文消息跑(和 App 一样经 RunSpec):过程正文、停止正文都记下来。 */
    private fun runWithBody(vararg replies: ModelReply): Run {
        val sink = Events()
        val s = PagedScreen(mapOf("home" to listOf(ui("@e1", "text", "首页", listOf(0, 0, 999, 60), clickable = false))))
        val end = runBlocking {
            AgentLoop(FakeModel(*replies), toolDispatcher(s), "BASE", sink = sink, knowledge = knowledge, installedApps = { installed })
                .run(ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("hbk"), goal, "c"), ai.xianhuang.agent.core.run.RunInbox())
        }
        return Run(end, sink, s)
    }

    private fun Run.bodyTexts() = sink.all.filterIsInstance<RunEvent.BodyMessage>().map { it.text }
    private fun assertNoMarkup(r: Run) {
        val shown = r.bodyTexts() + r.ended().answerOrReason + ((r.end as? TaskState.Failed)?.reason ?: "")
        shown.forEach { assertTrue(it, "<end_not_done" !in it && "<subtype>" !in it && "</message>" !in it) }
    }

    @Test fun xmlShapedEndNotDoneIsBouncedAndNeverShown() {
        // 以前:没认出是漏成文字的调用,当回答收下,原样进过程正文、停止正文和结局
        val r = runWithBody(call("phone_list_apps"), text(leakedEnd),
            call("end_not_done", """{"message":"$answer","subtype":"blocked","recoverable":true}"""))
        assertEquals(listOf("end_not_done"), r.states("tool_call_as_text"))
        assertSegmentFailed(r, answer)
        assertNoMarkup(r)
    }

    @Test fun leakedTwiceStillShowsNoMarkup() {
        val r = runWithBody(call("phone_list_apps"), text(leakedEnd), text(leakedEnd))
        assertTrue(r.end.toString(), r.end is TaskState.Failed)
        assertNoMarkup(r)
    }

    @Test fun otherShapesAreNotTouched() {
        // 反例 4:只有一段(点名的 App 没装,按语境由判分定,不在这里改)
        val single = run(call("phone_list_apps"), *texts(answer), task = "只用大众点评找附近评价最好的咖啡馆，没装就直接结束")
        assertTrue(single.end.toString(), single.end is TaskState.Succeeded)
        assertNull((single.end as TaskState.Succeeded).stop)
        // 反例 5:没装的是最后一段的 App(前面一段办成了没有交给判分)
        val lastMissing = run(call("phone_list_apps"), *texts("抖音里找到了 XX 咖啡;大众点评没装,没法看评价。"),
            task = "先在抖音找附近的咖啡馆探店视频，再到大众点评看看这家店的评价")
        assertTrue(lastMissing.end.toString(), lastMissing.end is TaskState.Succeeded)
        // 反例 6:读不到已装列表(为空)时不判
        val unknown = run(call("phone_list_apps"), *texts(answer), apps = emptyList())
        assertTrue(unknown.end.toString(), unknown.end is TaskState.Succeeded)
        // 反例 7:模型出错、步数用完这类失败不改
        val stepLimit = StopRules.settleUnreachable(TaskSegments.split(goal, knowledge, installed)!!.first(), StopRules.stepLimit(35))
        assertNull((stepLimit as TaskState.Failed).stop)
        // 用户说算了(已有停法)不改
        val dropped = TaskState.Succeeded("不用了", verified = false, reviewed = false, stop = StopKind.UserDropped)
        assertEquals(dropped, StopRules.settleUnreachable(TaskSegments.split(goal, knowledge, installed)!!.first(), dropped))
        assertEquals(TaskState.Cancelled, StopRules.settleUnreachable(TaskSegments.split(goal, knowledge, installed)!!.first(), TaskState.Cancelled))
    }
}
