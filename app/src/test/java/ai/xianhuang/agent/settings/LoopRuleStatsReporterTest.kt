package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主循环规则级统计上报(0732 r-registry):关着不发;后端没有接口(404)、不认字段(400)、不记就停报,收到开关再试。 */
class LoopRuleStatsReporterTest {
    private val body = JsonObject(mapOf("v" to JsonPrimitive(1)))

    private class Rig(var on: Boolean, var reply: () -> JsonObject?) {
        var collected = 0
        val posted = mutableListOf<JsonObject>()
        val reporter = LoopRuleStatsReporter(
            CoroutineScope(Dispatchers.Unconfined), enabled = { on },
            collect = { collected++; JsonObject(mapOf("v" to JsonPrimitive(1))) },
            post = { b -> posted += b; reply() },
        )
    }

    @Test fun disabledSendsNothing() {
        val r = Rig(on = false) { JsonObject(mapOf("recorded" to JsonPrimitive(true))) }
        repeat(3) { assertFalse(r.reporter.taskEnded("run-$it")) }
        assertEquals(0, r.collected)
        assertTrue(r.posted.isEmpty())
    }

    @Test fun enabledSendsOnePerTask() {
        val r = Rig(on = true) { JsonObject(mapOf("recorded" to JsonPrimitive(true))) }
        assertTrue(r.reporter.taskEnded("run-1"))
        assertTrue(r.reporter.taskEnded("run-2"))
        assertEquals(listOf(body, body), r.posted)
    }

    @Test fun notFoundOrBadRequestPausesUntilResume() {
        for (status in listOf(404, 400)) {
            val r = Rig(on = true) { throw HuangerError(status, "x") }
            assertTrue(r.reporter.taskEnded("run-1"))
            assertFalse("$status 后停报", r.reporter.taskEnded("run-2"))
            assertEquals(1, r.posted.size)
            r.reporter.resume()
            assertTrue(r.reporter.taskEnded("run-3"))
        }
    }

    /** 使用统计是另一个实例、另一个接口:它被后端拒了(没有接口 404、不认字段 400)只停它自己,规则统计照报。 */
    @Test fun usageRejectionDoesNotPauseRuleStats() {
        val rules = Rig(on = true) { JsonObject(mapOf("recorded" to JsonPrimitive(true))) }
        val usage = Rig(on = true) { throw HuangerError(404, "x") }
        for (i in 1..3) { rules.reporter.taskEnded("run-$i"); usage.reporter.taskEnded("run-$i") }
        assertEquals(3, rules.posted.size)
        assertEquals(1, usage.posted.size)
    }

    @Test fun notRecordedPausesAndNetworkErrorDoesNot() {
        val r = Rig(on = true) { JsonObject(mapOf("recorded" to JsonPrimitive(false))) }
        r.reporter.taskEnded("run-1")
        assertFalse(r.reporter.taskEnded("run-2"))
        val n = Rig(on = true) { throw java.io.IOException("offline") }
        assertTrue(runBlocking { n.reporter.send("run-1") })
        assertTrue(n.reporter.taskEnded("run-2"))
    }

    /** TM-3:决策遥测挂在使用统计的任务结束上:使用统计关着、停报时也照样通知,通知出错不影响使用统计。 */
    @Test fun taskEndAlsoNotifiesRegardlessOfOwnState() {
        val seen = mutableListOf<String>()
        val posted = mutableListOf<JsonObject>()
        var on = false
        var reply: () -> JsonObject? = { JsonObject(mapOf("recorded" to JsonPrimitive(true))) }
        val r = LoopRuleStatsReporter(
            CoroutineScope(Dispatchers.Unconfined), enabled = { on }, collect = { body }, post = { b -> posted += b; reply() },
            alsoOnTaskEnd = { id -> seen += id; if (id == "boom") error("x") },
        )
        assertFalse(r.taskEnded("run-1"))
        on = true
        reply = { throw HuangerError(404, "x") }
        assertTrue(r.taskEnded("run-2"))
        assertFalse("停报了", r.taskEnded("run-3"))
        r.resume(); reply = { JsonObject(mapOf("recorded" to JsonPrimitive(true))) }
        assertTrue(r.taskEnded("boom"))
        assertEquals(listOf("run-1", "run-2", "run-3", "boom"), seen)
        assertEquals(2, posted.size)
    }
}
