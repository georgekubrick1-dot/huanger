package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.order.PriceCompareResult
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.ride.RideCardPort
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 比价任务比完价没出比价卡:收下回答前提醒一次去出卡(0.7.0.3 比价卡按钮修复,照订单结果卡兜底)。 */
class CompareCardNudgeTest {
    private class Port : RideCardPort {
        val batches = mutableListOf<BizCardBatch>()
        override fun runId() = "turn-compare-1"
        override fun saveMap(png: ByteArray) = "/imgs/1.png"
        override fun publish(batch: BizCardBatch) { batches += batch }
    }

    private val task = "帮我在淘宝和闲鱼比比维达抽纸的价格"
    private val compared = "淘宝旗舰店 ¥29.9，闲鱼 ¥25，闲鱼更便宜但无发票。"
    private var seq = 0
    private fun card() = ModelReply(listOf(Part.ToolCall("c${++seq}", PriceCompareResult.TOOL,
        """{"product":"维达抽纸","rows":[{"platform":"闲鱼","price":"¥25"},{"platform":"淘宝","price":"¥29.9"}]}""")), StopReason.ToolUse, null)

    private class Run(val events: List<RunEvent.State>, val requests: Int, val port: Port, val end: TaskState)

    private suspend fun run(words: String, vararg replies: ModelReply): Run {
        val events = mutableListOf<RunEvent.State>()
        val port = Port()
        val model = ai.xianhuang.agent.core.agent.FakeModel(*replies)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), conversationId = "c1", runSpec = RunSpec(RunId("p"), words, "c1"), rideCards = port),
            "BASE", sink = object : RunSink { override fun event(e: RunEvent) { if (e is RunEvent.State) events += e } })
        val end = loop.run(words)
        return Run(events, model.requests.size, port, end)
    }

    private fun Run.nudges() = events.count { it.name == "compare_card_nudge" }

    @Test fun comparedWithoutCardIsNudgedOnceThenCardShown() = runTest {
        // 出卡后只回了一句:被退回的比价回答留着,和这一句一起交出(见 AnswerCarry),合起来照常过回答核对——
        // 剧本里价格没读到过,核对退回一次,改好的那份照交
        val fixed = "闲鱼更便宜，价格以卡片里为准。"
        val r = run(task, answerReply(compared), card(), answerReply("闲鱼更便宜。"), answerReply(fixed))
        assertEquals(1, r.nudges())
        assertEquals(1, r.port.batches.size)
        assertEquals(4, r.requests)
        assertEquals(fixed, (r.end as TaskState.Succeeded).answer)
    }

    @Test fun nudgedOnlyOnceEvenIfStillNoCard() = runTest {
        val r = run(task, answerReply(compared), answerReply(compared))
        assertEquals(1, r.nudges())
        assertEquals(2, r.requests)
        assertTrue(r.port.batches.isEmpty())
    }

    @Test fun cardAlreadyShownNoNudge() = runTest {
        // 第二次回答前可能还有别的收尾核对(回答里的数字核对),这里只看没有比价卡提醒
        val r = run(task, card(), answerReply(compared), answerReply(compared))
        assertEquals(0, r.nudges())
        assertEquals(1, r.port.batches.size)
    }

    @Test fun notComparedNoNudge() = runTest {
        val r = run(task, answerReply("淘宝和闲鱼都没找到这款维达抽纸，没能比价。"))
        assertEquals(0, r.nudges())
        assertEquals(1, r.requests)
    }

    @Test fun notCompareTaskNoNudge() = runTest {
        val r = run("淘宝和闲鱼最近有什么活动", answerReply(compared))
        assertEquals(0, r.nudges())
        assertEquals(1, r.requests)
    }

    private fun endNotDone(msg: String) = ModelReply(listOf(Part.ToolCall("n${++seq}", "end_not_done",
        kotlinx.serialization.json.buildJsonObject { put("message", kotlinx.serialization.json.JsonPrimitive(msg)) }.toString())), StopReason.ToolUse, null)

    /** 0727 cmpcard:比价卡已出、模型又 end_not_done(某一步被拦):用户已拿到比价结果,不记失败。 */
    @Test fun cardShownThenEndNotDoneSettlesAsSucceeded() = runTest {
        val r = run(task, card(), endNotDone("淘宝点领券购买被拦下，没有加购。"))
        assertEquals(1, r.port.batches.size)
        assertTrue("got ${r.end}", r.end is TaskState.Succeeded)
        assertEquals(1, r.events.count { it.name == "compare_card_settled" })
    }

    /** 1a70953a 那条路:比完价没出卡就 end_not_done,先提醒出卡,出了卡再收尾也不算失败。 */
    @Test fun endNotDoneBeforeCardIsNudgedThenCardThenSettled() = runTest {
        val r = run(task, endNotDone(compared), card(), endNotDone(compared))
        assertEquals(1, r.nudges())
        assertEquals(1, r.port.batches.size)
        assertTrue("got ${r.end}", r.end is TaskState.Succeeded)
    }

    /** 没出卡、真没比成:照旧是没办成。 */
    @Test fun endNotDoneWithoutPricesStaysFailed() = runTest {
        val r = run(task, endNotDone("淘宝和闲鱼都要登录，没能比价。"))
        assertTrue("got ${r.end}", r.end is TaskState.Failed)
        assertEquals(0, r.nudges())
    }
}
