package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.prompt.Feedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.0.1 抖音 g2-B3:首启「上滑查看更多视频」引导盖着首页,右上角搜索点了 5 次,每次都只有 small_change
 * (唱片在转),模型没认出引导层,最后转人工。同一控件连着点 N 次都只有小变化:提醒一次「可能有引导层挡着」。
 */
class CoveredTargetGuardTest {
    private val search = "com.ss.android.ugc.aweme|button|搜索|[888, 56, 969, 91]"

    private fun taps(g: OperationGuards, n: Int, target: String? = search, kind: String = "small_change", focusOnly: Boolean = false) =
        (1..n).map { g.noteAction(target); g.effect(kind, focusOnly = focusOnly) }

    private fun covered(out: List<List<GuardVerdict>>) =
        out.withIndex().filter { it.value.any { v -> v.code == "covered_target" } }.map { it.index + 1 }

    @Test fun thirdSmallChangeOnTheSameControlHintsAtAnOverlayOnce() {
        val out = taps(OperationGuards(), 6)
        assertEquals("只在第 3 下提醒一次", listOf(3), covered(out))
        val v = out[2].first { it.code == "covered_target" }
        assertEquals(Severity.Warn, v.severity)
        assertTrue(v.nudge!!.contains("3 times"))
        assertTrue(v.nudge!!.contains("first-run guide"))
    }

    @Test fun neverStopsTheTask() {
        val g = OperationGuards()
        taps(g, 10)
        assertEquals(null, g.stop)
    }

    @Test fun otherEffectsOrTargetsDoNotCount() {
        // 只有焦点变化的走 repeating_action;没效果的走 no_progress;明显变了是点开了
        assertTrue(covered(taps(OperationGuards(), 5, focusOnly = true)).isEmpty())
        assertTrue(covered(taps(OperationGuards(), 5, kind = "no_effect")).isEmpty())
        assertTrue(covered(taps(OperationGuards(), 5, kind = "done")).isEmpty())
        assertTrue("不知道落点不算", covered(taps(OperationGuards(), 5, target = null)).isEmpty())
        val g = OperationGuards()
        val alternating = (1..6).map { g.noteAction(if (it % 2 == 0) search else "xy|5|20"); g.effect("small_change") }
        assertTrue(covered(alternating).isEmpty())
    }

    @Test fun aRealChangeStartsOver() {
        val g = OperationGuards()
        taps(g, 2)
        g.noteAction(search); g.effect("done")
        assertTrue(covered(taps(g, 2)).isEmpty())
        assertEquals(listOf(1), covered(taps(g, 1)))
    }

    @Test fun hintTextIsGenericNotTiedToOneApp() {
        val text = Feedback.format("guard.covered_target", "count" to 4)
        assertTrue(text.contains("4 times"))
        assertTrue(!text.contains("抖音") && !text.contains("douyin", ignoreCase = true))
    }
}
