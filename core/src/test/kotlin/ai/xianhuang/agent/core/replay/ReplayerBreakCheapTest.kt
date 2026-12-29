package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2「断得便宜」:目标换着特征找(名字、资源名、相对位置)、页面停稳了还对不上不再干等、每步动作有上限;
 * 交还照旧带上做到第几步。
 */
class ReplayerBreakCheapTest {
    private class Rig(val r: Replayer, val sink: Events, val pauses: MutableList<Long>)

    private fun rig(s: ScreenPort, stepTimeoutMs: Long = Replayer.STEP_TIMEOUT_MS): Rig {
        val sink = Events()
        val pauses = mutableListOf<Long>()
        val d = toolDispatcher(s).also { it.captureTargets = true }
        val r = Replayer(d, ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), gate = {}, sink = sink,
            pause = { pauses += it }, stepTimeoutMs = stepTimeoutMs)
        return Rig(r, sink, pauses)
    }

    private fun replayed(sink: Events) = sink.all.filterIsInstance<RunEvent.Replay>()

    @Test fun targetFoundByNameWhenTheResourceIdChanged() = runTest {
        val s = Notes.screen()
        // App 小改版:「新建」的资源名换了,名字和位置没变
        s.pages["home"] = listOf(Notes.home[0], ui("@e2", "button", "新建", listOf(800, 900, 999, 999), rid = "n:id/add"), Notes.home[2])
        val g = rig(s)
        assertEquals(ReplayOutcome.Completed(3), g.r.run(RouteChoice(Notes.route(), listOf("今天天气不错"))))
        assertEquals(listOf("新建"), s.taps)
        assertTrue(replayed(g.sink)[1].detail, "found_by=name" in replayed(g.sink)[1].detail)
    }

    @Test fun targetFoundByResourceIdAndPlaceWhenTheNameChanged() = runTest {
        val s = Notes.screen()
        s.pages["home"] = listOf(Notes.home[0], ui("@e2", "button", "新增", listOf(810, 900, 999, 999), rid = "n:id/new"), Notes.home[2])
        s.links["home" to "新增"] = "editor"
        val g = rig(s)
        assertEquals(ReplayOutcome.Completed(3), g.r.run(RouteChoice(Notes.route(), listOf("今天天气不错"))))
        assertEquals(listOf("新增"), s.taps)
        assertTrue("found_by=resource" in replayed(g.sink)[1].detail)
    }

    @Test fun nothingIsGuessedWhenTheOtherFeaturesDoNotSettleIt() = runTest {
        // 资源名对上、但名字变了且离录制位置远:不认
        val far = Notes.screen().apply {
            pages["home"] = listOf(Notes.home[0], ui("@e2", "button", "新增", listOf(0, 0, 200, 100), rid = "n:id/new"), Notes.home[2])
        }
        assertTrue(rig(far).r.run(RouteChoice(Notes.route(), listOf("x"))) is ReplayOutcome.Diverged)
        assertTrue(far.taps.isEmpty())
        // 按名字挑的那一项(名字里有槽值):本次要的「工作」不在屏上,同资源名、同位置的「购物」不能顶上
        val s = Notes.screen().apply {
            pages["home"] = Notes.home + ui("@e6", "button", "购物", listOf(0, 200, 999, 260), rid = "n:id/folder")
        }
        val steps = Notes.steps.take(1) + RouteStep("phone_tap", "{}", Selector("button", "{1}", "n:id/folder", listOf(0, 200, 999, 260), 0, true), Notes.homeA, Notes.editorA)
        val route = Route("r2", "打开{1}文件夹", 1, listOf("com.notes"), emptyMap(), steps, lastUsedMs = 0)
        assertTrue(rig(s).r.run(RouteChoice(route, listOf("工作"))) is ReplayOutcome.Diverged)
        assertTrue(s.taps.isEmpty())
    }

    @Test fun aSettledWrongPageHandsBackAfterOneWait() = runTest {
        // App 打开后停在上次的页面(有内容、两次读到一模一样):不把几次开屏等待都等完
        val s = Notes.screen().apply {
            pages["orders"] = listOf(ui("@e1", "text", "我的订单", listOf(0, 0, 999, 60), clickable = false),
                ui("@e2", "button", "全部", listOf(0, 60, 300, 120)), ui("@e3", "button", "待收货", listOf(300, 60, 600, 120)))
            pagesAfterLaunch = "orders"
        }
        val g = rig(s)
        val out = g.r.run(RouteChoice(Notes.route(), listOf("x")))
        assertTrue(out is ReplayOutcome.Diverged); assertEquals(1, out.done)
        assertEquals(1, g.pauses.size)
        assertTrue(g.sink.all.any { it is RunEvent.State && it.name == "replay_page_settled" })
        // 交还那一步照样记一条对不上(上报的停在第几步、花了多久都按它算)
        val last = replayed(g.sink).last()
        assertEquals(2, last.step); assertTrue(!last.matched)
    }

    @Test fun aLoadingScreenStillGetsItsWaits() = runTest {
        // 开屏(字少)读到一样的也照旧等满:可能还在加载
        val s = Notes.screen().apply {
            pages["splash"] = listOf(ui("@e1", "text", "备忘录", listOf(0, 0, 999, 60), clickable = false))
            pagesAfterLaunch = "splash"
        }
        val g = rig(s)
        assertTrue(g.r.run(RouteChoice(Notes.route(), listOf("x"))) is ReplayOutcome.Diverged)
        assertEquals(Replayer.SETTLE_WAITS, g.pauses.size)
        assertTrue(g.sink.all.none { it is RunEvent.State && it.name == "replay_page_settled" })
    }

    @Test fun aStepThatTakesTooLongIsHandedBack() = runTest {
        val s = object : ScreenPort by Notes.screen() {
            val inner = Notes.screen()
            override suspend fun snapshot() = inner.snapshot()
            override suspend fun peek() = inner.peek()
            override suspend fun openApp(packageName: String, cold: Boolean) = inner.openApp(packageName, cold)
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { delay(60_000); return inner.tapRef(ref, snapshotId) }
        }
        val g = rig(s, stepTimeoutMs = 2_000)
        val out = g.r.run(RouteChoice(Notes.route(), listOf("x")))
        assertTrue("$out", out is ReplayOutcome.Diverged)
        out as ReplayOutcome.Diverged
        assertEquals(1, out.done)
        assertEquals(Replayer.STEP_TIMEOUT, out.error)
        // 这一下可能已经做了:交还时让模型先看屏
        assertTrue(out.executed)
    }
}
