package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 压缩摘要里的「已完成的写操作 + 读回结果 + 关键参数」:折掉的步骤里做成的写入(设闹钟、加日程、点了保存/确定……)
 * 连同带进去的值记一行,之后的读取里看到那个值就记下在第几步读回。压缩后模型看不到这些步骤,
 * 只看进展行常以为没做成、又建一条(0.6.8 评测 alarm-workday 压缩后重建出两条闹钟,calendar-event-test 从头再来)。
 *
 * 全从调用参数和工具结果确定性地取,不调模型;读回按压缩前的原文找(折叠前的结果已被缩短,看不到屏幕)。
 */
internal object WriteLedger {
    /** 一轮折掉的往返:[step] 是摘要里的步号。 */
    class Round(val step: Int, val messages: List<Message>)

    /** 最多记几条写操作(只留最近的),每个值截到 [VALUE_LIMIT] 字。 */
    const val MAX_WRITES = 6
    private const val VALUE_LIMIT = 40
    /** 拿来在读回里找的值至少这么长,太短(「6」「40」)到处都对得上。 */
    private const val MIN_PROBE = 4

    /** 点了就算把前面填的写进去的按钮:按调用里说的目标、理由、元素名认。 */
    private val SAVE = Regex("保存|存储|确定|完成|提交|创建日程|添加闹钟$|\\bsave\\b|\\bdone\\b|\\bok\\b", RegexOption.IGNORE_CASE)
    /** 打开新建页、选重复这类不是写入。 */
    private val NOT_SAVE = Regex("新建|打开|查看|核对|选择|设置重复|返回|取消")

    /** 自己就写进去的工具(不用再点保存);打开预填页的加日程要等之后点保存,单独当填的值记。 */
    private val SELF_WRITES = setOf(Verb.SetAlarm, Verb.SetTimer, Verb.BulkAddCalendarEvents)
    /** 填进表单的值:接到下一次保存上。 */
    private val FILLS = setOf(Verb.TypeText, Verb.SetWheel, Verb.AddCalendarEvent)

    /**
     * [rounds] 是全部往返(折掉的和原样留下的),只记步号不超过 [foldedThrough] 的写入(留下的模型自己看得到),读回在全部往返里找。
     * [original]:调用 id → 压缩前的结果原文。返回摘要里的行(按先后,至多 [MAX_WRITES] 条),
     * 每行「Step N 工具(值…) → applied; read back at step M」或「… → applied; not read back yet」。
     */
    fun lines(rounds: List<Round>, foldedThrough: Int, tools: ToolIndex, original: Map<String, String>): List<String> {
        class Write(val step: Int, val call: String, val values: List<String>) { var readAt: Int? = null }
        val writes = ArrayList<Write>()
        var pending = ArrayList<String>()
        for (r in rounds) {
            val call = r.messages.first().parts.firstActionCall() ?: continue
            val result = original[call.id] ?: r.messages.firstNotNullOfOrNull { m ->
                m.parts.firstNotNullOfOrNull { (it as? Part.ToolResult)?.takeIf { p -> p.callId == call.id }?.content }
            }
            val args = parse(call.argsJson)
            val res = result?.let(::parse)
            val ok = res != null && StatusRead.notFailed(res)
            // 之前记下的写入,在这一轮读到的内容里看到了它的值:算读回
            if (result != null) for (w in writes) if (w.readAt == null && w.step < r.step && w.values.any { probe(it)?.let { p -> p in result } == true }) w.readAt = r.step
            if (!ok || r.step > foldedThrough) continue
            val verb = tools.verb(call.name)
            when {
                verb in SELF_WRITES -> writes += Write(r.step, call.name, values(args, verb))
                verb in FILLS -> pending += values(args, verb)
                verb == Verb.Tap && saves(args, res) -> {
                    writes += Write(r.step, "${call.name}(${saveLabel(args, res)})", pending.distinct())
                    pending = ArrayList()
                }
            }
        }
        return writes.takeLast(MAX_WRITES).map { w ->
            val v = if (w.values.isEmpty()) "" else " with " + w.values.joinToString(", ") { "「${clip(it)}」" }
            val back = w.readAt?.let { "read back at step $it" } ?: "not read back yet"
            "Step ${w.step} ${w.call}$v → applied; $back"
        }
    }

    /**
     * F3/E B5:`e.ledger`=on 且账本不空时,压缩摘要里的写操作从运行时账本取(唯一事实来源),四态照账本写;否则 null(用 [lines])。
     */
    fun fromLedger(ledger: EffectLedger?): List<String>? {
        if (ledger == null || ledger.isEmpty) return null
        if (ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.LEDGER) != ai.xianhuang.agent.core.rules.Tier.On) return null
        return ledger.all.filter { it.status != EffectStatus.Superseded }.takeLast(MAX_WRITES).map { e ->
            val state = when {
                e.status == EffectStatus.DoneVerified -> "applied; read back" + (e.evidence?.obsId?.let { " (evidence #$it)" } ?: "")
                e.status == EffectStatus.Failed -> "failed"
                e.status == EffectStatus.Unconfirmed -> "applied; not confirmed"
                else -> "applied; not read back yet"
            }
            "Step ${e.step} ${e.tool}(${clip(e.target)}) expecting ${clip(e.expect.describe())} → $state"
        }
    }

    private fun saves(args: JsonObject?, res: JsonObject?): Boolean {
        val said = listOf("reason", "target", "element").mapNotNull { (args?.get(it) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        // 没说理由时才按点到的元素名认(弹窗里的「确定」多半只是选好时间)
        val words = said.ifEmpty { listOfNotNull((res?.get("relocatedTo") as? JsonPrimitive)?.contentOrNull) }
        return words.any { SAVE.containsMatchIn(it) } && words.none { NOT_SAVE.containsMatchIn(it) }
    }

    private fun saveLabel(args: JsonObject?, res: JsonObject?): String =
        listOf("target", "element", "reason").firstNotNullOfOrNull { (args?.get(it) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            ?: (res?.get("relocatedTo") as? JsonPrimitive)?.contentOrNull ?: "save"

    /** 这次写入带进去的值:标题、名称、打的字、滚轮的值、时间。 */
    private fun values(args: JsonObject?, verb: Verb?): List<String> {
        args ?: return emptyList()
        fun s(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
        return when (verb) {
            Verb.SetAlarm -> listOfNotNull(s("label"), time(args), s("days"))
            Verb.SetTimer -> listOfNotNull(s("seconds")?.let { "${it}s" }, s("label"))
            Verb.AddCalendarEvent -> listOfNotNull(s("title"), s("start"), s("end"))
            Verb.BulkAddCalendarEvents -> listOfNotNull((args["events"] as? kotlinx.serialization.json.JsonArray)?.size?.let { "$it events" })
            Verb.TypeText -> listOfNotNull(s("text"))
            Verb.SetWheel -> listOfNotNull(s("value"))
            else -> emptyList()
        }
    }

    private fun time(args: JsonObject): String? {
        val h = (args["hour"] as? JsonPrimitive)?.intOrNull ?: return null
        val m = (args["minute"] as? JsonPrimitive)?.intOrNull ?: 0
        return "%02d:%02d".format(h, m)
    }

    /** 在读回里找的那一段:取第一段够长的字(「标题 明天15:00」只找标题)。 */
    private fun probe(v: String): String? = v.split(' ', '\n').map(String::trim).firstOrNull { it.length >= MIN_PROBE }

    private fun clip(s: String): String {
        val one = s.replace('\n', ' ').trim()
        return if (one.length <= VALUE_LIMIT) one else one.take(VALUE_LIMIT) + "…"
    }

    private fun parse(json: String): JsonObject? = try {
        Json.parseToJsonElement(json.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
