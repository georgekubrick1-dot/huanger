package ai.xianhuang.agent.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordCloudQuotaTest {
    private fun body(message: String) = """{"error":{"code":"invalid_record","message":"$message","requestId":"r1"}}"""

    @Test fun quotaExceededIsRecognized() =
        assertTrue(RecordCloud.invalidRecord(body("quota exceeded")) is RecordCloud.QuotaExceeded)

    @Test fun recordTooLargeIsRecognized() =
        assertTrue(RecordCloud.invalidRecord(body("record too large")) is RecordCloud.RecordTooLarge)

    @Test fun otherInvalidRecordFallsBackToGenericFailure() {
        assertNull(RecordCloud.invalidRecord(body("bad archive")))
        assertNull(RecordCloud.invalidRecord("not json"))
        assertNull(RecordCloud.invalidRecord("""{"error":"x"}"""))
    }

    @Test fun holdIs24HoursAndStatusTextMatches() {
        assertEquals(24 * 3_600_000L, RecordCloud.QUOTA_FULL_HOLD_MS)
        assertEquals("云端空间已满时会自动替换最早的对话备份；这个对话暂时放不下，稍后重试", RecordCloud.QUOTA_FULL_STATUS)
    }

    @Test fun retryAfterHeaderIsSeconds() {
        assertEquals(3_000L, RecordCloud.retryAfterMs("3"))
        assertNull(RecordCloud.retryAfterMs(null))
        assertNull(RecordCloud.retryAfterMs("Wed, 21 Oct 2026 07:28:00 GMT"))
    }

    @Test fun deleteBackoffFollowsServerOrDoubles() {
        assertEquals(5_000L, RecordCloud.deleteBackoffMs(5_000L, 1))
        assertEquals(60_000L, RecordCloud.deleteBackoffMs(600_000L, 1))
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (1..7).map { RecordCloud.deleteBackoffMs(null, it) })
    }

    @Test fun evictedNoticeOnce() {
        assertEquals("已替换 2 条最早的云端备份；最近同步：11月14日 05:00", RecordCloud.evictedStatus(2, "最近同步：11月14日 05:00"))
        assertEquals("已替换 1 条最早的云端备份", RecordCloud.evictedStatus(1, ""))
    }
}
