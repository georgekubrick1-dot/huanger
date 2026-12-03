package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.action.DispatchCodes
import ai.xianhuang.agent.core.agent.StopRules
import ai.xianhuang.agent.core.tool.ToolDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无障碍服务断着时写屏动作一直发不出去(accessibility_off)。默认生效。
 * 场景取自 0.7.2.1 Redmi 23124RN87C 11-22 07:23–07:25「看一遍设置各页」:第 8 步返回、第 10 步点「返回」、第 11 步返回
 * 都没成功,中间两次读屏成功(读屏会等服务连回)。那时回的是 dispatch_target_changed 加「Do not replay the action」,
 * 第 3 次的提醒叫模型冷启动 App——原因其实是闲晃的无障碍服务被别的无障碍客户端挤掉了,等几秒原样再做就行。
 */
class AccessibilityOffGuardTest {
    private val off: JsonObject = buildJsonObject {
        put("ok", false); put("error", DispatchCodes.ACCESSIBILITY_OFF); put("retryable", true); put("execution", "partial_or_unknown")
        put("message", ToolDispatcher.ACCESSIBILITY_OFF_MESSAGE)
    }
    private val read: JsonObject = buildJsonObject { put("ok", true) }

    /** 返回 ✗ 读 点返回 ✗ 返回 ✗ 读:第 3 次提醒的是等一下原样再做,不是重开 App;第 6 次叫停,收尾说的是无障碍。 */
    @Test fun warnsToWaitAndRetryThenStopsNamingAccessibility() {
        val g = OperationGuards(Int.MAX_VALUE)
        val steps = listOf("phone_back", "phone_tap", "phone_back", "phone_back", "phone_tap", "phone_back")
        val out = steps.map { tool -> g.result("phone_observe", read); g.result(tool, off) }
        val hits = out.map { v -> v.filter { it.code == "accessibility_off" } }
        assertEquals(listOf(3, 6), hits.indices.filter { hits[it].isNotEmpty() }.map { it + 1 })
        val nudge = hits[2].single().nudge!!
        assertTrue(nudge, "3 actions" in nudge && "accessibility service" in nudge && "phone_wait" in nudge && "same step" in nudge)
        assertFalse("不该再叫模型重开 App:$nudge", "phone_launch_app" in nudge || "cold" in nudge)
        assertEquals(Severity.Stop, hits[5].single().severity)
        val end = StopRules.guard(g.stop!!)
        assertTrue(end.reason, "无障碍" in end.reason && "读不到" !in end.reason)
        assertTrue("不和窗口读不到那条混在一起", out.flatten().none { it.code == "dispatch_blocked" })
    }

    /** 连回之后有一个写屏动作做成了:从头数,不会叫停。 */
    @Test fun aWriteThatWentThroughAfterReconnectResetsTheCount() {
        val g = OperationGuards()
        repeat(2) { g.result("phone_back", off) }
        g.noteAction("key|back"); g.effect("changed")
        assertTrue((1..2).flatMap { g.result("phone_back", off) }.none { it.code == "accessibility_off" })
        assertNull(g.stop)
    }

    /** 窗口读不到(13R 副屏那种)和无障碍断了分开数:换了原因从头数,各说各的。 */
    @Test fun windowUnreadableAndAccessibilityOffAreCountedSeparately() {
        val g = OperationGuards()
        val changed = buildJsonObject { put("ok", false); put("error", "dispatch_target_changed") }
        repeat(2) { g.result("phone_tap", changed) }
        val v = (1..3).flatMap { g.result("phone_tap", off) }
        assertEquals(listOf("accessibility_off"), v.filter { it.code == "accessibility_off" || it.code == "dispatch_blocked" }.map { it.code })
    }

    /** 回给模型的话:说了不是页面变了、等一下原样再做;不再有「不要重放」。 */
    @Test fun theResultTellsTheModelToWaitAndRepeat() {
        val m = ToolDispatcher.ACCESSIBILITY_OFF_MESSAGE
        assertTrue(m, "accessibility service" in m && "did not change page" in m && "same step again" in m)
        assertFalse(m, "Do not replay" in m)
    }
}
