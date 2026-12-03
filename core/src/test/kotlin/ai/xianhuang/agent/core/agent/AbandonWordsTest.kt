package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.async

class AbandonWordsTest {
    @Test fun theThreeCardAnswersFromTheMeizuRegressionAllAbandon() {
        // 0.7.2.1 魅族回归问题 3:这三句各弹了一张新卡
        assertTrue(AbandonWords.abandons("不用了，放弃这件事，也别定闹钟"))
        assertTrue(AbandonWords.abandons("不定了，取消，这件事放弃"))
        assertTrue(AbandonWords.abandons("放弃，结束这个任务"))
    }

    @Test fun shortDropWords() {
        for (s in listOf("不用了", "算了吧", "取消", "结束", "放弃", "不做了", "停下吧", "那就算了", "好的，不用了", "不需要了。"))
            assertTrue(s, AbandonWords.abandons(s))
    }

    @Test fun newRequestsAndOtherAnswersAreNotAbandon() {
        for (s in listOf(
            "取消那个订单", "结束会员自动续费", "9点", "改成10点", "不要这个，换一个", "别买贵的", "继续",
            "从断点继续", "不用了，帮我改成明天下午三点提醒", "", "好", "不",
        )) assertFalse(s, AbandonWords.abandons(s))
    }

    @Test fun openingOnlyAfterAnUnfinishedTurn() {
        assertTrue(AbandonWords.afterUnfinished("failed"))
        assertTrue(AbandonWords.afterUnfinished("cancelled"))
        assertFalse(AbandonWords.afterUnfinished("succeeded"))
        assertFalse(AbandonWords.afterUnfinished(null))
    }

    @Test fun anAbandonedAlarmNeedsNoTimeQuestion() {
        assertFalse(AlarmTimeContract.needsAnswer("不用了，放弃这件事，也别定闹钟"))
    }
}

class AbandonCardLoopTest {
    private fun call(name: String, args: String) =
        ai.xianhuang.agent.core.model.ModelReply(listOf(ai.xianhuang.agent.core.model.Part.ToolCall("c-$name", name, args)),
            ai.xianhuang.agent.core.model.StopReason.ToolUse, null)

    @Test fun otherAnswerThatDropsTheTaskEndsAtOnce() = kotlinx.coroutines.runBlocking { val scope = this;
        val main = FakeModel(
            call("ask_user", """{"prompt":"闹钟具体设在几点几分？","options":["7:00","7:30"]}"""),
            call("ask_user", """{"prompt":"还要继续吗？","options":["继续","停下"]}"""),
            repeatLast = true,
        )
        val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        val sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } }
        val loop = AgentLoop(main, ai.xianhuang.agent.core.assembly.toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen()), "BASE", sink = sink)
        val run = scope.async { loop.run("帮我把喝水提醒改成闹钟") }
        kotlinx.coroutines.withTimeout(10_000) { while (loop.state.value !is TaskState.WaitingInput) kotlinx.coroutines.delay(10) }
        assertTrue(loop.answerInput("不定了，取消，这件事放弃"))
        val end = kotlinx.coroutines.withTimeout(10_000) { run.await() }
        assertTrue("$end", end is TaskState.Succeeded)
        // 只弹了这一张卡,没有再问
        org.junit.Assert.assertEquals(1, events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>().count { it.name == "waiting_input" })
        assertTrue(events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>().any { it.name == "user_abandoned" })
    }

    @Test fun pickingAnOptionStillContinues() = kotlinx.coroutines.runBlocking { val scope = this;
        val main = FakeModel(
            call("ask_user", """{"prompt":"还要继续吗？","options":["继续","算了"]}"""),
            ai.xianhuang.agent.core.testing.answerReply("好的，已经停下。"),
            repeatLast = true,
        )
        val loop = AgentLoop(main, ai.xianhuang.agent.core.assembly.toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen()), "BASE")
        val run = scope.async { loop.run("查一下明天天气") }
        kotlinx.coroutines.withTimeout(10_000) { while (loop.state.value !is TaskState.WaitingInput) kotlinx.coroutines.delay(10) }
        loop.answerInput("算了")
        val end = kotlinx.coroutines.withTimeout(10_000) { run.await() }
        // 「算了」是卡上的一个选项:照常交给模型
        assertTrue("$end", end is TaskState.Succeeded && "已经停下" in end.answer)
    }
}
