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
 * 发版回归的门槛(办成率、假成功、按缓存折算的输入成本中位数;输入 token 与缓存命中率只列不判)。
 * 门槛逻辑用合成数据测;两次真机评测的比较:
 *
 *   HUANGER_EVAL_BASE=<上一版运行目录> HUANGER_EVAL_NEW=<这一版运行目录> ./gradlew :core:test --tests '*EvalRegressionTest*' --rerun
 *
 * 可选 HUANGER_EVAL_CACHED_RATIO(缓存读价 / 原价,默认 0.1)、HUANGER_EVAL_MAX_COST_RISE(成本中位数允许的涨幅,默认 0.10)。
 *
 * 两个目录里都要有 scores.jsonl;结果写到 <这一版>/regression.md,不通过时测试失败。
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
        assertTrue(r.reasons.single(), "输入成本中位数" in r.reasons.single())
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

    private fun load(dir: File): List<Pair<TaskScore, Observed>> = File(dir, "scores.jsonl").readLines().filter { it.isNotBlank() }.map { line ->
        val o = Json.parseToJsonElement(line) as JsonObject
        fun b(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull == true
        fun l(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: 0
        TaskScore((o["id"] as JsonPrimitive).content, b("passed"), b("falseSuccess"), b("unverified"), emptyList(), null) to
            Observed((o["outcome"] as? JsonPrimitive)?.content.orEmpty(), "", emptyList(), null, emptyMap(), emptyMap(), l("steps").toInt(), l("wallMs"),
                l("inputTokens"), l("outputTokens"), l("cachedTokens"), null)
    }

    @Test fun compareTwoRuns() {
        val base = System.getenv("HUANGER_EVAL_BASE")?.let(::File)
        val cur = System.getenv("HUANGER_EVAL_NEW")?.let(::File)
        assumeTrue("HUANGER_EVAL_BASE / HUANGER_EVAL_NEW not set", base != null && cur != null)
        val b = load(base!!); val c = load(cur!!)
        val r = EvalReport.regression(b, c,
            maxCostRise = System.getenv("HUANGER_EVAL_MAX_COST_RISE")?.toDouble() ?: 0.10,
            cachedRatio = System.getenv("HUANGER_EVAL_CACHED_RATIO")?.toDouble() ?: EvalReport.DEFAULT_CACHED_RATIO)
        val pairs = c.count { x -> b.any { it.first.id == x.first.id } }
        File(cur, "regression.md").writeText(EvalReport.regressionMarkdown(r, pairs))
        println(EvalReport.regressionMarkdown(r, pairs))
        assertTrue(r.reasons.joinToString("\n"), r.passed)
    }
}
