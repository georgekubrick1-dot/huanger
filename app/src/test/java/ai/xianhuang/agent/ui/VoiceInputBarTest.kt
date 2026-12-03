package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 语音文字输入栏 VoiceInputBar(母版 4545:7980)的显示规则和几何。 */
class VoiceInputBarTest {
    @Test fun hintHidesTheMomentTheFieldIsFocused() {
        assertTrue(VoiceInputBarSpec.showsHint("", focused = false, converting = false))
        // 聚焦(光标出来、键盘弹起)就藏,不等打出第一个字
        assertFalse(VoiceInputBarSpec.showsHint("", focused = true, converting = false))
        // 失焦且没字时回来;有字、正在转写时都不显示
        assertFalse(VoiceInputBarSpec.showsHint("帮我", focused = false, converting = false))
        assertFalse(VoiceInputBarSpec.showsHint("", focused = false, converting = true))
    }

    @Test fun rightSideHasNoMic() {
        assertEquals(listOf(COMPOSER_SEND), VoiceInputBarSpec.trailing(busy = false))
        assertEquals(listOf(COMPOSER_STOP, COMPOSER_SEND), VoiceInputBarSpec.trailing(busy = true))
        assertFalse(VoiceInputBarSpec.trailing(true).contains(VoiceInputBarSpec.MIC_TAG))
    }

    @Test fun textStartsRightOfTheMicAt75_8() {
        assertEquals(75.8f, VoiceInputBarSpec.TextStart.value, 0.05f)
        assertEquals(46f, VoiceInputBarSpec.Height.value, 0f)
    }

    /** vivo Y37:键盘收起时点在发送键上沿外一点没反应。键旁边 [VoiceInputBarSpec.KeySlack] 的留白也算点到最近的键。 */
    @Test fun tapsJustOutsideAKeyGoToTheNearestKey() {
        val stop = androidx.compose.ui.geometry.Rect(500f, 16f, 560f, 76f)
        val send = androidx.compose.ui.geometry.Rect(572f, 16f, 632f, 76f)
        val slack = 20f
        fun at(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x, y)
        // 发送键上沿外 5 像素:算发送
        assertEquals(COMPOSER_SEND, VoiceInputBarSpec.nearKey(at(600f, 11f), stop, send, slack))
        // 右边留白里:发送
        assertEquals(COMPOSER_SEND, VoiceInputBarSpec.nearKey(at(645f, 46f), stop, send, slack))
        // 两键之间偏停止那边:停止;没有停止键时落到发送
        assertEquals(COMPOSER_STOP, VoiceInputBarSpec.nearKey(at(563f, 46f), stop, send, slack))
        assertEquals(COMPOSER_SEND, VoiceInputBarSpec.nearKey(at(563f, 46f), null, send, slack))
        // 离得远(输入框那边):谁都不算
        assertEquals(null, VoiceInputBarSpec.nearKey(at(300f, 46f), stop, send, slack))
        assertEquals(10f, VoiceInputBarSpec.KeySlack.value, 0f)
    }
}
