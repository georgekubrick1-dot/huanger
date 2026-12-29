package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.agent.StopRules
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同一个滚轮 / 步进控件上一格一格调(fine_adjust),和「换个办法失败又回来拨」(fine_adjust_again)。默认生效,不看开关。
 * 场景取自 0.7.2.1 正式服魅族 21(Flyme 时钟 SetAlarmActivity):分钟 29→31→33→34→36 一格一格拨,中途改走系统闹钟接口失败,
 * 又回来拨;交电费那次 51 步、7 分 50 秒。正式包的运行记录拉不出来,界面树按截图 mz_22–mz_29 和对话 mz_alarm_chat.txt 构造。
 */
class FineAdjustGuardTest {
    private var n = 0
    private val HOUR = "c2"; private val MINUTE = "c5"

    /** Flyme 添加闹钟页:时、分两个滚轮,各露出上中下三个数。 */
    private fun wheel(hour: Int, minute: Int, label: String = "闹钟"): JsonArray = buildJsonArray {
        fun el(role: String, name: String, x: Int, y: Int) = add(buildJsonObject {
            put("ref", "@e${++n}"); put("role", role); put("name", name)
            put("center", buildJsonObject { put("x", x); put("y", y) })
        })
        el("TextView", "添加闹钟", 500, 60)
        for ((dy, d) in listOf(-60 to -1, 0 to 0, 60 to 1)) {
            el("TextView", "%02d".format((hour + d + 24) % 24), 330, 400 + dy)
            el("TextView", "%02d".format((minute + d + 60) % 60), 660, 400 + dy)
        }
        el("TextView", "重复", 120, 700); el("TextView", "只响一次", 800, 700)
        el("TextView", "标签", 120, 780); el("TextView", label, 800, 780)
        el("Button", "取消", 120, 60); el("Button", "保存", 880, 60)
    }
    private fun other(title: String): JsonArray = buildJsonArray {
        add(buildJsonObject { put("ref", "@e${++n}"); put("role", "TextView"); put("name", title) })
    }

    private fun OperationGuards.show(els: JsonArray) = frame("f${++n}", elementsHash(els)!!, shapeHash(els))
    /** 在 [zone] 那一列做一下,之后界面是 [els]。 */
    private fun OperationGuards.nudge(zone: String?, els: JsonArray, effect: String? = "small_change"): List<GuardVerdict> {
        noteAction("xy|${n}|8", zone)
        return effect?.let { effect(it) }.orEmpty() + show(els)
    }
    private fun fine(v: List<GuardVerdict>) = v.filter { it.code.startsWith("fine_adjust") }

    @Test fun shapeIgnoresValuesButNotStructure() {
        assertEquals(shapeHash(wheel(9, 29)), shapeHash(wheel(9, 36)))
        assertEquals(shapeHash(wheel(8, 0)), shapeHash(wheel(10, 59)))
        assertNotEquals(elementsHash(wheel(9, 29)), elementsHash(wheel(9, 31)))
        // 标签改了字、换了页:样子不同
        assertNotEquals(shapeHash(wheel(9, 29)), shapeHash(wheel(9, 29, label = "交电费")))
        assertNotEquals(shapeHash(wheel(9, 29)), shapeHash(other("时钟")))
        assertNull(shapeHash(null))
    }

    /** 分钟一格一格拨:第 8、14 下提醒,第 20 下叫停;界面每下都变了,别的守卫数不到。 */
    @Test fun minuteWheelNudgesWarnAtEightAndFourteenAndStopAtTwenty() {
        for (effect in listOf("small_change", "changed", null)) {
            val g = OperationGuards(Int.MAX_VALUE)
            g.show(wheel(9, 29))
            val hits = (1..20).map { i -> g.nudge(MINUTE, wheel(9, (29 + i) % 60), effect) }
            assertEquals("$effect", listOf(8, 14, 20), hits.indices.filter { fine(hits[it]).isNotEmpty() }.map { it + 1 })
            val warn = fine(hits[7]).single()
            assertEquals(Severity.Warn, warn.severity)
            assertTrue(warn.nudge!!, "8 times" in warn.nudge!! && "phone_set_alarm" in warn.nudge!! && "ask_user" in warn.nudge!!)
            assertEquals(Severity.Stop, fine(hits[19]).single().severity)
            assertEquals("fine_adjust", g.stop?.code)
            assertTrue(StopRules.guard(g.stop!!).reason, "一格一格" in StopRules.guard(g.stop!!).reason)
            // 值一直在变,别的停滞守卫都没说话
            assertTrue(hits.flatten().none { it.code in setOf("no_progress", "same_spot", "repeating_action", "covered_target") })
        }
    }

    /** 来回拨(08→10→09)也一样数:看的是同一列上的小幅调整,不看方向。 */
    @Test fun backAndForthOnTheSameWheelCountsToo() {
        val g = OperationGuards()
        g.show(wheel(8, 0))
        val hours = listOf(10, 9, 10, 9, 10, 9, 10, 9)
        val hits = hours.map { g.nudge(HOUR, wheel(it, 0)) }
        assertEquals(listOf(8), hits.indices.filter { fine(hits[it]).isNotEmpty() }.map { it + 1 })
    }

    /** 正常设一个时间:时、分各拨三四下,分开数,不提醒。 */
    @Test fun settingEachWheelWithAFewNudgesIsNotFlagged() {
        val g = OperationGuards()
        g.show(wheel(7, 0))
        val v = listOf(8, 9, 10, 9).flatMap { g.nudge(HOUR, wheel(it, 0)) } + listOf(20, 28, 31, 30).flatMap { g.nudge(MINUTE, wheel(9, it)) } +
            listOf(8, 9, 10, 9).flatMap { g.nudge("c7", wheel(9, 30)) }
        assertTrue(fine(v).isEmpty())
    }

    /** 没有效果的拨动归「没有效果」那条说,不算小幅调整;换了页、改了字也不算。 */
    @Test fun noEffectAndRealPageChangesAreNotAdjustments() {
        val g = OperationGuards()
        g.show(wheel(9, 29))
        val still = (1..10).flatMap { g.nudge(MINUTE, wheel(9, 29), "no_effect") }
        assertTrue(fine(still).isEmpty())
        val g2 = OperationGuards()
        g2.show(other("列表 1"))
        val pages = (2..30).flatMap { g2.nudge("c4", other("第 $it 条的详情,标题各不相同 ${"x".repeat(it)}")) }
        assertTrue(fine(pages).isEmpty())
        // 不知道落在哪一列(按键、输入)的不数
        val g3 = OperationGuards()
        g3.show(wheel(9, 0))
        assertTrue(fine((1..25).flatMap { g3.nudge(null, wheel(9, it)) }).isEmpty())
    }

    /** 拨号盘、计算器:每下点的键分在几列上、屏上只有数字在变,一列上到不了门槛。 */
    @Test fun keypadTapsSpreadOverColumnsAreNotFlagged() {
        val g = OperationGuards()
        fun pad(shown: String) = buildJsonArray {
            add(buildJsonObject { put("ref", "@e${++n}"); put("role", "TextView"); put("name", shown) })
            for (k in 1..9) add(buildJsonObject { put("ref", "@e${++n}"); put("role", "Button"); put("name", "$k") })
        }
        g.show(pad("0"))
        val v = (1..11).flatMap { i -> g.nudge(listOf("c1", "c4", "c6")[i % 3], pad("1".repeat(i))) }
        assertTrue(fine(v).isEmpty())
    }

    /** 「拨轮盘 → 改走别的办法失败 → 回来再拨」:回来的第一下就提醒一次;计数接着原来的数,不从头算。 */
    @Test fun comingBackToTheWheelAfterAnotherWayFailedWarnsOnceAndKeepsCounting() {
        val g = OperationGuards(Int.MAX_VALUE)
        g.show(wheel(9, 29))
        val first = (1..5).flatMap { g.nudge(MINUTE, wheel(9, 29 + it)) }
        assertTrue(fine(first).isEmpty())
        // 改走系统闹钟接口:离开时钟页,失败,又落回添加闹钟页
        g.nudge(null, other("晃儿"), "changed")
        g.nudge(null, wheel(9, 34), "changed")
        val back = g.nudge(MINUTE, wheel(9, 35))
        val again = fine(back).single()
        assertEquals("fine_adjust_again", again.code)
        assertEquals(Severity.Warn, again.severity)
        assertTrue(again.nudge!!, "back and forth" in again.nudge!! && "ask_user" in again.nudge!!)
        // 第 7 下不再重复说回来这条;第 8 下照阶梯提醒(离开前 5 下 + 回来 3 下)
        assertTrue(fine(g.nudge(MINUTE, wheel(9, 36))).isEmpty())
        assertEquals("fine_adjust", fine(g.nudge(MINUTE, wheel(9, 37))).single().code)
        // 再离开、再回来:回来这条只说一次,阶梯照旧
        g.nudge(null, other("晃儿"), "changed"); g.nudge(null, wheel(9, 37), "changed")
        assertTrue(fine(g.nudge(MINUTE, wheel(9, 38))).none { it.code == "fine_adjust_again" })
    }

    /** 只在一屏上调了一两下就离开再回来的不提醒(改错一格、看了眼别处)。 */
    @Test fun leavingAfterOnlyACoupleOfNudgesDoesNotWarnOnReturn() {
        val g = OperationGuards()
        g.show(wheel(9, 0))
        g.nudge(MINUTE, wheel(9, 1)); g.nudge(MINUTE, wheel(9, 2))
        g.nudge(null, other("别处"), "changed"); g.nudge(null, wheel(9, 2), "changed")
        assertTrue(fine(g.nudge(MINUTE, wheel(9, 3))).isEmpty())
    }

    /** 叫停后执行入口不再放动作(guards.stop 有值),Stop 键走的是任务取消,和守卫无关。 */
    @Test fun stopVerdictIsLatched() {
        val g = OperationGuards()
        g.show(wheel(9, 0))
        repeat(20) { g.nudge(MINUTE, wheel(9, it + 1)) }
        assertEquals(Severity.Stop, g.stop?.severity)
        assertEquals(JsonPrimitive(20), g.stop!!.evidence["count"])
    }
}
