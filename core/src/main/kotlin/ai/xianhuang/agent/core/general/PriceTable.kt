package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.action.PurchaseBudget
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.ok
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

const val PRICE_TABLE = "price_table"

/**
 * 价格表的一行随对话存下的样子(见 [ai.xianhuang.agent.core.agent.Turn.prices]):候选、到手价、读到的时刻(毫秒,宿主填)、需另付的费用。
 * 只为下一轮下单前的确认卡对比价格用,不进给模型的上文。
 */
@kotlinx.serialization.Serializable
data class PriceQuote(val option: String, val price: Double, val readAt: Long, val extraFees: String = "")

/** 确认卡上的价格变化:同一对话里上一轮价格表里同一候选 [option] 在 [beforeAt] 读到 [before],这次申报 [now]。 */
data class PriceChange(val option: String, val before: Double, val beforeAt: Long, val now: Double) {
    val delta: Double get() = now - before
}

/** 价格与读取时刻的写法(价格表、确认卡共用)。 */
object PriceFormat {
    private val HHMM = DateTimeFormatter.ofPattern("HH:mm")
    /** 读到的时刻写成本地「16:32」。 */
    fun time(ms: Long, zone: ZoneId): String = HHMM.format(Instant.ofEpochMilli(ms).atZone(zone))
    /** 「26.1」「28.8」「100」:去掉多余的零,不带货币符号。 */
    fun number(p: Double): String = if (p == Math.floor(p)) p.toLong().toString() else "%.2f".format(java.util.Locale.ROOT, p).trimEnd('0').trimEnd('.')
    /** 「+2.7」「-1」:变化量,带正负号。 */
    fun delta(d: Double): String = (if (d > 0) "+" else "-") + number(Math.abs(d))
}

/**
 * 比价的候选价格表:每个候选(平台 + 店 + 规格)一行,记到手价、在哪读到的、读到的时刻(宿主按时钟填,不靠模型)、
 * 需另付的费用(高速费、过路费这类不含在价里的)。存在 [ToolContext.priceTable] 里,
 * 每一步的运行时状态都带着它(和 [UpdatePlan] 一样),旧步骤被压缩折叠掉也不丢;同一候选再记一次就覆盖,
 * 被覆盖的旧价留作「已更正」,收尾时回答里再出现它就退回(见 [PriceTableCheck])。
 *
 * 用户9527 盛辛巴:17:00 已改口「抖音实际 ¥142,¥100 是读错的,美团 ¥139 最低」,压缩后又回到「抖音 ¥100 最便宜」交给用户。
 * 唐煜 XH1-003:比价时美团一口价 26.1(同屏「约 17 元高速费需另行支付」没写),13 分钟后另开一轮叫车变成 28.8,
 * 确认卡只写 28.8。所以表随这一轮存下([quotes]),下一轮申报同一候选时确认卡写出变化([change])。
 */
internal object PriceTable : AgentTool {
    override val verb = Verb.PriceTable
    override val label = "记录比价"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    /** 少用:比价类任务开局预加载(见 [PriceTableCheck.wanted]),其余只在 load_tools 目录里列一句。 */
    override val deferred = true
    const val MAX_ROWS = 20
    private const val MAX_LEN = 80

    override val def = ToolDef(PRICE_TABLE, Prompts.tool(PRICE_TABLE), mapOf(
        "option" to buildJsonObject { put("type", "string"); put("description", "Which candidate: platform + shop + item/spec, e.g. 美团 · 盛辛巴(楚河汉街店) · 双人套餐. The same text updates that row.") },
        "price" to buildJsonObject { put("type", "number"); put("description", "Final price to pay in yuan (after coupons, with shipping/fees), as read on screen.") },
        "source" to buildJsonObject { put("type", "string"); put("description", "Where it was read: detail page / order page / list / screenshot.") },
        "note" to buildJsonObject { put("type", "string"); put("description", "Optional: what the price includes or excludes, distance, limits.") },
        "extraFees" to buildJsonObject { put("type", "string"); put("description", "Optional: fees to pay on top that the same screen states, in its words, e.g. 约 17 元高速费需另行支付.") },
        "quantity" to buildJsonObject { put("type", "integer"); put("description", "Number of items this final price covers (default 1)."); put("minimum", 1); put("maximum", 1000) },
        "remove" to buildJsonObject { put("type", "boolean"); put("description", "Drop this candidate (not the same item, shop too far).") },
    ), listOf("option"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val option = (a.o["option"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_LEN)?.takeIf { it.isNotEmpty() }
            ?: throw ArgError("option", "missing")
        val table = ctx.priceTable
        if ((a.o["remove"] as? JsonPrimitive)?.contentOrNull == "true") {
            table.remove(option)
            return ok { put("rows", table.rows.size) }
        }
        val price = (a.o["price"] as? JsonPrimitive)?.doubleOrNull ?: throw ArgError("price", "a number in yuan is required")
        if (!price.isFinite() || price < 0 || price > 10_000_000) throw ArgError("price", "out of range")
        if (table.rows.size >= MAX_ROWS && table.rows.none { it.option == option }) throw ArgError("option", "at most $MAX_ROWS candidates")
        val source = (a.o["source"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_LEN).orEmpty()
        val note = (a.o["note"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_LEN).orEmpty()
        val extra = (a.o["extraFees"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_LEN).orEmpty()
        val quantity = (a.o["quantity"] as? JsonPrimitive)?.intOrNull ?: 1
        if (quantity !in 1..1000) throw ArgError("quantity", "out of range")
        val corrected = table.put(option, price, source, note, ctx.currentStep, ctx.clock(), extra, quantity)
        val lowest = table.lowest(toolsBudget = ctx.purchaseBudget)
        return ok {
            put("rows", table.rows.size)
            corrected?.let { put("corrected", "${fmt(it)} → ${fmt(price)}") }
            lowest?.let { put("lowest", "${it.option} ${fmt(it.price)}") }
            if (ctx.purchaseBudget.limit != null || ctx.purchaseBudget.unresolved) {
                val rejected = eligibility(price, quantity, extra, ctx.purchaseBudget)
                put("withinBudget", rejected == null)
                rejected?.let { put("budgetError", it) }
            }
            put("readAt", time(ctx.clock(), ctx.zone))
        }
    }

    fun time(ms: Long, zone: ZoneId): String = PriceFormat.time(ms, zone)

    /** 随这一轮存下的表:当前每一行(被更正掉的旧价不存),最多 [MAX_ROWS] 行。 */
    fun quotes(t: Table): List<PriceQuote> = t.rows.take(MAX_ROWS).map { PriceQuote(it.option, it.price, it.readAt, it.extraFees) }

    /** 之前几轮里最近一次存下的表;最多往回看 [LOOKBACK] 轮,没有为空。 */
    fun latest(turns: List<ai.xianhuang.agent.core.agent.Turn>): List<PriceQuote> =
        turns.takeLast(LOOKBACK).lastOrNull { it.prices.isNotEmpty() }?.prices.orEmpty()

    const val LOOKBACK = 5

    /**
     * 下单前申报的金额和上一轮表里同一候选的价不同:给出变化,确认卡上写「刚才 16:32 是 26.1,现在 28.8(+2.7)」。
     * 同一候选的认法:这次的表里有一行价格就是申报金额、名字和上一轮某行一样,就是那一行;否则按名字认:
     * 上一轮某行名字按 · / | 空格括号分成几段(两个字以上),和申报的对象、内容里的词互相包含就算对上一段;
     * 第一段(平台)必须对上,且对上的段数最多(至少两段,名字只有一段时那一段)的只有一行。对不上、价没变为 null。
     */
    fun change(prior: List<PriceQuote>, current: List<Row>, target: String, content: String, amount: String?): PriceChange? {
        if (prior.isEmpty()) return null
        val now = amount?.let { ai.xianhuang.agent.core.action.PaymentResult.amountOf(it) }?.toDouble() ?: return null
        val linked = current.filter { same(it.price, now) }.mapNotNull { r -> prior.firstOrNull { it.option == r.option } }.distinct()
        val row = linked.singleOrNull() ?: byName(prior, "$target $content") ?: return null
        if (same(row.price, now)) return null
        return PriceChange(row.option, row.price, row.readAt, now)
    }

    private fun byName(prior: List<PriceQuote>, declared: String): PriceQuote? {
        val hay = norm(declared)
        val words = SEP.split(declared).map(::norm).filter { it.length >= 2 }
        fun hit(part: String) = part in hay || words.any { it.length >= 2 && (part in it || it in part) }
        val scored = prior.mapNotNull { q ->
            val parts = SEP.split(q.option).map(::norm).filter { it.length >= 2 }
            if (parts.isEmpty() || !hit(parts.first())) return@mapNotNull null
            val n = parts.count(::hit)
            if (n >= minOf(2, parts.size)) q to n else null
        }
        val best = scored.maxOfOrNull { it.second } ?: return null
        return scored.filter { it.second == best }.singleOrNull()?.first
    }

    private val SEP = Regex("[·・/|｜\\s()（）\\[\\]【】,，-]+")
    private fun norm(s: String) = s.lowercase().replace(Regex("\\s+"), "")
    private fun same(a: Double, b: Double) = Math.abs(a - b) < 0.005

    fun fmt(p: Double): String = "¥" + PriceFormat.number(p)

    /** 运行时状态里的表;没有行为 null。读到的时刻按 [zone] 写。 */
    fun render(t: Table, zone: ZoneId = ZoneId.systemDefault(), budget: PurchaseBudget? = null): String? = t.rows.takeIf { it.isNotEmpty() }?.let { rows ->
        val low = t.lowest(budget)
        buildString {
            append("Your price table (the final answer takes its prices from here; update a row with $PRICE_TABLE when you re-read it):")
            rows.sortedBy { it.price }.forEach { r ->
                append("\n- ").append(r.option).append(": ").append(fmt(r.price))
                append(" (")
                if (r.source.isNotEmpty()) append(r.source).append(", ")
                append("step ").append(r.step).append(", read ").append(time(r.readAt, zone)).append(')')
                if (r.note.isNotEmpty()) append(" — ").append(r.note)
                if (r.extraFees.isNotEmpty()) append("; extra fees: ").append(r.extraFees)
                val blocked = eligibility(r.price, r.quantity, r.extraFees, budget)
                if (blocked != null) append("; ineligible: ").append(blocked)
                if (r === low) append("  ← lowest eligible price")
            }
            t.corrected.takeIf { it.isNotEmpty() }?.let { c ->
                append("\nCorrected, do not use: ").append(c.joinToString("; ") { "${it.first} was ${fmt(it.second)}" })
            }
        }
    }

    /** [readAt]:读到的时刻(毫秒,宿主按时钟填);[extraFees]:同屏写着要另付的费用,没有为空。 */
    data class Row(val option: String, val price: Double, val source: String, val note: String, val step: Int,
        val readAt: Long = 0L, val extraFees: String = "", val quantity: Int = 1)

    private fun eligibility(price: Double, quantity: Int, extraFees: String, budget: PurchaseBudget?): String? {
        budget?.check("CNY $price", quantity)?.let { return it }
        val requested = budget?.limit?.quantity
        if (requested != null && quantity != requested) return "budget_quantity_mismatch"
        return if (budget?.limit != null && extraFees.isNotBlank()) "budget_amount_unknown" else null
    }

    /** 一个任务的表。线程安全:并行只读调用可能同时写。 */
    class Table {
        private val map = linkedMapOf<String, Row>()
        private val fixed = mutableListOf<Pair<String, Double>>()
        val rows: List<Row> get() = synchronized(this) { map.values.toList() }
        /** 被同一候选的新价覆盖掉的旧价(候选 → 旧价),按先后。 */
        val corrected: List<Pair<String, Double>> get() = synchronized(this) { fixed.toList() }

        /** 写入一行;覆盖了不同的旧价时返回旧价。 */
        fun put(option: String, price: Double, source: String, note: String, step: Int, readAt: Long = 0L, extraFees: String = "", quantity: Int = 1): Double? = synchronized(this) {
            val old = map[option]
            map[option] = Row(option, price, source, note, step, readAt, extraFees, quantity)
            old?.price?.takeIf { it != price }?.also { p -> fixed.removeAll { it.first == option && it.second == price }; fixed += option to p }
        }

        fun remove(option: String) = synchronized(this) { map.remove(option) }
        fun lowest(toolsBudget: PurchaseBudget? = null): Row? = rows.filter { row ->
            eligibility(row.price, row.quantity, row.extraFees, toolsBudget) == null
        }.minByOrNull { it.price }
    }
}

/**
 * 收尾前的确定性核对:有价格表时,回答必须写出表里的最低价,也不能把被更正掉的旧价当结论写出来;不对就退回一次。
 * 不调模型,按数字比对(¥139、139 元、139.0 都算)。
 */
internal object PriceTableCheck {
    /** 比价、团购、哪家便宜这类说法:开局预加载 [PriceTable]。 */
    private val COMPARE = Regex("比价|比比价|比一下价|(?:哪|谁)(?:家|里|个|边)(?:的)?(?:更|最)?便宜|最便宜|便宜点|全网最低|价格对比|对比.{0,6}价|团购|套餐.{0,6}(便宜|划算)")

    fun wanted(task: String): Boolean = COMPARE.containsMatchIn(task) || PurchaseBudget().apply { update(task) }.let { it.limit != null || it.unresolved }

    /** 回答与表不符时给模型的一句话;符合或没有表时为 null。 */
    fun mismatch(answer: String, t: PriceTable.Table, budget: PurchaseBudget? = null): String? {
        val rows = t.rows
        if (rows.size < 2) return null
        val said = numbers(answer)
        val low = t.lowest(budget) ?: return null
        val problems = mutableListOf<String>()
        if (said.none { same(it, low.price) }) problems += "the lowest price in your table, ${low.option} ${PriceTable.fmt(low.price)}, is not in the answer"
        val current = rows.map { it.price }
        t.corrected.filter { (_, old) -> current.none { same(it, old) } && said.any { same(it, old) } }.forEach { (opt, old) ->
            problems += "${PriceTable.fmt(old)} for $opt was corrected; the table now says ${PriceTable.fmt(rows.first { it.option == opt }.price)}"
        }
        // 写出了某行的价,那一行同屏有另付费用(带数字)却没写
        rows.filter { r -> r.extraFees.isNotEmpty() && said.any { same(it, r.price) } }.forEach { r ->
            val fees = numbers(r.extraFees)
            if (fees.isNotEmpty() && fees.none { f -> said.any { same(it, f) } }) problems += "${r.option} ${PriceTable.fmt(r.price)} needs extra fees (${r.extraFees}), which the answer leaves out"
        }
        return problems.takeIf { it.isNotEmpty() }?.joinToString("; ", "Your answer does not match your price table: ", ". Give the result from the table (or update the table with $PRICE_TABLE first if a price there is wrong).")
    }

    private val NUM = Regex("(?<![\\d.])(\\d{1,7}(?:\\.\\d{1,2})?)(?![\\d.])")
    private fun numbers(s: String): List<Double> = NUM.findAll(s.replace(",", "")).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
    private fun same(a: Double, b: Double) = Math.abs(a - b) < 0.005
}
