package ai.xianhuang.agent.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 话筒录音中的光圈取值与实时音量驱动的呼吸/波形动力学测试。 */
class VoiceMicRingsTest {
    @Test fun startIsRecordingState() {
        val r = VoiceMicRings.at(0f)
        assertEquals(28.dp, r.outer); assertEquals(0.16f, r.outerAlpha, 1e-4f)
        assertEquals(20.dp, r.inner); assertEquals(0.30f, r.innerAlpha, 1e-4f)
    }

    @Test fun endIsEnlargedState() {
        val r = VoiceMicRings.at(1f)
        assertEquals(32.dp, r.outer); assertEquals(0.08f, r.outerAlpha, 1e-4f)
        assertEquals(24.dp, r.inner); assertEquals(0.22f, r.innerAlpha, 1e-4f)
    }

    @Test fun timingMatchesPrototype() {
        assertEquals(600, VoiceMicRings.DURATION_MS)
        assertEquals(50, VoiceMicRings.HOLD_MS)
        assertEquals(0xFFFD6715.toInt(), VoiceMicRings.Color.toArgb())
    }

    @Test fun liveRingsBreatheGentlyWhenSilentAndExpandFasterWhenLoud() {
        val quietRest = VoiceMicRings.live(level = 0f, phase = 0f)
        val quietPeak = VoiceMicRings.live(level = 0f, phase = 0.5f)
        val loudPeak = VoiceMicRings.live(level = 1f, phase = 0.5f)
        assertTrue("安静时仍有轻微呼吸: ${quietRest.outer} -> ${quietPeak.outer}", quietPeak.outer > quietRest.outer)
        assertTrue("安静时呼吸幅度收敛: ${quietPeak.outer}", quietPeak.outer < 30.dp)
        assertTrue("说话越大声外圈扩得越明显: ${loudPeak.outer} > ${quietPeak.outer}", loudPeak.outer > quietPeak.outer + 4.dp)
        assertTrue("说话越大声内圈扩得越明显: ${loudPeak.inner} > ${quietPeak.inner}", loudPeak.inner > quietPeak.inner + 4.dp)
        assertTrue("呼吸频率随音量加快", VoiceMicRings.breathingHz(1f) > VoiceMicRings.breathingHz(0f) * 2f)
    }

    @Test fun waveAndFlowDynamicsScaleWithVoiceLevel() {
        assertTrue(VoiceWaveDynamics.waveHz(1f) > VoiceWaveDynamics.waveHz(0f) * 3f)
        assertTrue(VoiceWaveDynamics.rippleRatePerSec(1f) > VoiceWaveDynamics.rippleRatePerSec(0f) * 2f)
        assertTrue(VoiceWaveDynamics.flowRatePerSec(1f) > VoiceWaveDynamics.flowRatePerSec(0f))
        assertEquals(4f, VoiceWaveDynamics.barHeightDp(3, level = 0.9f, phaseRad = 1f, flat = true, reduceMotion = false), 1e-4f)
        val quietMax = (0 until 14).maxOf { k -> VoiceWaveDynamics.barHeightDp(k, level = 0f, phaseRad = 1.2f, flat = false, reduceMotion = false) }
        val loudMax = (0 until 14).maxOf { k -> VoiceWaveDynamics.barHeightDp(k, level = 1f, phaseRad = 1.2f, flat = false, reduceMotion = false) }
        assertTrue("安静轻微起伏($quietMax),大声明显拉高($loudMax)", quietMax in 4.2f..6.5f && loudMax > 16f)
    }
}
