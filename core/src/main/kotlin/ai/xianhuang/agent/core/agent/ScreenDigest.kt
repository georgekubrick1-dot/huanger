package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 实验(开关 [SpeedFlags.screenDigest],默认关):旧屏只留摘要。发出的请求里只有最近 [Policy.keep] 份屏幕
 * (读屏结果的元素表、窗口树,动作结果带的 `screen`)原样,更早的换成一段摘要([DIGEST]):在哪个 App、读屏与截图编号、标题、
 * 屏上开头的一些字([Policy.chars] 个字以内);结局字段和其余短字段照留,调用(点了什么)本来就在助手消息里。
 * 摘要随屏幕所在位置一起换,裁剪线只往后走,换过的屏在之后的请求里一直是同一份摘要。
 *
 * - 留下的第一份是差异屏幕时,往前补到最近一份全量的,差异才看得懂。
 * - [Policy.batch] 大于 0 时分段换:线之前攒满 `batch` 份还没换的屏才一起换,中间的请求只追加(前缀不变);
 *   为 0 时每多一份屏就换掉最旧的那一份(滑动窗口)。
 * - 线之前的助手画面(截图)换成可回看的占位,和压缩时一样;用户的话、照片不动。
 *
 * - 线之前最后一条用户或工具消息带上 [Message.cacheBreak]:显式缓存的服务商在那里多标一个断点(下一次换屏只改写线之后的)。
 *
 * 只返回副本,完整历史不变。在 [ContextCompressor] 之后作用于要发出的那份消息(压缩看到的仍是完整历史,
 * 状态不受影响)。设计与评测见 docs/dev/context-screen-digest.md。
 */
internal object ScreenDigest {
    data class Policy(val keep: Int = 1, val batch: Int = 0, val chars: Int = 200) {
        init { require(keep >= 1 && batch >= 0 && chars >= 0) }
    }

    /** 开关打开时的做法:按离线回放(见文档)前缀缓存下最省的一档。 */
    val DEFAULT = Policy()

    private val OBSERVATIONS = setOf(Verb.Observe, Verb.ListElements)
    private val OUTCOME = setOf("ok", "error", "message", "recoverable", "exitCode", "changed")
    private const val LONG = 300
    private const val SCREEN = "screen"
    private val TEXT_KEYS = listOf("text", "description", "title", "name")
    /** 元素名里常见的开发者 id(资源 id、带 # 的拼接名),不算屏上的字。 */
    private val DEV_NAME = Regex("""^[A-Za-z0-9_.:/#$-]*(_|:id/|#)[A-Za-z0-9_.:/#$ -]*$""")

    /** 一份屏幕在消息里的位置。[full]:全量(读屏或 screen.full);否则是差异。 */
    private data class Spot(val msg: Int, val callId: String, val full: Boolean)

    fun apply(messages: List<Message>, tools: ToolIndex, policy: Policy = DEFAULT): List<Message> {
        val verbs = HashMap<String, Verb?>()
        messages.forEach { m -> m.parts.filterIsInstance<Part.ToolCall>().forEach { verbs[it.id] = tools.verb(it.name) } }
        val spots = messages.flatMapIndexed { i, m ->
            m.parts.mapIndexedNotNull { j, p ->
                when {
                    p is Part.ToolResult -> screenOf(p, verbs[p.callId])?.let { Spot(i, p.callId, it) }
                    // 批做完后补的那一屏(用户消息里的整屏 JSON):同样是一份全量屏,旧的一样换成摘要
                    p is Part.Text && m.author == Author.Huanger && m.role == Role.User && batchScreen(p.text) != null -> Spot(i, textKey(i, j), true)
                    else -> null
                }
            }
        }
        if (spots.isEmpty()) return messages
        var first = (spots.size - policy.keep).coerceAtLeast(0)
        while (first > 0 && !spots[first].full) first--
        // 分段:线之前只换 batch+1 的整数倍份,攒够了才一起换
        val older = if (policy.batch == 0) first else first / (policy.batch + 1) * (policy.batch + 1)
        val line = spots[older].msg
        // 显式缓存的锚点:之后的请求最早从线上这份屏起改写(线之前的已是摘要或不是屏,字节不再变)。在线之前最后一条能标的消息
        // (用户的话或工具结果;助手消息不标)多标一个断点,下一次换屏时从这里命中,而不是退回系统提示词(见 Message.cacheBreak)。
        // 隐式缓存的服务商不看这个标记。
        val anchor = (line - 1 downTo 0).firstOrNull { messages[it].role == Role.User || messages[it].role == Role.Tool } ?: -1
        fun mark(ms: List<Message>) = if (anchor < 0) ms else ms.mapIndexed { i, m -> if (i == anchor) m.copy(cacheBreak = true) else m }
        if (older == 0) return mark(messages)
        val gone = spots.subList(0, older).map { it.callId }.toSet()
        return messages.mapIndexed { i, m ->
            if (i >= line || m.author == Author.User) m else {
                val parts = m.parts.mapIndexed { j, p ->
                    when {
                        p is Part.ToolResult && p.callId in gone -> p.copy(content = digest(p.content, policy.chars))
                        p is Part.Text && textKey(i, j) in gone -> Part.Text(batchDigest(p.text, policy.chars))
                        p is Part.Image && p.screenshotId != null -> Part.Text(HistoryPruner.olderImage(p.screenshotId))
                        else -> p
                    }
                }
                if (parts == m.parts) m else m.copy(parts = parts)
            }
        }.let(::mark)
    }

    /**
     * 路书分段取(段与段之间只传结果,不传点击历史):[line] 之前的屏全换成摘要(只留在哪个 App、编号、标题,[chars] 个字以内),
     * 截图换成可回看的占位。线之后第一份屏是差异时线往前挪到最近一份全量,差异才看得懂。用户的话不动。
     * 和 [apply] 不同,这里返回的是要替换进完整历史的那份(上一段的屏之后再也不用原样发)。
     */
    fun elideBefore(messages: List<Message>, line: Int, tools: ToolIndex, chars: Int = 0): List<Message> {
        val verbs = HashMap<String, Verb?>()
        messages.forEach { m -> m.parts.filterIsInstance<Part.ToolCall>().forEach { verbs[it.id] = tools.verb(it.name) } }
        val spots = messages.flatMapIndexed { i, m ->
            m.parts.mapNotNull { p -> (p as? Part.ToolResult)?.let { r -> screenOf(r, verbs[r.callId])?.let { Spot(i, r.callId, it) } } }
        }
        var cut = line
        val firstAfter = spots.indexOfFirst { it.msg >= line }
        if (firstAfter >= 0 && !spots[firstAfter].full) {
            var k = firstAfter
            while (k > 0 && !spots[k].full) k--
            cut = minOf(cut, spots[k].msg)
        }
        val gone = spots.filter { it.msg < cut }.map { it.callId }.toSet()
        if (gone.isEmpty()) return messages
        return messages.mapIndexed { i, m ->
            if (i >= cut || m.author == Author.User) m else {
                val parts = m.parts.map { p ->
                    when {
                        p is Part.ToolResult && p.callId in gone -> p.copy(content = digest(p.content, chars))
                        p is Part.Image && p.screenshotId != null -> Part.Text(HistoryPruner.olderImage(p.screenshotId))
                        else -> p
                    }
                }
                if (parts == m.parts) m else m.copy(parts = parts)
            }
        }
    }

    private fun textKey(msg: Int, part: Int) = "#batch-view:$msg:$part"

    /** 批后补屏的固定开头(提示词 batch_view_note 里 screen: 之前的部分)。 */
    private val BATCH_HEAD: String by lazy { Feedback.format("batch_view_note", "screen" to "").trimEnd() }

    /** 批后补屏消息里的那份屏(JSON);不是这种消息时为 null。 */
    private fun batchScreen(text: String): String? {
        if (!text.startsWith(BATCH_HEAD.substringBefore('\n'))) return null
        val at = text.indexOf(SCREEN_MARK).takeIf { it >= 0 } ?: return null
        return text.substring(at + SCREEN_MARK.length).trim().takeIf { it.startsWith("{") }
    }

    private const val SCREEN_MARK = "screen: "

    private fun batchDigest(text: String, chars: Int): String {
        val json = batchScreen(text) ?: return text
        return listOf(Feedback["screen_digest"], digest(json, chars)).joinToString("\n")
    }

    /** 这条结果是不是一份屏幕:true 全量、false 差异、null 不是。 */
    private fun screenOf(r: Part.ToolResult, verb: Verb?): Boolean? {
        if ("\"elements\":[" !in r.content && "\"$SCREEN\":{" !in r.content) return null
        val o = parse(r.content) ?: return null
        (o[SCREEN] as? JsonObject)?.let { s ->
            // 动作后附的整屏(withFrame,并行副屏常见)没有 full 字段但带完整元素表:也是全量。
            // 0.7.2.2 荣耀:当成差异后一路往前找全量找到头,旧屏一份都没换成摘要,子任务请求涨到 4 万字连撞 524
            if ("full" !in s) return if (s["elements"] is JsonArray) true else false
            return s["full"] == JsonPrimitive(true)
        }
        return if (verb in OBSERVATIONS && o["elements"] is JsonArray) true else null
    }

    private fun digest(content: String, chars: Int): String {
        val o = parse(content) ?: return content
        val screen = o[SCREEN] as? JsonObject
        val source = screen ?: o
        val words = LinkedHashSet<String>()
        listOf("tree", "elements", "added", "changed").forEach { k -> source[k]?.let { collect(it, words) } }
        val text = words.joinToString(" | ").let { if (it.length <= chars) it else it.take(chars) + "…" }
        fun s(k: String) = (source[k] as? JsonPrimitive)?.contentOrNull ?: (o[k] as? JsonPrimitive)?.contentOrNull
        val summary = buildJsonObject {
            put("note", Feedback["screen_digest"])
            listOf("currentApp", "currentSite", "title", "snapshotId", "screenshotId").forEach { k -> s(k)?.let { put(k, it) } }
            if (text.isNotEmpty()) put("text", text)
        }
        val kept = o.filter { (k, v) ->
            k != SCREEN && k !in BULKY && (k in OUTCOME || v.toString().length <= LONG)
        }
        return JsonObject(kept + (DIGEST to summary)).toString()
    }

    /**
     * 摘要放在另一个键下、不叫 screen:差异的基准按发出的请求里还看得见的屏算([visibleReads]),换成摘要的屏不能再当基准,
     * 裁剪、折叠认屏幕也只认 screen / elements。
     */
    const val DIGEST = "earlierScreen"

    private val BULKY = setOf("elements", "tree", "visibleText", "screenMap", "added", "removed", "changed", "treeChanges")

    private fun collect(e: JsonElement, out: MutableSet<String>) {
        when (e) {
            is JsonArray -> e.forEach { collect(it, out) }
            is JsonObject -> {
                TEXT_KEYS.forEach { k ->
                    (e[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && !DEV_NAME.matches(it) }?.let(out::add)
                }
                e.values.forEach { if (it is JsonArray || it is JsonObject) collect(it, out) }
            }
            else -> Unit
        }
    }

    private fun parse(s: String): JsonObject? = try {
        Json.parseToJsonElement(s) as? JsonObject
    } catch (e: SerializationException) {
        null
    }
}
