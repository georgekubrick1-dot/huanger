package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 只在准备调用本轮第一个工具时，独立判断用户是在讨论，还是要读取或操作。
 * 每个模型最多等 [timeoutMs];等不到就不再换下一个模型串行等(上游卡住时换谁都慢),按主模型自己的决定走。
 */
internal class IntentGate(
    private val judge: ChatModel,
    private val fallback: ChatModel? = null,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    enum class Intent { Discuss, Read, Act }

    /** 只问大模型:0.7.3.6 删掉了这里接决策模型的路(intent_gate 场景,用户判无效),不论决策模型开在哪一档。 */
    suspend fun assess(task: String, priorTurns: List<Turn>): Intent? {
        val prior = Conversation.context(priorTurns, maxTurns = 3, maxTokens = 800)
            ?.parts?.filterIsInstance<Part.Text>()?.joinToString("\n") { it.text }.orEmpty()
        return askModel(task, prior)
    }

    private suspend fun askModel(task: String, prior: String): Intent? {
        val input = buildString {
            if (prior.isNotEmpty()) appendLine(prior).appendLine()
            append("The user's current message:\n").append(task)
        }
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        for (candidate in listOfNotNull(judge, fallback)) {
            var timedOut = true
            val result = try {
                withTimeoutOrNull(timeoutMs) {
                    val reply = candidate.complete(Prompts.role("intent_gate"), messages, emptyList())
                    timedOut = false
                    parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                timedOut = false
                null
            }
            if (result != null) return result
            if (timedOut) return null
        }
        return null
    }

    companion object {
        /** 意图判断最多等多久(正常 1–2 秒;铺量 #35/#41 上游卡住时等了 8 秒以上)。 */
        const val TIMEOUT_MS = 4_000L

        /**
         * 用户原话里有让晃儿去做的祈使说法(「去更多设置里试试」「试一下」「帮我删掉」「把它删了」)。
         * 只用来否决「讨论」:命中时模型提议的手机操作照常执行,没命中时照旧按判断走。
         */
        fun imperative(words: String): Boolean = IMPERATIVE.containsMatchIn(words) && !HYPOTHETICAL.containsMatchIn(words)

        private val IMPERATIVE = Regex(
            "试(?:一下|一试|试|下)|(?:你|帮我|给我|麻烦)?去(?:试|删|点|找|看|打开|设置|更多|长按)|" +
                "(?:帮我|给我|你|把).{0,12}(?:删掉|删了|删除|关掉|取消掉|清掉)|^\\s*(?:删掉|删了|删除|关掉)|" +
                "(?i)\\b(?:try it|go (?:and )?(?:try|delete|open))\\b",
        )
        private val HYPOTHETICAL = Regex("(?:为什么|为啥|怎么会|是不是).{0,6}(?:没|不)(?:去)?试")

        fun parse(raw: String): Intent? = when (raw.trim().removePrefix("`").removeSuffix("`").trim().uppercase()) {
            "DISCUSS" -> Intent.Discuss
            "READ" -> Intent.Read
            "ACT" -> Intent.Act
            else -> null
        }
    }
}
