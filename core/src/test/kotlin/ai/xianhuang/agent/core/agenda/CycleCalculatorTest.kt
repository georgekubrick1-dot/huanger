package ai.xianhuang.agent.core.agenda

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CycleCalculatorTest {
    @Test fun recordedPeriodOverridesPredictedAndComputesDayOfPeriod() {
        val profile = CycleProfile(
            enabled = true,
            cycleDays = 28,
            periodDays = 5,
            records = listOf(
                CycleRecord(id = "r1", startDate = "2026-10-01", endDate = "2026-10-06", source = "manual"),
            ),
        )
        val day1 = CycleCalculator.evaluate(profile, LocalDate.parse("2026-10-01"))
        assertNotNull(day1)
        assertEquals(CyclePhaseKind.RecordedPeriod, day1!!.kind)
        assertEquals(1, day1.dayOfPeriod)
        assertEquals("manual", day1.sourceLabel)

        val day6 = CycleCalculator.evaluate(profile, LocalDate.parse("2026-10-06"))
        assertEquals(CyclePhaseKind.RecordedPeriod, day6?.kind)
        assertEquals(6, day6?.dayOfPeriod)
    }

    @Test fun adaptiveMeanCycleLengthAndPhasesAreProjectedAccurately() {
        // 两次间隔均为 30 天 -> 自适应周期应为 30 天，下次预测起点为 2026-11-30
        val profile = CycleProfile(
            enabled = true,
            cycleDays = 28,
            periodDays = 5,
            records = listOf(
                CycleRecord(id = "r1", startDate = "2026-10-01"),
                CycleRecord(id = "r2", startDate = "2026-10-31"),
            ),
        )
        assertEquals(30, CycleCalculator.effectiveCycleDays(profile))

        val nextStart = CycleCalculator.evaluate(profile, LocalDate.parse("2026-11-30"))
        assertEquals(CyclePhaseKind.PredictedPeriod, nextStart?.kind)
        assertEquals(1, nextStart?.dayOfPeriod)
        assertEquals(0, nextStart?.daysUntilNextPeriod)

        // 周期 30 天 -> ovulationIndex = 16 -> 2026-10-31 + 16 天 = 2026-11-16
        val ovulDay = CycleCalculator.evaluate(profile, LocalDate.parse("2026-11-16"))
        assertEquals(CyclePhaseKind.OvulationDay, ovulDay?.kind)

        val ovulWin = CycleCalculator.evaluate(profile, LocalDate.parse("2026-11-14"))
        assertEquals(CyclePhaseKind.OvulationWindow, ovulWin?.kind)

        // 下次经期前 2 天 -> 经前关怀
        val pms = CycleCalculator.evaluate(profile, LocalDate.parse("2026-11-28"))
        assertEquals(CyclePhaseKind.PmsCare, pms?.kind)
        assertEquals(2, pms?.daysUntilNextPeriod)
    }

    @Test fun externalMeiyouWindowsAndPrivacyModesBehaveProperly() {
        val profile = CycleProfile(
            enabled = true,
            privacy = CyclePrivacyMode.Discreet,
            externalWindows = listOf(
                CyclePredictionWindow(
                    startDate = "2026-12-05",
                    endDate = "2026-12-09",
                    phase = CyclePhaseKind.PredictedPeriod,
                    source = "meiyou",
                ),
            ),
        )
        val ext = CycleCalculator.evaluate(profile, LocalDate.parse("2026-12-05"))
        assertEquals(CyclePhaseKind.PredictedPeriod, ext?.kind)
        assertEquals(1, ext?.dayOfPeriod)
        assertEquals("meiyou", ext?.sourceLabel)

        val care = CycleCalculator.carePrompt(ext, profile.privacy)
        assertNotNull(care)
        assertTrue(care!!.discreet)
        assertEquals(CycleCareCode.PredictedArrival, care.code)

        // Hidden 模式完全静默
        val hidden = profile.copy(privacy = CyclePrivacyMode.Hidden)
        assertNull(CycleCalculator.evaluate(hidden, LocalDate.parse("2026-12-05")))
        assertTrue(CycleCalculator.range(hidden, LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-10")).isEmpty())
    }

    @Test fun privacyModeCyclesThroughThreeStates() {
        assertEquals(CyclePrivacyMode.Discreet, CyclePrivacyMode.Full.next())
        assertEquals(CyclePrivacyMode.Hidden, CyclePrivacyMode.Discreet.next())
        assertEquals(CyclePrivacyMode.Full, CyclePrivacyMode.Hidden.next())
    }
}
