package ai.xianhuang.agent.core.react

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 用户每发一句话,晃儿给这句话点一个表情(0.7.2.12,同 Telegram / 微信的消息表情):从 [ALLOWED] 里挑一个最贴切的,
 * 挑不出、超时、模型不可用或回了别的字都用 [FALLBACK](🫡 收到)。只是一个回应,不影响任务本身,也不进对话上下文。
 *
 * 0.7.3.4–0.7.3.5 曾接决策模型(场景 message_react);0.7.3.6 删了(用户看过测评判无效:和人标的一致率远低于大模型),
 * 不论决策模型开在哪一档都只问轻量大模型,和以前的关档一样。
 */
object MessageReaction {
    /** 兜底:收到。 */
    const val FALLBACK = "🫡"

    /**
     * 能点的表情,唯一的清单:顺序即提示词里的顺序,第一个是兜底。提示词(roles/message_react.md)里的清单与这里一致,
     * 由 MessageReactionTest 核对。
     * 只收字面意思明确、不会被读成暗示或嘲讽的;新于 Unicode 12 的只有原来就有的 🫡(minSdk 29 的系统字体不一定有)。
     */
    val ALLOWED: List<String> = listOf(
        // 回应、情绪
        FALLBACK, "👍", "👌", "🙏", "🤝", "❤️", "🥰", "😊", "👋", "😂", "😮", "🤔",
        "💡", "👀", "😢", "🤗", "💪", "🎉", "🎂", "🎁", "🧧", "🔥", "💯",
        // 吃喝、出行
        "😋", "🍜", "☕", "✈️", "🚄", "🚗", "🗺️", "🏨", "🧳",
        // 购物、钱、工作学习、看病
        "🛒", "📦", "💰", "🏷️", "💼", "📅", "⏰", "📚", "✍️", "🏥",
        // 天气、作息、运动娱乐
        "☀️", "🌧️", "❄️", "🌙", "😴", "⚽", "🎵", "🎬", "📸",
        // 宠物、家、数码
        "🐶", "🐱", "🏠", "🧹", "📱", "💻",
    )

    const val TIMEOUT_MS = 6_000L
    private const val MAX_INPUT = 300

    /** 角色提示词(prompts/roles/message_react.md);表情清单和 [ALLOWED] 一致由测试核对。 */
    val SYSTEM: String get() = Prompts.role("message_react")

    /** 材料:用户的话放进 <message>,不让它自己把标签合上。 */
    fun input(text: String): String = "<message>\n" + text.trim().take(MAX_INPUT).replace(TAG, "") + "\n</message>"
    private val TAG = Regex("</?\\s*message\\s*>", RegexOption.IGNORE_CASE)

    /**
     * 把模型的回复认成 [allowed] 里的一个表情;认不出为 null。取最先出现的那个;同一位置有几个都对得上时
     * (ZWJ 组合表情以另一个表情开头)取对上最长的那个。有没有变体选择符(U+FE0F)都认。
     */
    fun parse(reply: String, allowed: List<String> = ALLOWED): String? {
        val text = reply.trim()
        if (text.isEmpty()) return null
        var best: String? = null
        var bestAt = Int.MAX_VALUE
        var bestLength = 0
        for (e in allowed) for (form in linkedSetOf(e, e.replace(VS16, ""))) {
            if (form.isEmpty()) continue
            val at = text.indexOf(form)
            if (at < 0) continue
            if (at < bestAt || (at == bestAt && form.length > bestLength)) {
                best = e
                bestAt = at
                bestLength = form.length
            }
        }
        return best
    }
    private const val VS16 = "️"

    /** 给 [text] 挑一个表情:只问 [model];[model] 为 null、出错、超时([timeoutMs])或认不出时为 [FALLBACK]。 */
    suspend fun pick(model: ChatModel?, text: String, timeoutMs: Long = TIMEOUT_MS): String {
        val words = text.trim().take(MAX_INPUT)
        if (words.isEmpty()) return FALLBACK
        return askModel(model, words, timeoutMs) ?: FALLBACK
    }

    /** 问轻量大模型;没有模型、出错、超时或认不出为 null。 */
    private suspend fun askModel(model: ChatModel?, words: String, timeoutMs: Long): String? {
        if (model == null) return null
        val reply = try {
            withTimeoutOrNull(timeoutMs) {
                model.complete(SYSTEM, listOf(Message(Role.User, listOf(Part.Text(input(words))), Author.User)), emptyList())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        return parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
    }
}
