package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.core.decision.ClosedJudgment
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionPrompts
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 任务还开着(在跑、在问你、等你处理)时用户发来的一句话该去哪儿。 */
enum class MessageRoute {
    /** 回答正在问的问题(选了、给了缺的信息、说跳过/重试/处理好了)。 */
    Answer,
    /** 补充或修改当前任务(加条件、问进度、换做法、叫停)。 */
    Amend,
    /** 和当前任务无关的新请求。 */
    New,
}

/**
 * 分流:轻量模型按「当前任务的原话、正在问的问题和选项、用户这句话」判断 [MessageRoute]。
 * 拿不准、回得不对、出错都返回 null(调用方维持原来的做法:回答或插话)。限时由调用方包;取消照常往外抛。
 */
object MessageRouter {
    private const val MAX_TASK = 300
    private const val MAX_QUESTION = 300
    private const val MAX_OPTION = 40
    private const val MAX_OPTIONS = 6
    private const val MAX_MESSAGE = 400

    private val TAG = Regex("</?\\s*(task|question|options|message)\\s*>", RegexOption.IGNORE_CASE)

    /** 交给模型的材料;里面自带的标签去掉,免得提前收口。 */
    fun input(task: String, question: String?, options: List<String>?, message: String): String = buildString {
        append("<task>\n").append(headTail(plain(task), MAX_TASK).untag()).append("\n</task>\n")
        val q = question?.trim().orEmpty()
        append("<question>\n").append(q.take(MAX_QUESTION).untag().ifEmpty { "(none)" }).append("\n</question>\n")
        options?.filter(String::isNotBlank)?.takeIf { it.isNotEmpty() }?.let { opts ->
            append("<options>\n").append(opts.take(MAX_OPTIONS).joinToString("\n") { "- " + it.trim().take(MAX_OPTION).untag() }).append("\n</options>\n")
        }
        append("<message>\n").append(plain(message).take(MAX_MESSAGE).untag()).append("\n</message>")
    }

    /** 回复第一行有字的那行:ANSWER / TASK / NEW;UNSURE 和认不出的为 null。 */
    fun parse(reply: String): MessageRoute? {
        val line = reply.lineSequence().map { it.trim().trim('*', '`', '"', '\'', '.', '。') }.firstOrNull { it.isNotEmpty() }?.uppercase() ?: return null
        return when {
            line.startsWith("ANSWER") -> MessageRoute.Answer
            line.startsWith("TASK") -> MessageRoute.Amend
            line.startsWith("NEW") -> MessageRoute.New
            else -> null
        }
    }

    /**
     * [models] 依次试(轻量模型在前,主模型兜底);都判不出为 null。
     * [decider] 按模式接决策模型(见 [ClosedJudgment]):启用档有把握时直接用它的结论(没有提问却选了 answer 的不采用),
     * 否则照旧问 [models];默认不接。
     */
    suspend fun route(
        task: String, question: String?, options: List<String>?, message: String, models: List<ChatModel>,
        decider: Decider = Decider.NONE,
    ): MessageRoute? {
        if (plain(message).isBlank()) return null
        return ClosedJudgment.judge(
            decider, ROLE,
            state = { state(task, question, options, message) },
            questions = { mapOf(QUESTION to DecisionPrompts.choice(ROLE)) },
            adopt = ClosedJudgment.single(QUESTION) { c -> ofChoice(c, question)?.let { ClosedJudgment.Adopted(it) } },
            label = ::label,
        ) { askModels(task, question, options, message, models) }
    }

    private suspend fun askModels(task: String, question: String?, options: List<String>?, message: String, models: List<ChatModel>): MessageRoute? {
        val messages = listOf(Message(Role.User, listOf(Part.Text(input(task, question, options, message))), Author.User))
        for (m in models.distinct()) {
            val reply = try {
                m.complete(Prompts.role("message_route"), messages, emptyList()).parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
            // 模型明确说拿不准:不再换模型问,按原来的做法
            return parse(reply)
        }
        return null
    }

    /** 决策模型的调用场景与问题文件(prompts/decision/message_route.md)。 */
    const val ROLE = "message_route"
    const val QUESTION = "route"

    /**
     * 交给决策模型的材料(state 写法,见 prompts/decision/message_route.md):scenario 在前,然后 task、question(没在问为 "(none)")、
     * 有选项时 options、message;截断同 [input]。
     */
    fun state(task: String, question: String?, options: List<String>?, message: String): JsonObject = DecisionPrompts.state(ROLE, buildJsonObject {
        put("task", headTail(plain(task), MAX_TASK))
        put("question", question?.trim().orEmpty().take(MAX_QUESTION).ifEmpty { "(none)" })
        options?.filter(String::isNotBlank)?.takeIf { it.isNotEmpty() }?.let { opts ->
            putJsonArray("options") { opts.take(MAX_OPTIONS).forEach { add(it.trim().take(MAX_OPTION)) } }
        }
        put("message", plain(message).take(MAX_MESSAGE))
    })

    /** 决策模型的选项名换成去向;「没在提问却说是回答」和认不出的为 null(不采用,回落到大模型)。 */
    fun ofChoice(choice: String, question: String?): MessageRoute? = when (choice) {
        "answer" -> MessageRoute.Answer.takeIf { !question.isNullOrBlank() }
        "task" -> MessageRoute.Amend
        "new" -> MessageRoute.New
        else -> null
    }

    /** 大模型的结论写成决策模型的选项名(记录里比一致率用);判不出记 unsure(决策模型没有这个选项,记录里算不一致)。 */
    fun label(route: MessageRoute?): String = when (route) {
        MessageRoute.Answer -> "answer"
        MessageRoute.Amend -> "task"
        MessageRoute.New -> "new"
        null -> "unsure"
    }

    private fun plain(text: String) = UserScreenMessage.parse(AttachedPage.parse(text).words).words.trim()

    private fun String.untag() = replace(TAG, "")

    /**
     * G-10:任务原话超长时留头留尾,中间用「…」接上。只截头时后半的约束(「别用花呗」)分流模型看不到,
     * 会把补充约束的话判成新事。
     */
    internal fun headTail(text: String, max: Int): String {
        if (text.length <= max) return text
        val head = (max - 1) / 2
        return text.take(head) + "…" + text.takeLast(max - 1 - head)
    }
}
