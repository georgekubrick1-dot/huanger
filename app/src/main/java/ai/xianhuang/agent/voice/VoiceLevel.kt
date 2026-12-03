package ai.xianhuang.agent.voice

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 实时音量测量(纯本地计算,不走网络):从 16 位单声道 PCM 采样块或系统识别回调的 dB 值算 0..1 归一化音量,
 * 供按住说话波形/声波光晕和单点听写呼吸光圈在约 30–60Hz 刷新。
 *
 * 计算链路:
 * 1. [rmsDb]:PCM16 均方根转满量程分贝 dBFS(静音/极微弱幅值归到 [SILENCE_DB],不产生 NaN/-Infinity);
 * 2. [mapDb]:把 `[floorDb..ceilingDb]` 线性映射到 `0..1`(默认 `-52..-12 dBFS`,日常安静室内靠近 0,正常说话到高声落在中段至满格);
 * 3. [mapSystemRmsDb]:把 Android `RecognitionListener.onRmsChanged` 的相对分贝(`-2..10 dB`)映射到 `0..1`;
 * 4. [smooth] / [VoiceLevelMeter]:非对称一阶指数平滑——起音快([ATTACK_MS])跟紧音节起伏,落音缓([RELEASE_MS])避免帧间闪烁。
 */
object VoiceLevel {
    /** 16 位有符号 PCM 满量程幅值。 */
    const val PCM16_FULL_SCALE = 32768.0

    /** 低于 1 LSB 的静音下限(dBFS)。 */
    const val SILENCE_DB = -96f

    /** 环境底噪门限(dBFS):低于此值视为安静,映射为 0。 */
    const val DEFAULT_FLOOR_DB = -52f

    /** 正常偏大声说话的上限(dBFS):高于此值饱和为 1。 */
    const val DEFAULT_CEILING_DB = -12f

    /** 系统 SpeechRecognizer.onRmsChanged 常见安静基线与高声上限(dB)。 */
    const val SYSTEM_FLOOR_DB = -2f
    const val SYSTEM_CEILING_DB = 10f

    /** 起音与落音时间常数(毫秒):20ms(50Hz)采样下起音约 1–2 帧到位,落音约 140ms 自然回落。 */
    const val ATTACK_MS = 35f
    const val RELEASE_MS = 140f

    /** 默认 PCM 音量帧步长:20ms = 50Hz(在 30–60Hz 范围内,且整除 50ms/200ms 协议分包)。 */
    const val FRAME_MS = 20

    /**
     * 计算 `samples[offset ..< offset + length]` 的均方根分贝(dBFS,≤ 0)。
     * 空段或全零静音返回 [SILENCE_DB]。
     */
    fun rmsDb(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset): Float {
        if (length <= 0 || offset < 0 || offset + length > samples.size) return SILENCE_DB
        var sum = 0.0
        for (i in offset until offset + length) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        val rms = sqrt(sum / length)
        if (rms < 1.0) return SILENCE_DB
        val db = 20.0 * log10(rms / PCM16_FULL_SCALE)
        return if (db.isFinite()) db.toFloat().coerceIn(SILENCE_DB, 0f) else SILENCE_DB
    }

    /** 把 dB 值线性映射到 `0..1`,超出 `[floorDb, ceilingDb]` 的两端截断。 */
    fun mapDb(
        db: Float,
        floorDb: Float = DEFAULT_FLOOR_DB,
        ceilingDb: Float = DEFAULT_CEILING_DB,
    ): Float {
        if (!db.isFinite()) return 0f
        val span = ceilingDb - floorDb
        if (span <= 0f) return 0f
        return ((db - floorDb) / span).coerceIn(0f, 1f)
    }

    /** 从一段 PCM16 直接算出未平滑的 `0..1` 目标音量。 */
    fun fromPcm(
        samples: ShortArray,
        offset: Int = 0,
        length: Int = samples.size - offset,
        floorDb: Float = DEFAULT_FLOOR_DB,
        ceilingDb: Float = DEFAULT_CEILING_DB,
    ): Float = mapDb(rmsDb(samples, offset, length), floorDb, ceilingDb)

    /** 把 Android `RecognitionListener.onRmsChanged(rmsdB)` 映射到 `0..1`。 */
    fun mapSystemRmsDb(rmsdB: Float): Float = mapDb(rmsdB, SYSTEM_FLOOR_DB, SYSTEM_CEILING_DB)

    /**
     * 非对称指数平滑:从 [current] 朝 [target] 推进 [dtMs] 毫秒。
     * `target > current` 用 [attackMs](快升),否则用 [releaseMs](慢降)。
     */
    fun smooth(
        current: Float,
        target: Float,
        dtMs: Float,
        attackMs: Float = ATTACK_MS,
        releaseMs: Float = RELEASE_MS,
    ): Float {
        val safeCurrent = if (current.isFinite()) current.coerceIn(0f, 1f) else 0f
        val safeTarget = if (target.isFinite()) target.coerceIn(0f, 1f) else 0f
        if (dtMs <= 0f) return safeCurrent
        val tau = if (safeTarget > safeCurrent) attackMs else releaseMs
        val alpha = if (tau <= 0f) 1f else (1.0 - exp((-dtMs / tau).toDouble())).toFloat().coerceIn(0f, 1f)
        return (safeCurrent + (safeTarget - safeCurrent) * alpha).coerceIn(0f, 1f)
    }
}

/**
 * 有状态的实时音量表:按块喂入 PCM 或系统 dB,输出平滑后的 `0..1` 音量。
 * 线程安全由调用方保证(录音读线程单线程顺序调,或主线程回调顺序调)。
 */
class VoiceLevelMeter(
    private val floorDb: Float = VoiceLevel.DEFAULT_FLOOR_DB,
    private val ceilingDb: Float = VoiceLevel.DEFAULT_CEILING_DB,
    private val attackMs: Float = VoiceLevel.ATTACK_MS,
    private val releaseMs: Float = VoiceLevel.RELEASE_MS,
) {
    var value: Float = 0f
        private set

    fun updatePcm(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset, sampleRate: Int = Wav.RATE): Float {
        if (length <= 0 || sampleRate <= 0) return value
        val dtMs = length * 1000f / sampleRate
        val raw = VoiceLevel.fromPcm(samples, offset, length, floorDb, ceilingDb)
        value = VoiceLevel.smooth(value, raw, dtMs, attackMs, releaseMs)
        return value
    }

    fun updateSystemRmsDb(rmsdB: Float, dtMs: Float): Float {
        val raw = VoiceLevel.mapSystemRmsDb(rmsdB)
        value = VoiceLevel.smooth(value, raw, dtMs.coerceIn(10f, 200f), attackMs, releaseMs)
        return value
    }

    fun reset() {
        value = 0f
    }
}
