package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.assembly.recordedTools
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「还没分享的」列表加载时的离线预判:做不成草稿的不列;现记的路线按运行编号缓存。 */
class PendingCheckTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day
    private val pkg = "com.example.notes"
    private val goal = "在备忘录里新建一条笔记"

    private fun act(i: Int, tool: String, args: String, name: String?) = RunEvent.ActionTarget(
        i.toLong(), i, tool, args, name?.let { Selector("button", it, null, listOf(0, 0, 100, 100), 0) },
        Anchors(pkg, listOf("全部笔记")), Anchors(pkg, listOf("新笔记")), true, "c$i",
    )

    /** 一次办成的运行:打开 App 后点 [taps] 下。 */
    private fun run(taps: Int, extra: List<RunEvent> = emptyList()) = listOf(RunEvent.TaskStarted(0, goal, "m")) +
        act(1, "phone_launch_app", """{"package":"$pkg"}""", null) +
        (2 until 2 + taps).map { act(it, "phone_tap", """{"ref":"@e1","snapshotId":"s"}""", "新建$it") } + extra +
        RunEvent.TaskEnded(99, "succeeded", "好了")

    private fun turn(run: String, at: Long, route: String? = null) = Turn(goal, "好了", "succeeded", runId = run, shareRoute = route, endedAt = at)

    private val saved = Route("r1", goal, 0, listOf(pkg), emptyMap(), List(3) { i ->
        RouteStep("phone_tap", "{}", Selector("button", "新建$i", null, listOf(0, 0, 100, 100), 0), Anchors(pkg, emptyList()), Anchors(pkg, emptyList()))
    }, lastUsedMs = 0)

    @Test fun unshareableTurnsAreLeftOutOfTheList() {
        val events = mapOf(
            "ok" to run(taps = 3),
            // 0.7.3.9 起不设步数门槛:点一下办成的也列;只打开 App、界面上没有操作的不列
            "one" to run(taps = 1),
            "launch" to run(taps = 0),
            // 中途交给用户接手:记不成路线
            "takeover" to run(taps = 3, extra = listOf(RunEvent.Takeover(50, "login", "complete", 1000, 2))),
        )
        val loads = mutableListOf<String>()
        val turns = listOf(
            turn("ok", now - 1000), turn("one", now - 1500), turn("launch", now - 2000), turn("takeover", now - 3000), turn("gone", now - 4000),
            turn("saved", now - 5000, route = "r1"), turn("removed", now - 6000, route = "r-old"), turn("rec", now - 7000, route = "recorded-x"),
            // 底稿已被删掉、但运行记录还在:现记一条,照样能列
            turn("pruned", now - 8000, route = "r-pruned"),
        )
        val withPruned = events + ("pruned" to run(taps = 3))
        val check2 = PendingCheck({ id -> loads += id; withPruned[id].orEmpty() }, { listOf(saved) }, { false }, ::recordedTools)
        val list = PendingShares.from(listOf("c" to turns), now, check2.checker())
        assertEquals(listOf("ok", "one", "saved", "pruned"), list.map { it.runId })

        // 再加载一次:现记过的轮不再读运行记录(缓存)
        val before = loads.size
        assertEquals(listOf("ok", "one", "saved", "pruned"), PendingShares.from(listOf("c" to turns), now, check2.checker()).map { it.runId })
        assertEquals(before, loads.size)
        assertEquals(setOf("ok", "one", "launch", "takeover", "gone", "removed", "pruned"), loads.toSet())
    }

    @Test fun reasonsMatchWhatTheSheetWouldSay() {
        val check = PendingCheck({ id -> when (id) { "launch" -> run(taps = 0); "one" -> run(taps = 1); else -> emptyList() } },
            { emptyList() }, { it == "recorded-a" }, ::recordedTools)
        fun v(t: Turn) = check.verdict(PendingShares.from(listOf("c" to listOf(t)), now).single()) { null }
        assertEquals(PendingCheck.Verdict.NoUiStep, v(turn("launch", now)))
        assertEquals(PendingCheck.Verdict.Ok, v(turn("one", now)))
        assertEquals(PendingCheck.Verdict.Missing, v(turn("none", now)))
        assertEquals(PendingCheck.Verdict.Ok, v(turn("rec", now, route = "recorded-a")))
        assertEquals(PendingCheck.Verdict.Missing, v(turn("rec2", now, route = "recorded-b")))
    }

    @Test fun listStopsAfterEnoughChecks() {
        var checked = 0
        val turns = (1..PendingShares.MAX_CHECKED + 10).map { turn("t$it", now - it * 1000L) }
        val list = PendingShares.from(listOf("c" to turns), now) { checked++; false }
        assertTrue(list.isEmpty())
        assertEquals(PendingShares.MAX_CHECKED, checked)
        // 都能分享时列满上限
        assertEquals(PendingShares.MAX, PendingShares.from(listOf("c" to turns), now).size)
    }
}

/** 0.6.19.0:预判做不成的不列(没有「无法分享」)。 */
class PendingCheckClassifierTest {
    private val now = 100 * 24L * 60 * 60 * 1000
    @Test fun unshareableTurnsAreNotListed() {
        val check = PendingCheck({ emptyList() }, { emptyList() }, { it == "recorded-a" }, ::recordedTools)
        val turns = listOf(
            Turn("记一条", "好了", "succeeded", runId = "gone", endedAt = now - 1000),
            Turn("记一条", "好了", "succeeded", runId = "rec", shareRoute = "recorded-a", endedAt = now - 2000),
        )
        assertEquals(listOf("rec"), PendingShares.from(listOf("c" to turns), now, check.checker()).map { it.runId })
    }
}
