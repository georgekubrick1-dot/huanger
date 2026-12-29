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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for S1-P1 (#89 Xiaomi 14U) multi-segment premature-stop guard ([AgentLoopSegmentGuard])
 * both in isolation and end-to-end inside [AgentLoop].
 */
class AgentLoopSegmentGuardTest {
    private val seg1 = TaskSegment(1, "pinduoduo", "拼多多", listOf("com.xunmeng.pinduoduo"), "先在拼多多查一下 YSL 小金条口红价格")
    private val seg2 = TaskSegment(2, "amap", "高德地图", listOf("com.autonavi.minimap"), "去高德找武汉天地附近的西餐厅")
    private val seg3 = TaskSegment(3, "notes", "备忘录", listOf("com.notes"), "记到备忘录里")

    private var seq = 0
    private fun call(name: String, args: String = "{}", say: String = "") =
        ModelReply(listOfNotNull(say.takeIf { it.isNotEmpty() }?.let { Part.Text(it) }, Part.ToolCall("sg${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private val pdd = KnowledgeEntry("pinduoduo", "拼多多", Surface.Android, listOf("com.xunmeng.pinduoduo"), emptyList(), listOf("拼多多"), null, "", null)
    private val amap = KnowledgeEntry("amap", "高德地图", Surface.Android, listOf("com.autonavi.minimap"), emptyList(), listOf("高德地图", "高德"), null, "", null)
    private val knowledge = KnowledgeStore(listOf(pdd, amap))

    private fun screen() = PagedScreen(
        mapOf(
            "home" to listOf(
                ui("@e1", "text", "首页", listOf(0, 0, 999, 60), clickable = false),
                ui("@e2", "text", "YSL 小金条 ¥239", listOf(0, 70, 999, 130), clickable = false),
                ui("@e3", "text", "西餐厅 A", listOf(0, 140, 999, 200), clickable = false),
            ),
        ),
    )
    private fun allText(msgs: List<ai.xianhuang.agent.core.model.Message>) =
        msgs.flatMap { it.parts }.joinToString("\n") { (it as? Part.Text)?.text ?: (it as? Part.ToolResult)?.content ?: "" }

    @Test fun s1p1MidSegmentTransitionBounces() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
        guard.notePackage("com.xunmeng.pinduoduo")
        val bounce = guard.check(
            text = "拼多多的信息够用了，百亿补贴里 YSL 小金条 ¥239。接下来去高德找餐厅。",
            outcomes = emptyMap(),
            acted = true,
            toolless = false,
            hasTools = true,
            userDeclined = false,
        )
        assertNotNull(bounce)
        assertEquals(listOf(2), bounce!!.remaining.map { it.index })
        assertEquals("2:amap", bounce.detail)
        assertTrue(bounce.notice, bounce.notice.contains("2. 高德地图"))
    }

    @Test fun partialSummaryWithoutTransitionStillBounces() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
        guard.notePackage("com.xunmeng.pinduoduo")
        val bounce = guard.check(
            text = "拼多多上 YSL 小金条最便宜的是 ¥239（百亿补贴官方店）。",
            outcomes = emptyMap(),
            acted = true,
            toolless = false,
            hasTools = true,
            userDeclined = false,
        )
        assertNotNull(bounce)
        assertEquals("2:amap", bounce!!.detail)
    }

    @Test fun englishMidSegmentTransitionBounces() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
        guard.notePackage("com.xunmeng.pinduoduo")
        val bounce = guard.check(
            text = "Pinduoduo results are enough. Next I'll open Amap to find restaurants.",
            outcomes = emptyMap(),
            acted = true,
            toolless = false,
            hasTools = true,
            userDeclined = false,
        )
        assertNotNull(bounce)
    }

    @Test fun cappedPerRemainingSetNeverLoops() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
        guard.notePackage("com.xunmeng.pinduoduo")
        assertNotNull(guard.check("拼多多查好了，接下来去高德。", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false))
        // Second plain-text reply with the same remaining set must NOT bounce again
        assertNull(guard.check("拼多多查好了，接下来去高德。", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false))
    }

    @Test fun threeSegmentsProgressesThenCapsAtMaxNudges() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2, seg3))
        guard.notePackage("com.xunmeng.pinduoduo")
        val b1 = guard.check("拼多多查完了，接下来去高德。", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false)
        assertNotNull(b1)
        assertEquals("2:amap,3:notes", b1!!.detail)
        // Progress to segment 2
        guard.notePackage("com.autonavi.minimap")
        val b2 = guard.check("高德查完了，接下来去备忘录。", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false)
        assertNotNull(b2)
        assertEquals("3:notes", b2!!.detail)
        // Hard cap reached (MAX_NUDGES = 2)
        assertNull(guard.check("高德查完了，接下来去备忘录。", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false))
    }

    @Test fun inabilityAndUserHandoffDoNotBounce() {
        val cases = listOf(
            "高德地图未安装，无法继续查询附近餐厅。",
            "拼多多需要你先手动登录后才能继续查看，请登录后告诉我。",
            "拼多多需要你先登录，登录完接下来我再去高德找餐厅。",
            "拼多多查好了，需要我继续去高德找餐厅吗？",
            "Cannot open the second app because it is not installed.",
            "Please log in manually before I can continue.",
        )
        for (reply in cases) {
            val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
            guard.notePackage("com.xunmeng.pinduoduo")
            assertNull("Should not bounce on: $reply", guard.check(reply, emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false))
        }
    }

    @Test fun partialMissFollowedByTransitionStillBounces() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
        guard.notePackage("com.xunmeng.pinduoduo")
        val bounce = guard.check(
            text = "拼多多上暂时找不到该色号，接下来去高德找餐厅。",
            outcomes = emptyMap(),
            acted = true,
            toolless = false,
            hasTools = true,
            userDeclined = false,
        )
        assertNotNull(bounce)
    }

    @Test fun parallelCompareToolMarksExecutedPackagesVisited() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
        val content = buildJsonObject {
            put("ok", true)
            put("results", buildJsonArray {
                add(buildJsonObject { put("package", "com.xunmeng.pinduoduo"); put("status", "completed") })
                add(buildJsonObject { put("package", "com.autonavi.minimap"); put("status", "completed") })
            })
        }
        guard.noteToolResult(Verb.CompareApps, null, content, isError = false)
        assertTrue(guard.remaining(emptyMap()).isEmpty())
        assertNull(guard.check("都查好了。", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false))
    }

    @Test fun uninstalledSegmentIsNotRequired() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2), installedPackages = setOf("com.xunmeng.pinduoduo"))
        guard.notePackage("com.xunmeng.pinduoduo")
        assertTrue(guard.remaining(emptyMap()).isEmpty())
        assertNull(guard.check("拼多多查好了。", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = false))
    }

    @Test fun unactedToollessOrDeclinedDoesNotBounce() {
        val guard = AgentLoopSegmentGuard(listOf(seg1, seg2))
        assertNull(guard.check("好的", emptyMap(), acted = false, toolless = false, hasTools = true, userDeclined = false))
        assertNull(guard.check("好的", emptyMap(), acted = true, toolless = true, hasTools = true, userDeclined = false))
        assertNull(guard.check("好的", emptyMap(), acted = true, toolless = false, hasTools = false, userDeclined = false))
        assertNull(guard.check("好的", emptyMap(), acted = true, toolless = false, hasTools = true, userDeclined = true))
        assertNull(guard.check("好的", mapOf(1 to false), acted = true, toolless = false, hasTools = true, userDeclined = false))
    }

    /** End-to-end S1-P1 (#89) reproduction inside [AgentLoop]: bounce mid-segment transition and finish segment 2. */
    @Test fun agentLoopBouncesS1P1MidSegmentTransitionAndCompletesSegment2() {
        val goal = "先在拼多多查一下 YSL 小金条口红价格，再去高德找武汉天地附近的西餐厅"
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("phone_observe"),
            text("拼多多的信息够用了，百亿补贴里 YSL 小金条 ¥239。接下来去高德找餐厅。"),
            call("phone_launch_app", """{"package":"com.autonavi.minimap"}"""),
            text("拼多多 YSL 小金条 ¥239；高德上武汉天地附近找到西餐厅 A。"),
        )
        val sink = Events()
        val s = screen()
        val end = runBlocking {
            AgentLoop(main, toolDispatcher(s), "BASE", sink = sink, knowledge = knowledge).run(goal)
        }
        assertTrue(end.toString(), end is TaskState.Succeeded)
        val answer = (end as TaskState.Succeeded).answer
        assertTrue(answer, answer.contains("西餐厅 A"))
        val nudges = sink.all.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoopSegmentGuard.EVENT }
        assertEquals(1, nudges.size)
        assertEquals("2:amap", nudges.single().detail)
        // Bounce message was injected into history before the 4th model request
        val reqAfterBounce = allText(main.requests[3])
        assertTrue(reqAfterBounce, reqAfterBounce.contains("2. 高德地图"))
        assertEquals("com.autonavi.minimap", s.pkg)
    }

    /** If the model ignores the bounce and repeats plain text without launching segment 2, do not loop. */
    @Test fun agentLoopSegmentGuardNeverLoopsWhenModelIgnoresBounce() {
        val goal = "先在拼多多查一下 YSL 小金条口红价格，再去高德找武汉天地附近的西餐厅"
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("phone_observe"),
            text("拼多多的信息够用了，接下来去高德找餐厅。"),
            text("拼多多查到 YSL ¥239，目前先汇报这一部分。"),
        )
        val sink = Events()
        val end = runBlocking {
            AgentLoop(main, toolDispatcher(screen()), "BASE", sink = sink, knowledge = knowledge).run(goal)
        }
        assertTrue(end.toString(), end is TaskState.Succeeded)
        val nudges = sink.all.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoopSegmentGuard.EVENT }
        assertEquals(1, nudges.size)
        assertEquals(4, main.requests.size)
    }

    /** If the model reports inability to continue segment 2, accept cleanly without bouncing. */
    @Test fun agentLoopSegmentGuardAllowsInabilityWithoutBounce() {
        val goal = "先在拼多多查一下 YSL 小金条口红价格，再去高德找武汉天地附近的西餐厅"
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.xunmeng.pinduoduo"}"""),
            call("phone_observe"),
            text("拼多多查到 YSL ¥239；高德地图未安装，无法继续查询餐厅。"),
        )
        val sink = Events()
        val end = runBlocking {
            AgentLoop(main, toolDispatcher(screen()), "BASE", sink = sink, knowledge = knowledge).run(goal)
        }
        assertTrue(end.toString(), end is TaskState.Succeeded)
        val nudges = sink.all.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoopSegmentGuard.EVENT }
        assertTrue(nudges.isEmpty())
    }
}
