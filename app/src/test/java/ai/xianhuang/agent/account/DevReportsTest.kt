package ai.xianhuang.agent.account

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DevReportsTest {
    @Test fun bodyCloudReportCarriesOnlyIdDescriptionVersionAndKey() {
        val b = DevReports.body("conv-1", "  卡在登录页  ", "0.6.9-beta.2", "abcdef1234567890", null)
        assertEquals("conv-1", b["conversation"]!!.jsonPrimitive.content)
        assertEquals("卡在登录页", b["description"]!!.jsonPrimitive.content)
        assertEquals("0.6.9", b["appVersion"]!!.jsonPrimitive.content)
        assertEquals("abcdef1234567890", b["clientKey"]!!.jsonPrimitive.content)
        assertNull(b["recordId"])
        assertNull(b["archive"])
    }

    @Test fun bodyDropsBlankDescriptionUnknownVersionAndCapsLength() {
        val b = DevReports.body("c", "   ", "dev", "abcdef1234567890", "rec-1")
        assertNull(b["description"]); assertNull(b["appVersion"])
        assertEquals("rec-1", b["recordId"]!!.jsonPrimitive.content)
        val long = DevReports.body("c", "x".repeat(900), "0.6.9", "abcdef1234567890", null)
        assertEquals(DevReports.DESCRIPTION_MAX, long["description"]!!.jsonPrimitive.content.length)
    }

    @Test fun parseReadsReportIdAndConversation() {
        val res = Json.parseToJsonElement("""{"report":{"id":"dr-1","conversation":"conv-1","status":"RECEIVED"}}""").jsonObject
        assertEquals(DevReport("dr-1", "conv-1", cloud = true, receipt = null), DevReports.parse(res, cloud = true, receipt = null))
        assertThrows(IllegalArgumentException::class.java) { DevReports.parse(JsonObject(emptyMap()), true, null) }
    }

    @Test fun onlyReleasedEventWithNotifyPops() {
        assertTrue(DevReports.isReleased("dev_report.released", true))
        assertFalse(DevReports.isReleased("dev_report.released", false))
        assertFalse(DevReports.isReleased("comment.reply", true))
    }
}
