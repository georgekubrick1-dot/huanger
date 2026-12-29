package ai.xianhuang.agent.core.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.16 小米 14 淘宝(代码推断、未见现场):首页那个假搜索框点了十几次,每次只有焦点变化(small_change),
 * 无效果计数被清零,守卫从没提醒过。同一落点连点、每下只有焦点变化:第 3、5 下提醒,第 7 下叫停。
 */
class SameTargetGuardTest {
    private val box = "com.taobao.taobao|textbox|搜索|[40, 180, 1040, 280]"

    private fun tapRepeatedly(g: OperationGuards, n: Int, target: String = box, kind: String = "small_change", focusOnly: Boolean = true) =
        (1..n).map { g.noteAction(target); g.effect(kind, focusOnly = focusOnly) }

    @Test fun sameBoxWithOnlySmallChangeWarnsAt3And5StopsAt7() {
        val out = tapRepeatedly(OperationGuards(), 7)
        val hits = out.withIndex().filter { it.value.any { v -> v.code == "repeating_action" } }
        assertEquals(listOf(3, 5, 7), hits.map { it.index + 1 })
        assertEquals(listOf(Severity.Warn, Severity.Warn, Severity.Stop), hits.map { h -> h.value.first { it.code == "repeating_action" }.severity })
        assertTrue(hits.first().value.first().nudge!!.isNotBlank())
    }

    @Test fun realChangesOrNoEffectAreLeftToOtherGuards() {
        // 元素表有变化(加载出新内容、翻页)的连点不算;没效果的连点由 no_progress 阶梯管
        assertTrue(tapRepeatedly(OperationGuards(), 8, focusOnly = false).flatten().none { it.code == "repeating_action" })
        assertTrue(tapRepeatedly(OperationGuards(), 3, kind = "no_effect", focusOnly = false).flatten().none { it.code == "repeating_action" })
    }

    @Test fun doneOrPlaceChangedResetsTheRun() {
        val g = OperationGuards()
        tapRepeatedly(g, 2)
        g.noteAction(box); assertTrue(g.effect("done").isEmpty())
        // 点开过(界面明显变了),回来再点同一处不算连点
        assertTrue(tapRepeatedly(g, 2).flatten().none { it.code == "repeating_action" })
        g.noteAction(box); g.effect("place_changed")
        assertTrue(tapRepeatedly(g, 2).flatten().none { it.code == "repeating_action" })
    }

    @Test fun differentTargetsOrUnknownTargetNeverCount() {
        val g = OperationGuards()
        val out = (1..8).map { g.noteAction(if (it % 2 == 0) box else "xy|5|20"); g.effect("small_change", focusOnly = true) }
        assertTrue(out.flatten().none { it.code == "repeating_action" })
        val u = OperationGuards()
        assertTrue((1..8).map { u.noteAction(null); u.effect("small_change", focusOnly = true) }.flatten().none { it.code == "repeating_action" })
    }
}
