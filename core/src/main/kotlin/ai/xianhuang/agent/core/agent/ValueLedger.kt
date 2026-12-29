package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.tool.StatusRead
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 压缩摘要里的「已读到的值」(0.7.3.7 T1,R1-07):折掉的步骤里屏上、页上读到的带数字的短文字(价格、容量、件数、评分、日期……),
 * 按步号和所在的 App 或网址记下。压缩以后读屏原文没了,回答里的数只能凭记忆,丢值、编值至少 8 次,
 * 最严重一次屏上 256 GB、答成 512 GB。
 *
 * 全从工具结果原文确定性地取,不调模型:一份结果里按先后取带数字的短文字,前一条是不带数字的短文字时当它的标签
 * (「存储容量」「256GB」记成「存储容量 256GB」);同一条只记最近读到的那次;每步至多 [PER_STEP] 条,
 * 总长至多 [MAX_TEXT] 字,超了留最新的。
 * 屏上的列表(车次、酒店、订单)另按行整条留下(0.7.3.20,见 [ListRows]):拆成单个值、每步只留 12 条,
 * 翻了两屏的早班车一压缩就没了(s23-ctrip-2);行一共至多 [MAX_ROWS] 字,超了留最新的并写明少了几行。
 采集结果(phone_collect、phone_extract)另由 [CollectLedger] 整段留下,这里不重复。
 * 不检查回答里的数是不是都在这里:差价、合计、平均这类计算出来的数本来就不在屏上。
 */
internal object ValueLedger {
    const val MAX_TEXT = 1_500
    const val PER_STEP = 12
    /** 列表的行一共最多留这么多字。 */
    const val MAX_ROWS = 6_000
    /** 一条值最长多少字;更长的多半是整句描述,不是一个值。 */
    private const val VALUE_CHARS = 40
    /** 标签最长多少字。 */
    private const val LABEL_CHARS = 12
    private val SKIP = setOf(Verb.Collect, Verb.PhoneExtract)
    private val TEXT_KEYS = listOf("text", "name", "description", "title", "value")
    /** 控件 id、资源名一类(com.x:id/price、btn_buy),不是屏上的字。 */
    private val DEV_NAME = Regex("""^[A-Za-z0-9_.:/#$-]*(_|:id/|#)[A-Za-z0-9_.:/#$ -]*$""")
    /** 图片的哈希、UUID 一类:一口气 24 个以上的字母和数字。订单号、运单号是纯数字或更短,不在此列。 */
    private val MACHINE_ID = Regex("""^(?=.*\d)(?=.*[A-Za-z])[A-Za-z0-9._-]{24,}$""")
    private val CLOCK = Regex("""^\d{1,2}:\d{2}$""")
    /** 状态栏在屏幕最上面这一条里(千分位);只有整个落在里面的时刻才是状态栏的钟,页面上的时刻(发车、营业时间)照留。 */
    private const val STATUS_BAR = 45
    private val DIGIT = Regex("\\d")
    /** 页面正文(读网页、查询结果)按行切,每行再按句读点切成短片段。 */
    private val CLAUSE = Regex("[\\n。；;|]")

    /** 控件名、机器生成的编号,不是给人看的字。 */
    fun isDevName(text: String): Boolean = DEV_NAME.matches(text) || MACHINE_ID.matches(text)

    /** 折掉的往返([folded],每个带步号)里读到的值和列表的行,按步;没有为空串。整段包成不可信内容(屏上的字)。 */
    fun keep(folded: List<Pair<Int, List<Message>>>, tools: ToolIndex, original: Map<String, String>): String {
        val perStep = folded.mapNotNull { (step, round) -> read(step, round, tools, original) }
        val seen = HashSet<String>()
        val rows = keptRows(perStep)
        val lines = ArrayDeque<String>()
        var total = 0
        for (read in perStep.asReversed()) {
            val at = "Step ${read.step}" + (read.place?.let { " ($it)" } ?: "") + ":"
            // 值超了上限以后只剩列表的行
            val fresh = if (total > MAX_TEXT) emptyList() else read.values.filter { seen.add(it) }
            var head = at + fresh.joinToString(" · ", prefix = " ").takeIf { fresh.isNotEmpty() }.orEmpty()
            if (fresh.isNotEmpty()) total += head.length + 1
            if (total > MAX_TEXT) head = at
            val kept = rows.lines[read.step].orEmpty()
            if (head == at && kept.isEmpty()) continue
            lines.addFirst((listOf(head) + kept.map { "  $it" }).joinToString("\n"))
        }
        if (rows.dropped > 0) lines.addFirst("(${rows.dropped} earlier list rows are not kept here)")
        return Untrusted.wrap(lines.joinToString("\n"))
    }

    private class KeptRows(val lines: Map<Int, List<String>>, val dropped: Int)

    /**
     * 各步读到的列表行:翻页时上下两屏重叠的行、被屏幕边缘截掉一半的行只留最全的那条(一条的各段字都在另一条里就是它);
     * 从最近的往前留到 [MAX_ROWS] 字。
     */
    private fun keptRows(perStep: List<Read>): KeptRows {
        class Row(val step: Int, val text: String, val parts: Set<String>)
        val all = ArrayList<Row>()
        for (read in perStep.asReversed()) for (text in read.rows.asReversed()) {
            val row = Row(read.step, text, text.split(' ').toSet())
            if (all.any { it.parts.containsAll(row.parts) }) continue
            all.removeAll { row.parts.containsAll(it.parts) }
            all += row
        }
        var total = 0
        val kept = all.sortedByDescending { it.step }.takeWhile { total += it.text.length + 3; total <= MAX_ROWS }
        return KeptRows(kept.asReversed().groupBy({ it.step }, { it.text }), all.size - kept.size)
    }

    /**
     * 运行记录里一条观察的原文([text]:读屏文字按行,或一行一个 JSON 的业务结果)里带数字的短文字,取法和 [keep] 一样;
     * 停止小结按步带上(0.7.3.8 D6,R2-11:撞上验证码停下时,前面查到的价格只剩最后两次读屏里的)。
     */
    fun valuesOf(text: String): List<String> {
        val texts = LinkedHashSet<String>()
        for (line in text.lineSequence()) {
            val obj = line.trim().takeIf { it.startsWith("{") }?.let(::parse)
            if (obj != null) leaves(obj, texts) else CLAUSE.split(line).forEach { texts += it.trim() }
        }
        return values(texts.toList())
    }

    /** 业务结果按字段先后取全部字符串(价格、评分常在自己的字段里);不带引号的数(坐标、秒数、米数)不算屏上读到的值。 */
    private fun leaves(e: JsonElement, out: MutableSet<String>) {
        when (e) {
            is JsonArray -> e.forEach { leaves(it, out) }
            is JsonObject -> e.values.forEach { leaves(it, out) }
            is JsonPrimitive -> if (e.isString) CLAUSE.split(e.content).forEach { out += it.trim() }
        }
    }

    private class Read(val step: Int, val place: String?, val values: List<String>, val rows: List<String>)

    private fun read(step: Int, round: List<Message>, tools: ToolIndex, original: Map<String, String>): Read? {
        val call = round.firstOrNull()?.parts?.firstActionCall() ?: return null
        if (tools.verb(call.name) in SKIP) return null
        val raw = original[call.id] ?: round.firstNotNullOfOrNull { m ->
            m.parts.firstNotNullOfOrNull { (it as? Part.ToolResult)?.takeIf { r -> r.callId == call.id }?.content }
        } ?: return null
        val obj = parse(raw) ?: return null
        if (StatusRead.isError(obj)) return null
        val screen = obj["screen"] as? JsonObject ?: obj
        val rows = ListRows.of(screen)
        val texts = LinkedHashSet<String>()
        // 列表已从界面树里认出来时,识字读的那份是同一屏的重复(还带识别错的字),不再取
        collect(if (rows.fromTree) JsonObject(screen - "visibleText") else obj, texts)
        val values = values(texts.filterNot { ListRows.clean(it) in rows.used })
        if (values.isEmpty() && rows.lines.isEmpty()) return null
        val place = listOf("currentApp", "url").firstNotNullOfOrNull { (obj[it] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            ?: ((obj["screen"] as? JsonObject)?.get("currentApp") as? JsonPrimitive)?.contentOrNull
        return Read(step, place?.take(60), values, rows.lines)
    }

    /** 按先后取字:屏幕元素的 text/name/description/title/value,页面正文按句切开。 */
    private fun collect(e: JsonElement, out: MutableSet<String>) {
        when (e) {
            is JsonArray -> e.forEach { collect(it, out) }
            is JsonObject -> {
                for (k in TEXT_KEYS) {
                    val s = (e[k] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    if (CLOCK.matches(s.trim()) && inStatusBar(e)) continue
                    if (s.length <= VALUE_CHARS) out += s.trim()
                    else CLAUSE.split(s).forEach { out += it.trim() }
                }
                listOf("content", "result").forEach { k ->
                    (e[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { s -> CLAUSE.split(s).forEach { out += it.trim() } }
                }
                e.values.forEach { if (it is JsonArray || it is JsonObject) collect(it, out) }
            }
            else -> Unit
        }
    }

    /** 有大小、整个落在屏幕最上面那一条里。 */
    private fun inStatusBar(e: JsonObject): Boolean {
        val b = (e["bounds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }.orEmpty()
        return b.size == 4 && b[3] > b[1] && b[3] <= STATUS_BAR
    }

    /** 带数字的短文字,前一条是不带数字的短文字时把它当标签接在前面;去掉控件名、光秃秃的一两位数。 */
    private fun values(texts: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        var label: String? = null
        for (raw in texts) {
            val t = ListRows.clean(raw)
            if (t.isEmpty() || isDevName(t) || Untrusted.OPEN in t || Untrusted.CLOSE in t) continue
            if (!DIGIT.containsMatchIn(t)) { label = t.takeIf { it.length <= LABEL_CHARS }; continue }
            if (t.length > VALUE_CHARS || (t.all(Char::isDigit) && t.length <= 2)) { label = null; continue }
            out += label?.let { "$it $t" } ?: t
            label = null
            if (out.size >= PER_STEP) break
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
