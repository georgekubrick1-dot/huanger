package ai.xianhuang.agent.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 决策卡语音识别的「停止识别」按钮(0.6.18):实心红方块 + 白底,按下有缩放和变暗反馈,颜色对比够。 */
class CardVoiceStopStyleTest {
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test fun redSquareOnWhiteIsClearlyVisible() {
        // 红方块、红字在白底上至少 4.5:1(正文可读)
        assertTrue(contrast(CardVoiceStopStyle.Red, CardVoiceStopStyle.Bg) >= 4.5f)
        assertTrue(contrast(CardVoiceStopStyle.Red, CardVoiceStopStyle.PressedBg) >= 3f)
        assertEquals(10.dp, CardVoiceStopStyle.Square)
    }

    @Test fun pressGivesFeedback() {
        assertTrue(CardVoiceStopStyle.PRESSED_SCALE < 1f)
        assertTrue(CardVoiceStopStyle.PressedBg.luminance() < CardVoiceStopStyle.Bg.luminance())
    }

    /** 白胶囊放在浮层的橙色流动底上(浅深两套主色),边界要看得出。 */
    @Test fun whitePillStandsOutOnBothThemeAccents() {
        listOf(Color(0xFFFD6715), Color(0xFFFF7A33)).forEach { accent ->
            assertTrue(contrast(CardVoiceStopStyle.Bg, accent) >= 2.5f)
        }
    }
}
