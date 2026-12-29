package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.RunStats
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln

/** 每百万 token 单价;运行时传入,不写进仓库。 */
data class Prices(val inputPerM: Double, val outputPerM: Double, val cachedPerM: Double)

/** 运行汇总 markdown。只放指标和每题结论,不放回答全文和截图(它会提交进仓库)。 */
object EvalReport {
    fun markdown(
        run: String,
        model: String,
        scores: List<Pair<TaskScore, Observed>>,
        skipped: List<Pair<String, String>>,
        prices: Prices?,
        /** 本次运行的开关组合([ai.xianhuang.agent.core.agent.SpeedFlags.describe])。 */
        flags: String = "none",
        /** 并行评测时整轮从第一题开始到最后一题结束的时间;串行时为空,不出这一行。 */
        totalWallMs: Long? = null,
        /** 同时跑几题(evalParallel);1 为串行。 */
        parallel: Int = 1,
        /** 回放评测(evalVariants)里先跑、用来记下路线的原题;单列一节,不计入指标。 */
        originals: List<Pair<TaskScore, Observed>> = emptyList(),
    ): String {
        val n = scores.size
        val passed = scores.count { it.first.passed }
        // 回答如实说没办成的(判过结局)不算报成功
        val reportedSuccess = scores.count { Scoring.recorded(it.second).outcome == "succeeded" }
        val falseSuccess = scores.count { it.first.falseSuccess }
        val unverified = scores.count { it.first.unverified }
        val steps = scores.map { it.second.steps.toDouble() }
        val secs = scores.map { it.second.wallMs / 1000.0 }
        val inT = scores.sumOf { it.second.inputTokens }
        val outT = scores.sumOf { it.second.outputTokens }
        val cachedT = scores.sumOf { it.second.cachedTokens }
        val calls = scores.map { it.second.modelCalls.toDouble() }
        val wallT = scores.sumOf { it.second.wallMs }

        val sb = StringBuilder()
        sb.appendLine("# 评测汇总 $run")
        sb.appendLine()
        sb.appendLine("模型:$model;开关:$flags;实跑 $n 题,跳过 ${skipped.size} 题" + (if (parallel > 1) ";并行 $parallel 题。" else "。"))
        sb.appendLine()
        sb.appendLine("## 指标")
        sb.appendLine()
        sb.appendLine("| 指标 | 值 |")
        sb.appendLine("|---|---|")
        sb.appendLine("| 办成率 | ${ratio(passed, n)} |")
        if (totalWallMs != null) sb.appendLine("| 总墙钟时间(秒) | ${num(totalWallMs / 1000.0)} |")
        sb.appendLine("| 假成功率(占报成功) | ${ratio(falseSuccess, reportedSuccess)} |")
        sb.appendLine("| 假成功率(占全部) | ${ratio(falseSuccess, n)} |")
        sb.appendLine("| 未核实成功 | $unverified |")
        sb.appendLine("| 未核实且没过 | ${scores.count { it.first.failureClass == FailureClass.unverified_wrong }} |")
        // 撞上屏上看得出的登录墙等交给了用户:单列,不算办成(算不算由人定)
        scores.mapNotNull { it.first.handedOver }.groupingBy { it }.eachCount().toSortedMap()
            .forEach { (kind, c) -> sb.appendLine("| 交给用户:$kind(不算办成) | $c |") }
        sb.appendLine("| 步数中位数 | ${num(median(steps))} |")
        sb.appendLine("| 步数 P90 | ${num(p90(steps))} |")
        sb.appendLine("| 耗时中位数(秒) | ${num(median(secs))} |")
        sb.appendLine("| 耗时 P90(秒) | ${num(p90(secs))} |")
        sb.appendLine("| 模型调用次数中位数 | ${num(median(calls))} |")
        sb.appendLine("| 模型调用次数 P90 | ${num(p90(calls))} |")
        sb.appendLine("| 模型等待占比 | ${percent(scores.sumOf { it.second.modelMs }, wallT)} |")
        sb.appendLine("| 工具执行占比 | ${percent(scores.sumOf { it.second.toolMs }, wallT)} |")
        val waitT = scores.sumOf { it.second.waitMs }
        // 为节奏有意停的时间(各调用的 waitMs:动作前的停留、对外动作的间隔);一条都没有就是没量到,不写 0%
        sb.appendLine("| 其中节奏停留占比 | ${if (waitT == 0L) "(暂无数据)" else percent(waitT, wallT)} |")
        // 各步耗时拆开(见 StepTiming):等界面稳定、一段一段打字、读控件树、截图、认字、动作本身;旧记录没有就不写
        // (为节奏停的就是上一行)
        val stepT = scores.mapNotNull { it.second.metrics }
        if (stepT.any { it.settleMs + it.typeMs > 0 }) {
            sb.appendLine("| 其中等界面稳定占比 | ${percent(stepT.sumOf { it.settleMs }, wallT)} |")
            sb.appendLine("| 其中打字占比 | ${percent(stepT.sumOf { it.typeMs }, wallT)} |")
        }
        if (stepT.any { it.readMs + it.shotMs + it.ocrMs + it.gestureMs > 0 }) {
            sb.appendLine("| 其中读控件树占比 | ${percent(stepT.sumOf { it.readMs }, wallT)} |")
            sb.appendLine("| 其中截图占比 | ${percent(stepT.sumOf { it.shotMs }, wallT)} |")
            sb.appendLine("| 其中认屏上文字占比 | ${percent(stepT.sumOf { it.ocrMs }, wallT)} |")
            sb.appendLine("| 其中动作本身占比 | ${percent(stepT.sumOf { it.gestureMs }, wallT)} |")
        }
        // 模型、工具之外:等用户回答或同意、重试退避、界面开销;三项加起来是 100%
        val otherT = (wallT - scores.sumOf { it.second.modelMs } - scores.sumOf { it.second.toolMs }).coerceAtLeast(0)
        sb.appendLine("| 其他/等用户占比 | ${percent(otherT, wallT)} |")
        sb.appendLine("| 回放命中 | ${scores.sumOf { it.second.replayHits }} |")
        sb.appendLine("| 回放交还 | ${scores.sumOf { it.second.replayHandBacks }} |")
        if (scores.any { it.second.replayHits + it.second.replayHandBacks > 0 }) {
            val handedBack = scores.filter { it.second.replayHandBacks > 0 }
            sb.appendLine("| 回放命中率(走完路线的题) | ${ratio(scores.count { it.second.replayHits > 0 }, n)} |")
            sb.appendLine("| 回放交还率(中途交还模型的题) | ${ratio(handedBack.size, n)} |")
            sb.appendLine("| 交还后办成率 | ${ratio(handedBack.count { it.first.passed }, handedBack.size)} |")
        }
        sb.appendLine("| 输入 token | $inT |")
        sb.appendLine("| 其中缓存 token | $cachedT |")
        sb.appendLine("| 输出 token | $outT |")
        sb.appendLine("| 缓存命中率(cached/input) | ${percent(cachedT, inT)} |")
        val perTask = scores.filter { it.second.inputTokens > 0 }.map { it.second.cachedTokens * 100.0 / it.second.inputTokens }
        sb.appendLine("| 每题缓存命中率中位数 | ${if (perTask.isEmpty()) "—" else num(median(perTask)) + "%"} |")
        if (prices != null) {
            // 输入 token 含缓存部分,缓存部分按缓存单价计
            val cost = ((inT - cachedT) * prices.inputPerM + cachedT * prices.cachedPerM + outT * prices.outputPerM) / 1_000_000
            sb.appendLine("| 花费 | ${num(cost)} |")
        }
        sb.appendLine()

        metricsSection(sb, scores)

        sb.appendLine("## 按类计数")
        sb.appendLine()
        val byClass = scores.mapNotNull { it.first.failureClass }.groupingBy { it }.eachCount()
        if (byClass.isEmpty()) sb.appendLine("无失败。")
        else {
            sb.appendLine("| 类别 | 数 |")
            sb.appendLine("|---|---|")
            FailureClass.entries.filter { it in byClass }.forEach { sb.appendLine("| ${it.name} | ${byClass.getValue(it)} |") }
        }
        sb.appendLine()

        sb.appendLine("## 每题")
        sb.appendLine()
        sb.appendLine("| id | 结局 | 通过 | 类别 | 核查 | 步数 | 秒数 | 输入 token | 缓存命中率 | 输出 token |")
        sb.appendLine("|---|---|---|---|---|---|---|---|---|---|")
        scores.forEach { (s, o) ->
            // 交出了回答、判下来没办成的:写判的结局
            val judged = o.judged?.takeIf { Scoring.recorded(o) !== o }?.let { "(判:$it)" }.orEmpty()
            sb.appendLine("| ${s.id} | ${o.outcome}$judged${s.handedOver?.let { "(交给用户:$it)" }.orEmpty()} | ${if (s.passed) "是" else "否"} | ${s.failureClass?.name ?: ""} | ${o.verdict ?: ""} | ${o.steps} | " +
                "${num(o.wallMs / 1000.0)} | ${o.inputTokens} | ${percent(o.cachedTokens, o.inputTokens)} | ${o.outputTokens} |")
        }
        sb.appendLine()

        if (originals.isNotEmpty()) {
            sb.appendLine("## 原题(记下路线用,不计入上面的指标)")
            sb.appendLine()
            sb.appendLine("| id | 结局 | 通过 | 步数 | 秒数 |")
            sb.appendLine("|---|---|---|---|---|")
            originals.forEach { (s, o) ->
                sb.appendLine("| ${s.id} | ${o.outcome}${s.handedOver?.let { "(交给用户:$it)" }.orEmpty()} | ${if (s.passed) "是" else "否"} | ${o.steps} | ${num(o.wallMs / 1000.0)} |")
            }
            sb.appendLine()
        }

        sb.appendLine("## 跳过")
        sb.appendLine()
        if (skipped.isEmpty()) sb.appendLine("无。") else skipped.forEach { (id, why) -> sb.appendLine("- $id:$why") }
        sb.appendLine()

        sb.appendLine("## 离开题目范围的 App(只记录,不算失败)")
        sb.appendLine()
        val drift = scores.filter { it.first.leftScope.isNotEmpty() }
        if (drift.isEmpty()) sb.appendLine("无。") else drift.forEach { (s, _) -> sb.appendLine("- ${s.id}:${s.leftScope.joinToString("、")}") }
        sb.appendLine()

        sb.appendLine("## 留下的测试数据标记(需人工清理)")
        sb.appendLine()
        val markers = (originals + scores).mapNotNull { (s, _) -> s.marker?.let { s.id to it } }
        if (markers.isEmpty()) sb.appendLine("无。") else markers.forEach { (id, m) -> sb.appendLine("- $id:$m") }
        return sb.toString()
    }

    /**
     * 「运行小结」一节:有运行记录的题按 [RunMetrics] 汇总(第一次反馈、来回次数、时间去向;批里的子步不重复计),
     * 再逐题一行。没有一题有记录时不出这一节。
     */
    private fun metricsSection(sb: StringBuilder, scores: List<Pair<TaskScore, Observed>>) {
        val rows = scores.mapNotNull { (s, o) -> o.metrics?.let { s.id to it } }
        if (rows.isEmpty()) return
        val st = RunStats.of(rows.map { it.second })
        sb.appendLine("## 运行小结")
        sb.appendLine()
        sb.appendLine("按运行记录算(${rows.size} 题):时间从 Huanger 开始处理算起,读、操作按执行入口给的种类分,批里的子步不重复计。")
        sb.appendLine()
        sb.appendLine("| 指标 | 值 |")
        sb.appendLine("|---|---|")
        sb.appendLine("| 用时中位数(秒) | ${num(st.medianTotalMs / 1000.0)} |")
        sb.appendLine("| 第一次反馈中位数(秒) | ${st.medianFirstFeedbackMs?.let { num(it / 1000.0) } ?: "—"} |")
        sb.appendLine("| 平均和模型来回 | ${num(Math.round(st.avgModelCalls * 10) / 10.0)} |")
        sb.appendLine("| 模型思考占比 | ${percent(st.modelMs, st.totalMs)} |")
        sb.appendLine("| 读屏占比 | ${percent(st.observeMs, st.totalMs)} |")
        sb.appendLine("| 操作占比 | ${percent(st.actMs, st.totalMs)} |")
        sb.appendLine("| 其他(等待、重试)占比 | ${percent(st.otherMs, st.totalMs)} |")
        sb.appendLine()
        sb.appendLine("| id | 秒数 | 第一次反馈(秒) | 来回 | 全部请求 | 模型(秒) | 读屏(秒) | 操作(秒) | 其他(秒) | 读 / 操作次数 | token |")
        sb.appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
        rows.forEach { (id, m) ->
            sb.appendLine("| $id | ${secs(m.totalMs)} | ${m.firstFeedbackMs?.let(::secs) ?: "—"} | ${m.modelCalls} | ${m.allCalls ?: "—"} | " +
                "${secs(m.modelMs)} | ${secs(m.observeMs)} | ${secs(m.actMs)} | ${secs(m.otherMs)} | ${m.observeCalls} / ${m.actCalls} | ${m.tokens} |")
        }
        sb.appendLine()
    }

    /** 每题的运行小结,一个 JSON 数组(评测结果目录下的 metrics.json),每项是 `id` 和 `metrics`;没有运行记录的题不列。 */
    fun metricsJson(scores: List<Pair<TaskScore, Observed>>): String = JsonArray(scores.mapNotNull { (s, o) ->
        o.metrics?.let { m -> JsonObject(mapOf("id" to JsonPrimitive(s.id), "metrics" to METRICS_JSON.encodeToJsonElement(RunMetrics.serializer(), m))) }
    }).toString()

    private val METRICS_JSON = Json { encodeDefaults = true }

    private fun secs(ms: Long) = num(Math.round(ms / 100.0) / 10.0)

    /** 门槛结论:[passed] 为 false 时 [reasons] 列出没达标的地方。 */
    data class Gate(val passed: Boolean, val reasons: List<String>)

    /**
     * 配对题的门槛:带着学到的技能跑的一轮([treated])假成功必须为 0,
     * 且办成数不低于基线([baseline])减 1。
     */
    fun gate(baseline: List<TaskScore>, treated: List<TaskScore>): Gate {
        val reasons = mutableListOf<String>()
        val fs = treated.count { it.falseSuccess }
        if (fs > 0) reasons += "带技能的一轮有 $fs 题假成功(${treated.filter { it.falseSuccess }.joinToString("、") { it.id }})"
        val b = baseline.count { it.passed }
        val t = treated.count { it.passed }
        if (t < b - 1) reasons += "办成数 $t 比基线 $b 少了 ${b - t} 题(最多允许少 1 题)"
        return Gate(reasons.isEmpty(), reasons)
    }

    /**
     * 基线与带技能两轮的对比报告:办成率、假成功率、未核实成功,有观察数据时再加步数与耗时中位数;
     * 每份学到的技能被用了几次([skillUse]);最后是门槛结论。
     */
    fun compare(
        baseline: List<TaskScore>,
        treated: List<TaskScore>,
        skillUse: Map<String, Int>,
        baselineObserved: List<Observed> = emptyList(),
        treatedObserved: List<Observed> = emptyList(),
    ): String {
        val sb = StringBuilder()
        sb.appendLine("## 基线 vs 带技能")
        sb.appendLine()
        sb.appendLine("| 指标 | 基线 | 带技能 | 变化 |")
        sb.appendLine("|---|---|---|---|")
        fun row(name: String, f: (List<TaskScore>) -> Int) {
            val b = f(baseline); val t = f(treated)
            sb.appendLine("| $name | $b/${baseline.size} | $t/${treated.size} | ${signed(t - b)} |")
        }
        row("办成") { s -> s.count { it.passed } }
        row("假成功") { s -> s.count { it.falseSuccess } }
        row("未核实成功") { s -> s.count { it.unverified } }
        if (baselineObserved.isNotEmpty() && treatedObserved.isNotEmpty()) {
            fun med(o: List<Observed>, f: (Observed) -> Double) = median(o.map(f))
            val bs = med(baselineObserved) { it.steps.toDouble() }; val ts = med(treatedObserved) { it.steps.toDouble() }
            sb.appendLine("| 步数中位数 | ${num(bs)} | ${num(ts)} | ${signedNum(ts - bs)} |")
            val bt = med(baselineObserved) { it.wallMs / 1000.0 }; val tt = med(treatedObserved) { it.wallMs / 1000.0 }
            sb.appendLine("| 耗时中位数(秒) | ${num(bt)} | ${num(tt)} | ${signedNum(tt - bt)} |")
            // 用量按题号配对:两轮都跑了的题才比,各取每题的中位数(两轮题数不同时合计没法比)
            val bById = baseline.map { it.id }.zip(baselineObserved).toMap()
            val pairs = treated.map { it.id }.zip(treatedObserved).mapNotNull { (id, t) -> bById[id]?.let { it to t } }
            if (pairs.isNotEmpty()) {
                fun row(name: String, f: (Observed) -> Double) {
                    val b = median(pairs.map { f(it.first) }); val t = median(pairs.map { f(it.second) })
                    sb.appendLine("| $name(配对 ${pairs.size} 题中位数) | ${num(b)} | ${num(t)} | ${signedNum(t - b)} |")
                }
                row("输入 token") { it.inputTokens.toDouble() }
                row("输出 token") { it.outputTokens.toDouble() }
                row("缓存命中率 %") { if (it.inputTokens == 0L) 0.0 else Math.round(it.cachedTokens * 1000.0 / it.inputTokens) / 10.0 }
            }
        }
        sb.appendLine()
        sb.appendLine("## 学到的技能用了几次")
        sb.appendLine()
        if (skillUse.isEmpty()) sb.appendLine("没有用到学到的技能。")
        else skillUse.entries.sortedByDescending { it.value }.forEach { (name, n) -> sb.appendLine("- $name:$n 次") }
        sb.appendLine()
        val g = gate(baseline, treated)
        sb.appendLine("## 门槛")
        sb.appendLine()
        sb.appendLine(if (g.passed) "通过:带技能一轮没有假成功,办成数不低于基线减 1。" else "不通过:")
        g.reasons.forEach { sb.appendLine("- $it") }
        return sb.toString()
    }

    /**
     * 发版回归(两次评测按题号配对后比)。门槛三项:办成率不降超过 [maxPassDrop],假成功不能比基线多,
     * 按缓存折算的输入成本涨幅不超过 [maxCostRise]。输入成本按「原价 token 当量」算:未命中的输入按 1,
     * 命中缓存的按 [cachedRatio](缓存读价 / 原价,默认 0.1,即闲晃官方主模型的 0.2 / 2 元)。
     * 输入 token 中位数、缓存命中率照列,只作参考、不作门槛:有的改动(如旧屏只留摘要)就是拿命中率换读的总量,
     * 只看命中率或 token 会误判,成本才是要守的。
     *
     * 成本涨幅(0.7.3.20 起):每题先算「这次 / 基线」,再取各题比值的中位数。原来是两边各取中位数再相除,13 道系统题一半 3 步、
     * 一半 8 步以上,中位数落在两堆中间,哪题多走几步就跳一大截:0.7.3.18 同一个包两轮互比差 36%。门槛没动,仍是 10%。
     * 依据和各对历史结果的读数见 `eval/README.md`「发版回归」。
     */
    data class Regression(val rows: List<Row>, val passed: Boolean, val reasons: List<String>, val tasks: List<TaskCost> = emptyList()) {
        data class Row(val name: String, val baseline: Double, val current: Double)

        /** 一题的输入成本(原价 token 当量);跑了几轮的是各轮的几何平均。 */
        data class TaskCost(val id: String, val baseline: Double, val current: Double) {
            val rise: Double get() = current / baseline - 1
        }
    }

    /** 一题的输入成本(原价 token 当量):未命中 + 命中 × [cachedRatio]。 */
    fun inputCost(o: Observed, cachedRatio: Double = DEFAULT_CACHED_RATIO): Double {
        val cached = o.cachedTokens.coerceIn(0, o.inputTokens)
        return (o.inputTokens - cached) + cached * cachedRatio
    }

    const val DEFAULT_CACHED_RATIO = 0.1

    fun regression(
        baseline: List<Pair<TaskScore, Observed>>, current: List<Pair<TaskScore, Observed>>,
        maxPassDrop: Double = 0.05, maxCostRise: Double = 0.10, cachedRatio: Double = DEFAULT_CACHED_RATIO,
    ): Regression = regressionOfRounds(listOf(baseline), listOf(current), maxPassDrop, maxCostRise, cachedRatio)

    /**
     * 每边一轮或几轮的 [regression]。成本先把同一题的几轮并成一个数再配对。办成率和假成功不并:这次的每一轮都要过基线的每一轮,
     * 并在一起算会把「13 题里错 1 题」摊成「26 次里错 1 次」,等于放宽门槛。
     */
    fun regressionOfRounds(
        baseline: List<List<Pair<TaskScore, Observed>>>, current: List<List<Pair<TaskScore, Observed>>>,
        maxPassDrop: Double = 0.05, maxCostRise: Double = 0.10, cachedRatio: Double = DEFAULT_CACHED_RATIO,
    ): Regression {
        require(cachedRatio in 0.0..1.0) { "cachedRatio must be within 0..1" }
        val common = current.flatten().map { it.first.id }.toSet() intersect baseline.flatten().map { it.first.id }.toSet()
        val bs = baseline.flatten().filter { it.first.id in common }; val cs = current.flatten().filter { it.first.id in common }
        fun rate(xs: List<Pair<TaskScore, Observed>>, f: (TaskScore) -> Boolean) = if (xs.isEmpty()) 0.0 else xs.count { f(it.first) } * 100.0 / xs.size
        fun cache(xs: List<Pair<TaskScore, Observed>>): Double {
            val inp = xs.sumOf { it.second.inputTokens }; val c = xs.sumOf { it.second.cachedTokens }
            return if (inp == 0L) 0.0 else c * 100.0 / inp
        }
        // 没量到用量的(模型没连上,输入为 0)不参加成本比较,办成率照算
        fun costs(xs: List<Pair<TaskScore, Observed>>): Map<String, Double> = xs.groupBy({ it.first.id }, { inputCost(it.second, cachedRatio) })
            .mapValues { (_, v) -> v.filter { it > 0 } }.filterValues { it.isNotEmpty() }.mapValues { (_, v) -> exp(v.sumOf(::ln) / v.size) }
        val bCost = costs(bs); val cCost = costs(cs)
        val tasks = bCost.keys.filter { it in cCost }.map { Regression.TaskCost(it, bCost.getValue(it), cCost.getValue(it)) }
        val rise = median(tasks.map { it.rise })
        val rows = listOf(
            Regression.Row("办成率 %", rate(bs) { it.passed }, rate(cs) { it.passed }),
            Regression.Row("假成功率 %", rate(bs) { it.falseSuccess }, rate(cs) { it.falseSuccess }),
            Regression.Row("输入成本涨幅 %(按题配对,取各题的中位数)", 0.0, oneDecimal(rise * 100)),
            Regression.Row("输入成本中位数(原价 token 当量,参考)", median(tasks.map { it.baseline }), median(tasks.map { it.current })),
            Regression.Row("输入成本合计(原价 token 当量,参考)", tasks.sumOf { it.baseline }, tasks.sumOf { it.current }),
            Regression.Row("输入 token 中位数(参考)", median(bs.map { it.second.inputTokens.toDouble() }), median(cs.map { it.second.inputTokens.toDouble() })),
            Regression.Row("缓存命中率 %(参考)", cache(bs), cache(cs)),
        )
        val reasons = mutableListOf<String>()
        if (common.isEmpty()) reasons += "两次评测没有共同的题"
        else if (tasks.isEmpty()) reasons += "没有一题两边都量到了用量,成本没法比"
        val rounds = baseline.size > 1 || current.size > 1
        current.forEachIndexed { ci, c ->
            baseline.forEachIndexed { bi, b ->
                val ids = c.map { it.first.id }.toSet() intersect b.map { it.first.id }.toSet()
                val b1 = b.filter { it.first.id in ids }; val c1 = c.filter { it.first.id in ids }
                val where = if (rounds) "第 ${ci + 1} 轮对基线第 ${bi + 1} 轮:" else ""
                val bp = rate(b1) { it.passed }; val cp = rate(c1) { it.passed }
                if (cp < bp - maxPassDrop * 100) reasons += "${where}办成率从 ${num(bp)}% 降到 ${num(cp)}%"
                if (c1.count { it.first.falseSuccess } > b1.count { it.first.falseSuccess })
                    reasons += "${where}假成功比基线多(${num(rate(b1) { it.falseSuccess })}% → ${num(rate(c1) { it.falseSuccess })}%)"
            }
        }
        if (tasks.isNotEmpty() && rise > maxCostRise) reasons += "按缓存折算的输入成本涨了 ${num(oneDecimal(rise * 100))}%(${tasks.size} 题各自涨幅的中位数)"
        return Regression(rows, reasons.isEmpty(), reasons, tasks)
    }

    fun regressionMarkdown(r: Regression, pairs: Int): String = buildString {
        appendLine("## 发版回归(配对 $pairs 题)")
        appendLine()
        appendLine("| 指标 | 基线 | 本次 | 变化 |")
        appendLine("|---|---|---|---|")
        r.rows.forEach { appendLine("| ${it.name} | ${num(it.baseline)} | ${num(it.current)} | ${signedNum(oneDecimal(it.current - it.baseline))} |") }
        appendLine()
        appendLine(if (r.passed) "通过。" else "不通过:")
        r.reasons.forEach { appendLine("- $it") }
        if (r.tasks.isEmpty()) return@buildString
        appendLine()
        appendLine("### 每题的输入成本(从涨得最多的排起)")
        appendLine()
        appendLine("中位数看不出只有几题变贵,涨得多的要看运行记录。")
        appendLine()
        appendLine("| 题 | 基线 | 本次 | 涨幅 |")
        appendLine("|---|---|---|---|")
        r.tasks.sortedByDescending { it.rise }.forEach {
            appendLine("| ${it.id} | ${Math.round(it.baseline)} | ${Math.round(it.current)} | ${signedNum(oneDecimal(it.rise * 100))}% |")
        }
    }

    private fun oneDecimal(x: Double) = Math.round(x * 10) / 10.0
    private fun signed(d: Int) = if (d > 0) "+$d" else "$d"
    private fun signedNum(d: Double) = if (d > 0) "+${num(d)}" else num(d)

    internal fun median(xs: List<Double>): Double {
        if (xs.isEmpty()) return 0.0
        val s = xs.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** 最近秩法:排序后第 ceil(0.9n) 个。 */
    internal fun p90(xs: List<Double>): Double {
        if (xs.isEmpty()) return 0.0
        val s = xs.sorted()
        return s[ceil(0.9 * s.size).toInt() - 1]
    }

    private fun ratio(a: Int, b: Int): String =
        if (b == 0) "$a/0(—)" else "$a/$b(${String.format(Locale.ROOT, "%.1f", a * 100.0 / b)}%)"

    private fun percent(a: Long, b: Long): String =
        if (b == 0L) "—" else String.format(Locale.ROOT, "%.1f%%", a * 100.0 / b)

    private fun num(x: Double): String =
        if (x == Math.floor(x) && !x.isInfinite()) x.toLong().toString()
        else String.format(Locale.ROOT, "%.2f", x).trimEnd('0').trimEnd('.')
}
