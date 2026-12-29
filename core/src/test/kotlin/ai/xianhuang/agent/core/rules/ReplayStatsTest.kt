package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K5 第 ③ 条:「用没用回放 × 办没办成」按 App 上报的请求体。 */
class ReplayStatsTest {
    private val apps = mapOf("com.sankuai.meituan" to "meituan", "com.sdu.didi.psnger" to "didi")
    private val appOf: (String) -> String? = { apps[it] }

    private fun launched(at: Long, pkg: String) =
        RunEvent.ToolResult(at, 1, "phone_launch_app", """{"ok":true,"opened":{"package":"$pkg"}}""", true, null)
    private fun tapped(at: Long, pkg: String) =
        RunEvent.ToolResult(at, 2, "phone_tap", """{"ok":true,"changed":true,"actionApp":"$pkg"}""", true, null)
    private fun step(at: Long, route: String, n: Int, total: Int, ok: Boolean = true) = RunEvent.Replay(at, route, n, total, ok, "x")
    private fun ended(outcome: String = "succeeded", stop: String? = null) = RunEvent.TaskEnded(90_000, outcome, "好了", stop = stop)
    private fun judged(o: String) = RunEvent.OutcomeJudged(91_000, o)

    private fun rows(body: JsonObject) = (body["apps"] as JsonArray).map { it as JsonObject }
        .map { r -> listOf("key", "replay", "at", "total", "ms").joinToString(" ") { r[it]!!.jsonPrimitive.content } }

    @Test fun fullPartialMissAndNonePerApp() {
        val events = listOf(
            ReplayUse.looked(1_000),
            ReplayStats.routeEvent(2_000, "r1", listOf("com.sankuai.meituan")),
            step(3_000, "r1", 1, 3), step(4_000, "r1", 2, 3), step(5_100, "r1", 3, 3, ok = false),
            tapped(6_000, "com.sankuai.meituan"),
            launched(7_000, "com.sdu.didi.psnger"), tapped(8_000, "com.sdu.didi.psnger"),
            tapped(9_000, "com.unknown.shop"),
            ended(), judged("done"),
        )
        val body = ReplayStats.body(events, "honor", 70307, appOf)!!
        assertEquals("done", body["outcome"]!!.jsonPrimitive.content)
        assertEquals(1, body["v"]!!.jsonPrimitive.content.toInt())
        // 回放了的在前:停在第 2 步(第 3 步对不上),从开始回放到交还 3.1 秒;没回放的 App 这次找过路线算 miss;包名从不上报
        assertEquals(listOf("meituan partial 2 3 3100", "didi miss 0 0 0", "other miss 0 0 0"), rows(body))
        assertFalse(body.toString().contains("com."))
    }

    @Test fun completedRouteIsFullAndNoLookupIsNone() {
        val full = listOf(
            ReplayUse.looked(1_000), ReplayStats.routeEvent(1_000, "r1", listOf("com.sankuai.meituan")),
            step(2_000, "r1", 1, 2), step(2_500, "r1", 2, 2), ended(), judged("partial"),
        )
        assertEquals(listOf("meituan full 2 2 1500"), rows(ReplayStats.body(full, "honor", 1, appOf)!!))
        val none = listOf(tapped(1_000, "com.sankuai.meituan"), ended(), judged("done"))
        assertEquals(listOf("meituan none 0 0 0"), rows(ReplayStats.body(none, "honor", 1, appOf)!!))
    }

    @Test fun outcomesFollowTheEndingRules() {
        fun of(vararg e: RunEvent) = ReplayStats.outcome(e.toList())
        assertEquals("done", of(ended(), judged("done")))
        assertEquals("not_done", of(ended(), judged("not_possible")))
        assertEquals("unverified", of(ended("unverified"), judged("unverified")))
        assertEquals("unknown", of(ended()))
        assertEquals("not_done", of(ended("failed")))
        assertEquals("blocked", of(ended("failed", stop = "segment_failed")))
        assertEquals("blocked", of(ended("failed", stop = "user_absent")))
        assertEquals("dropped", of(ended("succeeded", stop = "user_dropped"), judged("done")))
        assertEquals("cancelled", of(ended("cancelled")))
        assertTrue(ReplayStats.OUTCOMES.containsAll(listOf("done", "partial", "not_done", "blocked", "dropped", "unverified", "unknown", "cancelled")))
    }

    @Test fun readyWaitsForTheJudgementOnlyWhenThereIsOne() {
        assertFalse(ReplayStats.ready(listOf(tapped(1, "com.sankuai.meituan"))))
        assertFalse(ReplayStats.ready(listOf(ended())))
        assertTrue(ReplayStats.ready(listOf(ended(), judged("done"))))
        assertTrue(ReplayStats.ready(listOf(ended("failed"))))
        assertTrue(ReplayStats.ready(listOf(ended("cancelled"))))
        assertTrue(ReplayStats.ready(listOf(ended("succeeded", stop = "user_dropped"))))
    }

    @Test fun nothingToReportAndRowCap() {
        assertNull(ReplayStats.body(listOf(ended(), judged("done")), "honor", 1, appOf))
        assertNull(ReplayStats.body(listOf(tapped(1, "com.sankuai.meituan")), "honor", 1, appOf))
        val many = (1..12).map { tapped(it.toLong(), "com.app$it") } + (1..12).map { i -> RunEvent.ToolResult(100L + i, 1, "phone_tap", "{}", true, null) }
        val keys = (1..12).associate { "com.app$it" to "app$it" }
        val body = ReplayStats.body(many + ended() + judged("done"), "honor", 1) { keys[it] }!!
        assertEquals(ReplayStats.MAX_APPS, rows(body).size)
        // 失败的动作、弹了选择器的打开不算在那个 App 里动过
        val failed = listOf(RunEvent.ToolResult(1, 1, "phone_tap", """{"ok":false,"actionApp":"com.sankuai.meituan"}""", false, null),
            RunEvent.ToolResult(2, 1, "phone_launch_app", """{"ok":true,"opened":{"package":"com.sdu.didi.psnger","picker":true}}""", true, null),
            ended(), judged("done"))
        assertNull(ReplayStats.body(failed, "honor", 1, appOf))
    }

    @Test fun replayTimeIsCapped() {
        val events = listOf(ReplayStats.routeEvent(0, "r1", listOf("com.sdu.didi.psnger")), step(900_000, "r1", 1, 1), ended(), judged("done"))
        assertEquals(listOf("didi full 1 1 ${ReplayStats.MAX_MS}"), rows(ReplayStats.body(events, "honor", 1, appOf)!!))
    }
}
