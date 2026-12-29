package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.agent.StopRules
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 写屏动作在投递前一直被拦(dispatch_blocked)。默认生效。
 * 场景取自 11-22 13R 副屏(13r-xianyu-price-q1-B-031225 等):无障碍连接是坏的,所有屏的窗口列表整场为空(不是读不到根节点),
 * 投递前绑不到目标,每个 phone_tap / phone_type_text 都回
 * dispatch_target_changed,中间的读屏照样成功(把连续失败数清零),模型空转到步数上限。返回内容照运行记录里的原样。
 */
class DispatchBlockedGuardTest {
    private val blocked: JsonObject = buildJsonObject {
        put("ok", false); put("error", "dispatch_target_changed"); put("retryable", false); put("execution", "partial_or_unknown")
        put("message", "Stopped before the next dispatch. Earlier stages may already have taken effect; read state and the user's new message before continuing. Do not replay the action.")
    }
    private val read: JsonObject = buildJsonObject { put("ok", true); put("readable", false) }
    private fun hits(v: List<GuardVerdict>) = v.filter { it.code == "dispatch_blocked" }

    /** uuXuXuXuX:读屏夹在中间,第 3 次被拦提醒重新打开 App,第 6 次叫停。 */
    @Test fun blockedWritesWithReadsInBetweenWarnAtThreeAndStopAtSix() {
        val g = OperationGuards(Int.MAX_VALUE)
        val out = (1..6).map { i ->
            g.result("phone_observe", read)
            g.result(if (i % 2 == 0) "phone_type_text" else "phone_tap", blocked)
        }
        assertEquals(listOf(3, 6), out.indices.filter { hits(out[it]).isNotEmpty() }.map { it + 1 })
        val warn = hits(out[2]).single()
        assertEquals(Severity.Warn, warn.severity)
        assertTrue(warn.nudge!!, "phone_launch_app" in warn.nudge!! && "cold" in warn.nudge!! && "3 actions" in warn.nudge!!)
        assertEquals(Severity.Stop, hits(out[5]).single().severity)
        assertEquals("dispatch_blocked", g.stop?.code)
        val end = StopRules.guard(g.stop!!)
        assertTrue(end.reason, "读不到" in end.reason && "发不出去" in end.reason)
        // 读屏把连续失败清零了,too_many_failures 没出过:以前就是这样空转的
        assertTrue(out.flatten().none { it.code == "too_many_failures" })
    }

    /** 有一个写屏动作真的发出去了(报回了效果):从头数。重新打开 App 后好了就不会叫停。 */
    @Test fun aWriteThatWentThroughResetsTheCount() {
        val g = OperationGuards()
        repeat(2) { g.result("phone_tap", blocked) }
        g.noteAction("xy|1|1"); g.effect("changed")
        val later = (1..2).flatMap { g.result("phone_tap", blocked) }
        assertTrue(hits(later).isEmpty())
        assertNull(g.stop)
    }

    /** 别的失败不归这条;连着被拦又没有读屏夹着时,叫停的是这条(说得清原因),不被连续失败那条盖过。 */
    @Test fun otherErrorsAreNotCountedAndTheStopNamesTheCause() {
        val g = OperationGuards()
        val other = buildJsonObject { put("ok", false); put("error", "ref_expired") }
        assertTrue(hits((1..4).flatMap { g.result("phone_tap", other) }).isEmpty())
        val g2 = OperationGuards()
        repeat(6) { g2.result("phone_tap", blocked) }
        assertEquals("dispatch_blocked", g2.stop?.code)
    }
}
