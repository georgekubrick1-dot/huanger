package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.agent.StopRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同一屏、同一个落点做了又做、界面变过又原样回来(same_spot)。默认生效,不看开关 loopGuard。
 * 场景取自 0.7.2.1 正式服 S23 时钟:建闹钟页点「设置日期」→ 选 23 日 → 点完成 → 回到建闹钟页日期没变 → 再点「设置日期」。
 * 屏的指纹是编的。
 */
class SameSpotGuardTest {
    private val form = 1L; private val picker = 2L; private val picked = 3L
    private val date = "com.sec.android.app.clockpackage|Button|设置日期|[60,880,1020,960]"
    private var n = 0

    /** 做一下、之后界面到了 [to];[effect] 给了就先报动作的实际效果(和执行入口一样)。 */
    private fun OperationGuards.step(target: String?, to: Long, effect: String? = "changed"): List<GuardVerdict> {
        noteAction(target)
        return (effect?.let { effect(it) }.orEmpty()) + frame("f${++n}", to)
    }

    /** 选日期的一遍:点「设置日期」、选日子、点完成,回到建闹钟页。返回点「设置日期」那一下的结论。 */
    private fun OperationGuards.round(effect: String? = "changed"): List<GuardVerdict> {
        val v = step(date, picker, effect)
        step("pkg|Button|23|[500,900,560,960]", picked, effect)
        step("pkg|Button|完成|[800,1500,1000,1560]", form, effect)
        return v
    }

    private fun spots(v: List<GuardVerdict>) = v.filter { it.code == "same_spot" }

    @Test fun clockDatePickerLoopWarnsOnTheThirdAndFifthRoundAndStopsOnTheSeventh() {
        for (effect in listOf("changed", null)) {
            val g = OperationGuards(Int.MAX_VALUE)
            g.frame("f0", form)
            val rounds = (1..7).map { g.round(effect) }
            assertTrue("头两遍不提醒(改错了重选一次是正常的)", spots(rounds[0] + rounds[1]).isEmpty())
            assertEquals(listOf(3, 5, 7), rounds.indices.filter { spots(rounds[it]).isNotEmpty() }.map { it + 1 })
            val warn = spots(rounds[2]).single()
            assertEquals(Severity.Warn, warn.severity)
            assertTrue(warn.nudge!!, "3 times" in warn.nudge!! && "Ways out" in warn.nudge!!)
            assertEquals(Severity.Warn, spots(rounds[4]).single().severity)
            assertEquals(Severity.Stop, spots(rounds[6]).single().severity)
            assertEquals("same_spot", g.stop?.code)
            // 收尾的话里说清卡在哪个控件上
            val end = StopRules.guard(g.stop!!)
            assertTrue(end.reason, "设置日期" in end.reason && "回到原样" in end.reason)
        }
    }

    @Test fun itIsOnByDefaultAndTheLoopSwitchDoesNotChangeIt() {
        fun run(g: OperationGuards): List<Int> {
            g.frame("f0", form)
            return (1..7).filter { spots(g.round()).isNotEmpty() }
        }
        assertEquals(listOf(3, 5, 7), run(OperationGuards()))
        assertEquals(listOf(3, 5, 7), run(OperationGuards(trackTrail = true)))
    }

    @Test fun goingThroughItemsOneByOneIsNeverCounted() {
        // 列表页同一个位置的「下一条」,每次都到一个新的详情页:做多少遍都不算
        val g = OperationGuards()
        g.frame("f0", form)
        val v = (1..12).flatMap { i -> g.step(date, 100L + i) + g.step("pkg|Button|返回|[0,0,80,80]", form) }
        assertTrue(v.toString(), spots(v).isEmpty())
        assertNull(g.stop)
    }

    @Test fun reachingSomethingNewStartsTheCountOver() {
        val g = OperationGuards()
        g.frame("f0", form)
        repeat(2) { g.round() }
        assertEquals(1, spots(g.round()).size)
        // 第 4 遍换了个办法,到了新的一屏(比如日期真的变了),再回来:从头数,接着两遍不提醒
        g.step(date, picker); g.step("pkg|Button|下个月|[900,700,960,760]", 50L); g.step("pkg|Button|完成|[800,1500,1000,1560]", form)
        assertTrue(spots(g.round()).isEmpty())
        assertEquals(1, spots(g.round()).size)
        assertNull(g.stop)
    }

    @Test fun differentControlsOnTheSameScreenAreCountedSeparately() {
        val g = OperationGuards()
        g.frame("f0", form)
        // 同一屏上轮着点不同的控件(各自弹出再收起):每个控件各数各的
        val v = (1..2).flatMap {
            g.step(date, picker) + g.step(null, form) + g.step("pkg|Button|闹钟声音|[60,1180,1020,1260]", 7L) + g.step(null, form)
        }
        assertTrue(v.toString(), spots(v).isEmpty())
    }

    @Test fun tapsThatChangeNothingAreLeftToTheNoEffectRule() {
        val g = OperationGuards()
        g.frame("f0", form)
        // 点了界面一点没变:不算「变过又回来」,由无效果那条提醒(第 3 下)
        val v = (1..3).flatMap { g.step(date, form, effect = "no_effect") }
        assertTrue(spots(v).isEmpty())
        assertEquals(listOf("no_progress"), v.map { it.code })
    }

    @Test fun actionsWithoutAKnownTargetAreNotCounted() {
        val g = OperationGuards()
        g.frame("f0", form)
        val v = (1..8).flatMap { g.step(null, picker) + g.step(null, form) }
        assertTrue(spots(v).isEmpty())
    }

    @Test fun unlimitedTasksStillHaveTheLoopSafetyNet() {
        // 正常任务不设步数上限(Int.MAX_VALUE):兜圈的安全网按 60 步算,到第 12 圈叫停(以前门槛是几亿,永远到不了)
        val g = OperationGuards(Int.MAX_VALUE, trackTrail = true)
        g.frame("f0", 1L)
        var stopAt = 0
        for (i in 1..40) {
            g.noteAction(); g.frame("s$i", if (i % 2 == 1) 2L else 1L)
            if (g.stop != null) { stopAt = i; break }
        }
        assertEquals("state_cycle", g.stop?.code)
        assertEquals(23, stopAt)
        assertTrue(StopRules.guard(g.stop!!).reason, "来回" in StopRules.guard(g.stop!!).reason)
    }

    @Test fun unlimitedTasksAreNotStoppedForRevisitingAHubWhileReachingNewPages() {
        // 不设步数上限的任务逐条处理:一次次经新页面回到同一个列表页,提醒可以有,不叫停
        val g = OperationGuards(Int.MAX_VALUE, trackTrail = true)
        g.frame("f0", 1L)
        for (i in 1..40) { g.step(null, 100L + i, effect = null); g.step(null, 1L, effect = null) }
        assertNull(g.stop)
    }
}
