package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.AskFirstChoice
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 付款卡、先问卡、确认卡挂着时,用户没点按钮、自己打了字:由模型按用户原话判断是同意、拒绝,还是跟这张卡无关
 * (0.7.2.12 c-money,小明 拍板第 5 项;L-4/L-22)。原来按词表下结论(开头是「不/别」就算拒绝),
 * 「不用问了，直接付」被记成拒绝。判断不了([Verdict.Unsure])由调用方再问一次;词表不再下结论。
 */
object CardReplyJudge {
    enum class Verdict { Agree, Refuse, Unrelated, Unsure }

    data class Result(val verdict: Verdict, val reason: String) {
        /** 写进运行记录的一行:结论|依据|用户原话。 */
        fun detail(words: String): String = "${verdict.name.lowercase()}|${reason.take(120)}|${words.take(200)}"
    }

    const val ROLE = "card_reply"
    const val TIMEOUT_MS = 4_000L
    private const val MAX = 400
    private val TAG = Regex("</?\\s*(card|options|message)\\s*>", RegexOption.IGNORE_CASE)

    fun input(card: String, options: List<String>, message: String): String = buildString {
        append("<card>\n").append(card.take(MAX).untag()).append("\n</card>\n")
        append("<options>\n").append(options.joinToString("\n") { "- " + it.take(40).untag() }).append("\n</options>\n")
        append("<message>\n").append(message.take(MAX).untag()).append("\n</message>")
    }

    /** 回复第一行:AGREE / REFUSE / UNRELATED / UNSURE,冒号后是依据;认不出为 null。 */
    fun parse(reply: String): Result? {
        val line = reply.lineSequence().map { it.trim().trim('*', '`', '"', '\'') }.firstOrNull { it.isNotEmpty() } ?: return null
        val head = line.substringBefore(':').substringBefore('：').trim().trim('*', '`').trim().uppercase()
        val reason = line.substringAfter(':', line.substringAfter('：', "")).trim()
        val v = when (head) {
            "AGREE" -> Verdict.Agree
            "REFUSE" -> Verdict.Refuse
            "UNRELATED" -> Verdict.Unrelated
            "UNSURE" -> Verdict.Unsure
            else -> return null
        }
        return Result(v, reason)
    }

    /** [models] 依次试;都出错、超时、回得认不出时为 [Verdict.Unsure]。 */
    suspend fun judge(card: String, options: List<String>, words: String, models: List<ChatModel>): Result {
        if (words.isBlank()) return Result(Verdict.Unsure, "empty")
        val messages = listOf(Message(Role.User, listOf(Part.Text(input(card, options, words))), Author.User))
        for (m in models.distinct()) {
            val r = try {
                withTimeoutOrNull(TIMEOUT_MS) {
                    parse(m.complete(Prompts.role(ROLE), messages, emptyList()).parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (r != null) return r
        }
        return Result(Verdict.Unsure, "no_judgment")
    }

    /** 先问卡、付款卡上的结论换成卡的选择:同意=这一次、拒绝=不允许;无关、判断不了为 null(不算同意也不算拒绝)。 */
    fun choice(r: Result): AskFirstChoice? = when (r.verdict) {
        Verdict.Agree -> AskFirstChoice.Once
        Verdict.Refuse -> AskFirstChoice.Deny
        else -> null
    }

    private fun String.untag() = replace(TAG, "")
}
