package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 压缩摘要里的「已收集的内容」:折掉的步骤里采集到的文字(phone_collect、phone_extract 的结果)和模型自己写下的进展说明。
 * 收集类任务(车次、订单、榜单)一屏一屏读,上下文涨满后压缩,原来连读到的条目一起丢掉,
 * 晃儿只好交半张表(铺量 #38:「具体车次号我这次没有逐条记全」)。这里把读到的条目单独留下,不随读屏一起丢。
 *
 * 全从调用结果和模型说的话确定性地取,不调模型;总长有上限,超了留最新的。
 */
internal object CollectLedger {
    /** 采集结果一共最多留这么多字(留最新的)。 */
    const val MAX_TEXT = 4_000
    /** 模型的进展说明最多留这么多字。 */
    const val MAX_NOTES = 1_200
    private val READS = setOf(Verb.Collect, Verb.PhoneExtract)
    /** 不可信内容外壳的起止行(phone_collect 的 text 外面包着),不算读到的条目。 */
    private val WRAPPER = setOf(Untrusted.OPEN, Untrusted.CLOSE)

    class Kept(val text: String, val notes: List<String>) {
        val isEmpty: Boolean get() = text.isEmpty() && notes.isEmpty()
    }

    /** [folded] 是折掉的往返;[original]:调用 id → 压缩前的结果原文。 */
    fun keep(folded: List<List<Message>>, tools: ToolIndex, original: Map<String, String>): Kept {
        val texts = ArrayList<String>()
        val notes = ArrayList<String>()
        for (round in folded) {
            val first = round.firstOrNull() ?: continue
            val call = first.parts.firstActionCall()
            first.parts.filterIsInstance<Part.Text>().joinToString(" ") { it.text }.trim()
                .replace(Regex("<task_progress>.*?</task_progress>", RegexOption.DOT_MATCHES_ALL), "").trim()
                .takeIf { it.isNotEmpty() }?.let(notes::add)
            if (call == null || tools.verb(call.name) !in READS) continue
            val raw = original[call.id] ?: round.firstNotNullOfOrNull { m ->
                m.parts.firstNotNullOfOrNull { (it as? Part.ToolResult)?.takeIf { r -> r.callId == call.id }?.content }
            } ?: continue
            val obj = parse(raw) ?: continue
            if (StatusRead.isError(obj)) continue
            val text = listOf("text", "content", "result").firstNotNullOfOrNull { (obj[it] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                ?: items(obj) ?: continue
            texts += text
        }
        // 读到的是屏上/网页上的文字:去掉各次的外壳后整段重新包成不可信内容
        return Kept(Untrusted.wrap(tail(dedupeLines(texts), MAX_TEXT)), tailNotes(notes))
    }

    /** phone_extract 的结果:items 里每条的 text 或 texts(一行一条)。 */
    private fun items(obj: JsonObject): String? = (obj["items"] as? JsonArray)?.mapNotNull { item ->
        val o = item as? JsonObject ?: return@mapNotNull null
        (o["text"] as? JsonPrimitive)?.contentOrNull
            ?: (o["texts"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(" · ")
    }?.filter(String::isNotBlank)?.joinToString("\n")?.takeIf(String::isNotEmpty)

    /** 多次采集常有重叠的行:按行去重,保持先后。 */
    private fun dedupeLines(texts: List<String>): String {
        val seen = LinkedHashSet<String>()
        for (t in texts) for (line in t.lines()) { val l = line.trim(); if (l.isNotEmpty() && l !in WRAPPER) seen += l }
        return seen.joinToString("\n")
    }

    private fun tail(s: String, max: Int): String = if (s.length <= max) s else "…" + s.takeLast(max)

    private fun tailNotes(notes: List<String>): List<String> {
        val out = ArrayDeque<String>()
        var total = 0
        for (n in notes.asReversed()) {
            val one = n.replace('\n', ' ').let { if (it.length > 300) it.take(300) + "…" else it }
            if (total + one.length > MAX_NOTES) break
            out.addFirst(one); total += one.length
        }
        return out.toList()
    }

    private fun parse(json: String): JsonObject? = try {
        Json.parseToJsonElement(json.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
