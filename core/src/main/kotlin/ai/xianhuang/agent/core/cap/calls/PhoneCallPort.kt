package ai.xianhuang.agent.core.cap.calls

import kotlinx.serialization.json.JsonObject

/**
 * 一通 AI 电话要办的事:只对这一通有效。[goal] 这通电话为了什么;[questions] 要逐条问到的事;
 * [context] 给 AI 答对方问话用的背景(公司与岗位介绍、答疑口径);[opening] 开场白里「受谁委托、为什么打」那半句;
 * [language] 这通电话说什么语言([LANG_ZH] 或 [LANG_EN]):开场白、提问、识别都按它来,goal、questions、context、opening 也该用这种语言写。
 */
data class PhoneCallTask(
    val goal: String,
    val questions: List<String>,
    val context: String = "",
    val opening: String = "",
    val language: String = LANG_ZH,
) {
    companion object {
        const val LANG_ZH = "zh"
        const val LANG_EN = "en"
        val LANGUAGES = listOf(LANG_ZH, LANG_EN)

        /** 没说用什么语言时按要问的话来定:目的和问题里一个汉字都没有、又有字母,就是英语,否则中文。 */
        fun inferLanguage(goal: String, questions: List<String>): String {
            val text = goal + questions.joinToString("")
            val han = text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
            return if (!han && text.any { it in 'a'..'z' || it in 'A'..'Z' }) LANG_EN else LANG_ZH
        }

        const val MAX_GOAL = 400
        const val MAX_QUESTIONS = 8
        const val MAX_QUESTION = 200
        const val MAX_CONTEXT = 1000
        const val MAX_OPENING = 120
    }
}

/**
 * 宿主的 AI 电话:用手机的运营商通话拨出,接通后由本机的语音会话按 [PhoneCallTask] 提问,挂断后整理结果。
 * 结果都是给模型看的 JSON:ok、status、message,以及通话的整理(见 docs/dev/calls.md)。号码的格式与来源、
 * 用户的同意由核心在调用前把关,宿主只再拦紧急号码和忙线。
 */
interface PhoneCallPort {
    /** 现在不能拨的原因(给模型看的一句英文);能拨为 null。 */
    fun unavailable(): String?

    /** 这个号码是不是系统认定的紧急号码。 */
    fun emergency(number: String): Boolean

    /** 拨出。[wait] 为 true 时等到这通电话结束、整理完再返回;否则拨出即返回,之后用 [state] 查。 */
    suspend fun dial(number: String, task: PhoneCallTask, conversationId: String?, wait: Boolean): JsonObject

    /** 现在的通话状态;没有通话时带上这个任务自己拨的上一通的结果(有的话)。别的任务、以前打的电话不带:模型会把它当成这一通的结果。 */
    suspend fun state(): JsonObject

    /** 挂断 AI 正在打的这一通。 */
    suspend fun hangup(): JsonObject

    /** AI 停止说话和收音,电话留给机主自己接着讲。 */
    suspend fun takeover(): JsonObject
}
