package ai.xianhuang.agent.calls

import ai.xianhuang.agent.core.model.Pcm16
import ai.xianhuang.agent.voice.cascade.CascadeVoiceSession
import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 手机自带的朗读([TextToSpeech]):把一句话合成到缓存目录的 WAV,读成 PCM 后删掉文件。电话里平时用后端合成
 * ([HuangerTtsStream]),后端用不了时才退到这里(见 [CallSpeaker])。
 * 一通电话开一个引擎、挂断时关;一次只合成一句。没有这种语言的语音时 [open] 返回 false。
 */
internal class CallTts(context: Context) : SystemVoice {
    private val context = context.applicationContext
    private val dir = File(this.context.cacheDir, "call-tts")
    private val mutex = Mutex()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    @Volatile private var tts: TextToSpeech? = null

    /** 连上默认朗读引擎并设成 [locale];连不上或没有这种语言的语音为 false。 */
    override suspend fun open(locale: Locale): Boolean {
        val ready = CompletableDeferred<Int>()
        val engine = withContext(Dispatchers.Main) { TextToSpeech(context) { status -> ready.complete(status) } }
        tts = engine
        if (withTimeoutOrNull(INIT_TIMEOUT_MS) { ready.await() } != TextToSpeech.SUCCESS) {
            close()
            return false
        }
        val language = runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (language < TextToSpeech.LANG_AVAILABLE) {
            close()
            return false
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) { pending.remove(utteranceId)?.complete(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) { pending.remove(utteranceId)?.complete(false) }
            override fun onError(utteranceId: String, errorCode: Int) { pending.remove(utteranceId)?.complete(false) }
        })
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        return true
    }

    /** 合成一句;失败抛出。 */
    override suspend fun synthesize(text: String): CascadeVoiceSession.PcmAudioOut = mutex.withLock {
        val engine = tts ?: error("tts closed")
        val id = UUID.randomUUID().toString()
        val file = File(dir, "$id.wav")
        val done = CompletableDeferred<Boolean>()
        pending[id] = done
        try {
            if (engine.synthesizeToFile(text, null, file, id) != TextToSpeech.SUCCESS) error("tts rejected")
            if (withTimeoutOrNull(SYNTH_TIMEOUT_MS) { done.await() } != true) error("tts failed")
            val wav = withContext(Dispatchers.IO) { Pcm16.parseWav(file.readBytes()) } ?: error("tts output is not wav")
            CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate)
        } finally {
            pending.remove(id)
            file.delete()
        }
    }

    override fun close() {
        val engine = tts
        tts = null
        pending.values.forEach { it.complete(false) }
        pending.clear()
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
    }

    companion object {
        private const val INIT_TIMEOUT_MS = 8_000L
        private const val SYNTH_TIMEOUT_MS = 20_000L

        /** 通话语言([ai.xianhuang.agent.core.cap.calls.PhoneCallTask.language])对应的朗读语言。 */
        fun localeOf(language: String): Locale = if (language == "en") Locale.US else Locale.SIMPLIFIED_CHINESE

        /** 这台手机的默认朗读引擎有没有 [locale] 的语音(准备清单用)。 */
        suspend fun available(context: Context, locale: Locale = Locale.SIMPLIFIED_CHINESE): Boolean {
            val tts = CallTts(context)
            return try { tts.open(locale) } finally { tts.close() }
        }
    }
}
