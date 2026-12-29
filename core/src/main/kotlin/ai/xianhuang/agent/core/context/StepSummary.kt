package ai.xianhuang.agent.core.context

import ai.xianhuang.agent.core.model.takeWhole
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 折叠掉的步骤的结构化摘要:目标 / 已确认的事实 / 进展 / 下一步。每折一轮就在上一份的基础上更新([next])。
 * 内容全从任务原话、工具结果和模型自己说的话里确定性地取,不另调模型:每次压缩都要重算摘要,
 * 调模型既多一次往返,同样的历史也可能得出不同的摘要,请求前缀就不稳了。
 * 各段都有上限(事实每种 [MAX_FACT_VALUES] 个、进展 [MAX_PROGRESS] 行、更早的结局 [MAX_EARLIER_KINDS] 种,每项截到 [CLIP] 字),
 * 步数再多摘要也不会无限变长。
 */
data class StepSummary(
    val goal: String,
    /** 事实种类 → 值(去重,新的在后)。 */
    val facts: Map<String, List<String>> = emptyMap(),
    val progress: List<String> = emptyList(),
    /** 并成计数的更早步骤:结局 → 步数。 */
    val earlier: Map<String, Int> = emptyMap(),
    /** 模型在折叠段里最后说的打算。 */
    val intent: String? = null,
    /** 折掉的步骤里做成的写操作(带关键参数)和之后读回的结果,按先后;压缩后据此不重做(见 [ai.xianhuang.agent.core.agent.WriteLedger])。 */
    val writes: List<String> = emptyList(),
    /** 折掉的步骤里采集到的文字(按行去重、留最新的),压缩后照样能写进回答(见 [ai.xianhuang.agent.core.agent.CollectLedger])。 */
    val collected: String = "",
    /** 折掉的步骤里模型自己写下的进展说明(读到了什么),留最新的几条。 */
    val notes: List<String> = emptyList(),
    /** 模型在折叠段里自己改口、更正过的话(「¥100 是我读错了,实际 ¥142」),留最新 [MAX_CORRECTIONS] 条;压缩后不再回到改口前的数。 */
    val corrections: List<String> = emptyList(),
    /**
     * 折掉的步骤里屏上、页上读到的带数字的短文字,按步一行(0.7.3.7 T1,见 [ai.xianhuang.agent.core.agent.ValueLedger]);
     * 压缩后回答里的数有处可查,不凭记忆。只记不卡:回答里算出来的数本来就不在屏上。
     */
    val values: String = "",
) {
    /** 折进一轮:[line] 是这一步的进展行(以「→ 结局」结尾),[results] 是这一轮成功的工具结果,[said] 是模型这一轮说的话。 */
    fun next(line: String, results: List<JsonObject>, said: String?): StepSummary {
        val f = facts.toMutableMap()
        for (r in results) for ((key, kind) in FACT_KEYS) {
            val v = (r[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            f[kind] = ((f[kind].orEmpty() - clip(v)) + clip(v)).takeLast(MAX_FACT_VALUES)
        }
        var p = progress + line
        var e = earlier
        while (p.size > MAX_PROGRESS) {
            val outcome = p.first().substringAfterLast("→ ").trim().let { if (it in e || e.size < MAX_EARLIER_KINDS) it else OTHER }
            e = e + (outcome to (e[outcome] ?: 0) + 1)
            p = p.drop(1)
        }
        val fixed = said?.takeIf { CORRECTION.containsMatchIn(it) }?.trim()?.take(CORRECTION_CLIP)
        val c = if (fixed == null) corrections else ((corrections - fixed) + fixed).takeLast(MAX_CORRECTIONS)
        return StepSummary(goal, f, p, e, said?.let(::clip)?.takeIf { it.isNotEmpty() } ?: intent, writes, collected, notes, c, values)
    }

    /** 换上折叠段里做成的写操作与读回(整份替换,条数由 [ai.xianhuang.agent.core.agent.WriteLedger] 管)。 */
    fun withWrites(lines: List<String>): StepSummary = copy(writes = lines)

    /** 换上折叠段里采集到的文字和进展说明(整份替换)。 */
    fun withCollected(text: String, notes: List<String>): StepSummary = copy(collected = text, notes = notes)

    /** 换上折叠段里读到的值(整份替换)。 */
    fun withValues(text: String): StepSummary = copy(values = text)

    /** [afterRule]:有写操作时接在它们后面的那句(压缩后先读回、已有的不再建)。 */
    fun render(header: String, afterRule: String? = null): String = buildString {
        appendLine(header)
        appendLine("Only the latest user message is the current task, and the tools are still available; earlier user messages are for reference only.")
        appendLine("Goal: $goal")
        appendLine("Confirmed facts:")
        if (facts.isEmpty()) appendLine("- (none yet)")
        FACT_KEYS.values.forEach { kind -> facts[kind]?.let { appendLine("- $kind: ${it.joinToString(", ")}") } }
        appendLine("Progress:")
        if (earlier.isNotEmpty()) appendLine("- ${earlier.values.sum()} earlier steps: " + earlier.entries.joinToString(", ") { "${it.key} ${it.value}" })
        progress.forEach { appendLine("- $it") }
        if (writes.isNotEmpty()) {
            appendLine("Done writes (already happened; key values):")
            writes.forEach { appendLine("- $it") }
            afterRule?.let { appendLine(it) }
        }
        if (corrections.isNotEmpty()) {
            appendLine("Corrections you made (they override any earlier value; do not go back to the corrected one):")
            corrections.forEach { appendLine("- $it") }
        }
        if (notes.isNotEmpty()) {
            appendLine("Your notes from those steps:")
            notes.forEach { appendLine("- $it") }
        }
        if (values.isNotEmpty()) {
            appendLine("$VALUES_HEAD (verbatim, by step; those screens are folded away):")
            appendLine(values)
        }
        if (collected.isNotEmpty()) {
            appendLine("Collected so far (already read; use it in the answer, do not read it again):")
            appendLine(collected)
        }
        append("Next: continue from the most recent steps kept below")
        intent?.let { append(" (last stated plan before folding: $it)") }
    }

    companion object {
        /** 「已读到的值」一段的标题开头(目标检查按它从摘要里取证据)。 */
        const val VALUES_HEAD = "Values read on screens"
        /** 结果里能当事实记下的短字段 → 事实种类。 */
        private val FACT_KEYS = linkedMapOf("currentApp" to "apps visited", "url" to "pages opened", "path" to "files read or written")
        private const val MAX_FACT_VALUES = 4
        private const val MAX_PROGRESS = 15
        private const val MAX_EARLIER_KINDS = 5
        private const val OTHER = "other"
        private const val MAX_CORRECTIONS = 4
        private const val CORRECTION_CLIP = 300
        /** 模型改口的说法:用户9527 S43「¥100 是我读错了,抖音实际 ¥142」,压缩后 S56 又回到 ¥100。 */
        private val CORRECTION = Regex("读错|看错|更正|纠正|改正|之前(说|写)的?不对|刚才(说|写)的?不对|其实是|实际(上)?是|实际价|应该是|不是.{0,12}而是|correction|I misread", RegexOption.IGNORE_CASE)
        private const val CLIP = 100

        private fun clip(s: String): String {
            val one = s.replace('\n', ' ').trim()
            return if (one.length <= CLIP) one else one.takeWhole(CLIP) + "…"
        }
    }
}
