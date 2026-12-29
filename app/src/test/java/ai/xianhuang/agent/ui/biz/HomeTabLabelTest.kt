package ai.xianhuang.agent.ui.biz

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 首页底栏四个 tab 的文字在各自格子里水平居中(0.6.18.3,Figma 4763:20262 标签 11/16 居中)。 */
class HomeTabLabelTest {
    private val src = File("src/main/java/ai/xianhuang/agent/ui/biz/HomeTabBar.kt").readText()

    @Test fun labelStyleIsCenteredElevenSixteen() {
        assertEquals(TextAlign.Center, HomeTabLabel.textAlign)
        assertEquals(11.sp, HomeTabLabel.fontSize)
        assertEquals(16.sp, HomeTabLabel.lineHeight)
    }

    @Test fun labelFillsCellAndUsesCenteredStyle() {
        // 四个 label 共用这一处 Text:占满格宽 + 居中样式,不再只靠 Column 的 horizontalAlignment
        val text = Regex("""Text\(tab\.label,[^\n]*""").findAll(src).map { it.value }.toList()
        assertEquals(1, text.size)
        assertTrue(text[0], text[0].contains("Modifier.fillMaxWidth()") && text[0].contains("style = HomeTabLabel"))
    }

    @Test fun cellsAreEqualWidthAndCentered() {
        // 五格(含中间晃儿)同一个 Column(weight(1f)),forEach 里没有别的分支改宽度
        assertTrue(src.contains("BizTab.entries.forEach"))
        assertTrue(src.contains("Column(Modifier.weight(1f).height(58.dp)"))
        assertEquals(1, Regex("""\.weight\(""").findAll(src).count())
        assertTrue(src.contains("horizontalAlignment = Alignment.CenterHorizontally"))
        assertEquals(5, BizTab.entries.size)
    }
}
