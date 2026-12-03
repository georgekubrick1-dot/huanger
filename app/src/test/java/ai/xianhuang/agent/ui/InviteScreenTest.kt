package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.GrabResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class InviteScreenTest {
    private val now = java.time.Instant.parse("2026-11-07T15:30:00Z").toEpochMilli() // 北京 11-07 23:30

    @Test fun nextReleaseText_relativeDays() {
        assertEquals("明天 00:00", nextReleaseText(java.time.Instant.parse("2026-11-07T16:00:00Z").toEpochMilli(), now))
        assertEquals("今天 23:45", nextReleaseText(java.time.Instant.parse("2026-11-07T15:45:00Z").toEpochMilli(), now))
        assertEquals("11月10日 09:30", nextReleaseText(java.time.Instant.parse("2026-11-10T01:30:00Z").toEpochMilli(), now))
    }

    @Test fun grabResult_parse() {
        fun p(s: String) = GrabResult.parse(Json.parseToJsonElement(s).jsonObject)
        assertEquals(GrabResult.Got("AB12CD"), p("""{"code":"AB12CD"}"""))
        assertEquals(GrabResult.Got("AB12CD"), p("""{"code":"AB12CD","again":true}"""))
        assertEquals(GrabResult.SoldOut(1794067200000, "抢完了"),
            p("""{"code":null,"waitlisted":true,"nextReleaseAt":1794067200000,"message":"抢完了"}"""))
        // 老网关没有 nextReleaseAt
        assertEquals(GrabResult.SoldOut(0, "今天的名额抢完了"), p("""{"code":null,"waitlisted":true,"message":"今天的名额抢完了"}"""))
    }
}
