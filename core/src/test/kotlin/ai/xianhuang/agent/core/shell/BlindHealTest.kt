package ai.xianhuang.agent.core.shell

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    /** 0.7.3.20 红米 13R 飞猪冷启动:首页切换时晃儿的屏空了约 2 秒,窗口自己回来,不该去重绑无障碍。 */
    @Test fun aStartingAppGetsTimeToReportItsWindows() {
        val w = watch()
        repeat(5) { assertFalse(w.read(true, spanMs = BlindWatch.OTHER_DISPLAY_SPAN_MS)); clock += 500 }
        assertFalse(w.read(false))
        // 一直空着、满 10 秒:照样去修
        repeat(10) { assertFalse(w.read(true, spanMs = BlindWatch.OTHER_DISPLAY_SPAN_MS)); clock += 1_000 }
        assertTrue(w.read(true, spanMs = BlindWatch.OTHER_DISPLAY_SPAN_MS))
    }

    /** 只有晃儿的屏空着、没空满 10 秒:还不算连接坏了;满了才算。所有屏都空的照旧 2 秒就算。 */
    @Test fun anEmptyScreenOfOursIsNotABrokenConnectionUntilTenSeconds() {
        val w = watch()
        repeat(9) { w.read(true, spanMs = BlindWatch.OTHER_DISPLAY_SPAN_MS); assertFalse(w.sustained); clock += 1_000 }
        clock += 1_000
        w.read(true, spanMs = BlindWatch.OTHER_DISPLAY_SPAN_MS); assertTrue(w.sustained)
        w.read(false); assertFalse(w.sustained)
        repeat(2) { w.read(true); assertFalse(w.sustained); clock += 1_000 }
        w.read(true); assertTrue(w.sustained)
    }

    private fun gap() = WindowGap(now = { clock })

    /** 0.7.3.20 vivo 抖音冷启动、换页:窗口空几秒自己回来,一来就接着读,不等满。 */
    @Test fun aWindowThatShowsUpLateIsWaitedForAndReadAtOnce() = runTest {
        val back = clock + 2_300
        assertTrue(gap().await(sleep = { clock += it }) { clock < back })
        assertTrue("一来就继续,最多晚一拍", clock - back < WindowGap.POLL_MS)
    }

    /** 一直空着:这一段一共只等一次上限,后面几次读屏不再各等一遍;窗口来过之后再空,重新算。 */
    @Test fun aScreenThatStaysEmptyIsWaitedForOnlyOnce() = runTest {
        val g = gap(); val t0 = clock
        assertFalse(g.await(sleep = { clock += it }) { true })
        assertTrue(clock - t0 in WindowGap.LIMIT_MS until WindowGap.LIMIT_MS + WindowGap.POLL_MS)
        val t1 = clock
        assertFalse(g.await(sleep = { clock += it }) { true })
        assertEquals(t1, clock)
        g.over()
        assertFalse(g.await(sleep = { clock += it }) { true })
        assertTrue(clock - t1 >= WindowGap.LIMIT_MS)
    }

    /** 窗口就在,或读不到的已经是别的缘故(所有屏都空、服务断开):一点不等。 */
    @Test fun nothingToWaitForCostsNothing() = runTest {
        val t0 = clock
        gap().await(sleep = { clock += it }) { false }
        assertEquals(t0, clock)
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

    /** C-3: 服务明确断连(immediate=true)不等 3 次阈值立即触发自愈，同时仍受冷却期和最大次数保护。 */
    @Test fun immediateTriggerHealsOnFirstReadWhileRespectingCooldownAndCap() {
        val w = watch()
        assertTrue(w.read(blind = true, immediate = true))
        w.healed(false)
        assertTrue(w.lost)
        // 冷却期内即使 immediate=true 也不反复自愈
        clock += 1_000
        assertFalse(w.read(blind = true, immediate = true))
        // 冷却期满后再试一次(达 MAX_HEALS=2)
        clock += BlindWatch.COOLDOWN_MS
        assertTrue(w.read(blind = true, immediate = true))
        w.healed(false)
        // 达到上限不再试
        clock += BlindWatch.COOLDOWN_MS * 2
        assertFalse(w.read(blind = true, immediate = true))
    }

    /** C-3: Step 1 前活性预检在健康时零开销返回 null，失明时直接执行自愈步骤。 */
    @Test fun preflightSkipsWhenHealthyAndHealsWhenBlind() = runTest {
        var stepRan = 0
        val healthy = BlindHeal.preflight(
            isBlind = { false },
            steps = listOf(HealStep("refresh_info") { stepRan++; HealStepResult.Done }),
            stillBlind = { false },
        )
        assertNull(healthy)
        assertEquals(0, stepRan)

        var blind = true
        val healed = BlindHeal.preflight(
            isBlind = { blind },
            steps = listOf(
                HealStep("refresh_info") { stepRan++; blind = false; HealStepResult.Done },
            ),
            stillBlind = { blind },
        )
        assertNotNull(healed)
        assertTrue(healed!!.healed)
        assertEquals(1, stepRan)
        assertEquals(listOf("refresh_info:healed"), healed.trail)
    }
}
