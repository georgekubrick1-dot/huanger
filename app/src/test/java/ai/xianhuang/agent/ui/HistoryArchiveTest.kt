package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 历史记录里的归档:普通列表 / 归档视图怎么分、哪行能左滑、归档视图怎么分组、搜索按归档筛。 */
class HistoryArchiveTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli() + 3_600_000

    private fun row(id: String, start: Int = 0, archivedAt: Long? = null, current: Boolean = false, running: Boolean = false, saved: Boolean = true) =
        TopicRow(id, start, id, 0L, pinned = false, running = running, current = current, archivedAt = archivedAt, saved = saved)

    @Test fun archivedRowsLeaveTheListButTheOpenOneStays() {
        val (active, archived) = splitArchived(listOf(row("a"), row("b", archivedAt = 5), row("c", archivedAt = 9), row("d", archivedAt = 1, current = true)))
        assertEquals(listOf("a", "d"), active.map { it.conversationId })
        assertEquals(listOf("c", "b"), archived.map { it.conversationId })
    }

    @Test fun onlyTheLastTopicOfASavedIdleConversationSwipes() {
        assertTrue(canSwipeArchive(row("a", start = 3), lastStart = 3))
        assertFalse(canSwipeArchive(row("a", start = 0), lastStart = 3))
        assertFalse(canSwipeArchive(row("a", running = true), lastStart = 0))
        assertFalse(canSwipeArchive(row("a", saved = false), lastStart = 0))
        assertFalse(canSwipeArchive(row("a", archivedAt = 1), lastStart = 0))
    }

    @Test fun archiveViewGroupsByWeekMonthAndEarlier() {
        val now = at(2026, 11, 13) // 周五
        val rows = listOf(row("w", archivedAt = at(2026, 11, 10)), row("m", archivedAt = at(2026, 11, 2)), row("e", archivedAt = at(2026, 10, 30)), row("none"))
        val groups = archiveGroups(rows, now, zone)
        assertEquals(listOf(ArchivePeriod.ThisWeek, ArchivePeriod.ThisMonth, ArchivePeriod.Earlier), groups.map { it.first })
        assertEquals(listOf("e", "none"), groups.last().second.map { it.conversationId })
    }

    @Test fun searchPoolFollowsTheArchiveFilter() {
        val active = listOf(row("a"), row("d", archivedAt = 1, current = true))
        val archived = listOf(row("b", archivedAt = 5))
        assertEquals(setOf("a", "d", "b"), searchPool(active, archived, SearchArchiveFilter.All).map { it.conversationId }.toSet())
        assertEquals(listOf("a"), searchPool(active, archived, SearchArchiveFilter.Active).map { it.conversationId })
        assertEquals(setOf("b", "d"), searchPool(active, archived, SearchArchiveFilter.Archived).map { it.conversationId }.toSet())
    }
}
