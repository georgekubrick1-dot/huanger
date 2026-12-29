package ai.xianhuang.agent.calls

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 设置 › AI 电话里的开关和选项:总开关(默认关)、通话录音(默认开)、中文和英语各用哪个音色(空 = 后端默认)。只存本机。 */
class CallSettings(context: Context) {
    data class State(val enabled: Boolean, val record: Boolean, val voiceZh: String = "", val voiceEn: String = "") {
        /** [language](zh / en)的通话用哪个音色;空为后端默认。 */
        fun voice(language: String): String = if (language == "en") voiceEn else voiceZh
    }

    private val prefs = context.applicationContext.getSharedPreferences("huanger_calls", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(State(prefs.getBoolean(ENABLED, false), prefs.getBoolean(RECORD, true),
        prefs.getString(VOICE_ZH, "").orEmpty(), prefs.getString(VOICE_EN, "").orEmpty()))
    val state: StateFlow<State> = _state

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(ENABLED, on).apply()
        _state.value = _state.value.copy(enabled = on)
    }

    fun setRecord(on: Boolean) {
        prefs.edit().putBoolean(RECORD, on).apply()
        _state.value = _state.value.copy(record = on)
    }

    fun setVoice(language: String, voice: String) {
        val english = language == "en"
        prefs.edit().putString(if (english) VOICE_EN else VOICE_ZH, voice).apply()
        _state.value = if (english) _state.value.copy(voiceEn = voice) else _state.value.copy(voiceZh = voice)
    }

    private companion object {
        const val ENABLED = "enabled"
        const val RECORD = "record"
        const val VOICE_ZH = "voice_zh"
        const val VOICE_EN = "voice_en"
    }
}
