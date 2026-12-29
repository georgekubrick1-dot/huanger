package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpCopyTest {
    @Test
    fun noPhoneNumberAnywhereOnTheHelpPage() {
        // 0.6.18.4:不再透出客服手机号,服务走交流群活码 / 反馈 / 上报对话 / 邮件
        val src = java.io.File("src/main/java/ai/xianhuang/agent/ui/HelpScreen.kt").readText()
        assertFalse(Regex("1[3-9]\\d{9}").containsMatchIn(src))
        assertFalse(src.contains("tel:"))
        java.io.File("src/main/res").walk().filter { it.name == "strings_about.xml" }.forEach {
            assertFalse(it.path, Regex("1[3-9]\\d{9}").containsMatchIn(it.readText()))
            assertFalse(it.path, it.readText().contains("help_phone"))
        }
    }

    @Test
    fun emailUrlEncodesSubjectWithoutPlus() {
        val url = HelpCopy.emailUrl("闲晃反馈（0.6.18）")
        assertTrue(url.startsWith("mailto:service@xianhuang.ai?subject="))
        assertFalse(url.contains("+"))
        assertFalse(url.contains(" "))
        assertEquals("mailto:service@xianhuang.ai?subject=a%20b", HelpCopy.emailUrl("a b"))
    }

    @Test
    fun rowsGoFromSelfHelpToContact() {
        assertEquals(
            listOf(HelpCopy.Row.Faq, HelpCopy.Row.Feedback, HelpCopy.Row.ReportConversation, HelpCopy.Row.Group, HelpCopy.Row.Email),
            HelpCopy.ORDER,
        )
    }

    @Test
    fun faqPointsToSupportPage() {
        assertTrue(HelpCopy.FAQ_URL.startsWith("https://"))
    }
}
