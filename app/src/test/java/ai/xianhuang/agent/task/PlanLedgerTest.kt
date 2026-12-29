package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.trigger.PlanChat
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.rn.RnReminders
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.ui.biz.ReminderFeed
import ai.xianhuang.agent.ui.biz.ReminderRow
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanLedgerTest {
    private val dir: File = Files.createTempDirectory("ledger").toFile()

    @Test fun recordsNewConversationSourceAcrossInstances() {
        PlanLedger(dir).addChat(PlanChat("c1", "daily", "daily:1000", 1_000, "天气 · 11月15日"))
        val again = PlanLedger(dir)
        assertEquals("c1", again.venueOf("daily:1000"))
        assertEquals("daily", again.chats().single().triggerId)
        again.removePlan("daily")
        assertNull(PlanLedger(dir).venueOf("daily:1000"))
    }

    @Test fun noticeIsRecordedOncePerWindow() {
        val ledger = PlanLedger(dir)
        val n = PlanNotice("water", "water:5000", "thread-a", "该喝水了", 5_000, "run-1")
        assertTrue(ledger.addNotice(n))
        assertFalse(ledger.addNotice(n.copy(text = "again")))
        assertEquals(listOf(n), PlanLedger(dir).notices())
    }

    @Test fun corruptFileReadsAsEmptyAndIsKept() {
        File(dir, "plan-notices.json").writeText("{oops")
        assertEquals(emptyList<PlanNotice>(), PlanLedger(dir).notices())
        assertTrue(File(dir, "plan-notices.json.corrupt").isFile)
    }

    @Test fun inboxListsLedgerNoticesWithTheirOriginRunAndDedupesAgainstTheTriggerLedger() {
        val plan = TriggerDefinition("water", "thread-a", "喝水", 5_000, reminderText = "该喝水了", calendarTime = "08:00", calendarZone = "Asia/Shanghai")
        val window = TriggerWindow("water", 5_000, 5_000, state = TriggerWindowState.Delivered)
        val notice = PlanNotice("water", "water:5000", "thread-a", "该喝水了", 5_000, "run-1").row()
        val rows = ReminderFeed.merge(emptyList(), listOf(plan), listOf(window), notices = listOf(notice))
        assertEquals(1, rows.size)
        assertEquals("run-1", (rows.single() as ReminderRow.Local).originRun)
        val json = RnReminders.json(TriggerSnapshot(listOf(plan), listOf(window)), notices = listOf(notice))
        assertTrue(json.contains("\"originRun\":\"run-1\""))
    }

    @Test fun outOfPointsNoticeWithDeletedOriginHasNoThread() {
        val row = PlanNotice("daily", "daily:1", "", "没有执行", 1, kind = PlanNotice.KIND_OUT_OF_POINTS).row()
        assertEquals("", row.threadId)
    }
}
