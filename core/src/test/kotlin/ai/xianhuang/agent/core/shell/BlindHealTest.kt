package ai.xianhuang.agent.core.shell

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 无障碍假连接(0.7.2.4 Redmi Note 13R):连续几次读屏都瞎才自愈,自愈按步骤核,修不好明确说断了。 */
class BlindHealTest {
    private var clock = 0L
    private fun watch() = BlindWatch(now = { clock })

    @Test fun oneOrTwoBlindReadsDoNotTriggerHealing() {
        val w = watch()
        assertFalse(w.read(true)); clock += 1_000
        assertFalse(w.read(true)); clock += 1_000
        // 第三次、且第一次瞎起已过 2 秒:该修了
        assertTrue(w.read(true))
        assertEquals(3, w.blindReads)
    }

    @Test fun quickPollsAreNotASustainedBlindness() {
        val w = watch()
        // 刚打开 App 时 0.5 秒一眼,连读 3 次也只过了 1 秒
        repeat(3) { assertFalse(w.read(true)); clock += 500 }
        clock += 500
        assertTrue(w.read(true))
    }

    @Test fun aReadableScreenResetsTheStreak() {
        val w = watch()
        w.read(true); clock += 1_500; w.read(true); clock += 1_500
        assertFalse(w.read(false))
        assertFalse(w.read(true)); clock += 1_500
        assertFalse(w.read(true))
    }

    @Test fun failedHealMarksLostUntilTheScreenIsReadableAgain() {
        val w = watch()
        repeat(2) { w.read(true); clock += 1_500 }
        assertTrue(w.read(true))
        w.healed(false)
        assertTrue(w.lost)
        // 冷却期内不再修,但仍是断了
        clock += 1_000
        repeat(5) { assertFalse(w.read(true)); clock += 1_000 }
        assertTrue(w.lost)
        // 读得到了:不再算断
        assertFalse(w.read(false))
        assertFalse(w.lost)
    }

    @Test fun healingIsRetriedAfterCooldownButOnlyUpToTheCap() {
        val w = watch()
        repeat(2) { w.read(true); clock += 1_500 }
        assertTrue(w.read(true)); w.healed(false)
        clock += BlindWatch.COOLDOWN_MS
        repeat(2) { w.read(true); clock += 1_500 }
        assertTrue(w.read(true)); w.healed(false)
        clock += BlindWatch.COOLDOWN_MS * 3
        repeat(5) { assertFalse(w.read(true)); clock += 1_500 }
        assertTrue(w.lost)
    }

    @Test fun successfulHealClearsLost() {
        val w = watch()
        repeat(2) { w.read(true); clock += 1_500 }
        assertTrue(w.read(true)); w.healed(true)
        assertFalse(w.lost)
        assertEquals(0, w.blindReads)
    }

    @Test fun healStopsAtTheFirstStepThatRestoresWindows() = runTest {
        var blind = true
        val ran = mutableListOf<String>()
        val out = BlindHeal.run(
            listOf(
                HealStep("refresh_info") { ran += "refresh_info"; blind = false; HealStepResult.Done },
                HealStep("rebind") { ran += "rebind"; HealStepResult.Done },
            ),
        ) { blind }
        assertTrue(out.healed)
        assertEquals(listOf("refresh_info"), ran)
        assertEquals(listOf("refresh_info:healed"), out.trail)
    }

    @Test fun healFallsThroughToRebindAndRecordsEveryStep() = runTest {
        var blind = true
        val out = BlindHeal.run(
            listOf(
                HealStep("refresh_info") { HealStepResult.Done },
                HealStep("rebind") { blind = false; HealStepResult.Done },
            ),
        ) { blind }
        assertTrue(out.healed)
        assertEquals(listOf("refresh_info:still_blind", "rebind:healed"), out.trail)
        assertEquals("result=healed reads=4 steps=refresh_info:still_blind,rebind:healed a11y_fix=none", out.detail(4, mapOf("a11y_fix" to "none")))
    }

    @Test fun skippedOrThrowingStepsDoNotStopTheOthersAndFailureIsReported() = runTest {
        var checks = 0
        val out = BlindHeal.run(
            listOf(
                HealStep("refresh_info") { throw IllegalStateException("binder") },
                HealStep("rebind") { HealStepResult.Skipped },
            ),
        ) { checks++; true }
        assertFalse(out.healed)
        assertEquals(listOf("refresh_info:failed", "rebind:skipped"), out.trail)
        // 没真做的步骤不去核
        assertEquals(0, checks)
        assertTrue(out.detail(3).startsWith("result=failed reads=3"))
    }
}
