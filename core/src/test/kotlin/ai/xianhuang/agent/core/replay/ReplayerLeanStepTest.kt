package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.8 β P2:回放第 1 步打开 App 常撞 8 秒步上限(0.7.3.7 R2 问题 4,6 次真回放 3 次),交还时 App 其实已开在首页。
 * 两处:回放的一步不再做给模型看的收尾(动作后等界面停稳再附读屏、认字、截图,见 LeanStep);
 * 做到上限还没做完时,屏上已是这一步要到的地方(打开 App 看前台,别的步看动作后那一页)就接着走,不是才交还。
 * 时间都是虚拟时间(runTest)。
 */
class ReplayerLeanStepTest {
    /** 端口慢的那几样:打开到前台要 [openMs],界面一直不停(等稳定等满时限),认字一次 [ocrMs],截图记次数。 */
    private class Slow(val openMs: Long = 0, val ocrMs: Long = 3_000, val afterOpenMs: Long = 0, val tapAfterMs: Long = 0) {
        val s = Notes.screen()
        var ocr = 0
        var shots = 0
        var settles = 0L
        val port = object : ai.xianhuang.agent.core.uistate.ScreenPort by s {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
                delay(openMs)
                val r = s.openApp(packageName, cold)
                // 已到前台,端口还在收尾(等开屏、等界面停稳)
                delay(afterOpenMs)
                return r
            }
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                val r = s.tapRef(ref, snapshotId)
                delay(tapAfterMs)
                return r
            }
            override suspend fun waitStable(timeoutMs: Long): Boolean { settles += timeoutMs; delay(timeoutMs); return false }
            override suspend fun readVisibleText(): List<VisibleTextLine>? { ocr++; delay(ocrMs); return emptyList() }
            override suspend fun screenshotPng(): ByteArray? { shots++; return byteArrayOf(1) }
        }
    }

    private fun replayer(p: Slow, sink: Events, stepTimeoutMs: Long = Replayer.STEP_TIMEOUT_MS): Replayer {
        // 和正式包一样:动作后附读屏(inlineScreen)
        val d = toolDispatcher(p.port, inlineScreen = true).also { it.captureTargets = true }
        return Replayer(d, ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), gate = {}, sink = sink,
            pause = { delay(it) }, stepTimeoutMs = stepTimeoutMs)
    }

    /** 冷启动 7 秒才到前台:以前再等界面停稳 1.5 秒就过了 8 秒上限;回放不做给模型看的收尾,在上限内做完(不靠超时后再看)。 */
    @Test fun aSlowColdStartFitsTheStepCapWithoutTheModelsScreen() = runTest {
        val p = Slow(openMs = 7_000)
        val sink = Events()
        assertEquals(ReplayOutcome.Completed(3), replayer(p, sink).run(RouteChoice(Notes.route(), listOf("今天天气不错"))))
        assertEquals(listOf("新建"), p.s.taps)
        assertTrue(sink.all.none { it is RunEvent.State && it.name == "replay_step_slow" })
        // 回放的每一步、每次核对读屏都不认字、不截图
        assertEquals(0, p.ocr)
        assertEquals(0, p.shots)
        // 打开那一步记下时间花在哪(只进运行记录)
        val launch = sink.all.filterIsInstance<RunEvent.ToolResult>().first { it.tool == "phone_launch_app" }
        assertTrue(launch.resultJson, "launchPhases" in launch.resultJson)
    }

    /** 模型自己打开 App 照旧附动作后的那一屏(只有回放省)。 */
    @Test fun theModelStillGetsTheScreenAfterALaunch() = runTest {
        val p = Slow(ocrMs = 0)
        val r = toolDispatcher(p.port, inlineScreen = true).execute(Part.ToolCall("m1", "phone_launch_app", """{"package":"com.notes"}"""))
        assertTrue(r.content.toString(), "screen" in r.content)
        assertTrue(p.settles > 0)
    }

    /** App 已在前台、打开这一步还在收尾就到了上限:接着走第 2 步,不交还。 */
    @Test fun aLaunchStillFinishingWithTheAppInFrontGoesOn() = runTest {
        val p = Slow(afterOpenMs = 20_000)
        val sink = Events()
        assertEquals(ReplayOutcome.Completed(3), replayer(p, sink).run(RouteChoice(Notes.route(), listOf("今天天气不错"))))
        assertEquals(listOf("新建"), p.s.taps)
        assertTrue(sink.all.any { it is RunEvent.State && it.name == "replay_step_slow" })
        assertTrue(sink.all.filterIsInstance<RunEvent.Replay>().all { it.matched })
    }

    /** 反例:到上限时 App 还没到前台(桌面还在):照旧按超时交还,说这一下可能已经做了。 */
    @Test fun aLaunchThatNeverCameToTheFrontIsHandedBack() = runTest {
        val p = Slow(openMs = 20_000)
        val out = replayer(p, Events()).run(RouteChoice(Notes.route(), listOf("x")))
        assertTrue("$out", out is ReplayOutcome.Diverged)
        out as ReplayOutcome.Diverged
        assertEquals(0, out.done)
        assertEquals(Replayer.STEP_TIMEOUT, out.error)
        assertTrue(out.executed)
        assertTrue(p.s.taps.isEmpty())
    }

    /** 点下去已经换到了下一页、端口还在等界面停稳就到了上限:动作后锚点在屏上,接着走。 */
    @Test fun aTapStillFinishingOnItsNextPageGoesOn() = runTest {
        val p = Slow(tapAfterMs = 60_000)
        val out = replayer(p, Events()).run(RouteChoice(Notes.route(), listOf("今天天气不错")))
        assertEquals(ReplayOutcome.Completed(3), out)
        assertEquals(listOf("今天天气不错"), p.s.typed)
    }

    /** 反例:点下去到上限还停在原页(动作后锚点不在):照旧交还。 */
    @Test fun aTapStillOnTheOldPageIsHandedBack() = runTest {
        val p = Slow(tapAfterMs = 60_000).apply { s.links.clear() }
        val out = replayer(p, Events()).run(RouteChoice(Notes.route(), listOf("x")))
        assertTrue("$out", out is ReplayOutcome.Diverged)
        assertEquals(Replayer.STEP_TIMEOUT, (out as ReplayOutcome.Diverged).error)
        assertEquals(1, out.done)
    }
}
