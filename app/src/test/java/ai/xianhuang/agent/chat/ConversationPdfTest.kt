package ai.xianhuang.agent.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ConversationPdfTest {
    private val labels = ConversationPdf.Labels("我", "晃儿") { "导出于 $it" }

    private fun msg(id: String, at: Long, author: String, text: String) =
        BodyMessage(id, at, 0, "c1", "r1", "answer", text, author = author)

    /** 按时间先后排、标出谁说的;原文按纯文本转义,不当 HTML 解释;空白消息不排。 */
    @Test fun rendersMessagesInOrderAsEscapedText() {
        val html = ConversationPdf.html(
            "明天<天气>",
            listOf(msg("b", 2_000, "assistant", "明天有雨 <script>x()</script> & 记得带伞"), msg("a", 1_000, "user", "明天天气?"), msg("c", 3_000, "assistant", "  ")),
            labels, now = 5_000, locale = Locale.CHINA,
        )
        assertTrue(html, html.contains("<title>明天&lt;天气&gt;</title>"))
        assertTrue(html.contains("导出于 "))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("明天有雨 &lt;script&gt;x()&lt;/script&gt; &amp; 记得带伞"))
        val user = html.indexOf("明天天气?")
        val agent = html.indexOf("明天有雨")
        assertTrue(user in 0 until agent)
        assertEquals(2, Regex("<section ").findAll(html).count())
        assertTrue(html.contains("class=\"msg user\"><div class=\"who\">我"))
        assertTrue(html.contains("class=\"msg agent\"><div class=\"who\">晃儿"))
        // 不加载任何外部资源
        assertFalse(html.contains("src=") || html.contains("href="))
    }

    /** 打印任务名(另存时的默认文件名)去掉文件名里不能有的字符;标题空时用兜底名。 */
    @Test fun jobNameIsFileSafe() {
        assertEquals("a b c", ConversationPdf.jobName("a/b:c", "x"))
        assertEquals("x", ConversationPdf.jobName("  \n ", "x"))
        assertEquals(60, ConversationPdf.jobName("长".repeat(100), "x").length)
    }
}
