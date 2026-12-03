package ai.xianhuang.agent.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * 写给用户的回答是不是原始的结构化输出:整段 JSON、JSON 片段(`…","evidence":"…"}`),或照抄的界面元素
 * (`resource-id=`、`bounds=[…]`)。这些是机器之间的格式,用户看不懂,要整理成自然语言再交出(0.6.13 外卖跟进实测)。
 * 代码块里的不算(用户要的可能就是代码);用户自己要 JSON、代码时由调用方跳过。纯函数。
 */
internal object RawOutput {
    private val FENCE = Regex("```[\\s\\S]*?(```|$)")
    /** 两个字段之间的接缝:`"…","键":` */
    private val SEAM = Regex("\"\\s*,\\s*\"[A-Za-z_][A-Za-z0-9_]*\"\\s*:")
    /** 对象开头:`{"键":` */
    private val OPEN = Regex("\\{\\s*\"[A-Za-z_][A-Za-z0-9_]*\"\\s*:")
    private val ELEMENT = Regex("resource-id=|content-desc=|class(?:Name)?=\"?android\\.|bounds=\\[\\d")
    /** 用户自己要的就是这类格式。 */
    private val ASKED = Regex("(?i)json|代码|源码|\\bcode\\b|原始数据|原文输出")

    fun looksRaw(answer: String): Boolean {
        val text = answer.replace(FENCE, " ").trim()
        if (text.isEmpty()) return false
        if ((text.startsWith("{") || text.startsWith("[")) && parses(text)) return true
        return SEAM.containsMatchIn(text) || OPEN.containsMatchIn(text) || ELEMENT.containsMatchIn(text)
    }

    fun userAsked(words: String): Boolean = ASKED.containsMatchIn(words)

    private fun parses(text: String): Boolean = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        .let { it is JsonObject || it is JsonArray }
}
