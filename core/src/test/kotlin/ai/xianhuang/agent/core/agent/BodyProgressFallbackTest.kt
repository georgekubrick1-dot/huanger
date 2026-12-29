package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.BodyMessagePublisher
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行中正文进展的执行层兜底:模型发了不兜底;连着 8 步或 20 秒没发就把最近一步做成了的动作模型写的用意发成一条;
 * 不拼模板句(0.7.3.8 D5,R2-10);同一句不重发。
 */
class BodyProgressFallbackTest {
    private fun fallback(sink: MutableList<RunEvent>): Pair<BodyMessagePublisher, BodyProgressFallback> {
        val pub = BodyMessagePublisher("c", "r", clock = { 0L })
        val fb = BodyProgressFallback(pub, startedAt = 0L)
        pub.attach(object : RunSink { override fun event(e: RunEvent) { sink += e; fb.event(e) } })
        return pub to fb
    }
    private fun act(step: Int, target: String? = "com.example.shop", title: String? = null, failed: Boolean = false, code: String = "error", subject: String? = null) =
        RunEvent.Activity(step * 1000L, step, "act", "phone_tap", target, if (failed) code else "changed", title = title, failed = failed, subject = subject)
    /** 第 [step] 步:模型写了用意 [reason],动作做了。 */
    private fun BodyProgressFallback.did(step: Int, reason: String? = "打开开票申请页", failed: Boolean = false) {
        reason?.let { noteReason(step, it) }
        event(act(step, failed = failed))
    }

    /** 以前合成的是「进展：做了「点击 · 转转」。」一类动作级模板句;现在只说模型自己写的用意,没写就不说。 */
    @Test fun saysTheModelsOwnReasonNotATemplate() {
        val out = mutableListOf<RunEvent>()
        val (_, fb) = fallback(out)
        for (step in 1..8) { assertNull(fb.beforeStep(step, step * 1000L)); fb.did(step, reason = if (step == 8) "进入开票申请页填抬头" else null) }
        val msg = fb.beforeStep(9, 9000L)!!
        assertEquals("progress", msg.kind)
        assertEquals("进入开票申请页填抬头", msg.text)
        // 一整段都没写用意:不发模板句
        val (_, quiet) = fallback(mutableListOf())
        for (step in 1..8) { quiet.beforeStep(step, step * 1000L); quiet.did(step, reason = null) }
        assertNull(quiet.beforeStep(9, 100_000L))
    }

    /** 没做成的动作不说(以前说「界面上没找到要操作的地方，重新看看」这类内部口吻);说之前最近做成的那一步。 */
    @Test fun failedStepsAreNotNarrated() {
        val (_, fb) = fallback(mutableListOf())
        fb.did(1, reason = "打开转转我的订单")
        fb.did(2, reason = "点去结算", failed = true)
        assertEquals("打开转转我的订单", fb.beforeStep(9, 100_000L)!!.text)
        val (_, onlyFailed) = fallback(mutableListOf())
        onlyFailed.did(1, reason = "点去结算", failed = true)
        assertNull(onlyFailed.beforeStep(9, 100_000L))
    }

    @Test fun firesAfterEightQuietStepsFromTheLastAction() {
        val out = mutableListOf<RunEvent>()
        val (_, fb) = fallback(out)
        for (step in 1..8) {
            assertNull(fb.beforeStep(step, step * 1000L))
            fb.did(step, reason = "第 $step 步")
        }
        assertEquals("第 8 步", fb.beforeStep(9, 9000L)!!.text)
        // 下一步不再发;再连着 8 步才有下一条
        assertNull(fb.beforeStep(10, 10_000L))
    }

    // 一段话显示过、只是先不发成正文(见 FollowUpDraft):和发了一条进展一样重新数,这一步不补兜底句
    @Test fun textShownButNotYetPublishedCountsAsProgress() {
        val out = mutableListOf<RunEvent>()
        val (_, fb) = fallback(out)
        for (step in 1..8) {
            assertNull(fb.beforeStep(step, step * 1000L))
            fb.did(step)
        }
        fb.noteShown(8500L)
        assertNull(fb.beforeStep(9, 9000L))
        assertTrue(out.isEmpty())
    }

    /** R2-10:手机任务中段最长无新内容中位 34 秒;现在 20 秒没有正文就在下一步开始前说一句。 */
    @Test fun firesAfterTwentySecondsEvenWithFewSteps() {
        val out = mutableListOf<RunEvent>()
        val (_, fb) = fallback(out)
        fb.beforeStep(1, 0L)
        fb.noteReason(1, "看转转我的订单")
        fb.event(RunEvent.Activity(1000L, 1, "observe", "phone_observe", "com.example.shop", "completed", title = "我的订单"))
        assertNull(fb.beforeStep(2, 19_000L))
        assertEquals("看转转我的订单", fb.beforeStep(2, 21_000L)!!.text)
    }

    @Test fun modelMessageResetsTheCountAndNothingNewMeansNothingSaid() {
        val out = mutableListOf<RunEvent>()
        val (pub, fb) = fallback(out)
        for (step in 1..6) { fb.beforeStep(step, step * 1000L); fb.did(step, reason = "第 $step 步") }
        fb.beforeStep(7, 7000L)
        // 模型在第 7 步自己说了:从这里重新数
        pub.publish("progress", "找到了 11 月 3 日那笔订单。", eventKey = "model:7")
        fb.did(7, reason = "第 7 步")
        // 第 8~15 步又连着 8 步没说:第 16 步开始前才兜底
        for (step in 8..15) { assertNull(fb.beforeStep(step, step * 1000L)); fb.did(step, reason = "第 $step 步") }
        assertNotNull(fb.beforeStep(16, 16_000L))
        // 之后一直没有新动作:时间到了也不说空话
        assertNull(fb.beforeStep(17, 500_000L))
        assertEquals(listOf("progress", "progress"), out.filterIsInstance<RunEvent.BodyMessage>().map { it.kind })
    }

    @Test fun sameLineIsNotRepeated() {
        val out = mutableListOf<RunEvent>()
        val (_, fb) = fallback(out)
        fb.did(1, reason = "往下翻找订单"); assertNotNull(fb.beforeStep(9, 100_000L))
        fb.did(9, reason = "往下翻找订单"); assertNull(fb.beforeStep(17, 200_000L))
        fb.did(17, reason = "打开订单详情"); assertEquals("打开订单详情", fb.beforeStep(25, 300_000L)!!.text)
        val body = out.filterIsInstance<RunEvent.BodyMessage>()
        assertEquals(body.size, body.map { it.eventId }.toSet().size)
    }

    @Test fun loopPostsAFallbackWhenTheModelStaysSilentButNotWhenItSpeaks() = runTest {
        var n = 0
        fun tap(text: String = "") = ModelReply(listOfNotNull(Part.Text(text).takeIf { text.isNotEmpty() },
            Part.ToolCall("t${++n}", "phone_tap", """{"x":${100 + n * 7},"y":${200 + n * 11},"reason":"点第 $n 处"}""")), StopReason.ToolUse, null)
        suspend fun run(id: String, vararg replies: ModelReply): List<RunEvent.BodyMessage> {
            val events = mutableListOf<RunEvent>()
            val loop = AgentLoop(FakeModel(*replies, ai.xianhuang.agent.core.testing.answerReply("好了。")), toolDispatcher(FakeScreen()), "BASE",
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            loop.run(RunSpec(RunId(id), "点一点", "c"), RunInbox())
            return events.filterIsInstance<RunEvent.BodyMessage>()
        }
        // 模型 10 步都没写正文:第 9 步开始前兜底一条
        val silent = run("silent", *Array(10) { tap() })
        assertEquals(listOf("progress", "result"), silent.map { it.kind })
        assertTrue(silent.first().text, silent.first().text.startsWith("点第 "))
        // 模型每隔几步自己说了:不兜底
        val spoken = run("spoken", *Array(10) { i -> if (i % 4 == 0) tap("<body_message kind=\"progress\">第 ${i + 1} 步的结果。</body_message>") else tap() })
        assertTrue(spoken.none { it.text.startsWith("点第 ") })
        assertEquals(3, spoken.count { it.kind == "progress" })
    }
}
