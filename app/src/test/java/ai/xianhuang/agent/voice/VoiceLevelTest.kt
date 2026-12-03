package ai.xianhuang.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class VoiceLevelTest {
    private fun tone(amplitude: Int, samples: Int = 320, hz: Double = 440.0): ShortArray =
        ShortArray(samples) { i ->
            (amplitude * sin(2.0 * PI * hz * i / Wav.RATE)).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

    @Test fun silenceAndEmptyPcmMapToZero() {
        assertEquals(VoiceLevel.SILENCE_DB, VoiceLevel.rmsDb(ShortArray(0)), 1e-4f)
        assertEquals(VoiceLevel.SILENCE_DB, VoiceLevel.rmsDb(ShortArray(320)), 1e-4f)
        assertEquals(0f, VoiceLevel.fromPcm(ShortArray(320)), 1e-4f)
    }

    @Test fun fullScaleSquareWaveReachesZeroDbAndOne() {
        val loud = ShortArray(320) { Short.MAX_VALUE }
        val db = VoiceLevel.rmsDb(loud)
        assertEquals(0f, db, 0.05f)
        assertEquals(1f, VoiceLevel.fromPcm(loud), 1e-4f)
    }

    @Test fun dbMappingIsMonotonicAndClampedAtFloorAndCeiling() {
        assertEquals(0f, VoiceLevel.mapDb(-80f), 1e-4f)
        assertEquals(0f, VoiceLevel.mapDb(VoiceLevel.DEFAULT_FLOOR_DB), 1e-4f)
        assertEquals(0.5f, VoiceLevel.mapDb((VoiceLevel.DEFAULT_FLOOR_DB + VoiceLevel.DEFAULT_CEILING_DB) / 2f), 1e-4f)
        assertEquals(1f, VoiceLevel.mapDb(VoiceLevel.DEFAULT_CEILING_DB), 1e-4f)
        assertEquals(1f, VoiceLevel.mapDb(-3f), 1e-4f)
        assertEquals(0f, VoiceLevel.mapDb(Float.NaN), 1e-4f)

        val whisper = VoiceLevel.fromPcm(tone(220))
        val normal = VoiceLevel.fromPcm(tone(1800))
        val loud = VoiceLevel.fromPcm(tone(12000))
        assertTrue("whisper=$whisper normal=$normal", normal > whisper)
        assertTrue("normal=$normal loud=$loud", loud > normal)
        assertEquals(1f, loud, 1e-3f)
    }

    @Test fun systemRmsDbMapsQuietToZeroAndSpeechToUnitRange() {
        assertEquals(0f, VoiceLevel.mapSystemRmsDb(-5f), 1e-4f)
        assertEquals(0f, VoiceLevel.mapSystemRmsDb(-2f), 1e-4f)
        assertEquals(0.5f, VoiceLevel.mapSystemRmsDb(4f), 1e-4f)
        assertEquals(1f, VoiceLevel.mapSystemRmsDb(10f), 1e-4f)
        assertEquals(1f, VoiceLevel.mapSystemRmsDb(14f), 1e-4f)
    }

    @Test fun asymmetricSmoothingAttacksFastAndReleasesGradually() {
        val afterAttack = VoiceLevel.smooth(current = 0f, target = 1f, dtMs = 20f)
        val afterRelease = VoiceLevel.smooth(current = 1f, target = 0f, dtMs = 20f)
        val attackGain = afterAttack - 0f
        val releaseDrop = 1f - afterRelease
        assertTrue("起音步进($attackGain)应明显快于落音步进($releaseDrop)", attackGain > releaseDrop * 2f)
        assertEquals(0.4f, VoiceLevel.smooth(current = 0.4f, target = 1f, dtMs = 0f), 1e-4f)
    }

    @Test fun meterUpdatesAt50HzFramesAndReturnsSmoothlyToZero() {
        val meter = VoiceLevelMeter()
        val speech = tone(6000, samples = Wav.RATE * VoiceLevel.FRAME_MS / 1000) // 20ms @ 16kHz = 320 samples (50Hz)
        val silence = ShortArray(speech.size)

        var prev = 0f
        repeat(6) {
            val v = meter.updatePcm(speech)
            assertTrue("说话期间音量应单调上升并落在 0..1: prev=$prev v=$v", v >= prev && v in 0f..1f)
            prev = v
        }
        assertTrue("连续 120ms 语音后音量应明显抬升: $prev", prev > 0.65f)

        val firstDecay = meter.updatePcm(silence)
        assertTrue("刚停嘴一帧平滑回落不突跳为 0: $firstDecay", firstDecay > 0.4f && firstDecay < prev)
        repeat(40) { meter.updatePcm(silence) }
        assertTrue("持续静音后回落至接近 0: ${meter.value}", meter.value < 0.02f)

        meter.reset()
        assertEquals(0f, meter.value, 0f)
    }
}
