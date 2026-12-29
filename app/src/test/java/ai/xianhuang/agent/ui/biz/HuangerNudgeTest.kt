package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaStatus
import ai.xianhuang.agent.core.agenda.CyclePrivacyMode
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.agenda.InboxProposal
import ai.xianhuang.agent.core.agenda.ProposalState
import ai.xianhuang.agent.task.SuperAgendaStore
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HuangerNudgeTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    // 2026-11-25 是周三
    private fun at(day: Int, hour: Int) = ZonedDateTime.of(2026, 11, day, hour, 0, 0, 0, zone)

    @Test fun everyCandidateIsAShortActionPhrase() {
        NudgePage.entries.forEach { page ->
            val all = HuangerNudgeRules.candidates(page)
            assertTrue(all.isNotEmpty())
            all.forEach { p ->
                assertTrue("$page「$p」应为 2..8 字", p.length in HuangerNudgeRules.MIN_CHARS..HuangerNudgeRules.MAX_CHARS)
                assertFalse("$p 不应带标点结尾", p.last() in "，。！？,.!?")
            }
        }
        assertEquals("要记日程、设提醒，按住直接说", HuangerNudgeRules.text("记日程、设提醒"))
    }

    @Test fun phraseAlwaysComesFromThePageCandidates() {
        for (page in NudgePage.entries) for (hour in 0..23) for (weekend in listOf(true, false))
            for (tab in listOf(null) + DiscoverTab.entries) for (n in listOf(0, 3)) {
                val c = NudgeContext(page, hour, weekend, tab, agendaToday = n, pendingProposals = n,
                    cycleTracked = n > 0, cycleSensitiveToday = n > 0, friendsUnread = n)
                assertTrue(HuangerNudgeRules.phrase(c) in HuangerNudgeRules.candidates(page))
            }
    }

    @Test fun planPhrasesFollowPageContent() {
        fun plan(c: NudgeContext.() -> NudgeContext) = HuangerNudgeRules.phrase(NudgeContext(NudgePage.Plan, 9).c())
        assertEquals("记日程、设提醒", plan { this })
        assertEquals("改日程、加提醒", plan { copy(agendaToday = 2) })
        assertEquals("管经期", plan { copy(agendaToday = 2, cycleTracked = true, cycleSensitiveToday = true) })
        // 低调模式不在气泡里写「经期」
        assertEquals("改日程、加提醒", plan { copy(agendaToday = 2, cycleTracked = true, cycleSensitiveToday = true, cycleDiscreet = true) })
        // 不在经期前后不提
        assertEquals("记日程、设提醒", plan { copy(cycleTracked = true) })
        assertEquals("把通知记进日程", plan { copy(pendingProposals = 1, cycleTracked = true, cycleSensitiveToday = true) })
    }

    @Test fun otherPagesPhrases() {
        fun p(page: NudgePage, hour: Int = 15, weekend: Boolean = false, tab: DiscoverTab? = null, unread: Int = 0) =
            HuangerNudgeRules.phrase(NudgeContext(page, hour, weekend, tab, friendsUnread = unread))
        assertEquals("找家店吃饭", p(NudgePage.Discover, hour = 12))
        assertEquals("找附近好店", p(NudgePage.Discover, hour = 15, tab = DiscoverTab.Shops))
        assertEquals("排个周末路线", p(NudgePage.Discover, weekend = true))
        assertEquals("排一条路线", p(NudgePage.Discover, tab = DiscoverTab.Routes))
        assertEquals("排个周末路线", p(NudgePage.Discover, tab = DiscoverTab.Routes, weekend = true))
        assertEquals("找个搭子", p(NudgePage.Discover, hour = 12, tab = DiscoverTab.People))
        assertEquals("看看谁找我", p(NudgePage.Friends, unread = 3))
        assertEquals("约晃友出去玩", p(NudgePage.Friends))
        assertEquals("查剩余点数", p(NudgePage.Me))
    }

    @Test fun timingNeedsDwellQuietAndCooldown() {
        val t = HuangerNudgeTiming
        fun ready(now: Long, entered: Long = 0, touch: Long = 0, pressing: Boolean = false, blocked: Boolean = false,
                  shown: Boolean = false, last: Long? = null) = t.ready(now, entered, touch, pressing, blocked, shown, last)
        assertFalse(ready(1_999))
        assertTrue(ready(2_000))
        // 刚滚动/点过
        assertFalse(ready(5_000, touch = 4_000))
        assertTrue(ready(6_000, touch = 4_000))
        assertFalse(ready(9_000, pressing = true))
        assertFalse(ready(9_000, blocked = true))
        // 同一次进入只冒一次
        assertFalse(ready(9_000, shown = true))
        // 全局冷却 10 分钟
        assertFalse(ready(600_000, last = 1_000))
        assertTrue(ready(601_000, last = 1_000))
        assertFalse(t.expired(shownAt = 1_000, now = 5_999))
        assertTrue(t.expired(shownAt = 1_000, now = 6_000))
    }

    @Test fun contextFromAppData() {
        val now = at(25, 9)
        val todayMs = now.withHour(20).toInstant().toEpochMilli()
        val agenda = listOf(
            AgendaItem(id = "a", threadId = "c", title = "开会", atMs = todayMs, createdAtMs = 0),
            AgendaItem(id = "b", threadId = "c", title = "已办", atMs = todayMs, createdAtMs = 0, status = AgendaStatus.DONE),
            AgendaItem(id = "c", threadId = "c", title = "明天", atMs = todayMs + 86_400_000L, createdAtMs = 0),
        )
        val snap = SuperAgendaStore.Snapshot(
            proposals = listOf(InboxProposal(id = "p", dedupKey = "k", title = "评审", state = ProposalState.Dismissed)),
        )
        val c = NudgeContexts.of(NudgePage.Plan, now, agenda = agenda, superAgenda = snap)
        assertEquals(1, c.agendaToday)
        assertEquals(0, c.pendingProposals)
        assertFalse(c.cycleTracked)
        assertFalse(c.weekend)
        assertEquals("改日程、加提醒", HuangerNudgeRules.phrase(c))

        // 正在经期:提「管经期」;隐藏时不提
        val cycle = CycleProfile(records = listOf(CycleRecord(id = "r", startDate = now.toLocalDate().minusDays(1).toString())))
        val inPeriod = NudgeContexts.of(NudgePage.Plan, now, superAgenda = SuperAgendaStore.Snapshot(cycle = cycle))
        assertTrue(inPeriod.cycleTracked && inPeriod.cycleSensitiveToday)
        assertEquals("管经期", HuangerNudgeRules.phrase(inPeriod))
        val hidden = NudgeContexts.of(NudgePage.Plan, now, superAgenda = SuperAgendaStore.Snapshot(cycle = cycle.copy(privacy = CyclePrivacyMode.Hidden)))
        assertFalse(hidden.cycleTracked)

        assertTrue(NudgeContexts.of(NudgePage.Discover, at(27, 18)).weekend)
        assertFalse(NudgeContexts.of(NudgePage.Discover, at(27, 16)).weekend)
        assertTrue(NudgeContexts.of(NudgePage.Discover, at(29, 10)).weekend)
    }
}
