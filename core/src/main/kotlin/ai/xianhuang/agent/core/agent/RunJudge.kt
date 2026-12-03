package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

/**
 * 看屏判结局(0724 判分器修复):把整轮发给用户的话和这次运行已经读到的屏(界面树文字、文字识别、截图)一起交给一个看得懂图的模型,
 * 判「办成 / 办错 / 没办成 / 办了但核不了」。只用运行里已有的记录和截图,不再操作手机。
 *
 * 评测里它取代旧的字面核对(answer_grounded / answer_regex / 按收尾方式判,见 [ai.xianhuang.agent.core.eval.Scoring]);
 * App 里交出回答后在后台和 [OutcomeJudge] 一起跑,判出来就以它为准(见 [combine]),超时、出错退回 [OutcomeJudge] 的结果。
 */
class RunJudge(
    private val model: ChatModel,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    enum class Verdict(val wire: String) {
        Done("done"), Wrong("wrong"), NotDone("not_done"),
        /** 交出了结果,但手上的屏和截图不够判对错。 */
        Uncertain("uncertain");

        companion object { fun ofWire(s: String?) = entries.firstOrNull { it.wire == s?.trim()?.lowercase() } }
    }

    data class Result(val verdict: Verdict, val reason: String, val superlative: String? = null, val model: String? = null)

    /**
     * [screenshot] 按截图编号(media 事件的 mediaId)取这次运行存下的画面(jpg/png 字节),取不到为 null;
     * [shrink] 发出前把图压小(长边约 [IMAGE_SIDE]),没有就原样发。出错、超时、读不懂返回 null,从不抛(取消照常往外抛)。
     */
    suspend fun judge(
        goal: String, events: List<RunEvent>, screenshot: (Int) -> ByteArray? = { null },
        shrink: ((ByteArray) -> ByteArray)? = null, zone: ZoneId = ZoneId.systemDefault(),
    ): Result? = try {
        withTimeoutOrNull(timeoutMs) {
            val m = material(goal, events, zone)
            val images = if (model.capabilities.vision) m.imageIds.mapNotNull { id ->
                screenshot(id)?.let { b -> (shrink?.invoke(b) ?: b) }?.let { Part.Image(Base64.getEncoder().encodeToString(it), mime = "image/jpeg") }
            } else emptyList()
            val reply = model.complete(Prompts.role(ROLE), listOf(Message(Role.User, listOf(Part.Text(m.text)) + images, Author.User)), emptyList())
            parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })?.copy(model = model.name.ifBlank { null })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** 交给模型的文字材料和要附的截图编号。 */
    data class Material(val text: String, val imageIds: List<Int>)

    companion object {
        const val ROLE = "run_judge"
        const val DEFAULT_TIMEOUT_MS = 45_000L
        const val IMAGE_SIDE = 960
        private const val MAX_SAID = 12_000
        private const val MAX_SCREENS = 24_000
        private const val MAX_IMAGES = 8
        private val TAG = Regex("</?\\s*(clock|days|request|said|screens)\\s*>", RegexOption.IGNORE_CASE)
        /** 每做一步自动发的「进展：做了「…」」不是内容。 */
        private val BOILER = Regex("^进展[:：]做了「")
        private val OCR = Regex("\\{\"text\":\"((?:[^\"\\\\]|\\\\.)*)\",\"bounds\":\\[[^\\]]*],\"center\":\\[[^\\]]*],\"source\":\"ocr\"\\}")
        private val WS = Regex("\\s+")

        private fun untag(s: String) = s.replace(TAG, "")

        /** 整轮发给用户的话:中途问答、进展 / 结果 / 卡住的正文、最终回答和结束方式。 */
        fun said(events: List<RunEvent>): List<String> = events.mapNotNull { e ->
            when (e) {
                is RunEvent.BodyMessage -> if (e.kind in setOf("progress", "result", "blocked") && !BOILER.containsMatchIn(e.text)) "[${e.kind}] ${e.text}" else null
                is RunEvent.State -> if (e.name == "waiting_input") "[问用户] ${e.detail}" else null
                is RunEvent.TaskEnded -> "[end ${e.outcome}] ${e.answerOrReason}"
                else -> null
            }
        }

        private class Read(val step: Int, val lines: MutableList<String>)

        /** 每次读屏的文字:界面树(observed)加上同一次结果里的文字识别行。 */
        private fun reads(events: List<RunEvent>): List<Read> {
            val out = mutableListOf<Read>()
            for (e in events) when (e) {
                is RunEvent.Observed -> if (e.kind == ai.xianhuang.agent.core.observation.ObsKind.Read.wire) out += Read(e.step, e.text.lines().filter { it.isNotBlank() }.toMutableList())
                is RunEvent.ToolResult -> if ("\"source\":\"ocr\"" in e.resultJson && out.isNotEmpty()) {
                    val ocr = OCR.findAll(e.resultJson).mapNotNull { m -> runCatching { Json.decodeFromString<String>("\"" + m.groupValues[1] + "\"") }.getOrNull() }.toList()
                    if (ocr.isNotEmpty()) out.last().lines += "[文字识别] " + ocr.joinToString(" ")
                }
                else -> Unit
            }
            return out
        }

        private fun bigrams(s: String): Set<String> = WS.replace(s, "").let { t -> (0 until maxOf(0, t.length - 1)).map { t.substring(it, it + 2) }.toSet() }

        /**
         * 读屏文字逐行去重(先出现的留下);太长时留和发给用户的话重合多的那几次读屏。
         */
        fun screens(events: List<RunEvent>, said: String): String {
            val seen = HashSet<String>()
            val blocks = reads(events).mapNotNull { r -> r.lines.filter { seen.add(it) }.takeIf { it.isNotEmpty() }?.let { r.step to it } }
            val want = bigrams(said)
            val total = blocks.sumOf { b -> b.second.sumOf { it.length + 1 } }
            val kept = if (total <= MAX_SCREENS) blocks else {
                var n = 0
                blocks.withIndex().sortedByDescending { (_, b) -> (bigrams(b.second.joinToString(" ")) intersect want).size }
                    .filter { (_, b) -> val l = b.second.sumOf { it.length + 1 }; (n + l <= MAX_SCREENS).also { if (it) n += l } }
                    .sortedBy { it.index }.map { it.value }
            }
            return kept.joinToString("\n") { (step, lines) -> "--- 第 $step 步读屏 ---\n" + lines.joinToString("\n") }
        }

        /**
         * 要附的截图:最后三张,加上同一步读屏文字和发给用户的话重合最多的几张,再补界面树几乎没字的(图层、网页、游戏只看得到图)。
         */
        fun pickImages(events: List<RunEvent>, said: String): List<Int> {
            val media = events.filterIsInstance<RunEvent.Media>().map { it.mediaId to it.step }.distinctBy { it.first }
            if (media.isEmpty()) return emptyList()
            val byStep = reads(events).groupBy { it.step }.mapValues { (_, rs) -> rs.flatMap { it.lines }.joinToString(" ") }
            val want = bigrams(said)
            val ids = media.map { it.first }.sorted()
            val textOf = media.toMap().mapValues { (_, step) -> byStep[step].orEmpty() }
            val chosen = LinkedHashSet(ids.takeLast(3))
            for (id in ids.sortedByDescending { (bigrams(textOf[it].orEmpty()) intersect want).size }) {
                if (chosen.size >= MAX_IMAGES - 2) break
                chosen += id
            }
            for (id in ids.reversed()) {
                if (chosen.size >= MAX_IMAGES) break
                if (textOf[id].orEmpty().length < 40) chosen += id
            }
            return chosen.sorted()
        }

        fun material(goal: String, events: List<RunEvent>, zone: ZoneId = ZoneId.systemDefault()): Material {
            val said = said(events).joinToString("\n")
            val start = events.firstOrNull { it is RunEvent.TaskStarted }?.atMs ?: events.firstOrNull()?.atMs ?: 0L
            val t = Instant.ofEpochMilli(start).atZone(zone)
            val clock = "%04d-%02d-%02d %02d:%02d 星期%s".format(t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, "一二三四五六日"[t.dayOfWeek.value - 1])
            // 判分器自己算星期常算错(hhealth-2:把 11-29 周日判成周四 / 周六),给出今天起两周每天的星期
            val days = (0L until 14L).joinToString(" ") { n -> t.toLocalDate().plusDays(n).let { d -> "%d-%d周%s".format(d.monthValue, d.dayOfMonth, "一二三四五六日"[d.dayOfWeek.value - 1]) } }
            val text = "<clock>$clock</clock>\n<days>$days</days>\n\n<request>\n${untag(goal)}\n</request>\n\n<said>\n${untag(said).takeLast(MAX_SAID)}\n</said>\n\n" +
                "<screens>\n${untag(screens(events, said))}\n</screens>"
            return Material(text, pickImages(events, said))
        }

        /** 回复里最后一个能读懂的 {"verdict": …} 对象;读不懂为 null。 */
        fun parse(raw: String): Result? {
            var end = raw.lastIndexOf('}')
            while (end >= 0) {
                var start = raw.lastIndexOf('{', end)
                while (start >= 0) {
                    val o = runCatching { Json.parseToJsonElement(raw.substring(start, end + 1)) as? JsonObject }.getOrNull()
                    val v = Verdict.ofWire((o?.get("verdict") as? JsonPrimitive)?.contentOrNull)
                    if (o != null && v != null) return Result(v, (o["reason"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["superlative"] as? JsonPrimitive)?.contentOrNull)
                    start = if (start == 0) -1 else raw.lastIndexOf('{', start - 1)
                }
                end = if (end == 0) -1 else raw.lastIndexOf('}', end - 1)
            }
            return null
        }

        /**
         * App 里的最终结局:看屏判出来就以它为准,没判成用 [OutcomeJudge] 的。
         * done → 办成;uncertain → [RunOutcome.Unverified](办成但没能核实,不学);wrong → 没有办成;
         * not_done → [OutcomeJudge] 说只办了一部分的保留 partial,否则没有办成。
         */
        const val STATE = "screen_judge"

        /** 记进运行记录的那一条(state screen_judge):结论在前,原因脱敏、截短;没判成写 none。评测按第一个词打分(见 RunFacts.screenJudged)。 */
        fun event(atMs: Long, r: Result?, fallback: String? = null): RunEvent.State = RunEvent.State(atMs, STATE,
            r?.let { "${it.verdict.wire} ${ai.xianhuang.agent.core.record.Redactor.text(it.reason)}".take(300) } ?: listOfNotNull("none", fallback).joinToString(" "))

        fun combine(text: JudgedOutcome, screen: Result?): JudgedOutcome = when (screen?.verdict) {
            null -> text
            Verdict.Done -> JudgedOutcome(RunOutcome.Done, "", screen.model)
            Verdict.Uncertain -> JudgedOutcome(RunOutcome.Unverified, screen.reason, screen.model)
            Verdict.Wrong -> JudgedOutcome(RunOutcome.NotPossible, screen.reason, screen.model)
            Verdict.NotDone -> JudgedOutcome(if (text.outcome == RunOutcome.Partial) RunOutcome.Partial else RunOutcome.NotPossible, screen.reason, screen.model)
        }
    }
}
