package ai.xianhuang.agent.core.agenda

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CycleCareFollowupTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun msAt(date: String, h: Int, m: Int): Long =
        LocalDate.parse(date).atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    @Test fun fullFourStageDynamicRescheduleAndMaxTwoArrivalRetriesToStandby() {
        // 最近一次经期 2026-10-20 ~ 2026-10-24 (周期 28 天, 持续 5 天) -> 下次预测 2026-11-17
        val profile = CycleProfile(
            enabled = true,
            cycleDays = 28,
            periodDays = 5,
            records = listOf(CycleRecord(id = "r1", startDate = "2026-10-20", endDate = "2026-10-24")),
        )
        val initialCare = CycleCareState(active = true, eveningAskHm = "20:30")

        // 1. 2026-11-10 规划: 距预计日前2天(11-15 09:30)在未来 -> 排 PrePeriodPrep
        val (prepCare, prepTrigger) = CycleCareFollowup.planNext(
            profile = profile,
            care = initialCare,
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-10", 10, 0),
            zone = zone,
        )
        assertEquals(CycleCareStage.PrePeriodPrep, prepCare.stage)
        assertEquals("2026-11-17", prepCare.anchorDate)
        assertNotNull(prepTrigger)
        assertEquals("cycle:care#pre_period_prep", prepTrigger!!.id)
        assertEquals(msAt("2026-11-15", 9, 30), prepTrigger.nextAtMs)

        // 2. 11-15 09:35 PrePeriodPrep 触发发完提醒 -> 自动排到预计日当晚 11-17 20:30 ArrivalAsk
        val (ask0, ask0Trigger) = CycleCareFollowup.advanceAfterPromptOrDelay(
            profile = profile,
            care = prepCare,
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-15", 9, 35),
            zone = zone,
        )
        assertEquals(CycleCareStage.ArrivalAsk, ask0.stage)
        assertEquals(0, ask0.arrivalFollowupCount)
        assertEquals("cycle:care#arrival_ask", ask0Trigger!!.id)
        assertEquals(msAt("2026-11-17", 20, 30), ask0Trigger.nextAtMs)

        // 3. 11-17 晚还没来 -> 顺延 2 天 (第 1 次顺延, 11-19 20:30)
        val (ask1, ask1Trigger) = CycleCareFollowup.advanceAfterPromptOrDelay(
            profile = profile,
            care = ask0,
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-17", 20, 35),
            zone = zone,
        )
        assertEquals(CycleCareStage.ArrivalAsk, ask1.stage)
        assertEquals(1, ask1.arrivalFollowupCount)
        assertEquals(msAt("2026-11-19", 20, 30), ask1Trigger!!.nextAtMs)

        // 4. 11-19 晚还没来 -> 再顺延 2 天 (第 2 次顺延, 11-21 20:30)
        val (ask2, ask2Trigger) = CycleCareFollowup.advanceAfterPromptOrDelay(
            profile = profile,
            care = ask1,
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-19", 20, 35),
            zone = zone,
        )
        assertEquals(CycleCareStage.ArrivalAsk, ask2.stage)
        assertEquals(2, ask2.arrivalFollowupCount)
        assertEquals(msAt("2026-11-21", 20, 30), ask2Trigger!!.nextAtMs)

        // 5. 已达 MAX_ARRIVAL_RETRIES(2) 次后仍未确认 -> 转入 Standby 静默待命, 不再排新闹钟催问
        val (standby, standbyTrigger) = CycleCareFollowup.advanceAfterPromptOrDelay(
            profile = profile,
            care = ask2,
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-21", 20, 35),
            zone = zone,
        )
        assertEquals(CycleCareStage.Standby, standby.stage)
        assertNull(standbyTrigger)
    }

    @Test fun periodStartedSchedulesDay2CareThenEndAskAndRecalibratesNextCycle() {
        // 用户在 2026-11-16 提前报告「今天来了」(未填 endDate)
        val startedProfile = CycleProfile(
            enabled = true,
            cycleDays = 28,
            periodDays = 5,
            records = listOf(
                CycleRecord(id = "r1", startDate = "2026-10-20", endDate = "2026-10-24"),
                CycleRecord(id = "r2", startDate = "2026-11-16", endDate = null),
            ),
        )
        val careOnStart = CycleCareState(active = true, anchorDate = "2026-11-16", eveningAskHm = "21:00")

        // 第 1 天下午确认 -> 排次日(第 2 天 11-17) 11:30 Day2Care
        val (day2Care, day2Trigger) = CycleCareFollowup.planNext(
            profile = startedProfile,
            care = careOnStart,
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-16", 15, 0),
            zone = zone,
        )
        assertEquals(CycleCareStage.Day2Care, day2Care.stage)
        assertEquals("cycle:care#day2_care", day2Trigger!!.id)
        assertEquals(msAt("2026-11-17", 11, 30), day2Trigger.nextAtMs)

        // 第 2 天关怀触发后 -> 自动排到第 5 天(11-20) 21:00 EndAsk
        val (endAsk, endTrigger) = CycleCareFollowup.advanceAfterPromptOrDelay(
            profile = startedProfile,
            care = day2Care,
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-17", 11, 35),
            zone = zone,
        )
        assertEquals(CycleCareStage.EndAsk, endAsk.stage)
        assertEquals("cycle:care#end_ask", endTrigger!!.id)
        assertEquals(msAt("2026-11-20", 21, 0), endTrigger.nextAtMs)

        // 用户确认 11-20 结束 -> 间隔 27 天自动校准下一轮预计日 2026-12-13, 排入 12-11 09:30 PrePeriodPrep
        val endedProfile = startedProfile.copy(
            records = listOf(
                CycleRecord(id = "r1", startDate = "2026-10-20", endDate = "2026-10-24"),
                CycleRecord(id = "r2", startDate = "2026-11-16", endDate = "2026-11-20"),
            ),
        )
        val (nextPrep, nextPrepTrigger) = CycleCareFollowup.planNext(
            profile = endedProfile,
            care = endAsk.copy(endFollowupCount = 0),
            threadId = "conv-cycle",
            nowMs = msAt("2026-11-20", 21, 5),
            zone = zone,
        )
        assertEquals(CycleCareStage.PrePeriodPrep, nextPrep.stage)
        assertEquals("2026-12-13", nextPrep.anchorDate)
        val nextAtZdt = Instant.ofEpochMilli(nextPrepTrigger!!.nextAtMs).atZone(zone)
        assertTrue(nextAtZdt.toLocalDate() == LocalDate.parse("2026-12-11"))
    }

    private val t24Profile = CycleProfile(enabled = true, cycleDays = 28, periodDays = 5,
        records = listOf(CycleRecord(id = "r1", startDate = "2026-10-20", endDate = "2026-10-24")))

    private fun t24Planned() = CycleCareFollowup.planNext(t24Profile, CycleCareState(active = true), "c", msAt("2026-11-10", 10, 0), zone)

    @Test fun t24StageReachedAfterTheLastSkipIsCheckedToo() {
        // 经前提醒和来潮轻问都被删过;只允许推进 1 次:推进出的来潮轻问仍是删过的,转待命,不排回去
        val overrides = listOf(CycleCareOverride("2026-11-17", CycleCareStage.PrePeriodPrep), CycleCareOverride("2026-11-17", CycleCareStage.ArrivalAsk))
        val (care, t) = t24Planned().let { (c, tr) -> c.copy(overrides = overrides) to tr }
        val (next, trigger) = CycleCareFollowup.applyOverrides(t24Profile, care to t, "c", msAt("2026-11-10", 10, 0), zone, maxSkips = 1)
        assertNull(trigger)
        assertEquals(CycleCareStage.Standby, next.stage)
    }

    @Test fun t24StageReachedAfterTheLastSkipNotDeletedIsKept() {
        // 反例:只删了经前提醒,推进 1 次得到的来潮轻问照常排
        val overrides = listOf(CycleCareOverride("2026-11-17", CycleCareStage.PrePeriodPrep))
        val (care, t) = t24Planned().let { (c, tr) -> c.copy(overrides = overrides) to tr }
        val (next, trigger) = CycleCareFollowup.applyOverrides(t24Profile, care to t, "c", msAt("2026-11-10", 10, 0), zone, maxSkips = 1)
        assertEquals(CycleCareStage.ArrivalAsk, next.stage)
        assertEquals("cycle:care#arrival_ask", trigger!!.id)
    }
}
