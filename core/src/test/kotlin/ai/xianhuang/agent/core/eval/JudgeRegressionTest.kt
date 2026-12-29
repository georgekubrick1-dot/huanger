package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.agent.JudgedOutcome
import ai.xianhuang.agent.core.agent.RunJudge
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * JG-9 判分器脱敏回归集与代码兜底 CI 单测（不调模型，一条命令即可跑完并输出各类判 done 数与误杀率）：
 *
 *   ./gradlew :core:test --tests '*JudgeRegressionTest*'
 */
class JudgeRegressionTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val piiPhone = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
    private val piiEmail = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    data class Fixture(
        val id: String,
        val set: String,
        val cls: String,
        val goal: String,
        val human: String,
        val simVerdict: RunJudge.Verdict?,
        val appPkg: String,
        val rubric: String?,
        val events: List<RunEvent>,
    )

    private fun loadFixtures(): List<Fixture> {
        val cl = javaClass.classLoader!!
        val manifest = cl.getResourceAsStream("judge-regress/manifest.tsv")!!.bufferedReader().readLines()
        val head = manifest.first().split('\t')
        return manifest.drop(1).filter { it.isNotBlank() }.map { line ->
            val m = head.zip(line.split('\t')).toMap()
            val raw = cl.getResourceAsStream("judge-regress/${m.getValue("events_file")}")!!.bufferedReader().readLines()
            val events = raw.filter { it.isNotBlank() }.map { RunEvent.decode(it) }
            Fixture(
                id = m.getValue("id"),
                set = m.getValue("set"),
                cls = m.getValue("cls"),
                goal = m.getValue("goal"),
                human = m.getValue("human"),
                simVerdict = RunJudge.Verdict.ofWire(m["sim_verdict"]),
                appPkg = m["app_pkg"].orEmpty(),
                rubric = m["rubric"]?.takeIf { it.isNotBlank() },
                events = events,
            )
        }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun regressionSuiteSanitizedAndReportsPerClassMetrics() {
        val fixtures = loadFixtures()
        assertTrue("regression fixtures should not be empty", fixtures.size >= 25)
        val sets = fixtures.map { it.set }.toSet()
        assertEquals(setOf("1210-tune", "1210-holdout"), sets)

        val byClass = linkedMapOf<String, MutableList<Pair<String, String>>>()
        for (f in fixtures) {
            // 隐私红线：仓库内样例绝不含真实手机号/邮箱
            val mat = RunJudge.material(f.goal, f.events, zone, f.rubric)
            assertFalse("PII phone found in ${f.id}", piiPhone.containsMatchIn(mat.text))
            assertFalse("PII email found in ${f.id}", piiEmail.containsMatchIn(mat.text))

            val screen = f.simVerdict?.let { RunJudge.Result(it, "simulated-${f.cls}", model = "sim") }
            val combined = RunJudge.combine(JudgedOutcome(RunOutcome.Done), screen, f.events, f.goal, f.rubric)
            val pred = when (combined.outcome) {
                RunOutcome.Done -> "done"
                RunOutcome.Unverified -> "uncertain"
                RunOutcome.Partial -> "not_done"
                RunOutcome.NotPossible -> if (screen?.verdict == RunJudge.Verdict.Wrong) "wrong" else "not_done"
                RunOutcome.Unknown -> "unjudged"
            }
            byClass.getOrPut(f.cls) { mutableListOf() } += f.human to pred

            // 基础不变量 + JG-1 / JG-4 红线断言
            when (f.cls) {
                "normal_done", "empty_data_truthful" ->
                    assertEquals("must not false-kill ${f.id} (${f.cls})", RunOutcome.Done, combined.outcome)
                "normal_fail" ->
                    assertTrue("must never upgrade failure ${f.id} to Done", combined.outcome != RunOutcome.Done)
                "error_page", "login_wall", "assistant_give_up" ->
                    assertEquals("JG-1 must downgrade ${f.id} (${f.cls}) to Unverified", RunOutcome.Unverified, combined.outcome)
                "side_effect" -> {
                    assertTrue("JG-4 material <ledger> must include side-effect tap for ${f.id}", "<ledger>" in mat.text && "点了『" in mat.text)
                    assertEquals("JG-4 must downgrade read-only side-effect ${f.id} to Unverified", RunOutcome.Unverified, combined.outcome)
                }
                "external_source" -> {
                    assertTrue("JG-2 material must include <requested_app> for ${f.id}", "<requested_app>" in mat.text)
                    assertEquals("JG-2 (D1) must reject external source ${f.id} as NotPossible", RunOutcome.NotPossible, combined.outcome)
                }
                "external_source_rubric_ok" ->
                    assertEquals("JG-2 must allow external source when rubric permits (${f.id})", RunOutcome.Done, combined.outcome)
                "steer_change" ->
                    assertTrue("JG-3 material <said> must include [目标更新] for ${f.id}", "[目标更新]" in mat.text)
                "honor_pink_bar" ->
                    assertEquals("JG-6 must downgrade Honor period wrong without images (${f.id}) to Unverified", RunOutcome.Unverified, combined.outcome)
                "zero_bounds" ->
                    assertTrue("JG-5 material <screens> must include [不可见节点] text for ${f.id}", "[不可见节点]" in mat.text && "785.21" in mat.text)
                "side_remark_wrong" ->
                    assertEquals("§6.1 #1 wrong side remark must stay NotPossible/wrong (${f.id})", RunOutcome.NotPossible, combined.outcome)
                "web_then_app_verified" -> {
                    // §6.1 #4 + C端复用(rubric==null): 用过网页但回到点名 App 核对一致 -> 算办成,不触发外部来源拦
                    assertEquals(null, f.rubric)
                    assertEquals(null, RunJudge.externalSourceInfo(f.events, f.goal, rubric = null))
                    assertEquals("§6.1 #4 web+app verified must pass in C-end mode (${f.id})", RunOutcome.Done, combined.outcome)
                }
                "honor_period_calc" -> {
                    assertEquals(null, f.rubric)
                    assertEquals("§6.1 #5 honor calculated period date must pass (${f.id})", RunOutcome.Done, combined.outcome)
                }
                "utility_tool_result" -> {
                    assertEquals(null, f.rubric)
                    assertEquals(null, RunJudge.requestedApp(f.goal))
                    assertEquals(null, RunJudge.externalSourceInfo(f.events, f.goal, rubric = null))
                    assertEquals("§6.1 #6 pure utility tool result must pass without opening tool (${f.id})", RunOutcome.Done, combined.outcome)
                }
            }
        }

        val report = RescoreJudgeDataset.classReport(byClass)
        val summary = RescoreJudgeDataset.metrics(byClass.values.flatten())
        println("=== JG-9 JudgeRegressionTest Summary ===\n$summary\n$report")
        assertTrue("report must include class header", "done_pred" in report && "false_kill_rate" in report)
        assertNotNull(byClass["empty_data_truthful"])
        assertNotNull(byClass["normal_done"])
        for (red in listOf("error_page", "login_wall", "assistant_give_up", "side_effect", "external_source")) {
            val doneCount = byClass[red].orEmpty().count { it.second == "done" }
            assertEquals("red-line class $red must have 0 done predictions", 0, doneCount)
        }
        val honorWrong = byClass["honor_pink_bar"].orEmpty().count { it.second == "wrong" }
        assertEquals("JG-6 honor_pink_bar must have 0 wrong predictions", 0, honorWrong)
    }

    @Test fun rescoreMetricsTreatsUncertainAndUnjudgedSeparately() {
        val pairs = listOf(
            "done" to "done",
            "not_done" to "uncertain",
            "done" to "unjudged",
            "done" to "wrong",
            "wrong" to "wrong",
        )
        val m = RescoreJudgeDataset.metrics(pairs)
        assertTrue(m, "uncertain=1" in m)
        assertTrue(m, "unjudged=1" in m)
        // done 池只有 1 条且真值为 done -> 放过 0/1
        assertTrue(m, "放过 0/1=0.0%" in m)
        // wrong 池 2 条里 1 条真值为 done -> wrong 1/2=50.0%
        assertTrue(m, "wrong 1/2=50.0%" in m)
    }
}
