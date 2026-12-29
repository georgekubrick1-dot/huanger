package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.testing.fakeModel
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.testing.TOOLS
import ai.xianhuang.agent.core.assembly.toolDispatcher

class StructuredCompactionTest {
    private var seq = 0
    private val head = listOf(
        Message(Role.User, listOf(Part.Text("帮我查上海的天气")), Author.User),
        Message(Role.User, listOf(Part.Text(ContextBuilder.envelope(ContextKind.Memory, "记忆", "1. 喜欢摄氏度"))), Author.Huanger),
    )

    private fun round(name: String, args: String = "{}", result: String = """{"ok":true,"changed":true}""", said: String? = null): List<Message> {
        val id = "c${++seq}"
        return listOf(
            Message(Role.Assistant, listOfNotNull(said?.let { Part.Text(it) }, Part.ToolCall(id, name, args)), Author.Huanger),
            Message(Role.Tool, listOf(Part.ToolResult(id, result, isError = false)), Author.Huanger),
        )
    }

    private fun taps(n: Int) = (1..n).flatMap { round("phone_tap", """{"target":"按钮$it"}""") }
    private fun summaries(ms: List<Message>) = ms.mapNotNull { m -> m.plainText().takeIf { it.startsWith(ContextCompressor.HEADER) } }

    @Test fun fourSectionsFromResults() {
        val h = head +
            round("phone_launch_app", """{"package":"com.weather"}""", """{"ok":true,"currentApp":"com.weather"}""", said = "先打开天气 App") +
            round("web_navigate", """{"url":"https://wttr.in/"}""", """{"ok":true,"url":"https://wttr.in/Shanghai"}""") +
            round("phone_tap", """{"target":"刷新"}""", """{"ok":false,"error":"ref_expired"}""", said = "刷新一下再读") +
            taps(12)
        val s = summaries(ContextCompressor(TOOLS,structured = true).compress(h, contextTokens = 100).messages).single()
        assertEquals(
            listOf(
                ContextCompressor.HEADER,
                ContextCompressor.SUMMARY_REMINDER,
                "Goal: 帮我查上海的天气",
                "Confirmed facts:",
                "- apps visited: com.weather",
                "- pages opened: https://wttr.in/Shanghai",
                "Progress:",
                "- Step 1 phone_launch_app(com.weather) → applied",
                "- Step 2 web_navigate → applied",
                "- Step 3 phone_tap(刷新) → ref_expired",
            ) + (4..14).map { "- Step $it phone_tap(按钮${it - 3}) → unverified" } +
                // 模型在折掉的步骤里写下的说明照留(铺量 #38)
                listOf("Your notes from those steps:", "- 先打开天气 App", "- 刷新一下再读") +
                "Next: continue from the most recent steps kept below (last stated plan before folding: 刷新一下再读)",
            s.lines(),
        )
    }

    @Test fun oneSummaryAcrossPinnedRoundsAndPairsIntact() {
        val takeover = round("hand_to_user", """{"reason":"login"}""", """{"outcome":"complete","ok":true}""")
        val h = head + taps(3) + takeover + taps(2) + taps(12)
        val out = ContextCompressor(TOOLS,structured = true).compress(h, contextTokens = 100).messages
        // 一份摘要在第一段的位置;接管往返原样保留在后面
        assertEquals(1, summaries(out).size)
        assertTrue(out[2].plainText().startsWith(ContextCompressor.HEADER))
        assertEquals(takeover, out.subList(3, 5))
        val calls = out.flatMap { m -> m.parts.filterIsInstance<Part.ToolCall>().map { it.id } }
        val results = out.flatMap { m -> m.parts.filterIsInstance<Part.ToolResult>().map { it.callId } }
        assertEquals(calls, results)
    }

    @Test fun progressRollsOlderStepsIntoCounts() {
        val h = head + (1..20).flatMap { i ->
            if (i % 5 == 0) round("phone_tap", """{"target":"坏$i"}""", """{"ok":false,"error":"ref_expired"}""") else round("phone_tap", """{"target":"好$i"}""")
        } + taps(12)
        val s = summaries(ContextCompressor(TOOLS,structured = true).compress(h, contextTokens = 100).messages).single().lines()
        // 上下文很小,只留最近一次往返:折了 31 步,最近 15 步逐条,更早 16 步并成计数
        assertTrue(s.toString(), "- 16 earlier steps: unverified 13, ref_expired 3" in s)
        assertEquals(15, s.count { it.startsWith("- Step ") })
        assertTrue("- Step 17 phone_tap(好17) → unverified" in s && s.none { it.startsWith("- Step 16") })
    }

    @Test fun plainSummaryWhenOff() {
        val h = head + taps(15)
        val s = summaries(ContextCompressor(TOOLS).compress(h, contextTokens = 100).messages).single()
        assertTrue("Goal: " !in s && s.lines()[1] == ContextCompressor.SUMMARY_REMINDER && s.lines()[2].startsWith("Step 1"))
    }

    @Test fun calibratedEstimateDecidesWhenToCompact() {
        val h = head + taps(20)
        val context = windowFor(uncalibrated(h))
        val c = ContextCompressor(TOOLS)
        assertEquals(h, c.compress(h, context).messages)
        // 服务商报的比粗估多一倍:同样的历史按校准后的估算已越过触发点,压缩一次
        c.calibrate(1000, 2000)
        assertTrue(c.compress(h, context).foldedSteps > 0)
    }

    @Test fun compactionIsStickyForTheTask() {
        val all = head + taps(20)
        val context = windowFor(uncalibrated(all))
        val c = ContextCompressor(TOOLS)
        assertTrue(c.compress(all, context, fixedOverhead = 100).foldedSteps > 0)
        // 回到触发点以下仍接着用压缩的结果;新的实例(新任务)从原样起
        assertTrue(c.compress(all, context).foldedSteps > 0)
        assertEquals(0, ContextCompressor(TOOLS).compress(all, context).foldedSteps)
        c.forget()
        assertEquals(0, c.compress(all, context).foldedSteps)
    }

    @Test fun userTextInFoldedRoundsIsKept() {
        val said = Message(Role.User, listOf(Part.Text("顺便把亮度也调低"), Part.Image("PPPP")), Author.User)
        val h = head + round("phone_tap", """{"target":"设置"}""") + said + taps(14)
        for (structured in listOf(false, true)) {
            val out = ContextCompressor(TOOLS,structured = structured).compress(h, contextTokens = 100).messages
            assertTrue(summaries(out).isNotEmpty() && said in out)
        }
    }

    @Test fun summaryStaysBounded() {
        val long = "x".repeat(5000)
        val h = head + (1..200).flatMap { i ->
            round("tool_$i$long", """{"target":"$long"}""", """{"ok":false,"error":"$long$i","url":"https://e.com/$i$long","currentApp":"app$i"}""", said = long)
        } + taps(12)
        val s = summaries(ContextCompressor(TOOLS,structured = true).compress(h, contextTokens = 100).messages).single()
        assertTrue("${s.length}", s.length < 4000)
        assertTrue(long !in s)
        val plain = summaries(ContextCompressor(TOOLS).compress(h, contextTokens = 100).messages).single()
        assertTrue(plain.lines().drop(2).all { it.length < 120 })
    }

    @Test fun loopUsesStructuredSummaryWhenFlagOn() = runTest {
        val m = fakeModel("main", contextTokens = 100) {
            for (i in 1..14) call("wait", "seconds" to 1 + i / 100.0)
            answer("等完了")
        }
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", flags = SpeedFlags(structuredCompaction = true)).run("等一会儿")
        val s = summaries(m.requests.last().messages).single()
        assertTrue(s, "Goal: 等一会儿" in s && "Progress:" in s && "Next: " in s)
    }

    @Test fun calibratedRatioIsSmoothedAndBounded() {
        assertEquals(2.0, TokenEstimate.calibrated(null, 1000, 2000), 1e-9)
        assertEquals(1.0 * 0.7 + 2.0 * 0.3, TokenEstimate.calibrated(1.0, 1000, 2000), 1e-9)
        assertEquals(TokenEstimate.MAX_SCALE, TokenEstimate.calibrated(null, 10, 10_000), 1e-9)
        assertEquals(TokenEstimate.MIN_SCALE, TokenEstimate.calibrated(null, 10_000, 10), 1e-9)
        assertEquals(1.3, TokenEstimate.calibrated(1.3, 0, 500), 1e-9)
    }

    @Test fun doneWritesKeepValuesAndReadBackAcrossCompaction() {
        // 0.6.8 评测 alarm-workday:保存、回读之后被压缩,模型以为没存上又建了一条
        val h = head +
            round("phone_type_text", """{"ref":"@e66","snapshotId":"p3","text":"晨跑闹钟"}""", """{"ok":true,"typed":4}""") +
            round("phone_set_wheel", """{"ref":"@e51","snapshotId":"p4","value":"6"}""", """{"ok":true,"value":"6"}""") +
            round("phone_tap", """{"ref":"@e49","snapshotId":"p5","reason":"保存闹钟"}""", """{"ok":true,"changed":true}""") +
            round("phone_observe", "{}", """{"ok":true,"snapshotId":"p6","elements":[{"ref":"@e1","name":"06:40 晨跑闹钟 周一至周五"}]}""") +
            round("phone_set_alarm", """{"hour":7,"minute":15,"label":"午睡提醒"}""", """{"ok":true,"handledBy":"com.clock"}""") +
            taps(12)
        val s = summaries(ContextCompressor(TOOLS, structured = true).compress(h, contextTokens = 100).messages).single()
        assertTrue(s, "Done writes (already happened; key values):" in s)
        assertTrue(s, "- Step 3 phone_tap(保存闹钟) with 「晨跑闹钟」, 「6」 → applied; read back at step 4" in s)
        assertTrue(s, "- Step 5 phone_set_alarm with 「午睡提醒」, 「07:15」 → applied; not read back yet" in s)
        // 压缩后的第一步:先读回,已有的不再建,旧编号作废
        // F5 B7:原句「do not create it again … read the screen before tapping」改成事实句
        assertTrue(s, "needs no second copy" in s && "the screen has the current ones" in s && "do not create it again" !in s)
        // 打开新建页、选重复不是写入
        assertTrue(s, "phone_tap(按钮" !in s.substringAfter("Done writes"))
    }

    @Test fun noWritesNoRule() {
        val s = summaries(ContextCompressor(TOOLS, structured = true).compress(head + taps(15), contextTokens = 100).messages).single()
        assertTrue(s, "Done writes" !in s && "do not create it again" !in s)
    }
}
