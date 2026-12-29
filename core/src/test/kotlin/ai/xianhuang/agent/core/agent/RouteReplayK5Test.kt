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
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.PagedScreen
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.replay.ui
import ai.xianhuang.agent.core.rules.ReplayStats
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K5 第 ④ 条:App 升级后头一次回放按整屏固定文字严格认页,走完了写回新版本号;版本没变照旧。
 * P2:交还时总说现在在哪一页。回放开始记一条路线归属事件(按 App 上报用)。
 */
class RouteReplayK5Test {
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val pick = """{"route": 1, "slots": ["今天天气不错"]}"""

    private class Rig(val store: MemRoutes, val sink: Events, val history: MutableList<Message>)

    private fun replay(screen: PagedScreen, route: ai.xianhuang.agent.core.replay.Route, version: String?): Rig {
        val d = toolDispatcher(screen).also { it.captureTargets = true }
        val sink = Events()
        val store = MemRoutes(route)
        val history = mutableListOf<Message>()
        runBlocking {
            val r = RouteReplay(RouteMatcher(FakeModel(text(pick)), store, null, appVersion = { version }), d, {}, {}, sink::event, { 0L })
            r.run("在备忘录里写今天天气不错", history, ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), ContextBuilder(), StepTrack())
        }
        return Rig(store, sink, history)
    }

    /** 记了整屏固定文字的路线:第 2 步动作前那一页是备忘录首页。 */
    private fun framed() = Notes.route(Notes.steps.mapIndexed { i, st ->
        if (i == 1) st.copy(before = st.before.copy(frame = ai.xianhuang.agent.core.replay.PageScore.frame(
            ai.xianhuang.agent.core.uistate.ScreenSnapshot("s", "com.notes", Notes.home, 1000, 1000)))) else st
    }).copy(appVersions = mapOf("com.notes" to "1.0"))

    @Test fun sameVersionReplaysAsBefore() {
        val g = replay(Notes.screen(), framed(), "1.0")
        assertTrue(g.sink.all.none { it is RunEvent.State && it.name == RouteReplay.STRICT_EVENT })
        assertEquals(mapOf("com.notes" to "1.0"), g.store.m["r1"]!!.appVersions)
        // 按 App 上报要的路线归属
        assertTrue(g.sink.all.any { it is RunEvent.State && it.name == ReplayStats.ROUTE_EVENT && it.detail == "r1 com.notes" })
    }

    @Test fun upgradedAppPassesStrictCheckAndTheVersionIsWrittenBack() {
        val g = replay(Notes.screen(), framed(), "2.0")
        assertTrue(g.sink.all.any { it is RunEvent.State && it.name == RouteReplay.STRICT_EVENT })
        assertTrue(g.sink.all.filterIsInstance<RunEvent.Replay>().all { it.matched })
        assertEquals(mapOf("com.notes" to "2.0"), g.store.m["r1"]!!.appVersions)
    }

    @Test fun upgradedAppWhosePageChangedIsHandedBackAndKeepsTheOldVersion() {
        // 升级后首页改了样子:老办法的两段锚点还在,但整屏固定文字对不上(多了一大块新东西),严格认页不认
        val s = Notes.screen().apply {
            pages["home"] = Notes.home + listOf("推荐", "会员中心", "AI 写作", "模板", "云同步", "发现").mapIndexed { i, n ->
                ui("@n$i", "button", n, listOf(0, 200 + i * 60, 999, 260 + i * 60))
            }
        }
        val g = replay(s, framed(), "2.0")
        assertTrue(g.sink.all.filterIsInstance<RunEvent.Replay>().any { !it.matched })
        assertTrue(s.taps.isEmpty())
        assertEquals(mapOf("com.notes" to "1.0"), g.store.m["r1"]!!.appVersions)
        // 版本没变时同一屏按老办法照走(说明是严格认页拦下的)
        val same = Notes.screen().apply { pages["home"] = s.pages["home"]!! }
        replay(same, framed(), "1.0")
        assertEquals(listOf("新建"), same.taps)
    }

    @Test fun handBackAlwaysSaysWhereTheScreenIsNow() {
        val s = Notes.screen().apply {
            pages["orders"] = listOf(ui("@e1", "text", "我的订单", listOf(0, 0, 999, 60), clickable = false),
                ui("@e2", "button", "全部", listOf(0, 60, 300, 120)), ui("@e3", "button", "待收货", listOf(300, 60, 600, 120)))
            pagesAfterLaunch = "orders"
        }
        val g = replay(s, Notes.route(), null)
        val said = g.history.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(said, said.contains("1 of 3 steps were run automatically"))
        assertTrue(said, said.contains("Where you are now: com.notes"))
        assertTrue(g.sink.all.any { it is RunEvent.State && it.name == "replay_where" })
        // 不开 replayBrief 时不多说路线还剩哪几步
        assertFalse(said, said.contains("type 「今天天气不错」"))
    }
}
