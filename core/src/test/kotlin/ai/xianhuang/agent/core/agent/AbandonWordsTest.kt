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

    // 0.7.3.5 小米 P6:卡上的回答(选中的选项或「其他」里写的)多认「先 / 暂时 / 这次」开头和「不买了」这种光一个动作的
    @Test fun cardAnswersAlsoAllowLeadWordsAndBareStops() {
        for (s in listOf("算了，先不查了", "算了,先不查了。", "算了，先不买了", "这次不用了", "暂时不需要了", "先算了吧", "那就先算了",
            "不用了，不买了", "取消吧，不想换了", "算了，这次先不订了"))
            assertTrue(s, AbandonWords.dropsOnCard(s))
        // 卡外的判定(开局整句放弃、问时间时说不要了)不变:这些照旧不认
        for (s in listOf("算了，先不查了", "算了，先不买了", "这次不用了", "不用了，不买了"))
            assertFalse(s, AbandonWords.abandons(s))
    }

    @Test fun cardAnswersCarryingANewRequestAreNotDrops() {
        for (s in listOf(
            "算了，换一家", "不装了，用浏览器查", "不要这个，换一个", "别买贵的", "算了，别买贵的", "不用了，不买贵的了", "算了，改成明天",
            "先不查了", "不买了", "先用浏览器查", "这次选第二个", "去应用商店安装美团", "不用了，帮我改成明天下午三点提醒", "继续", "", "好",
        )) assertFalse(s, AbandonWords.dropsOnCard(s))
    }

    @Test fun whateverAbandonsAlsoDropsOnCard() {
        for (s in listOf("不用了，放弃这件事，也别定闹钟", "不定了，取消，这件事放弃", "放弃，结束这个任务",
            "不用了", "算了吧", "取消", "结束", "放弃", "不做了", "停下吧", "那就算了", "好的，不用了", "不需要了。"))
            assertTrue(s, AbandonWords.abandons(s) && AbandonWords.dropsOnCard(s))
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

    // 0.7.2.12 c-money(修法B):魅族 0.7.2.1 回归问题 3 回放。卡上答「不定了，取消，这件事放弃」:只作废这张卡,
    // 原话带提示交模型,由模型收尾;客户端不再自己结束任务。模型收尾后不得再出卡(原来连交 3 张)
    @Test fun meizuReplayVoidsOnlyThisCardAndTheModelEnds() = kotlinx.coroutines.runBlocking { val scope = this;
        val main = FakeModel(
            call("ask_user", """{"prompt":"闹钟具体设在几点几分？","options":["7:00","7:30"]}"""),
            ai.xianhuang.agent.core.testing.answerReply("好，闹钟这件事先不做了，已经停下。"),
            repeatLast = true,
        )
        val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        val sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } }
        val loop = AgentLoop(main, ai.xianhuang.agent.core.assembly.toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen()), "BASE", sink = sink)
        val run = scope.async { loop.run("帮我把喝水提醒改成闹钟") }
        kotlinx.coroutines.withTimeout(10_000) { while (loop.state.value !is TaskState.WaitingInput) kotlinx.coroutines.delay(10) }
        assertTrue(loop.answerInput("不定了，取消，这件事放弃"))
        val end = kotlinx.coroutines.withTimeout(10_000) { run.await() }
        val states0 = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>().map { it.name + ":" + it.detail }
        assertTrue("$end $states0", end is TaskState.Succeeded && "已经停下" in end.answer)
        val states = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>()
        org.junit.Assert.assertEquals(1, states.count { it.name == "waiting_input" })
        assertTrue(states.any { it.name == "abandon_words_hint" && it.detail == "card" })
        assertFalse(states.any { it.name == "user_abandoned" })
        // 原话和提示都交到了模型手里
        val second = main.requests[1].flatMap { it.parts }.joinToString { it.toString() }
        assertTrue("不定了，取消，这件事放弃" in second && "This card is void" in second)
    }

    // 反例:卡上答的是新要求(不是放弃),不加提示,照常交模型
    @Test fun newRequestOnCardGetsNoAbandonHint() = kotlinx.coroutines.runBlocking { val scope = this;
        val main = FakeModel(
            call("ask_user", """{"prompt":"闹钟具体设在几点几分？","options":["7:00","7:30"]}"""),
            ai.xianhuang.agent.core.testing.answerReply("好的，改成明天下午三点提醒。"),
        )
        val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        val sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } }
        val loop = AgentLoop(main, ai.xianhuang.agent.core.assembly.toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen()), "BASE", sink = sink)
        val run = scope.async { loop.run("帮我把喝水提醒改成闹钟") }
        kotlinx.coroutines.withTimeout(10_000) { while (loop.state.value !is TaskState.WaitingInput) kotlinx.coroutines.delay(10) }
        assertTrue(loop.answerInput("不用了，帮我改成明天下午三点提醒"))
        kotlinx.coroutines.withTimeout(10_000) { run.await() }
        assertFalse(events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>().any { it.name == "abandon_words_hint" })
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
