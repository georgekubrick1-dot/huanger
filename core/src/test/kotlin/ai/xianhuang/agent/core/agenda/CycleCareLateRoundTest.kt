package ai.xianhuang.agent.core.agenda

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 6300 上报(0.7.1.2):只记了一次经期,预计日已过一周(推迟期),旧推算直接跳到下个月,中间这一轮在回答和提醒里都没了;
 * 开启时还没读到任何日子就按今天 + 周期排了提醒。日期用相对「今天」的偏移,不写用户真实日期。
 */
class CycleCareLateRoundTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 3, 20)
    private fun ms(d: LocalDate, h: Int = 15) = d.atTime(h, 45).atZone(zone).toInstant().toEpochMilli()
    private fun profile(lastStart: LocalDate) =
        CycleProfile(cycleDays = 28, periodDays = 5, records = listOf(CycleRecord("r1", lastStart.toString())))

    @Test fun lateRoundStaysTheNextPredictionInsteadOfJumpingAMonth() {
        // 上次开始在 35 天前:28 天的预计日是 7 天前,这一轮推迟中
        val p = profile(today.minusDays(35))
        assertEquals(today.minusDays(7), CycleCareFollowup.nextPredictedStartDate(p, today))
        assertEquals(7, CycleCareFollowup.overdueDays(p, today))
    }

    @Test fun lateRoundSchedulesArrivalAskForItNotPrePeriodNextMonth() {
        val p = profile(today.minusDays(35))
        val (care, trigger) = CycleCareFollowup.planNext(p, CycleCareState(active = true), "c", ms(today), zone)
        assertEquals(CycleCareStage.ArrivalAsk, care.stage)
        assertEquals(today.minusDays(7).toString(), care.anchorDate)
        assertEquals(today.atTime(20, 30).atZone(zone).toInstant().toEpochMilli(), trigger!!.nextAtMs)
        // 过了今晚的轻问时刻:排到明晚
        val (_, late) = CycleCareFollowup.planNext(p, CycleCareState(active = true), "c", ms(today, 21), zone)
        assertEquals(today.plusDays(1).atTime(20, 30).atZone(zone).toInstant().toEpochMilli(), late!!.nextAtMs)
    }

    @Test fun aWholeMissedRoundRollsForwardOneRoundAtATime() {
        // 上次开始在 60 天前:第一轮(32 天前)整轮没记,只推到下一轮(4 天前),不再往后跳
        val p = profile(today.minusDays(60))
        assertEquals(today.minusDays(4), CycleCareFollowup.nextPredictedStartDate(p, today))
    }

    @Test fun upcomingRoundIsNotLate() {
        val p = profile(today.minusDays(10))
        assertEquals(today.plusDays(18), CycleCareFollowup.nextPredictedStartDate(p, today))
        assertEquals(0, CycleCareFollowup.overdueDays(p, today))
        val (care, _) = CycleCareFollowup.planNext(p, CycleCareState(active = true), "c", ms(today), zone)
        assertEquals(CycleCareStage.PrePeriodPrep, care.stage)
    }

    @Test fun staleExternalPredictionDoesNotHideTheLateRound() {
        // 美柚旧的预测窗口早于最近一次实测起点:不用它
        val p = profile(today.minusDays(35)).copy(externalWindows = listOf(
            CyclePredictionWindow(today.minusDays(40).toString(), today.minusDays(36).toString())))
        assertEquals(today.minusDays(7), CycleCareFollowup.nextPredictedStartDate(p, today))
    }

    @Test fun noRecordMeansStandbyInsteadOfAGuessedDate() {
        val (care, trigger) = CycleCareFollowup.planNext(CycleProfile(), CycleCareState(active = true), "c", ms(today), zone)
        assertEquals(CycleCareStage.Standby, care.stage)
        assertTrue(care.active)
        assertNull(care.anchorDate)
        assertNull(trigger)
    }

    @Test fun shortFollowupAfterPeriodTalkCarriesTheTopic() {
        assertTrue(CycleTopic.continues("记住我的经期，提前三天提醒我", "从美柚同步到的信息…", "11月去哪了？"))
        assertTrue(CycleTopic.continues("帮我看看", "经期这块已经接好了", "怎么直接到12月了"))
        // 这句自己就说了经期、上一轮不是经期、或者是长的新要求:不接
        assertFalse(CycleTopic.continues("记住我的经期", "好", "我11月的经期去哪了"))
        assertFalse(CycleTopic.continues("帮我点份外卖", "已下单", "11月去哪了？"))
        assertFalse(CycleTopic.continues("记住我的经期", "好", "帮我规划一下周末从武汉出发去宜昌两天的自驾路线和住宿"))
    }
}
