package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleHit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规则命中上报的发送逻辑(0.7.2.2):服务端没打开时一个请求都不发、连运行事件都不读;
 * 打开后每个任务最多一个请求;后端说不记或没有这个接口就停报,等下次收到开关再试。
 */
class RuleHitReporterTest {
    private val item = RuleHit("com.sankuai.meituan", 1200300403L, "flow", "mt.shop.search", "stop", 1)

    private class Rig(var on: Boolean, var items: List<RuleHit>, var reply: () -> JsonObject?) {
        var collected = 0
        val posted = mutableListOf<JsonObject>()
        val reporter = RuleHitReporter(
            CoroutineScope(Dispatchers.Unconfined), enabled = { on }, brand = { "vivo" },
            collect = { _, _ -> collected++; items },
            post = { body -> posted += body; reply() },
        )
    }

    private val recorded = { JsonObject(mapOf("recorded" to JsonPrimitive(true), "accepted" to JsonPrimitive(1))) }

    @Test fun switchOffSendsNothingAndDoesNotEvenReadTheRun() {
        val r = Rig(on = false, items = listOf(item), reply = recorded)
        assertFalse(r.reporter.taskEnded("run-1", cancelled = false))
        assertFalse(runBlocking { r.reporter.send("run-1", false) })
        assertEquals("关着时不读运行事件", 1, r.collected) // 直接调 send 才会读;taskEnded 那一次没有读
        assertTrue("关着时一个请求都不发", r.posted.isEmpty())
        val untouched = Rig(on = false, items = listOf(item), reply = recorded)
        repeat(5) { untouched.reporter.taskEnded("run-$it", cancelled = it % 2 == 0) }
        assertEquals(0, untouched.collected)
        assertTrue(untouched.posted.isEmpty())
    }

    @Test fun switchOnSendsOneRequestPerTaskWithOnlyTheAggregate() {
        val r = Rig(on = true, items = listOf(item), reply = recorded)
        assertTrue(r.reporter.taskEnded("run-1", cancelled = false))
        assertEquals(1, r.posted.size)
        assertEquals(
            """{"v":1,"brand":"vivo","items":[{"package":"com.sankuai.meituan","versionCode":1200300403,"kind":"flow","id":"mt.shop.search","reason":"stop","count":1}]}""",
            r.posted.single().toString(),
        )
        r.reporter.taskEnded("run-2", cancelled = true)
        assertEquals(2, r.posted.size)
    }

    @Test fun nothingHitMeansNoRequest() {
        val r = Rig(on = true, items = emptyList(), reply = recorded)
        assertTrue(r.reporter.taskEnded("run-1", cancelled = false))
        assertEquals(1, r.collected)
        assertTrue(r.posted.isEmpty())
    }

    @Test fun notSignedInMeansNothingHappensAndLaterTasksStillTry() {
        val r = Rig(on = true, items = listOf(item), reply = { null })
        r.reporter.taskEnded("run-1", cancelled = false)
        r.reporter.taskEnded("run-2", cancelled = false)
        assertEquals("post 返回 null = 没登录,没发出去;下一个任务照常试", 2, r.posted.size)
    }

    @Test fun stopsAfterServerSaysNotRecordedUntilSwitchesArriveAgain() {
        val r = Rig(on = true, items = listOf(item), reply = { JsonObject(mapOf("recorded" to JsonPrimitive(false), "accepted" to JsonPrimitive(0))) })
        r.reporter.taskEnded("run-1", cancelled = false)
        assertEquals(1, r.posted.size)
        assertFalse(r.reporter.taskEnded("run-2", cancelled = false))
        assertEquals("后端说不记(开关关了 / 超了每日上限):本进程不再报", 1, r.posted.size)
        assertEquals(1, r.collected)
        r.reporter.resume()
        r.reply = recorded
        assertTrue(r.reporter.taskEnded("run-3", cancelled = false))
        assertEquals(2, r.posted.size)
        assertTrue(r.reporter.taskEnded("run-4", cancelled = false))
        assertEquals(3, r.posted.size)
    }

    @Test fun stopsAfter404AndStaysQuietOnOtherErrors() {
        val gone = Rig(on = true, items = listOf(item), reply = { throw HuangerError(404, "not found") })
        gone.reporter.taskEnded("run-1", cancelled = false)
        assertFalse("后端还没这个接口:不再报", gone.reporter.taskEnded("run-2", cancelled = false))
        assertEquals(1, gone.posted.size)

        var n = 0
        val flaky = Rig(on = true, items = listOf(item), reply = {
            when (n++) { 0 -> throw HuangerError(429, "rate_limited"); 1 -> throw java.io.IOException("offline"); else -> recorded() }
        })
        repeat(3) { flaky.reporter.taskEnded("run-$it", cancelled = false) }
        assertEquals("限流、断网:丢掉这一次,不重试,下个任务照常", 3, flaky.posted.size)
    }

    @Test fun switchTurnedOffWhileCollectingStillSendsNothing() {
        lateinit var r: Rig
        r = Rig(on = true, items = listOf(item), reply = recorded)
        val reporter = RuleHitReporter(CoroutineScope(Dispatchers.Unconfined), enabled = { r.on }, brand = { "vivo" },
            collect = { _, _ -> r.on = false; listOf(item) }, post = { body -> r.posted += body; recorded() })
        reporter.taskEnded("run-1", cancelled = false)
        assertTrue(r.posted.isEmpty())
    }
}
