package ai.xianhuang.agent.core.trace

import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okio.ByteString.Companion.encodeUtf8
import java.io.File

/**
 * 开发者记录(0721,用户授权:上传的开发者记录不再脱敏):这次运行里每一次模型调用的完整请求和回复,
 * 主循环和所有旁路调用(结局判定、方向核对、压缩、提醒、记忆提取、轻量模型、子任务……)都记,一次一份
 * `native-traces/<run>/calls/<序号>.json`:system 全文、tools 定义、messages 全文、模型名、角色、回复、token、耗时、出错。
 *
 * 不脱敏、不截断;只有图片的 base64 换成指纹和读屏编号(截图本身在 `runs/<run>/screens/`)。
 * 每次运行总量上限 [limitBytes]:超了先丢已经记过的读屏树(工具结果里的 elements/tree,内容相同的只记第一次),
 * 请求和回复的其余部分照记;仍超时停记,原因写进 `calls/manifest.json`。
 * 详细记录关着时不建这个对象(调用方不包装模型)。
 */
class ModelCallLog(private val dir: File, private val limitBytes: Long = DEFAULT_LIMIT_BYTES) {
    private var seq = 0
    private var bytes = 0L
    private val seenTrees = HashSet<String>()
    private val dropped = LinkedHashMap<String, Int>()
    @Volatile private var stopped: String? = null

    init { dir.mkdirs(); writeManifest() }

    val used: Long @Synchronized get() = bytes

    /** 记一次调用;[role] 是调用场景(按系统提示词认出的内部角色,主循环为 main,子任务为 child)。 */
    @Synchronized fun record(
        model: String, role: String, system: String, messages: List<Message>, tools: List<ToolSpec>,
        reply: ModelReply?, error: Throwable?, startedAtMs: Long, latencyMs: Long,
    ) {
        if (stopped != null) { count("call_after_limit"); writeManifest(); return }
        val n = ++seq
        var body = encode(n, model, role, system, messages, tools, reply, error, startedAtMs, latencyMs, dropTrees = false)
        if (bytes + body.size > limitBytes) {
            body = encode(n, model, role, system, messages, tools, reply, error, startedAtMs, latencyMs, dropTrees = true)
        }
        if (bytes + body.size > limitBytes) {
            stopped = "run_limit"
            count("call_after_limit")
            writeManifest()
            return
        }
        runCatching { File(dir, "%05d.json".format(n)).writeBytes(body) }.onSuccess { bytes += body.size }
            .onFailure { stopped = "write_error"; }
        writeManifest()
    }

    private fun count(what: String) { dropped[what] = (dropped[what] ?: 0) + 1 }

    private fun encode(
        n: Int, model: String, role: String, system: String, messages: List<Message>, tools: List<ToolSpec>,
        reply: ModelReply?, error: Throwable?, startedAtMs: Long, latencyMs: Long, dropTrees: Boolean,
    ): ByteArray = buildJsonObject {
        put("seq", n); put("model", model); put("role", role); put("startedAtMs", startedAtMs); put("latencyMs", latencyMs)
        put("system", system)
        put("tools", JsonArray(tools.map { t -> buildJsonObject {
            put("name", t.name); put("description", t.description)
            put("parameters", runCatching { Json.parseToJsonElement(t.parametersJsonSchema) }.getOrElse { JsonPrimitive(t.parametersJsonSchema) })
        } }))
        put("messages", JsonArray(messages.map { m -> buildJsonObject {
            put("role", m.role.name.lowercase()); put("author", m.author.name.lowercase())
            put("parts", JsonArray(m.parts.map { part(it, dropTrees) }))
        } }))
        reply?.let { r -> put("reply", buildJsonObject {
            put("stopReason", r.stopReason.name)
            put("parts", JsonArray(r.parts.map { part(it, false) }))
            r.usage?.let { u -> put("usage", buildJsonObject {
                put("input", u.inputTokens); put("output", u.outputTokens); put("cached", u.cachedInputTokens); put("reasoning", u.reasoningTokens)
            }) }
        }) }
        error?.let { put("error", (it::class.simpleName ?: "error") + ": " + it.message.orEmpty()) }
    }.toString().toByteArray()

    private fun part(p: Part, dropTrees: Boolean): JsonElement = when (p) {
        is Part.Text -> buildJsonObject { put("type", "text"); put("text", p.text) }
        is Part.Image -> buildJsonObject {
            put("type", "image"); put("mime", p.mime); put("width", p.width); put("height", p.height)
            p.screenshotId?.let { put("screenshotId", it) }
            put("sha256", p.pngBase64.encodeUtf8().sha256().hex()); put("base64Chars", p.pngBase64.length)
        }
        is Part.ToolCall -> buildJsonObject { put("type", "tool_call"); put("id", p.id); put("name", p.name); put("arguments", p.argsJson) }
        is Part.ToolResult -> buildJsonObject {
            put("type", "tool_result"); put("callId", p.callId); put("isError", p.isError)
            put("content", if (dropTrees) treeless(p.content) else p.content)
        }
        is Part.Thinking -> buildJsonObject { put("type", "thinking"); put("text", p.text) }
    }

    /** 超限时的取舍:同一份读屏树(elements/tree)只留第一次,后面的换成指纹。 */
    private fun treeless(content: String): String {
        val o = runCatching { Json.parseToJsonElement(content) as? JsonObject }.getOrNull() ?: return content
        fun strip(obj: JsonObject): JsonObject = JsonObject(obj.mapValues { (k, v) ->
            when {
                k in TREE_KEYS -> {
                    val key = v.toString().encodeUtf8().sha256().hex()
                    if (seenTrees.add(key)) v else { count("repeated_screen_tree"); JsonPrimitive("[dropped repeated screen tree sha256=$key]") }
                }
                v is JsonObject -> strip(v)
                else -> v
            }
        })
        return strip(o).toString()
    }

    @Synchronized private fun writeManifest() {
        val m = buildJsonObject {
            put("calls", seq); put("bytes", bytes); put("limitBytes", limitBytes)
            stopped?.let { put("stopped", it) }
            put("dropped", JsonObject(dropped.mapValues { JsonPrimitive(it.value) }))
            put("note", NOTE)
        }
        runCatching { File(dir, "manifest.json").writeText(m.toString()) }
    }

    companion object {
        /** 64 MiB:本轮 118 次调用、最长 11.7 万字的请求全量约 12 MiB,留 5 倍余量;压缩后远低于上传的 40 MiB。 */
        const val DEFAULT_LIMIT_BYTES = 64L * 1024 * 1024
        private val TREE_KEYS = setOf("elements", "tree")
        const val NOTE = "完整记录每次模型调用(主循环与旁路),不脱敏、不截断;图片只记指纹与读屏编号(截图见 runs/<run>/screens)。" +
            "密码箱里的密钥、支付密码、输入框标为密码的文字本来就不经过模型,这里不会出现。超过上限时先丢重复的读屏树(dropped 计数),仍超则停记(stopped)。"
    }
}

/** 包一层:每次调用记进 [log]。[role] 为 null 时按系统提示词认([Prompts.roleOf]),认不出记成 [fallbackRole]。 */
fun ChatModel.logged(log: () -> ModelCallLog?, fallbackRole: String = "main"): ChatModel {
    val inner = this
    fun roleOf(system: String, tools: List<ToolSpec>) = runCatching { Prompts.roleOf(system, tools.map { it.name }) }.getOrNull() ?: fallbackRole
    suspend fun <T : ModelReply> around(system: String, messages: List<Message>, tools: List<ToolSpec>, call: suspend () -> T): T {
        val l = log() ?: return call()
        val start = System.currentTimeMillis()
        try {
            return call().also { l.record(inner.name, roleOf(system, tools), system, messages, tools, it, null, start, System.currentTimeMillis() - start) }
        } catch (e: CancellationException) {
            l.record(inner.name, roleOf(system, tools), system, messages, tools, null, e, start, System.currentTimeMillis() - start); throw e
        } catch (e: Throwable) {
            l.record(inner.name, roleOf(system, tools), system, messages, tools, null, e, start, System.currentTimeMillis() - start); throw e
        }
    }
    return if (inner is StreamingChatModel) object : StreamingChatModel, ChatModel by inner {
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = around(system, messages, tools) { inner.complete(system, messages, tools) }
        override suspend fun completeStreaming(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit) =
            around(system, messages, tools) { inner.completeStreaming(system, messages, tools, onText) }
    } else object : ChatModel by inner {
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = around(system, messages, tools) { inner.complete(system, messages, tools) }
    }
}
