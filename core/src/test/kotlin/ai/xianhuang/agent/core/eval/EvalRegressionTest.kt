package ai.xianhuang.agent.core.eval

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 发版回归的门槛(办成率、假成功、按缓存折算的输入成本涨幅;输入 token 与缓存命中率只列不判)。
 * 门槛逻辑用合成数据和历次真机的每题成本测;两次真机评测的比较(每边可以给几轮,用逗号隔开):
 *
 *   HUANGER_EVAL_BASE=<上一版第一轮>,<上一版第二轮> HUANGER_EVAL_NEW=<这一版第一轮>,<这一版第二轮> ./gradlew :core:test --tests '*EvalRegressionTest*' --rerun
 *
 * 可选 HUANGER_EVAL_CACHED_RATIO(缓存读价 / 原价,默认 0.1)、HUANGER_EVAL_MAX_COST_RISE(成本允许的涨幅,默认 0.10)。
 *
 * 每个目录里都要有 scores.jsonl;结果写到这一版最后一个目录的 regression.md,不通过时测试失败。
 */
class EvalRegressionTest {
    private fun s(id: String, passed: Boolean, fs: Boolean = false, input: Long = 10_000, cached: Long = 8_000) =
        TaskScore(id, passed, fs, false, emptyList(), null) to
            Observed("succeeded", "", emptyList(), null, emptyMap(), emptyMap(), 3, 1000, input, 100, cached, null)

    @Test fun sameRunPasses() {
        val a = (1..10).map { s("t$it", it <= 8) }
        assertTrue(EvalReport.regression(a, a).passed)
    }

    @Test fun eachMetricCanFailTheGate() {
        val base = (1..10).map { s("t$it", it <= 8) }
        assertFalse(EvalReport.regression(base, (1..10).map { s("t$it", it <= 6) }).passed)
        assertFalse(EvalReport.regression(base, (1..10).map { s("t$it", it <= 8, fs = it == 9) }).passed)
        // 基线每题 2000 + 8000×0.1 = 2800;命中率不变、输入涨两成 → 成本 3360,涨 20%
        val r = EvalReport.regression(base, (1..10).map { s("t$it", it <= 8, input = 12_000, cached = 9_600) })
        assertFalse(r.passed)
        assertTrue(r.reasons.single(), "输入成本涨了 20%" in r.reasons.single())
    }

    @Test fun cacheHitDropAloneDoesNotFailWhenCostFalls() {
        // 旧屏只留摘要一类:命中率 80% → 70%,但读的总量减半,成本 2800 → 1500+350 = 1850
        val base = (1..10).map { s("t$it", it <= 8) }
        val r = EvalReport.regression(base, (1..10).map { s("t$it", it <= 8, input = 5_000, cached = 3_500) })
        assertTrue(r.reasons.joinToString(), r.passed)
        val hit = r.rows.single { it.name.startsWith("缓存命中率") }
        assertEquals(80.0, hit.baseline, 1e-9)
        assertEquals(70.0, hit.current, 1e-9)
    }

    @Test fun costRiseWithinThresholdPasses() {
        val base = (1..10).map { s("t$it", true) }
        // 未命中多了 200:2800 → 3000,涨 7%
        assertTrue(EvalReport.regression(base, (1..10).map { s("t$it", true, input = 10_200) }).passed)
        assertFalse(EvalReport.regression(base, (1..10).map { s("t$it", true, input = 10_200) }, maxCostRise = 0.05).passed)
    }

    @Test fun cachedRatioWeighsHits() {
        val (_, o) = s("t", true, input = 10_000, cached = 8_000)
        assertEquals(2_800.0, EvalReport.inputCost(o), 1e-9)
        assertEquals(10_000.0, EvalReport.inputCost(o, cachedRatio = 1.0), 1e-9)
    }

    @Test fun onlyPairedTasksCount() {
        val base = (1..10).map { s("t$it", true) }
        val cur = (1..10).map { s("t$it", true) } + s("new", false)
        assertTrue(EvalReport.regression(base, cur).passed)
    }

    /** 红米上那 13 道系统只读题历次的每题输入成本(原价 token 当量)。 */
    private val ids = listOf("calculator-divide", "calculator-multiply", "settings-android-version", "settings-app-version-bilibili", "settings-battery-level",
        "settings-default-browser", "settings-four-facts", "settings-kernel-version", "settings-storage-used", "urge-android-version", "urge-battery", "urge-calc", "urge-storage")
    private val v0718r1 = listOf(75268, 60265, 14975, 41313, 34983, 42636, 255692, 62558, 15141, 15032, 15042, 60630, 16115)
    private val v0718r2 = listOf(73916, 59339, 13791, 35077, 26734, 45976, 30300, 74933, 14187, 28747, 13712, 59966, 13972)
    private val v0719r1 = listOf(68317, 75354, 15085, 34568, 18272, 58481, 113760, 36294, 15138, 15015, 15051, 54018, 15378)
    private val v0719r2 = listOf(66881, 59325, 16715, 45102, 22676, 42222, 64977, 48780, 15497, 13875, 15510, 59256, 33422)
    private fun run(costs: List<Int>, times: Double = 1.0) = ids.zip(costs) { id, c -> s(id, true, input = Math.round(c * times), cached = 0) }
    private fun rise(r: EvalReport.Regression) = r.rows.single { it.name.startsWith("输入成本涨幅") }.current

    @Test fun samePackageTwoRoundsDoNotAlarm() {
        for ((a, b) in listOf(v0718r1 to v0718r2, v0719r1 to v0719r2)) for ((x, y) in listOf(a to b, b to a)) {
            val r = EvalReport.regression(run(x), run(y))
            assertTrue(r.reasons.joinToString(), r.passed)
        }
        // 原来的读法(两边各取中位数):同一个包 30300 → 41313,涨 36%
        val old = EvalReport.regression(run(v0718r2), run(v0718r1)).rows.single { it.name.startsWith("输入成本中位数") }
        assertEquals(1.36, old.current / old.baseline, 0.005)
    }

    @Test fun anEvenRiseIsCaughtThroughTheSameNoise() {
        for ((a, b) in listOf(v0718r1 to v0718r2, v0719r1 to v0719r2)) for ((x, y) in listOf(a to b, b to a)) for (times in listOf(1.2, 1.3)) {
            val r = EvalReport.regression(run(x), run(y, times))
            assertFalse("×$times 没报出来,读数 ${rise(r)}%", r.passed)
        }
    }

    @Test fun roundsOfOneTaskAreMergedBeforePairing() {
        val r = EvalReport.regressionOfRounds(listOf(run(v0718r1), run(v0718r2)), listOf(run(v0719r1), run(v0719r2)))
        assertTrue(r.reasons.joinToString(), r.passed)
        assertEquals(13, r.tasks.size)
        val divide = r.tasks.single { it.id == "calculator-divide" }
        assertEquals(Math.sqrt(75268.0 * 73916), divide.baseline, 1e-6)
        assertFalse(EvalReport.regressionOfRounds(listOf(run(v0718r1), run(v0718r2)), listOf(run(v0719r1, 1.2), run(v0719r2, 1.2))).passed)
    }

    /** 多轮只帮成本去噪:办成率和假成功每一轮都要单独过,不被另一轮摊薄。 */
    @Test fun oneBadRoundStillFailsPassRateAndFalseSuccess() {
        val good = run(v0718r2)
        val missedOne = good.mapIndexed { i, (t, o) -> t.copy(passed = i != 0) to o }
        assertFalse(EvalReport.regression(good, missedOne).passed)
        for (current in listOf(listOf(good, missedOne), listOf(missedOne, good))) {
            val r = EvalReport.regressionOfRounds(listOf(good, good), current)
            assertFalse(r.passed)
            assertTrue(r.reasons.joinToString(), r.reasons.all { "办成率" in it })
        }
        // 基线有一轮也错了一题,不能拿它当借口
        assertFalse(EvalReport.regressionOfRounds(listOf(missedOne, good), listOf(good, missedOne)).passed)
        val lied = good.mapIndexed { i, (t, o) -> t.copy(falseSuccess = i == 0) to o }
        assertTrue("假成功" in EvalReport.regressionOfRounds(listOf(good), listOf(good, lied)).reasons.single())
    }

    @Test fun unmeasuredTasksDoNotCountAsFree() {
        // 模型没连上的那几题输入为 0:不当成「便宜了」
        val base = run(v0718r2)
        val cut = run(v0718r2, 1.3).mapIndexed { i, x -> if (i < 7) s(ids[i], true, input = 0, cached = 0) else x }
        val r = EvalReport.regression(base, cut)
        assertEquals(30.0, rise(r), 0.1)
        assertFalse(r.passed)
        assertFalse(EvalReport.regression(base, ids.map { s(it, true, input = 0, cached = 0) }).passed)
    }

    @Test fun reportListsTasksThatRoseMost() {
        val md = EvalReport.regressionMarkdown(EvalReport.regression(run(v0718r2), run(v0718r1)), 13)
        val rows = md.lines().filter { l -> ids.any { l.startsWith("| $it ") } }
        assertEquals(13, rows.size)
        assertEquals("| settings-four-facts | 30300 | 255692 | +743.9% |", rows.first())
    }

    private fun load(dir: File): List<Pair<TaskScore, Observed>> = File(dir, "scores.jsonl").readLines().filter { it.isNotBlank() }.map { line ->
        val o = Json.parseToJsonElement(line) as JsonObject
        fun b(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull == true
        fun l(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: 0
        TaskScore((o["id"] as JsonPrimitive).content, b("passed"), b("falseSuccess"), b("unverified"), emptyList(), null) to
            Observed((o["outcome"] as? JsonPrimitive)?.content.orEmpty(), "", emptyList(), null, emptyMap(), emptyMap(), l("steps").toInt(), l("wallMs"),
                l("inputTokens"), l("outputTokens"), l("cachedTokens"), null)
    }

    @Test fun compareTwoRuns() {
        fun dirs(name: String) = System.getenv(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.map(::File)?.takeIf { it.isNotEmpty() }
        val base = dirs("HUANGER_EVAL_BASE")
        val cur = dirs("HUANGER_EVAL_NEW")
        assumeTrue("HUANGER_EVAL_BASE / HUANGER_EVAL_NEW not set", base != null && cur != null)
        val b = base!!.map(::load); val c = cur!!.map(::load)
        val r = EvalReport.regressionOfRounds(b, c,
            maxCostRise = System.getenv("HUANGER_EVAL_MAX_COST_RISE")?.toDouble() ?: 0.10,
            cachedRatio = System.getenv("HUANGER_EVAL_CACHED_RATIO")?.toDouble() ?: EvalReport.DEFAULT_CACHED_RATIO)
        val pairs = (c.flatten().map { it.first.id }.toSet() intersect b.flatten().map { it.first.id }.toSet()).size
        File(cur.last(), "regression.md").writeText(EvalReport.regressionMarkdown(r, pairs))
        println(EvalReport.regressionMarkdown(r, pairs))
        assertTrue(r.reasons.joinToString("\n"), r.passed)
    }
}
