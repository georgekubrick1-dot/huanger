package ai.xianhuang.agent.core.inquiry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InquiryTest {
    private fun arr(s: String) = Json.parseToJsonElement(s) as JsonArray

    @Test fun parsesThreeKindsAndDefaultsToReply() {
        val a = Inquiry.parse(arr("""[{"label":"去开通","kind":"navigate","target":"phone_setup"},{"label":"来了"},{"label":"关闭","kind":"dismiss"}]"""))!!
        assertEquals(listOf(InquiryAction.NAVIGATE, InquiryAction.REPLY, InquiryAction.DISMISS), a.map { it.kind })
        assertEquals("phone_setup", a[0].target)
        assertNull("只跳页不回话", a[0].answer)
        assertEquals("来了", a[1].answer)
        assertEquals("关闭", a[2].answer)
    }

    @Test fun rejectsUnknownKindTargetOrBlankLabel() {
        assertNull(Inquiry.parse(arr("""[{"label":"x","kind":"pay"}]""")))
        assertNull(Inquiry.parse(arr("""[{"label":"x","kind":"navigate","target":"wallet"}]""")))
        assertNull(Inquiry.parse(arr("""[{"label":"  "}]""")))
        assertNull(Inquiry.parse(arr("""["来了"]""")))
    }

    @Test fun replyOverridesLabelAndTargetDroppedForNonNavigate() {
        val a = Inquiry.parse(arr("""[{"label":"来了","reply":"生理期今天来了","target":"phone_setup"}]"""))!!.single()
        assertEquals("生理期今天来了", a.answer)
        assertNull(a.target)
    }

    @Test fun encodeDecodeRoundTrips() {
        val a = listOf(InquiryAction("去开通", InquiryAction.NAVIGATE, InquiryAction.PHONE_SETUP), InquiryAction("这次不用"))
        assertEquals(a, Inquiry.decode(Inquiry.encode(a)))
        assertNull(Inquiry.decode("not json"))
        assertEquals(listOf("a", "b"), Inquiry.replies(listOf("a", "b")).labels)
    }
}
