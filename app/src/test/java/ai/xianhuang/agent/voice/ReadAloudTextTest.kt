package ai.xianhuang.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ReadAloudTextTest {
    @Test fun plainStripsMarkdownAndLinks() {
        assertEquals("标题\n要点 一\n看这里", ReadAloud.plain("## 标题\n\n- **要点** 一\n\n[看这里](https://x.cn)\n```\ncode\n```"))
    }

    @Test fun longTextSplitsAtSentenceEnds() {
        val text = "第一句。".repeat(400)
        val parts = ReadAloud.chunks(text, max = 100)
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { it.length <= 100 })
        assertTrue(parts.dropLast(1).all { it.endsWith("。") })
    }

    @Test fun chineseTextUsesChineseVoice() {
        assertEquals(Locale.SIMPLIFIED_CHINESE, ReadAloud.localeFor("好的,已经订好了", Locale.ENGLISH))
        assertEquals(Locale.ENGLISH, ReadAloud.localeFor("Done, booked.", Locale.ENGLISH))
    }
}
