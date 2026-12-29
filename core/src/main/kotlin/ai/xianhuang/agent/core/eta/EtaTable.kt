package ai.xianhuang.agent.core.eta

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** 一道做过的题:在哪个 App([EtaTable] 里的下标)、总步数和每步毫秒的对数、原话的特征代号。 */
internal class EtaItem(val app: Int?, val logSteps: Double, val logPace: Double, val codes: Set<String>)

/** 估出来的总步数和每步毫秒(都是对数);[similarity] 是最相近那道题有多像(0–1)。 */
data class EtaGuess(val logSteps: Double, val logPace: Double, val similarity: Double)

/**
 * 步数和用时的估算表(0.7.3.20,ADR 0084):由真机运行记录算出来,每次发版重建。
 * 包里一份(resources 的 `eta/table.json`),服务端可以下发更新的一份,
 * 两边由 EtaGoldenTest 对着同一份金样比;改这里就一起改那边,并把 [FORMAT] 加一。
 *
 * 口径:总步数 = 原话相近的几道历史题的中位步数按相近程度加权,掺一点这个 App 的中位数;没有相近的题、也不认识 App 时
 * 就是全部任务的中位数。表里只有题目原话的特征代号,没有原话。
 */
class EtaTable private constructor(
    val revision: Int,
    /** 数据到哪一天(yyyy-MM-dd)。 */
    val until: String,
    private val params: Map<String, Double>,
    private val base: Pair<Double, Double>,
    private val apps: List<App>,
    private val items: List<EtaItem>,
) {
    private class App(val pkg: String, val logSteps: Double, val logPace: Double, val names: List<String>)

    private val packages = apps.withIndex().associate { (i, a) -> a.pkg to i }
    private val names = buildMap { apps.forEachIndexed { i, a -> a.names.forEach { put(it, i) } } }
    private val idf2: Map<String, Double> = HashMap<String, Int>().also { df ->
        items.forEach { it.codes.forEach { c -> df.merge(c, 1, Int::plus) } }
    }.mapValues { (_, n) -> ln((items.size + 1.0) / (n + 1.0)).pow(2) }
    private val unseen2 = ln(items.size + 1.0).pow(2)
    private val norms = items.map { norm(it.codes) }

    val spread: Double get() = param("spread")
    val paceSteps: Double get() = param("paceSteps")

    private fun param(key: String): Double = params[key] ?: DEFAULTS.getValue(key)
    private fun weight(codes: Collection<String>) = codes.sorted().sumOf { idf2[it] ?: unseen2 }
    private fun norm(codes: Set<String>) = sqrt(weight(codes))

    /** 包名在表里的下标;表里没有为 null。 */
    internal fun indexOf(pkg: String?): Int? = pkg?.let(packages::get)
    internal fun packageAt(app: Int?): String? = app?.let(apps::getOrNull)?.pkg

    /** 这件事在哪个 App:打开了的包名最准,再是任务说明里写的叫法,再是原话里提到的(取最长的)。不认识为 null。 */
    fun appOf(goal: String, hint: String? = null, pkg: String? = null): Int? {
        packages[pkg]?.let { return it }
        hint?.let { names[appName(it)] }?.let { return it }
        val text = appName(goal)
        return names.keys.filter { it.length >= 2 && it in text }
            .maxWithOrNull(compareBy<String> { it.length }.thenBy { it })?.let(names::get)
    }

    /** 估这句话要几步、每步多久;[own] 是本机跑过的(见 [EtaDevice]),和表里的题一起找相近的。 */
    internal fun guess(goal: String, app: Int? = null, own: List<EtaItem> = emptyList()): EtaGuess {
        val fs = codes(goal)
        val n = norm(fs)
        class Hit(val score: Double, val at: Int, val item: EtaItem)
        val hits = ArrayList<Hit>()
        var near = 0.0
        (items + own).forEachIndexed { i, it ->
            val common = fs.intersect(it.codes)
            val m = norms.getOrElse(i) { _ -> norm(it.codes) }
            val sim = if (common.isEmpty() || n == 0.0 || m == 0.0) 0.0 else weight(common) / (n * m)
            val score = sim + if (app != null && it.app == app) param("appBonus") else 0.0
            if (score > 0) { hits += Hit(score, i, it); near = max(near, sim) }
        }
        hits.sortWith(compareByDescending<Hit> { it.score }.thenBy { it.at })
        val prior = app?.let(apps::getOrNull)?.let { it.logSteps to it.logPace } ?: base
        var total = param("prior")
        var steps = total * prior.first
        var pace = total * prior.second
        for (h in hits.take(param("neighbors").toInt())) {
            val u = h.score.pow(param("power"))
            steps += u * h.item.logSteps
            pace += u * h.item.logPace
            total += u
        }
        return EtaGuess(steps / total, pace / total, near)
    }

    /**
     * 正在做第 [step] 步时,估总共几步:历史上跑到这一步还没结束的任务,最后步数的中位数(总步数按对数逻辑分布算)。
     * 跑得越久估得越多,总不小于 [step]。
     */
    fun totalSteps(guess: EtaGuess, step: Int): Double {
        val m = exp(guess.logSteps)
        val done = (step - 0.5) / m
        return max(m * (1 + 2 * done.pow(1 / spread)).pow(spread), step.toDouble())
    }

    /**
     * 总共干活多久(毫秒):已经用掉的 [activeMs] + 剩下的步数 × 每步用时。每步用时是历史的和这次的合起来,跑得越多越信这次的。
     * [done] 是这次做完了几步([activeMs] 就花在这几步上)。
     */
    fun totalMs(guess: EtaGuess, totalSteps: Double, step: Int, activeMs: Long, done: Int = step - 1): Double {
        var pace = guess.logPace
        if (done > 0) {
            val seen = ln(max(activeMs, 1L).toDouble() / done).coerceIn(pace - PACE_CLAMP, pace + PACE_CLAMP)
            pace += (seen - pace) * done / (done + paceSteps)
        }
        return activeMs + max(totalSteps - (step - 1), 0.5) * exp(pace)
    }

    companion object {
        const val FORMAT = 1
        const val RESOURCE = "eta/table.json"
        /** 整份的上限(字节);超了整份不用。现在约 100 KB。 */
        const val MAX_BYTES = 1024 * 1024
        private const val MAX_ROWS = 20_000
        /** 这次每步用时离历史最多算 4 倍。 */
        private val PACE_CLAMP = ln(4.0)
        private val DEFAULTS = mapOf("neighbors" to 20.0, "power" to 3.0, "prior" to 0.1, "appBonus" to 0.15, "spread" to 0.28, "paceSteps" to 10.0)
        /** 随表下发的参数能取的范围;出了范围整份不用。 */
        private val RANGES = mapOf("neighbors" to 1.0..200.0, "power" to 0.5..10.0, "prior" to 0.001..10.0, "appBonus" to 0.0..1.0,
            "spread" to 0.05..1.0, "paceSteps" to 1.0..200.0)

        /** 包里那份;读不出来为 null(那就不显示估算)。 */
        val bundled: EtaTable? by lazy {
            EtaTable::class.java.classLoader.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }?.let(::parse)
        }

        /** 读一份表;不是 JSON、格式不认、缺项、数字不像话的都为 null(整份不用)。 */
        fun parse(text: String): EtaTable? {
            if (text.length > MAX_BYTES) return null
            return runCatching {
                val o = Json.parseToJsonElement(text) as JsonObject
                require(o.int("format") == FORMAT)
                val revision = o.int("revision")
                require(revision > 0)
                val params = (o["params"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
                    RANGES[k]?.let { range -> k to (v as JsonPrimitive).doubleOrNull!!.also { require(it in range) } }
                }.toMap()
                val g = o["global"] as JsonArray
                val apps = (o["apps"] as JsonArray).map { row ->
                    row as JsonArray
                    App(row.text(0), row.log(1, STEPS), row.log(2, PACE), (row[3] as JsonArray).map { (it as JsonPrimitive).content })
                }
                val rows = o["questions"] as JsonArray
                require(rows.size <= MAX_ROWS)
                val items = rows.map { row ->
                    row as JsonArray
                    val app = (row[1] as JsonPrimitive).intOrNull
                    require(app == null || app in apps.indices)
                    EtaItem(app, row.log(2, STEPS), row.log(3, PACE), row.text(4).chunked(CODE).toSet())
                }
                EtaTable(revision, (o["until"] as? JsonPrimitive)?.contentOrNull.orEmpty(), params, g.log(0, STEPS) to g.log(1, PACE), apps, items)
            }.getOrNull()
        }

        private val STEPS = 1.0..5_000.0
        private val PACE = 50.0..3_600_000.0
        private fun JsonObject.int(key: String): Int = (get(key) as JsonPrimitive).intOrNull!!
        private fun JsonArray.text(i: Int): String = (get(i) as JsonPrimitive).also { require(it.isString) }.content
        private fun JsonArray.log(i: Int, range: ClosedFloatingPointRange<Double>): Double =
            ln((get(i) as JsonPrimitive).doubleOrNull!!.also { require(it in range) })

        // ---- 原话的特征 ----

        private const val CODE = 4
        private const val ALPHABET = "0123456789abcdefghijklmnopqrstuv"
        private val BRACKETS = Regex("[（(][^）)]*[）)]")

        /** 英文单词和数字整个算一个,其余文字两字一组(单独一个字就是它自己);括号里的话不看。 */
        internal fun features(text: String): Set<String> {
            val out = HashSet<String>()
            val run = ArrayList<String>()
            var kind: Boolean? = null
            fun flush() {
                if (run.isEmpty()) return
                if (kind == true || run.size == 1) out += run.joinToString("") else run.zipWithNext { a, b -> out += a + b }
                run.clear()
            }
            val plain = text.lowercase(Locale.ROOT).replace(BRACKETS, " ")
            var i = 0
            while (i < plain.length) {
                val c = plain.codePointAt(i)
                i += Character.charCount(c)
                val k = when {
                    c in 'a'.code..'z'.code || c in '0'.code..'9'.code -> true
                    c > 127 && Character.isLetter(c) -> false
                    else -> null
                }
                if (k != kind) { flush(); kind = k }
                if (k != null) run += String(Character.toChars(c))
            }
            flush()
            return out
        }

        /** 一个特征的 4 位代号(FNV-1a 折成 20 位)。 */
        internal fun code(feature: String): String {
            var h = 0x811C9DC5.toInt()
            for (b in feature.toByteArray(Charsets.UTF_8)) h = (h xor (b.toInt() and 0xFF)) * 0x01000193
            h = (h xor (h ushr 20)) and 0xFFFFF
            return String(CharArray(CODE) { ALPHABET[(h ushr (15 - 5 * it)) and 31] })
        }

        internal fun codes(text: String): Set<String> = features(text).mapTo(HashSet(), ::code)

        /** App 叫法归一:小写、去空格。 */
        internal fun appName(name: String): String = name.lowercase(Locale.ROOT).filterNot(Char::isWhitespace)
    }
}

/** 界面上写的数:取整到好读的一档,而且不每步都跳。 */
data class EtaShown(val steps: Int, val ms: Long) {
    companion object {
        private val STEP_GEARS = (1..10) + listOf(12, 14, 16, 18, 20, 25, 30, 35, 40, 45, 50) + (60..200 step 10) + (220..1000 step 20)
        private val TIME_GEARS = listOf(10L, 20, 30, 40, 50, 60, 90).map { it * 1000 } +
            listOf(2L, 3, 4, 5, 6, 7, 8, 9, 10, 12, 15, 20, 25, 30, 40, 50, 60, 90, 120, 180, 240, 300, 360, 480, 600).map { it * 60_000 }
        /** 新估的和正写着的差到这么多倍才换。 */
        private const val STEP_CHANGE = 1.3
        private const val TIME_CHANGE = 1.4

        /** 超出最大一档以后,每隔这么多一档。 */
        private const val STEP_UNIT = 100.0
        private const val TIME_UNIT = 3_600_000.0

        /** 最接近 [x] 又大于 [above] 的那一档。 */
        private fun gear(gears: List<Double>, unit: Double, x: Double, above: Double): Double =
            gears.filter { it > above }.minWithOrNull(compareBy<Double> { abs(ln(it / max(x, 1e-9))) }.thenBy { it }) ?: ((floor(above / unit) + 1) * unit)

        private val STEPS = STEP_GEARS.map(Int::toDouble)
        private val TIMES = TIME_GEARS.map(Long::toDouble)

        /** 正写着 [shown](还没写过为 null),新估出 [steps] 步、[ms] 毫秒时该写什么:写着的还没被追上、也没差多少就不动。 */
        fun next(shown: EtaShown?, steps: Double, ms: Double, step: Int, elapsedMs: Long): EtaShown {
            fun apart(a: Double, b: Double) = max(a / b, b / a)
            if (shown != null && shown.steps > step && shown.ms > elapsedMs &&
                apart(steps, shown.steps.toDouble()) < STEP_CHANGE && apart(ms, shown.ms.toDouble()) < TIME_CHANGE) return shown
            return EtaShown(gear(STEPS, STEP_UNIT, steps, step.toDouble()).toInt(), gear(TIMES, TIME_UNIT, ms, elapsedMs.toDouble()).toLong())
        }

        /** 一步里就超过了写着的总时长:先往上顶一档(下一步会重新估)。没超过原样返回。 */
        fun keepAhead(ms: Long, elapsedMs: Long): Long = if (ms > elapsedMs) ms else gear(TIMES, TIME_UNIT, elapsedMs.toDouble(), elapsedMs.toDouble()).toLong()

        /** 前面几轮的 [steps] 步、[ms] 毫秒加进来以后仍取整到一档(往大取)。 */
        fun plus(shown: EtaShown, steps: Int, ms: Long): EtaShown = if (steps == 0 && ms == 0L) shown else EtaShown(
            (shown.steps + steps).toDouble().let { gear(STEPS, STEP_UNIT, it, it - 1) }.toInt(),
            (shown.ms + ms).toDouble().let { gear(TIMES, TIME_UNIT, it, it - 1) }.toLong())
    }
}
