package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.model.takeWhole
import ai.xianhuang.agent.core.model.wholeEnd
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 单个工具结果的长度上限(省 token):一次结果超过 [MAX_CHARS] 字时,只把开头约 [KEEP_CHARS] 字交给模型,
 * 全文存在本任务里(见 [Store]),结果里写明「resultId + nextOffset,用 read_result 接着读」。
 * 之后每一步都要带着这条结果重读,直到下一次压缩,所以大结果截短在源头最省。
 *
 * 只截「长文字字段」(字符串值),结局字段(ok、error、snapshotId、观察编号这类短值)原样留着;
 * 读屏一类结果(元素表、屏幕差异)不截,见 [exempt]——它们由读屏自己的上限和差异屏管。
 */
internal object ResultCap {
    /** 超过这么多字才截。 */
    const val MAX_CHARS = 6_000
    /** 截后交给模型的正文大约多少字。 */
    const val KEEP_CHARS = 5_000
    /** read_result 一次默认读多少字。 */
    const val PAGE_CHARS = 5_000
    /** 本任务最多存几条被截的全文(最早的先丢)。 */
    const val MAX_STORED = 30

    /** 本任务里被截短的结果全文。 */
    class Store {
        private val texts = LinkedHashMap<String, String>()
        private var next = 1
        @Synchronized fun put(text: String): String {
            val id = "r${next++}"
            texts[id] = text
            while (texts.size > MAX_STORED) texts.remove(texts.keys.first())
            return id
        }
        @Synchronized fun get(id: String): String? = texts[id]
    }

    /** 读屏、读元素这类结果不截(截了会丢可点的元素,模型就点不准)。 */
    fun exempt(verb: Verb?): Boolean = verb in EXEMPT

    private val EXEMPT = setOf(
        Verb.Observe, Verb.ListElements, Verb.Query, Verb.PhoneFind, Verb.Screenshot, Verb.ViewPastScreens, Verb.ViewUserScreen,
        Verb.ToolLoad, Verb.ReadResult, Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser,
        // 自带长度上限、模型自己定了要多长的:子任务的回报(maxResultChars)、读记录(分页)
        Verb.SpawnAgent, Verb.HistoryRead, Verb.NoticesRead,
    )

    /**
     * 太长就截:把最长的几个字符串字段依次截短到整份约 [KEEP_CHARS] 字,全文(整份 JSON)存进 [store]。
     * 返回截过的结果;没超就原样返回。
     */
    fun cap(content: JsonObject, store: Store): JsonObject {
        // 带着屏幕(动作后的差异屏、元素表)的不截:截了模型就点不准,屏幕由差异屏和读屏上限自己管
        if (SCREEN_KEYS.any { it in content }) return content
        val raw = content.toString()
        if (raw.length <= MAX_CHARS) return content
        val id = store.put(raw)
        var budget = KEEP_CHARS
        // 短字段先算:它们原样留着
        val strings = mutableListOf<Pair<List<Any>, String>>()
        collect(content, emptyList(), strings)
        val longOnes = strings.filter { it.second.length > LONG_FIELD }.sortedByDescending { it.second.length }
        val fixed = raw.length - longOnes.sumOf { it.second.length }
        budget = (budget - fixed).coerceAtLeast(MIN_FIELD * longOnes.size.coerceAtLeast(1))
        // 按长度比例分给各长字段
        val total = longOnes.sumOf { it.second.length }.coerceAtLeast(1)
        val cuts = longOnes.associate { (path, s) ->
            val keep = (budget.toLong() * s.length / total).toInt().coerceAtLeast(MIN_FIELD)
            path to if (s.length <= keep) s else s.takeWhole(keep) + " …[cut]"
        }
        val capped = if (cuts.isEmpty()) content else rewrite(content, emptyList(), cuts) as JsonObject
        // 没有长字符串(一大串短条目的数组):整份截成一段文字
        // 整份截成一段文字时,结果语义(ok、status、executed、evidence)原样留着(F3/E B6)
        val out = if (capped.toString().length > MAX_CHARS) JsonObject(mapOf("ok" to JsonPrimitive(true)) +
            StatusRead.KEEP_ON_CUT.mapNotNull { k -> content[k]?.let { k to it } } +
            ("preview" to JsonPrimitive(raw.takeWhole(KEEP_CHARS) + " …[cut]"))
        ) else capped
        return JsonObject(out + mapOf(
            "truncated" to JsonPrimitive(true),
            "resultId" to JsonPrimitive(id),
            "totalChars" to JsonPrimitive(raw.length),
            "nextOffset" to JsonPrimitive(KEEP_CHARS),
            "more" to JsonPrimitive("This result is cut to save context. Call read_result with resultId \"$id\" and offset $KEEP_CHARS to read the rest only if you need it."),
        ))
    }

    /** read_result:从全文的 [offset] 起读 [max] 字。 */
    fun page(store: Store, id: String, offset: Int, max: Int): JsonObject? {
        val text = store.get(id) ?: return null
        val from = offset.coerceIn(0, text.length)
        // 切点落在 emoji 中间时退一格,整个留给下一页
        val to = text.wholeEnd(from, max)
        return JsonObject(buildMap {
            put("ok", JsonPrimitive(true))
            put("resultId", JsonPrimitive(id))
            put("text", JsonPrimitive(text.substring(from, to)))
            put("offset", JsonPrimitive(from))
            put("totalChars", JsonPrimitive(text.length))
            if (to < text.length) put("nextOffset", JsonPrimitive(to))
        })
    }

    private val SCREEN_KEYS = setOf("screen", "elements", "snapshotId")
    private const val LONG_FIELD = 400
    private const val MIN_FIELD = 300

    private fun collect(e: JsonElement, path: List<Any>, out: MutableList<Pair<List<Any>, String>>) {
        when (e) {
            is JsonObject -> e.forEach { (k, v) -> collect(v, path + k, out) }
            is JsonArray -> e.forEachIndexed { i, v -> collect(v, path + i, out) }
            is JsonPrimitive -> if (e.isString) out += path to e.content
        }
    }

    private fun rewrite(e: JsonElement, path: List<Any>, cuts: Map<List<Any>, String>): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { (k, v) -> rewrite(v, path + k, cuts) })
        is JsonArray -> JsonArray(e.mapIndexed { i, v -> rewrite(v, path + i, cuts) })
        is JsonPrimitive -> cuts[path]?.let(::JsonPrimitive) ?: e
    }
}
