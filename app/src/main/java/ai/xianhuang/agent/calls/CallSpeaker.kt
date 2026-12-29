package ai.xianhuang.agent.calls

import ai.xianhuang.agent.voice.cascade.CascadeVoiceSession.PcmAudioOut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** 手机自带的朗读,[CallSpeaker] 退回它时用到的三件事。 */
internal interface SystemVoice {
    suspend fun open(locale: Locale): Boolean
    suspend fun synthesize(text: String): PcmAudioOut
    fun close()
}

/**
 * 电话里的「说」:先用后端合成([HuangerTtsStream],自然、首包快),后端用不了时退到手机自带的朗读([CallTts])。
 *
 * - 一句话后端没出声就失败:这一句改用系统朗读;已经出了一半才断:这一句就到这儿,不重说。
 * - 后端连着失败 [maxBackendFailures] 次,这通电话剩下的都用系统朗读(不再每句都等超时)。
 * - 握手被拒(没登录、点数用完、次数用完、太频繁)直接算后端用不了。
 *
 * [backendSentences]、[systemSentences] 记这通各用了几句,写进通话记录。
 */
internal class CallSpeaker(
    private val backend: HuangerTtsStream?,
    private val system: SystemVoice,
    private val locale: Locale,
    private val maxBackendFailures: Int = 2,
    private val log: (String) -> Unit = {},
) {
    private val systemLock = Mutex()
    @Volatile private var systemState = 0 // 0 没试过,1 可用,-1 不可用
    @Volatile private var backendDown = backend == null
    private val failuresInRow = AtomicInteger(0)
    private val backendCount = AtomicInteger(0)
    private val systemCount = AtomicInteger(0)
    private val cutCount = AtomicInteger(0)
    @Volatile private var backendProblem = ""

    val backendSentences: Int get() = backendCount.get()
    val systemSentences: Int get() = systemCount.get()
    /** 出声出到一半断掉的句数。 */
    val cutSentences: Int get() = cutCount.get()
    /** 后端合成用的模型和音色,如 qwen3-tts-flash-realtime/Jennifer;后端没连上过为空。 */
    val backendVoice: String get() = backend?.info?.let { "${it.model}/${it.voice}" }.orEmpty()
    /** 后端用不了的原因(握手状态码或错误说明);一直可用为空。 */
    val problem: String get() = backendProblem

    /** 这通用的是哪种声音:backend、system、mixed;一句都没说为空。 */
    val engine: String get() = when {
        backendSentences > 0 && systemSentences > 0 -> MIXED
        backendSentences > 0 -> BACKEND
        systemSentences > 0 -> SYSTEM
        else -> ""
    }

    /** 准备好至少一种声音:后端连上,或系统朗读有这种语言。两样都没有为 false。 */
    suspend fun open(): Boolean {
        if (backend != null) {
            try {
                backend.open()
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 拨号前连不上:先看系统朗读能不能用;后端算失败一次,接通后头两句还会再试
                backendFailed(e, hard = false)
            }
        }
        return systemReady()
    }

    /** 合成一句,音频一块块交出去(后端)或整句一次交出去(系统朗读);两样都不行抛出。 */
    suspend fun stream(text: String, onAudio: suspend (PcmAudioOut) -> Unit) {
        val b = backend
        if (b != null && !backendDown) {
            try {
                b.say(text) { pcm -> onAudio(PcmAudioOut(pcm, b.info?.sampleRate ?: CallAudioFormat.OUTPUT_RATE)) }
                backendOk()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backendFailed(e, hard = false)
                // 已经出过声:不重说,这一句就到这儿
                if (e is TtsFailure && e.gotAudio) { cutCount.incrementAndGet(); return }
            }
        }
        onAudio(bySystem(text))
    }

    /** 合成一整句(开场白、后面几句先合成好时用)。 */
    suspend fun synthesize(text: String): PcmAudioOut {
        val b = backend
        if (b != null && !backendDown) {
            try {
                val out = ByteArrayOutputStream()
                b.say(text) { pcm -> out.write(pcm) }
                backendOk()
                return PcmAudioOut(out.toByteArray(), b.info?.sampleRate ?: CallAudioFormat.OUTPUT_RATE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 整句合成时出到一半的不要:没人听到过,用系统朗读重来
                backendFailed(e, hard = false)
            }
        }
        return bySystem(text)
    }

    /** 断开后端连接(下一句会重连);只给仿真模拟掉线用。 */
    internal fun dropBackendConnection() { backend?.dropConnection() }

    fun close() {
        backend?.close()
        system.close()
    }

    private fun backendOk() {
        failuresInRow.set(0)
        backendCount.incrementAndGet()
    }

    private fun backendFailed(e: Exception, hard: Boolean) {
        val code = (e as? TtsFailure)?.code ?: 0
        backendProblem = if (code > 0) "http_$code" else (e.message ?: "failed").take(60)
        // 握手被拒(401、402、403、429)重试也没用
        if (hard || code in 400..499 || failuresInRow.incrementAndGet() >= maxBackendFailures) {
            if (!backendDown) log("voice backend down: $backendProblem")
            backendDown = true
        } else log("voice backend failed once: $backendProblem")
    }

    private suspend fun systemReady(): Boolean = systemLock.withLock {
        if (systemState == 0) systemState = if (runCatching { system.open(locale) }.getOrDefault(false)) 1 else -1
        systemState > 0
    }

    private suspend fun bySystem(text: String): PcmAudioOut {
        if (!systemReady()) throw TtsFailure("no voice available")
        return system.synthesize(text).also { systemCount.incrementAndGet() }
    }

    companion object {
        const val BACKEND = "backend"
        const val SYSTEM = "system"
        const val MIXED = "mixed"
    }
}
