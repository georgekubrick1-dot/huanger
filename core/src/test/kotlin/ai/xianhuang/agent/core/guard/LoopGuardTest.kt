package ai.xianhuang.agent.core.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 兜圈提醒(开关 SpeedFlags.loopGuard → [OperationGuards] 的 trackTrail)。开着的用例移植自 Mika 826037f90(Apache-2.0);
 * 关着的用例钉住基线:同样的序列一条 same_state / state_cycle 都不出。
 */
class LoopGuardTest {
    private fun on(budget: Int? = null) = OperationGuards(budget, trackTrail = true)

    private fun walk(g: OperationGuards, seq: List<Long>, tag: String = "s") =
        seq.mapIndexed { i, h -> g.noteAction(); g.frame("$tag${i + 1}", h) }

    private fun loops(v: List<GuardVerdict>) = v.filter { it.code == "state_cycle" || it.code == "same_state" }

    @Test fun threeStateLoopWarnsAfterThreeRounds() {
        val g = on()
        g.frame("s0", 1L)
        // 1→2→3 转满三圈(轨迹攒到 9)时提醒兜圈;周期循环全程没有 same_state(由兜圈那条单独说)
        val verdicts = walk(g, listOf(2L, 3L, 1L, 2L, 3L, 1L, 2L, 3L))
        assertTrue(loops(verdicts.dropLast(1).flatten()).isEmpty())
        assertEquals(listOf("state_cycle"), verdicts.last().map { it.code })
        val v = verdicts.last().single()
        assertEquals(Severity.Warn, v.severity)
        assertTrue(v.nudge!!.contains("3 states"))
        assertNull(g.stop)
    }

    @Test fun twoStateLoopWarnsAtThreeAndFourRoundsThenStopsByBudget() {
        val g = on(budget = 30)
        g.frame("s0", 1L)
        // 步数上限 30 → 阶梯 [3, 4, max(6, 30/5)=6]:第 5 帧(3 圈)、第 7 帧(4 圈)提醒,第 11 帧(6 圈)叫停
        var stopAt = 0
        val warnAt = mutableListOf<Int>()
        for (i in 1..11) {
            g.noteAction()
            val v = g.frame("s$i", if (i % 2 == 1) 2L else 1L)
            if (v.any { it.code == "state_cycle" && it.severity == Severity.Warn }) warnAt += i
            if (g.stop != null) { stopAt = i; break }
        }
        assertEquals(listOf(5, 7), warnAt)
        assertEquals(11, stopAt)
        assertEquals("state_cycle", g.stop?.code)
    }

    @Test fun irregularReturnToTheSameScreenWarnsOnTheThirdVisit() {
        val g = on()
        g.frame("s0", 1L)
        // 每次经不同的新页面回到同一屏(不构成周期):第二次到 1 不提醒,第三次提醒
        val first = walk(g, listOf(2L, 3L, 4L, 1L), "a").flatten()
        assertTrue(first.toString(), loops(first).isEmpty())
        val second = walk(g, listOf(5L, 6L, 7L), "b").flatten()
        assertTrue(second.toString(), second.isEmpty())
        g.noteAction()
        val last = g.frame("c", 1L)
        assertEquals(listOf("same_state"), last.map { it.code })
        assertEquals(Severity.Warn, last.single().severity)
    }

    @Test fun goingBackAndForthOnceIsNotALoop() {
        val g = on()
        g.frame("s0", 1L)
        // 进详情再退回来一两次是正常操作:不提醒
        assertTrue(loops(walk(g, listOf(2L, 1L, 2L)).flatten()).isEmpty())
    }

    @Test fun reachingANewScreenClearsTheCycleCount() {
        val g = on()
        g.frame("s0", 1L)
        // 1↔2 转了两圈半后到了新的一屏 9:圈数从头算,再转两圈也不提醒
        val v = walk(g, listOf(2L, 1L, 2L, 9L, 1L, 2L, 1L, 2L)).flatten()
        assertTrue(v.toString(), loops(v).isEmpty())
    }

    @Test fun lookingWithoutActingNeverCountsAsALoop() {
        val g = on()
        // 只读屏不动手:界面自己在两屏之间变(轮播、加载),相邻相同的不重复记,不动作也不提醒「没有效果」
        val v = (1..20).flatMap { g.frame("look-$it", 7L) }
        assertTrue(v.isEmpty())
    }

    @Test fun offKeepsBaselineForTheSameSequences() {
        // 关着(默认):上面三种序列一条兜圈/回访提醒都不出,也不叫停
        val three = OperationGuards()
        three.frame("s0", 1L)
        assertTrue(loops(walk(three, listOf(2L, 3L, 1L, 2L, 3L, 1L, 2L, 3L)).flatten()).isEmpty())

        val two = OperationGuards(30)
        two.frame("s0", 1L)
        val seq = (1..40).map { if (it % 2 == 1) 2L else 1L }
        assertTrue(loops(walk(two, seq).flatten()).isEmpty())
        assertNull(two.stop)

        val revisit = OperationGuards()
        revisit.frame("s0", 1L)
        assertTrue(loops(walk(revisit, listOf(2L, 3L, 4L, 1L, 5L, 6L, 7L, 1L)).flatten()).isEmpty())
    }

    @Test fun onAndOffAgreeOnEverythingElse() {
        // 没有回访、没有兜圈的序列:开和关给出的结论逐条相同(无效果、没到新状态这些阶梯不受开关影响)
        fun run(g: OperationGuards): List<String> {
            g.frame("f0", 42L)
            val same = (1..12).flatMap { g.noteAction(); g.frame("f$it", 42L) }
            return same.map { "${it.code}:${it.severity}:${it.evidence}" } + listOf("stop=${g.stop?.code}")
        }
        assertEquals(run(OperationGuards()), run(on()))
    }
}
