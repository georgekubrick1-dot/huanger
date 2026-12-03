package ai.xianhuang.agent.core.agent

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentGateTest {
    @Test fun classifierSeesCurrentMessageAndRecentContextWithoutTools() = runTest {
        val judge = FakeModel(ai.xianhuang.agent.core.testing.answerReply("DISCUSS"))
        val decision = IntentGate(judge).assess("以后可以帮我同步发布，对吧？",
            listOf(Turn("打开两个 App 看看", "看过了", "succeeded")))
        assertEquals(IntentGate.Intent.Discuss, decision)
        assertTrue(judge.offeredTools.single().isEmpty())
        val input = judge.requests.single().single().parts.single() as ai.xianhuang.agent.core.model.Part.Text
        assertTrue(input.text.contains("The user's current message:\n以后可以帮我同步发布，对吧？"))
        // 上一轮的对话在当前的这句话之前
        assertTrue(input.text, "打开两个 App 看看" in input.text)
        assertTrue(input.text, input.text.indexOf("打开两个 App 看看") < input.text.indexOf("The user's current message:"))
    }

    @Test fun onlyKnownIntentLabelsAreAccepted() {
        assertEquals(IntentGate.Intent.Read, IntentGate.parse(" READ "))
        assertEquals(IntentGate.Intent.Act, IntentGate.parse("ACT"))
        assertNull(IntentGate.parse("maybe"))
    }

    @Test fun fallsBackToMainModelWhenLightJudgeFails() = runTest {
        val light = FakeModel(IllegalStateException("unavailable"))
        val main = FakeModel(ai.xianhuang.agent.core.testing.answerReply("READ"))
        assertEquals(IntentGate.Intent.Read, IntentGate(light, main).assess("查一下订单", emptyList()))
        assertTrue(light.offeredTools.single().isEmpty())
        assertTrue(main.offeredTools.single().isEmpty())
    }

    @Test fun slowJudgeTimesOutWithoutSerialFallback() = runTest {
        val slow = object : ai.xianhuang.agent.core.model.ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ai.xianhuang.agent.core.model.ModelReply {
                kotlinx.coroutines.delay(60_000); error("unreachable")
            }
        }
        val main = FakeModel(ai.xianhuang.agent.core.testing.answerReply("READ"))
        val start = testScheduler.currentTime
        assertNull(IntentGate(slow, main).assess("查一下订单", emptyList()))
        assertEquals(IntentGate.TIMEOUT_MS, testScheduler.currentTime - start)
        assertTrue(main.requests.isEmpty())
    }

    @Test fun imperativeWordsOverrideDiscuss() {
        // 8b93 第 9、10 轮原话
        for (w in listOf("去更多设置里试试能不能删", "删除无非这几种方式：长按、三个点、更多设置等，都试一下就可以找到了，去调时间能删掉闹钟吗？",
            "帮我把刚才那个闹钟删掉", "删掉多余的闹钟", "你去长按试试"))
            org.junit.Assert.assertTrue(w, IntentGate.imperative(w))
        for (w in listOf("为什么删除要确认3次", "你为什么不去试一下长按", "闹钟一般怎么删", "1小时40分为什么只加了40分"))
            org.junit.Assert.assertFalse(w, IntentGate.imperative(w))
    }
}
