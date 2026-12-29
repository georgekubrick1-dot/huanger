package ai.xianhuang.agent.core.agenda

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 0727 gap7 s4-hhealth-2(荣耀运动健康):App 平均周期 22 天、最近一次 11-14 开始,屏上「距预测经期 5 天」= 11-29。
 * 旧逻辑要求外部预测晚于最近起点 21 天以上,11-29 被丢掉,退回自己推算 12-11,模型照着答错。
 * 日期用相对「今天」的偏移。
 */
class CycleCareShortAppCycleTest {
    private val today = LocalDate.of(2026, 3, 20)
    private val lastStart = today.minusDays(10)
    private fun profile(vararg w: CyclePredictionWindow) = CycleProfile(
        cycleDays = 22, periodDays = 5,
        records = listOf(CycleRecord("r1", lastStart.toString())),
        externalWindows = w.toList(),
    )

    @Test fun appPredictionWithinTwentyOneDaysOfLastStartIsUsed() {
        val app = lastStart.plusDays(15)
        val p = profile(CyclePredictionWindow(app.toString(), app.plusDays(4).toString(), source = "honor_health"))
        assertEquals(app, CycleCareFollowup.nextPredictedStartDate(p, today))
    }

    @Test fun windowInsideTheRecordedPeriodIsStillIgnored() {
        // 预测窗口落在这次经期里面(旧的那一轮):不当下一次
        val stale = lastStart.plusDays(2)
        val p = profile(CyclePredictionWindow(stale.toString(), stale.plusDays(4).toString(), source = "honor_health"))
        assertEquals(lastStart.plusDays(22), CycleCareFollowup.nextPredictedStartDate(p, today))
    }
}
