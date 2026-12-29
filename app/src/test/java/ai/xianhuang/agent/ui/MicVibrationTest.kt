package ai.xianhuang.agent.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 录音按钮震动不能依赖系统「触感反馈」开关：单点、长按开始、滑动取消/编辑区域都走 [MicVibration]，
 * 并声明无障碍用途：触摸反馈用途在系统触感开关关掉时被压掉，小米 HyperOS 还会压掉未声明用途的震动。
 */
class MicVibrationTest {
    private fun src(name: String): String {
        val candidates = listOf("src/main/java/ai/xianhuang/agent/ui/$name", "app/src/main/java/ai/xianhuang/agent/ui/$name")
        return candidates.map(::File).first { it.exists() }.readText()
    }

    @Test fun pulsesAreLongEnoughToFeelAndRegionIsLighter() {
        assertTrue(MicVibration.TAP_MS >= 40L)
        assertTrue(MicVibration.REGION_MS in 15L until MicVibration.TAP_MS)
    }

    @Test fun vibrationDeclaresAccessibilityUsageNotTouch() {
        val s = src("MicVibration.kt")
        assertTrue(s.contains("VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY)"))
        assertTrue(s.contains("AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY"))
        assertTrue(!s.contains("USAGE_TOUCH"))
        assertTrue(!s.contains("USAGE_ASSISTANCE_SONIFICATION"))
        assertTrue(!s.contains("performHapticFeedback"))
    }

    @Test fun holdAndRegionHapticsBypassSystemHapticSwitch() {
        val s = src("VoiceHold.kt")
        assertTrue(s.contains("vh.haptic = { MicVibration.click("))
        assertTrue(s.contains("vh.regionHaptic = { MicVibration.region("))
        assertTrue(!s.contains("HapticFeedbackType.LongPress"))
        assertTrue(!s.contains("HapticFeedbackType.TextHandleMove"))
    }

    @Test fun tapDictationUsesIndependentVibration() {
        assertTrue(src("ChatScreen.kt").contains("MicVibration.click("))
        assertTrue(src("CardVoiceInput.kt").contains("MicVibration.click("))
    }
}
