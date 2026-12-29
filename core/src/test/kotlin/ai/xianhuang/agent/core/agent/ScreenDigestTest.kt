package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.testing.TOOLS
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDigestTest {
    private val task = Message(Role.User, listOf(Part.Text("关个性化广告")), Author.User)
    private val filler = (1..30).joinToString(",") { """{"role":"TextView","text":"第${it}项设置"}""" }

    private fun observe(id: String) = listOf(
        Message(Role.Assistant, listOf(Part.ToolCall(id, "phone_observe", "{}")), Author.Huanger),
        Message(Role.Tool, listOf(Part.ToolResult(id,
            """{"ok":true,"currentApp":"com.android.settings","snapshotId":"s$id","screenshotId":7,"elements":[{"ref":"@e1","name":"隐私"}],"tree":[{"title":"设置","nodes":[$filler]}]}""",
            false)), Author.Huanger),
    )

    private fun tapDiff(id: String) = listOf(
        Message(Role.Assistant, listOf(Part.ToolCall(id, "phone_tap", """{"ref":"@e1"}""")), Author.Huanger),
        Message(Role.Tool, listOf(Part.ToolResult(id,
            """{"ok":true,"changed":true,"screen":{"snapshotId":"s$id","base":"x","full":false,"currentApp":"com.android.settings","added":[$filler],"removed":[],"changed":[],"unchanged":3}}""",
            false)), Author.Huanger),
    )

    private fun results(ms: List<Message>) = ms.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().associate { it.callId to it.content }
    private fun digested(c: String) = "\"note\":" in c && "\"tree\"" !in c && "\"added\"" !in c && "\"elements\"" !in c

    @Test fun keepsTheLatestScreenAndDigestsOlderOnes() {
        val h = listOf(task) + observe("c1") + observe("c2") + observe("c3")
        val out = ScreenDigest.apply(h, TOOLS, ScreenDigest.Policy(keep = 1))
        val r = results(out)
        assertTrue(digested(r.getValue("c1")) && digested(r.getValue("c2")))
        assertEquals(results(h)["c3"], r["c3"])
        val s = Json.parseToJsonElement(r.getValue("c1")).jsonObject[ScreenDigest.DIGEST]!!.jsonObject
        assertEquals("com.android.settings", s["currentApp"]!!.jsonPrimitive.content)
        assertEquals("sc1", s["snapshotId"]!!.jsonPrimitive.content)
        assertTrue(s["text"]!!.jsonPrimitive.content.startsWith("设置 | 第1项设置 | 第2项设置"))
        // 结局字段留着,配对与条数不变,用户的话不动,原历史不变
        assertEquals("true", Json.parseToJsonElement(r.getValue("c1")).jsonObject["ok"].toString())
        assertEquals(h.size, out.size)
        assertEquals(task, out.first())
        assertTrue("\"tree\"" in results(h).getValue("c1"))
    }

    @Test fun digestedScreensAreNoLongerABaseForDiffs() {
        val h = listOf(task) + observe("c1") + observe("c2")
        assertEquals(setOf("sc1", "sc2"), visibleReads(h))
        assertEquals(setOf("sc2"), visibleReads(ScreenDigest.apply(h, TOOLS)))
    }

    @Test fun keptDiffPullsInTheFullScreenItIsBasedOn() {
        val h = listOf(task) + observe("c1") + observe("c2") + tapDiff("c3")
        val r = results(ScreenDigest.apply(h, TOOLS, ScreenDigest.Policy(keep = 1)))
        assertTrue(digested(r.getValue("c1")))
        assertEquals(results(h)["c2"], r["c2"])
        assertEquals(results(h)["c3"], r["c3"])
    }

    /** 动作后附的整屏(withFrame):screen 里没有 full,带完整元素表。0.7.2.2 荣耀并行副屏就是这种,旧屏必须照样换成摘要。 */
    private fun tapFrame(id: String) = listOf(
        Message(Role.Assistant, listOf(Part.ToolCall(id, "phone_tap", """{"ref":"@e1"}""")), Author.Huanger),
        Message(Role.Tool, listOf(Part.ToolResult(id,
            """{"ok":true,"changed":true,"screen":{"currentApp":"com.xingin.xhs","snapshotId":"s$id","screenshotId":3,"truncated":false,"elements":[$filler]}}""",
            false)), Author.Huanger),
    )

    @Test fun framesWithoutFullFlagAreDigestedToo() {
        val h = listOf(task) + observe("c1") + tapFrame("c2") + tapFrame("c3") + tapFrame("c4")
        val r = results(ScreenDigest.apply(h, TOOLS, ScreenDigest.Policy(keep = 2)))
        assertTrue(digested(r.getValue("c1")))
        assertTrue(digested(r.getValue("c2")))
        assertEquals(results(h)["c3"], r["c3"])
        assertEquals(results(h)["c4"], r["c4"])
        val sq = results(ScreenDigest.apply(h, TOOLS, ScreenDigest.Policy(keep = 1, chars = 80)))
        assertTrue(digested(sq.getValue("c3")))
        assertEquals(results(h)["c4"], sq["c4"])
    }

    @Test fun digestOfAnOldScreenNeverChangesAsTheTaskGoesOn() {
        var h = listOf(task) + observe("c1") + observe("c2")
        val first = results(ScreenDigest.apply(h, TOOLS))["c1"]
        for (i in 3..6) {
            h = h + observe("c$i")
            assertEquals(first, results(ScreenDigest.apply(h, TOOLS))["c1"])
        }
    }

    @Test fun segmentedOnlyRewritesWhenABatchIsFull() {
        val p = ScreenDigest.Policy(keep = 1, batch = 2)
        var h = listOf(task) + observe("c1")
        val digestedCounts = (2..8).map { i ->
            h = h + observe("c$i")
            results(ScreenDigest.apply(h, TOOLS, p)).values.count { digested(it) }
        }
        // 线之前攒满 3 份才一起换:之间的请求只追加
        assertEquals(listOf(0, 0, 3, 3, 3, 6, 6), digestedCounts)
    }

    @Test fun marksACacheBreakBeforeTheKeptScreen() {
        // 留下的是 c3:锚点在它之前最后一条工具结果(已换成摘要的 c2),之后各步的锚点只往后走
        val h = listOf(task) + observe("c1") + observe("c2") + observe("c3")
        val out = ScreenDigest.apply(h, TOOLS)
        assertEquals(listOf(4), out.indices.filter { out[it].cacheBreak })
        assertTrue(digested(results(listOf(out[4])).getValue("c2")))
        // 下一步多一屏,上一步的锚点之前逐字不变(显式缓存从这里命中)
        val next = ScreenDigest.apply(h + observe("c4"), TOOLS)
        assertEquals(listOf(6), next.indices.filter { next[it].cacheBreak })
        assertEquals(out.subList(0, 5).map { it.copy(cacheBreak = false) }, next.subList(0, 5))
        // 只有一屏时锚点在它之前(任务原话),换屏一开始就能命中
        val one = ScreenDigest.apply(listOf(task) + observe("c1"), TOOLS)
        assertEquals(listOf(0), one.indices.filter { one[it].cacheBreak })
        // 完整历史不带锚点
        assertTrue(h.none { it.cacheBreak })
    }

    /** 批做完后补的整屏(用户消息里的文字,XH2-013 淘宝子任务请求里最大的几块)。 */
    private fun batchView(id: String) = listOf(
        Message(Role.Assistant, listOf(Part.ToolCall(id, "do_steps", "{}")), Author.Huanger),
        Message(Role.Tool, listOf(Part.ToolResult(id, """{"ok":true,"completed":1,"total":1}""", false)), Author.Huanger),
        Message(Role.User, listOf(Part.Text(ai.xianhuang.agent.core.prompt.Feedback.format("batch_view_note", "screen" to
            """{"ok":true,"currentApp":"com.taobao.taobao","snapshotId":"s$id","elements":[{"ref":"@e1","name":"抽纸"}],"tree":[{"title":"搜索","nodes":[$filler]}]}"""))), Author.Huanger),
    )

    @Test fun olderBatchViewScreensAreDigestedToo() {
        val h = listOf(task) + batchView("c1") + batchView("c2") + observe("c3")
        val out = ScreenDigest.apply(h, TOOLS, ScreenDigest.Policy(keep = 1))
        val texts = out.flatMap { it.parts }.filterIsInstance<Part.Text>().drop(1).map { it.text }
        assertEquals(2, texts.size)
        texts.forEach { t -> assertTrue(t, "\"tree\"" !in t && "\"elements\"" !in t && "sc" in t && "com.taobao.taobao" in t) }
        assertEquals(results(h)["c3"], results(out)["c3"])
        assertEquals(h.size, out.size)
        // 最新的那一屏是批后补屏时原样留着
        val latest = ScreenDigest.apply(listOf(task) + observe("c1") + batchView("c2"), TOOLS, ScreenDigest.Policy(keep = 1))
        assertTrue("\"tree\"" in (latest.last().parts.single() as Part.Text).text)
        assertTrue(digested(results(latest).getValue("c1")))
    }

    @Test fun nothingToDoWithoutScreens() {
        val h = listOf(task)
        assertTrue(ScreenDigest.apply(h, TOOLS) === h)
        // 只有一屏:内容不换,只多一个缓存锚点
        val one = listOf(task) + observe("c1")
        assertEquals(one, ScreenDigest.apply(one, TOOLS).map { it.copy(cacheBreak = false) })
    }

    @Test fun offByDefaultAndOnlyChangesTheSentCopy() = runTest {
        assertFalse(SpeedFlags.OFF.screenDigest)
        // 开了摘要时平常留最近 2 份整屏:第 3 份之前的才换摘要
        val h = listOf(task) + observe("c1") + observe("c2") + observe("c3")
        suspend fun sent(flags: SpeedFlags): List<Message> {
            val model = FakeModel(answerReply("ok"))
            ModelCaller(model, toolDispatcher(FakeScreen()), null, flags, RetryPolicy.NONE, {}, { 0 }).apply { reset("") }.ask(h, emptyList(), step = 1)
            return model.requests.single()
        }
        assertEquals(h, sent(SpeedFlags.OFF))
        val on = sent(SpeedFlags(screenDigest = true))
        assertTrue(digested(results(on).getValue("c1")))
        assertEquals(results(h)["c2"], results(on)["c2"])
        assertEquals(results(h)["c3"], results(on)["c3"])
        assertTrue("\"tree\"" in results(h).getValue("c1"))
    }

    @Test fun flagRoundTrips() {
        assertEquals(SpeedFlags(screenDigest = true), SpeedFlags.parse("screenDigest"))
        assertEquals("screenDigest", SpeedFlags(screenDigest = true).describe())
        assertEquals(SpeedFlags(screenSlim = true), SpeedFlags.parse("screenSlim"))
        assertEquals("screenDigest,screenSlim", SpeedFlags(screenDigest = true, screenSlim = true).describe())
        assertFalse(SpeedFlags.OFF.screenSlim)
    }
}
