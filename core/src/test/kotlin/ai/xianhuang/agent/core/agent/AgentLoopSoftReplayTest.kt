package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.FakeDecisionModel
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.PagedScreen
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.replay.SoftReplay
import ai.xianhuang.agent.core.replay.ui
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 软回放接在经验回放后面:启用档执行并把做过的步骤交代给主模型,影子档只比对、不执行。 */
class AgentLoopSoftReplayTest {
    private val goal = "在备忘录里写今天天气不错"
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private fun popup(vararg extra: ai.xianhuang.agent.core.uistate.UiElement) = Notes.screen().apply {
        pages["popup"] = listOf(
            ui("@e51", "text", "新用户专享", listOf(100, 300, 900, 360), clickable = false),
            ui("@e52", "button", "关闭", listOf(850, 250, 950, 300)),
        ) + extra
        links["popup" to "关闭"] = "home"
        pagesAfterLaunch = "popup"
    }

    private class Run(val sink: Events, val main: FakeModel, val screen: PagedScreen)

    private fun run(screen: PagedScreen, fake: FakeDecisionModel, mode: DecisionMode, main: FakeModel = FakeModel(text("写好了")), soft: Boolean = true): Run {
        val sink = Events()
        runBlocking {
            AgentLoop(main, toolDispatcher(screen), "BASE", sink = sink, flags = SpeedFlags(replay = true),
                routes = RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["今天天气不错"]}""")), MemRoutes(Notes.route()), null),
                decisionModel = fake, decisionPolicy = DecisionPolicy.of(mode).copy(softReplay = soft)).run(goal)
        }
        return Run(sink, main, screen)
    }

    private fun firstPrompt(r: Run) = r.main.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }

    @Test fun onModeClosesPopupFinishesRouteAndTellsTheModel() {
        val r = run(popup(), FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.95)), DecisionMode.On)
        assertEquals(listOf("关闭", "新建"), r.screen.taps)
        val msg = firstPrompt(r)
        assertTrue(msg, "were then chosen automatically" in msg && "「关闭」" in msg)
        assertTrue(msg, "All steps of the earlier way of doing this were run" in msg)
    }

    @Test fun onModeBlockerScreenHandsBackWithoutAsking() {
        val fake = FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.99))
        val r = run(popup(ui("@e59", "text", "请输入验证码", listOf(100, 400, 900, 460), clickable = false)), fake, DecisionMode.On)
        // 选路线(route_match)也会问决策模型;软回放这一屏不能问
        assertTrue(fake.calls.none { it.role == SoftReplay.ROLE })
        assertTrue(r.screen.taps.isEmpty())
        assertTrue(r.sink.all.filterIsInstance<RunEvent.State>().any { it.name == "soft_replay_handback" && SoftReplay.BLOCKED in it.detail })
    }

    @Test fun shadowModeComparesWithTheMainModelAndDoesNotAct() {
        val fake = FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.99))
        val main = FakeModel(ModelReply(listOf(Part.ToolCall("m1", "phone_back", "{}")), StopReason.ToolUse, null), text("写好了"))
        val r = run(popup(), fake, DecisionMode.Shadow, main)
        // 决策模型没点任何东西
        assertTrue(r.screen.taps.isEmpty())
        val d = r.sink.all.filterIsInstance<RunEvent.Decision>().single { it.role == SoftReplay.ROLE }
        assertEquals("soft_replay", d.role)
        assertEquals("back", d.llmChoice)
        assertEquals(false, d.agrees)
        assertFalse(d.adopted)
    }

    @Test fun softReplayOffByDefaultHandsBackWithoutAskingOrTapping() {
        assertFalse(DecisionPolicy.of(DecisionMode.On).softReplay)
        for (mode in listOf(DecisionMode.On, DecisionMode.Shadow)) {
            val fake = FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.99))
            val r = run(popup(), fake, mode, soft = false)
            assertTrue(fake.calls.none { it.role == SoftReplay.ROLE })
            assertTrue(r.screen.taps.isEmpty())
            assertTrue(r.sink.all.filterIsInstance<RunEvent.Decision>().none { it.role == SoftReplay.ROLE })
        }
    }
}
