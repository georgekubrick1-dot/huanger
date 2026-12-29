package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用户点停止(任务协程被取消)时,页面流正在做的那一步要能被打断:等下一页的等待、重读、动作本身都不吞取消,
 * 取消之后不再读屏、不再做动作、也不当成「流走完了」交还(0.7.2.1 run5:App 里点停止停不下)。屏和 App 是编的。
 */
class FlowCancelTest {
    private val pkg = "com.example.flow"
    private var n = 0
    private val rules = PageRuleSet.parse("""
    {"version":2,"revision":3,"cards":{"mode":"act"},"apps":[{"package":"$pkg","rules":[],
      "pages":[
        {"id":"f.a","type":"fa","name":"甲页","verified":true,"match":{"all":[{"vid":"to_b"}]},
         "controls":{"to_b":{"label":"看列表","sel":{"vid":"to_b"},"risk":"reversible"}}},
        {"id":"f.b","type":"fb","name":"乙页","verified":true,"match":{"all":[{"vid":"result"}]},"controls":{}}
      ],
      "flows":[{"id":"f.flow","intent":"look","slots":[],"steps":[
        {"on":"f.a","do":"tap","control":"to_b","expect":"f.b"},
        {"on":"f.b","do":"stop","reason":"read"}]}]}]}
    """.trimIndent())!!

    /** 一直停在甲页(点了不换页):流会一直等、重读、重试。 */
    private fun stuck(): Pair<ScreenSnapshot, PageMatch?> {
        val s = ScreenSnapshot("a${++n}", pkg, listOf(UiElement("@e${++n}", "Button", "看列表", 500, 100, listOf(0, 60, 999, 140), "$pkg:id/to_b", true, false, false)), 1080, 2400)
        return s to PageCardMatcher.match(rules.cardsFor(pkg), s)
    }

    private val ran = ActionOutcome.Ran(ToolExecution(JsonObject(mapOf("ok" to JsonPrimitive(true), "changed" to JsonPrimitive(true)))), emptyList(), emptyList(), JsonObject(emptyMap()), 1)

    @Test fun stopInterruptsTheFlowWhileItWaitsForTheNextPage() = runTest {
        for (fast in listOf(false, true)) {
            var reads = 0; var acts = 0
            val events = mutableListOf<String>()
            var handback: RuleFlowRunner.Handback? = null
            val runner = RuleFlowRunner(
                set = { rules }, read = { reads++; stuck() }, act = { acts++; ran }, routine = { null }, said = { emptyList() },
                emit = { name, _ -> events += name }, clock = { 0L }, fast = { fast }, awaitChange = { ms -> delay(ms); false })
            val job = launch { handback = runner.run("look", emptyMap()) }
            // 点了一下,正在等下一页
            testScheduler.advanceTimeBy(700)
            assertEquals("fast=$fast", 1, acts)
            assertTrue(job.isActive)
            val readsAtStop = reads
            job.cancel()
            testScheduler.advanceUntilIdle()
            assertTrue("等待被打断,协程按取消结束", job.isCancelled)
            assertNull("不当成流走完了交还", handback)
            assertEquals("取消之后不再做动作", 1, acts)
            assertEquals("也不再读屏", readsAtStop, reads)
            assertFalse(RuleFlowRunner.EVENT_END in events)
        }
    }

    @Test fun stopDuringTheActionOrTheReadIsNotSwallowed() = runTest {
        // 动作、读屏自己抛出取消(执行入口里正在等的那一下被打断):流不把它当成普通失败吞掉
        for (where in listOf("act", "read")) {
            var reads = 0
            val events = mutableListOf<String>()
            val runner = RuleFlowRunner(
                set = { rules },
                read = { if (where == "read" && ++reads > 1) throw CancellationException("stop"); stuck() },
                act = { if (where == "act") throw CancellationException("stop"); ran },
                routine = { null }, said = { emptyList() }, emit = { name, _ -> events += name }, clock = { 0L }, pause = {})
            val thrown = runCatching { runner.run("look", emptyMap()) }.exceptionOrNull()
            assertTrue("$where: $thrown", thrown is CancellationException)
            assertFalse(where, RuleFlowRunner.EVENT_END in events)
        }
    }
}
