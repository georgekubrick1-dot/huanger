package ai.xianhuang.agent.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * 朗读:用手机自带的语音引擎(系统 TTS)把晃儿的回复念出来,不上传、不带模型文件。两种用法:
 * - 自动朗读:对话页右上角「声音」或设置 › 人格与朗读里的「自动朗读回复」开着时(默认关),每轮回复说完一句念一句;
 * - 一键朗读:长按一条回复选「朗读」([read]),不管开关;念的时候同一处换成「停止朗读」([stop])。
 * 开关存在本机;关掉时当场停。一次只念一段,新的一段来了先停旧的。[speaking] 是此刻在念哪一段(key),没在念为 null。
 * 一键朗读与停止参考上游 Mika e5dfe650d / 794e43ef6(上游用服务商 TTS,我们只用系统引擎)。
 */
class ReadAloud private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("read_aloud", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _speaking = MutableStateFlow<String?>(null)
    /** 此刻在念的那一段的 key(一键朗读的那条消息,或自动朗读的那一轮);没在念为 null。 */
    val speaking: StateFlow<String?> = _speaking.asStateFlow()
    private val _failed = MutableStateFlow(0)
    /** 引擎用不了(没有装语音引擎、初始化失败)时 +1,界面据此提示一句;重试再点就行。 */
    val failed: StateFlow<Int> = _failed.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: Pair<String, String>? = null
    /** 最后一段排进去的话的编号:它念完(或出错)才算这一段念完。 */
    @Volatile private var lastUtterance: String? = null
    /** 念过的段落(按 key),同一段不重复念。 */
    private val spoken = LinkedHashSet<String>()

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(KEY, on).apply()
        if (!on) stop() else ensure()
    }

    /** 自动朗读:念 [text];[key] 标识这一段(同一段只念一次)。开关关着时不念。 */
    fun speak(key: String, text: String) {
        if (!_enabled.value) return
        // 边出字边念时已经念过开头:只补念剩下的
        if (streamKey == key) {
            val clean = plain(text)
            val rest = if (clean.startsWith(streamSpoken)) clean.substring(streamSpoken.length) else ""
            streamKey = null
            spoken.add(key)
            if (rest.isNotBlank()) enqueue(key, rest)
            return
        }
        val clean = plain(text)
        if (clean.isBlank() || !spoken.add(key)) return
        while (spoken.size > 200) spoken.remove(spoken.first())
        ensure()
        if (ready) say(key, clean) else pending = key to clean
    }

    /** 一键朗读:不管自动朗读开没开,从头念 [text];正在念的(别的或同一条)先停。返回有没有可念的字。 */
    fun read(key: String, text: String): Boolean {
        val clean = plain(text)
        if (clean.isBlank()) return false
        streamKey?.let { spoken.add(it) }
        streamKey = null
        ensure()
        if (ready) say(key, clean) else pending = key to clean
        return true
    }

    private var streamKey: String? = null
    private var streamSpoken = ""

    /**
     * 回复还在一个字一个字出来时调:[draft] 是到目前为止显示的字。说完的句子(到句号、问号、换行……)马上念,
     * 末尾没说完的半句先留着,等下一次或 [speak] 收尾时再念。这样念的进度大致跟着出字。
     */
    fun feed(key: String, draft: String) {
        if (!_enabled.value || key in spoken) return
        val clean = plain(draft)
        if (streamKey != key) { streamKey = key; streamSpoken = "" }
        if (!clean.startsWith(streamSpoken)) return
        val fresh = clean.substring(streamSpoken.length)
        val cut = fresh.indexOfLast { it in SENTENCE_END }
        if (cut < 0) return
        val sentence = fresh.substring(0, cut + 1)
        streamSpoken += sentence
        if (sentence.isNotBlank()) enqueue(key, sentence)
    }

    private fun enqueue(key: String, text: String) {
        ensure()
        val t = tts
        if (!ready || t == null) { pending = key to (pending?.second.orEmpty() + text); return }
        _speaking.value = key
        val id = "ra-${System.nanoTime()}"
        lastUtterance = id
        t.speak(text, TextToSpeech.QUEUE_ADD, null, id)
    }

    /** 已经显示过的段落记成念过(打开开关、换对话时不把旧的回复全念一遍)。 */
    fun markSeen(key: String) {
        spoken.add(key)
        while (spoken.size > 200) spoken.remove(spoken.first())
    }

    /** 当场停下(按住说话时打断、点了「停止朗读」);这一段剩下的也不再念。 */
    fun stop() {
        pending = null
        streamKey?.let { spoken.add(it) }
        streamKey = null
        lastUtterance = null
        tts?.stop()
        _speaking.value = null
    }

    private fun ensure() {
        if (tts != null) return
        val created = TextToSpeech(app) { status ->
            ready = status == TextToSpeech.SUCCESS
            val t = tts
            if (ready && t != null) {
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { if (utteranceId != null && utteranceId == lastUtterance) _speaking.value = null }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { if (utteranceId != null && utteranceId == lastUtterance) { _speaking.value = null; _failed.value++ } }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {}
                })
                pending?.let { (k, s) -> say(k, s) }
                pending = null
            } else giveUp()
        }
        tts = created
        // 有的手机根本没装语音引擎,初始化回调可能一直不来:等一会儿还没好就当失败,下次点朗读再试
        main.postDelayed({ if (tts === created && !ready) { created.shutdown(); giveUp() } }, INIT_TIMEOUT_MS)
    }

    /** 没有可用的语音引擎:放掉这个实例,界面提示一句,下次点朗读再试。 */
    private fun giveUp() {
        if (tts == null && pending == null) return
        pending = null
        _speaking.value = null
        tts = null
        ready = false
        _failed.value++
    }

    private fun say(key: String, text: String) {
        val t = tts ?: return
        t.stop()
        val locale = localeFor(text)
        if (t.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) t.language = locale
        _speaking.value = key
        // 引擎单次有长度上限,长回复分段排队念
        val parts = chunks(text)
        parts.forEachIndexed { i, part ->
            val id = "ra-$i-${System.nanoTime()}"
            if (i == parts.lastIndex) lastUtterance = id
            if (t.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.ERROR) {
                // 引擎拒收(没有这门语言的数据、引擎已断开):别停在「正在念」
                lastUtterance = null
                t.stop()
                _speaking.value = null
                _failed.value++
                return
            }
        }
    }

    companion object {
        private const val KEY = "enabled"
        private const val MAX_CHUNK = 3000
        private const val INIT_TIMEOUT_MS = 5_000L
        private val SENTENCE_END = setOf('。', '！', '？', '；', '!', '?', ';', '\n', '：', ':')
        @Volatile private var instance: ReadAloud? = null
        fun get(context: Context): ReadAloud = instance ?: synchronized(this) { instance ?: ReadAloud(context).also { instance = it } }

        /** 去掉 Markdown 标记、链接网址、代码块,只留要念的字。 */
        fun plain(md: String): String = md
            .replace(Regex("```[\\s\\S]*?```"), "")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")
            .replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("(?m)^\\s{0,3}(#{1,6}|>|[-*+]|\\d+\\.)\\s+"), "")
            .replace(Regex("[*_~|]"), "")
            .replace(Regex("\\n{2,}"), "\n")
            .trim()

        /** 长回复按引擎上限切段,尽量在句末切开。 */
        fun chunks(text: String, max: Int = MAX_CHUNK): List<String> {
            val out = mutableListOf<String>()
            var rest = text
            while (rest.length > max) {
                val window = rest.substring(0, max)
                val cut = window.indexOfLast { it in SENTENCE_END }.takeIf { it >= max / 2 } ?: (max - 1)
                out += rest.substring(0, cut + 1)
                rest = rest.substring(cut + 1)
            }
            if (rest.isNotBlank()) out += rest
            return out
        }

        /** 有汉字就用中文念,否则按手机的语言(界面切成别的语言时英文回复不用中文腔念)。 */
        fun localeFor(text: String, fallback: Locale = Locale.getDefault()): Locale =
            if (text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) Locale.SIMPLIFIED_CHINESE else fallback
    }
}
