package ai.xianhuang.agent.calls

/** 通话语音会话(听、想、说)往外报的事:桥按它播声音、记转写、收尾。 */
sealed interface CallVoiceEvent {
    /** 一块要播进电话的声音:24 kHz 单声道 PCM16。 */
    class Audio(val pcm: ByteArray) : CallVoiceEvent
    data object UserSpeaking : CallVoiceEvent
    data object UserSpeechEnded : CallVoiceEvent
    /** 对方正在说的这一句,识别到目前为止的全文(还会变);空串表示这一句作废了。只给界面看,不进转写。 */
    data class UserPartial(val text: String) : CallVoiceEvent
    /** 听出来的对方的一句(几句连着说时合成一句)。 */
    data class UserTranscript(val text: String) : CallVoiceEvent
    /** 没听清(识别结果是空的)。 */
    data object UserTranscriptionEmpty : CallVoiceEvent
    data object AssistantAudioStarted : CallVoiceEvent
    /** 开始播的这一句的文字。 */
    data class AssistantTranscript(val text: String) : CallVoiceEvent
    data object AssistantAudioEnded : CallVoiceEvent
    /** 对方插话,正在说的这段停了:已经排出去的声音要清掉。 */
    data object AssistantInterrupted : CallVoiceEvent
    /** 一轮的时延:对方说完(断句那一刻)到晃儿这轮第一块声音送出的毫秒数。 */
    data class TurnLatency(val ms: Long, val heardMs: Long) : CallVoiceEvent
    /** 晃儿一段话中间断了 [ms] 毫秒(合成没跟上播放);[withinSentence] 为 true 是一句话说到一半断的,否则是两句之间。 */
    data class SpeechGap(val ms: Long, val withinSentence: Boolean) : CallVoiceEvent
    /** 该说的说完了、声音也播完了,可以挂断。[reason]:done(问完了)、silence(对方一直没声音)、limit(到时长上限)。 */
    data class Finished(val reason: String) : CallVoiceEvent
    data class Failed(val error: Throwable) : CallVoiceEvent
    data object Closed : CallVoiceEvent
}

/** 电话里负责「想」的一方:记着这通电话说过的话,听到一句给一段回复。 */
internal interface CallBrainPort {
    /** 晃儿照稿说出去的话(开场白、催一句、道别)记进对话。 */
    fun remember(text: String)

    /** 听到 [heard],回复经 [say] 一段段给出(只给新增的字);返回 true 表示这段说完就该结束通话。 */
    suspend fun reply(heard: String, say: suspend (String) -> Unit): Boolean
}

/** 通话音频的固定参数:下行 16 kHz、上行 24 kHz,PCM16 单声道。 */
internal object CallAudioFormat {
    const val INPUT_RATE = 16_000
    const val OUTPUT_RATE = 24_000
    /** 20 ms 的下行帧。 */
    const val INPUT_CHUNK_BYTES = INPUT_RATE / 50 * 2
}
