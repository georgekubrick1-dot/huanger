package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.assist.AssistRoute
import ai.xianhuang.agent.core.assist.AssistSource
import ai.xianhuang.agent.core.assist.AssistStep
import ai.xianhuang.agent.core.assist.AssistTools
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** playwayAuto 开局照点只照 followable 的路书;关着的流导出的提示路书只给模型看(用户 2026-11-23 定)。 */
class AgentLoopRouteAutoTest {
    private fun route(followable: Boolean) = AssistRoute(
        id = "flow-x.read", template = "X里看看我今天走了多少步", packageName = "com.x",
        steps = listOf(AssistStep("launch")), followable = followable, cardId = "x.read",
    )

    private fun src(r: AssistRoute) = object : AssistSource {
        override fun routes() = listOf(r)
        override fun skeleton(packageName: String): String? = null
    }

    private suspend fun run(followable: Boolean): Pair<FakeScreen, List<String>> {
        val screen = FakeScreen()
        val used = mutableListOf<String>()
        val loop = AgentLoop(FakeModel(ai.xianhuang.agent.core.testing.answerReply("done")), toolDispatcher(screen), "BASE",
            flags = SpeedFlags(playwayHint = true, playwayAuto = true), assist = src(route(followable)))
        loop.events.subscribe(object : RunSink {
            override fun event(e: RunEvent) { if (e is RunEvent.State && e.name == AssistTools.USED) used += e.detail }
        })
        loop.run("X里看看我今天走了多少步")
        return screen to used
    }

    @Test fun followableRouteIsTappedAtKickoff() = runTest {
        val (screen, used) = run(true)
        assertTrue(screen.calls.toString(), screen.calls.any { it.startsWith("open com.x") })
        assertEquals(1, used.count { "how=auto" in it })
    }

    @Test fun hintOnlyRouteIsNotTappedAtKickoff() = runTest {
        val (screen, used) = run(false)
        assertTrue(screen.calls.toString(), screen.calls.none { it.startsWith("open com.x") })
        assertTrue(used.toString(), used.none { "how=auto" in it })
    }
}
