package ai.xianhuang.agent.account

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DeveloperReportJournalTest {
    private val data = mutableMapOf<String, String>()
    private fun journal() = DeveloperReportJournal({ data[it] }, { key, value -> data[key] = value })

    @Test fun unknownResultRetriesUseStableKeyAcrossRestartAndIsolateOwnerAndConversation() {
        val key = journal().clientKey("a", "c")
        assertEquals(key, journal().clientKey("a", "c"))
        assertNotEquals(key, journal().clientKey("b", "c"))
        assertNotEquals(key, journal().clientKey("a", "other"))
        assertNull(journal().confirmed("a", "c"))
    }

    @Test fun partialIsNotReportedAndReceiptSurvivesRestart() {
        journal().saveReceipt("a", "c", "receipt")
        assertEquals("receipt", journal().receipt("a", "c"))
        assertNull(journal().confirmed("a", "c"))
        assertNull(journal().receipt("b", "c"))
    }

    @Test fun confirmationRequiresMatchingConversationAndReportIdAndSurvivesRestart() {
        val j = journal()
        assertThrows(IllegalArgumentException::class.java) { j.confirm("a", "c", DevReport(null, "c", true, null)) }
        assertThrows(IllegalArgumentException::class.java) { j.confirm("a", "c", DevReport("dr-1", "other", true, null)) }
        j.confirm("a", "c", DevReport("dr-1", "c", true, null))
        assertEquals("dr-1", journal().confirmed("a", "c")?.reportId)
        assertNull(journal().confirmed("b", "c"))
        assertNull(journal().confirmed("a", "other"))
    }

    @Test fun duplicateConcurrentClicksOnlySubmitOnce() = runTest {
        val j = journal()
        var sends = 0
        val jobs = List(8) {
            launch {
                j.singleFlight {
                    if (j.confirmed("a", "c") == null) {
                        sends++; delay(10)
                        j.confirm("a", "c", DevReport("dr-1", "c", true, null))
                    }
                }
            }
        }
        jobs.joinAll()
        assertEquals(1, sends)
    }
    private fun turn(runKey: String, status: String = "succeeded", endedAt: Long = 1L) =
        ai.xianhuang.agent.core.agent.Turn("hi", "ok", status, runKey = runKey, endedAt = endedAt)

    @Test fun progressFingerprintChangesOnNewTurnRunningOrFinishedButNotOnRepeat() {
        val one = listOf(turn("k1"))
        assertEquals(ReportProgress.of(one, null), ReportProgress.of(listOf(turn("k1")), null))
        assertNotEquals(ReportProgress.of(one, null), ReportProgress.of(one + turn("k2"), null))
        assertNotEquals(ReportProgress.of(one, null), ReportProgress.of(one, "live"))
        assertNotEquals(ReportProgress.of(listOf(turn("k1", "running", 0)), null), ReportProgress.of(one, null))
    }

    @Test fun sameProgressStaysReportedNewProgressStartsNewReportWithNewKey() {
        val j = journal()
        assertEquals(ReportAgain.Never, j.again("a", "c", "p1"))
        assertNull(j.begin("a", "c", "p1"))
        val k1 = j.clientKey("a", "c")
        j.saveReceipt("a", "c", "r1")
        j.confirm("a", "c", DevReport("dr-1", "c", false, "r1"))
        assertEquals(ReportAgain.Same, journal().again("a", "c", "p1"))
        assertEquals("dr-1", journal().begin("a", "c", "p1")?.reportId)
        assertEquals(k1, j.clientKey("a", "c"))

        assertEquals(ReportAgain.NewProgress, journal().again("a", "c", "p2"))
        assertNull(j.begin("a", "c", "p2"))
        val k2 = j.clientKey("a", "c")
        assertNotEquals(k1, k2)
        assertNull(j.receipt("a", "c"))
        assertNull(j.confirmed("a", "c"))
        // 新的一条还没确认时,界面仍显示上一条;中途失败重试沿用同一新键
        assertEquals("dr-1", j.latest("a", "c")?.reportId)
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", "p2"))
        j.saveReceipt("a", "c", "r2")
        assertNull(j.begin("a", "c", "p3"))
        assertEquals(k2, j.clientKey("a", "c"))
        assertEquals("r2", j.receipt("a", "c"))
        j.confirm("a", "c", DevReport("dr-2", "c", false, "r2"))
        assertEquals("dr-2", journal().latest("a", "c")?.reportId)
        // 上传后对话又有进展:按上传时的指纹判断,仍算新进展
        assertEquals(ReportAgain.NewProgress, journal().again("a", "c", "p3"))
        assertEquals(ReportAgain.Same, journal().again("a", "c", "p2"))

        assertNull(j.begin("a", "c", "p3"))
        val k3 = j.clientKey("a", "c")
        assertTrue(setOf(k1, k2, k3).size == 3)
    }

    @Test fun legacyRecordWithoutFingerprintMayReportAgainWithNewKey() {
        val j = journal()
        val old = j.clientKey("a", "c")
        j.confirm("a", "c", DevReport("dr-old", "c", true, null))
        assertEquals(ReportAgain.Unknown, journal().again("a", "c", "p"))
        assertNull(j.begin("a", "c", "p"))
        assertNotEquals(old, j.clientKey("a", "c"))
        assertEquals("dr-old", j.latest("a", "c")?.reportId)
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", "p"))
    }

    @Test fun repeatedReportsKeepBoundedHistoryAndDistinctKeys() {
        val j = journal()
        val keys = (1..30).map { n ->
            assertNull(j.begin("a", "c", "p$n"))
            j.clientKey("a", "c").also { j.confirm("a", "c", DevReport("dr-$n", "c", false, null)) }
        }
        assertEquals(30, keys.toSet().size)
        assertEquals("dr-30", j.latest("a", "c")?.reportId)
        assertEquals(ReportAgain.Same, j.again("a", "c", "p30"))
        val history = Json.parseToJsonElement(data.values.single()).jsonObject["history"]!!.jsonArray
        assertEquals(20, history.size)
        assertEquals("dr-29", history.last().jsonObject["reportId"]!!.jsonPrimitive.content)
    }
}
