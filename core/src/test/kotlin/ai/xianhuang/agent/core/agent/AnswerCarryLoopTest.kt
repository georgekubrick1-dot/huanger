package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.testing.Screen
import ai.xianhuang.agent.core.testing.ScriptedScreen
import ai.xianhuang.agent.core.testing.button
import ai.xianhuang.agent.core.testing.fakeModel
import ai.xianhuang.agent.core.testing.field
import ai.xianhuang.agent.core.testing.label
import ai.xianhuang.agent.core.verify.Verifier
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * 0.7.3.3 对话 4e377dfc 的形状:完整回答被写操作对账退回,模型看过屏后只回了一句「确认了一下……还在」,
 * 交出的结果只剩这一句。留着的完整回答要和这一句一起交出;要求整段改写的退回不把旧回答接回来。
 */
class AnswerCarryLoopTest {
    @After fun resetRules() { Rules.overrides = { emptyMap() } }

    private val full = "已经给张三发了「明天见」。\n\n聊天里能看到这条消息，旁边显示「已发送」；" +
        "另外他上一条说周五下午三点在公司楼下等你，你要改时间的话我可以再帮你发一条。"
    private val short = "我确认了一下，聊天里「明天见」还在。"

    private fun screen() = ScriptedScreen(listOf(
        Screen(CHAT, listOf(label("@e1", "张三", 40), field("@e2", "发消息"), button("@e3", "+", 950))),
        Screen(CHAT, listOf(label("@e1", "张三", 40), field("@e2", "明天见", hint = false), button("@e3", "发送", 950))),
        Screen(CHAT, listOf(label("@e1", "张三", 40), label("@e4", "明天见", 600), label("@e5", "已发送", 640), field("@e2", "发消息"))),
    ))

    private fun loop(main: ai.xianhuang.agent.core.testing.FakeChatModel, s: ScriptedScreen) = AgentLoop(
        main, toolDispatcher(s), SystemPrompt.identity(), 20,
        verifier = Verifier(fakeModel("checker") { verdict("pass", "聊天里显示已发送", "给张三发明天见" to "已发送") }, null),
        clock = { CLOCK }, zone = ZoneOffset.UTC,
    )

    @Test fun shortReplyAfterWriteCheckKeepsTheFullAnswer() = runTest {
        // 剧本时钟冻住:发送后的读屏永远不过账本稳定期,交回答时对账一定退回一次
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.On, EffectSwitches.HANDBACK to Tier.Shadow) }
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_type_text", "text" to "明天见", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s1")
            answer(full)
            call("phone_observe")
            answer(short)
        }
        val end = loop(main, screen()).run("给张三发明天见")
        end as TaskState.Succeeded
        assertTrue(end.answer, end.answer.startsWith(full))
        assertTrue(end.answer, short in end.answer)
        // 第二次回答是看完屏后交的:退回提醒在它之前
        assertTrue(main.requests.last().messages.any { m -> m.parts.any { it.toString().contains("have not been read back") } })
    }

    @Test fun fullRestatementAfterWriteCheckIsUsedAlone() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.On, EffectSwitches.HANDBACK to Tier.Shadow) }
        val restated = "我确认了一下：已经给张三发了「明天见」，聊天里能看到这条消息并显示「已发送」；" +
            "他上一条说周五下午三点在公司楼下等你，要改时间的话我可以再帮你发一条。"
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_type_text", "text" to "明天见", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s1")
            answer(full)
            call("phone_observe")
            answer(restated)
        }
        val end = loop(main, screen()).run("给张三发明天见")
        end as TaskState.Succeeded
        assertTrue(end.answer, end.answer.startsWith(restated))
        assertFalse(end.answer, "旁边显示" in end.answer)
    }

    @Test fun answerWithoutBounceIsUnchanged() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.Off) }
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_type_text", "text" to "明天见", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s1")
            answer(full)
        }
        val end = loop(main, screen()).run("给张三发明天见")
        end as TaskState.Succeeded
        assertEquals(full, end.answer)
    }

    companion object {
        const val CLOCK = 1_761_300_000_000L
        const val CHAT = "com.chat"
    }
}
