package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.RouteMatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P8:开场回放里出了任何意外都不连累任务,按对不上交还模型、带上已做到第几步。 */
class RouteReplayGuardTest {
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val pick = """{"route": 1, "slots": ["今天天气不错"]}"""

    @Test fun exceptionInTheMiddleOfReplayHandsBackWithProgress() = runBlocking {
        val screen = Notes.screen()
        val d = toolDispatcher(screen).also { it.captureTargets = true }
        val sink = Events()
        val store = MemRoutes(Notes.route())
        var gates = 0
        // 第二步前的关卡抛了一个谁都没接住的异常
        val gate: suspend () -> Unit = { if (++gates == 2) throw IllegalStateException("boom") }
        val replay = RouteReplay(RouteMatcher(FakeModel(text(pick)), store, null), d, gate, {}, sink::event, { 0L })
        val history = mutableListOf<Message>()
        val executor = ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink))
        replay.run("在备忘录里写今天天气不错", history, executor, ContextBuilder(), StepTrack())
        val said = history.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(said, said.contains("1 of 3 steps were run automatically"))
        assertTrue(said, said.contains("Step 2 was run"))
        assertTrue(said, said.contains("replay_error"))
        assertTrue(sink.all.any { it is RunEvent.State && it.name == RouteReplay.ERROR_EVENT })
        assertEquals(1, store.m["r1"]!!.consecutiveMisses)
    }

    @Test fun exceptionOutsideTheReplayerIsSwallowed() = runBlocking {
        val screen = Notes.screen()
        val d = toolDispatcher(screen)
        val sink = Events()
        val broken = object : ai.xianhuang.agent.core.replay.RouteStore by MemRoutes(Notes.route()) {
            override fun all(): List<ai.xianhuang.agent.core.replay.Route> = throw IllegalStateException("store broken")
        }
        val replay = RouteReplay(RouteMatcher(FakeModel(text(pick)), broken, null), d, {}, {}, sink::event, { 0L })
        val executor = ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink))
        // 找路线时抛了:不回放,任务照常交给模型
        assertEquals(null, replay.run("在备忘录里写今天天气不错", mutableListOf(), executor, ContextBuilder(), StepTrack()))
    }
}
