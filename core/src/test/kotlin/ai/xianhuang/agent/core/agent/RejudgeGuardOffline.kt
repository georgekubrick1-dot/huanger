package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 离线重判:拿运行记录里存着的看屏判分结论,用现在的代码兜底([RunJudge.guardVerdict])重算一遍。不调模型、不连手机。没设清单时跳过。
 *
 *   HUANGER_REJUDGE_LIST=/path/list.tsv HUANGER_REJUDGE_OUT=/path/out.tsv ./gradlew :core:test --tests '*RejudgeGuardOffline*' --rerun
 *
 * 清单每行:`键 \t events.jsonl 路径 \t 题注里的「办成」(可空)`。原话取记录里第一条 task_started。
 * 存着的结论是当时兜底之后的;当时兜底改过的(理由是兜底写的那几句)还原成模型原判:降级的原判都是办成,荣耀经期那条原判是办错。
 * 旧记录的模型回复里没有 answered / absence_ok,按没交出、不算处理(最严)。
 *
 * 输出每行:键、存着的结论、还原的模型原判、现在兜底后的结论(最严)、不管收尾情况时的结论、收尾类别、官网域名、不学的原因。
 * 只写结论和类别,不写回答原文。
 */
class RejudgeGuardOffline {
    private val guardDowngrades = listOf("末屏命中报错", "末屏命中登录墙", "助手自述未能给出结果", "只读任务出现改数据点击", "外部来源：")

    @Test fun rejudge() {
        val list = System.getenv("HUANGER_REJUDGE_LIST")?.let(::File)
        assumeTrue("HUANGER_REJUDGE_LIST not set", list != null && list.isFile)
        val out = File(System.getenv("HUANGER_REJUDGE_OUT") ?: (list!!.path + ".out"))
        val rows = mutableListOf("key\tstored\tmodel\tnew\tnew_no_end\tending\tofficial\tnot_learnable\tnew_reason")
        list!!.readLines().filter { it.isNotBlank() }.forEach { line ->
            val cols = line.split('\t')
            val key = cols[0]
            val file = File(cols.getOrElse(1) { "" })
            val rubric = cols.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
            if (!file.isFile) { rows += "$key\tmissing\t\t\t\t\t\t\t"; return@forEach }
            val events = file.readLines().mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }
            val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty()
            val stored = events.filterIsInstance<RunEvent.State>().lastOrNull { it.name == RunJudge.STATE }?.detail?.trim()
            val storedWire = stored?.substringBefore(' ')?.substringBefore(':')
            val storedReason = stored?.substringAfter(' ', "").orEmpty()
            val storedVerdict = RunJudge.Verdict.ofWire(storedWire)
            val model = when {
                storedVerdict == null -> null
                storedVerdict == RunJudge.Verdict.Uncertain && storedReason.startsWith("荣耀经期无截图") -> RunJudge.Verdict.Wrong
                guardDowngrades.any { storedReason.startsWith(it) } -> RunJudge.Verdict.Done
                else -> storedVerdict
            }
            val ending = RunJudge.endingOf(events)
            val official = RunJudge.officialSiteOf(events, goal)
            if (model == null) {
                rows += listOf(key, storedWire ?: "none", "", "", "", ending?.kind?.name ?: "", official ?: "", "", "").joinToString("\t")
                return@forEach
            }
            val strict = RunJudge.guardVerdict(RunJudge.Result(model, storedReason), events, goal, rubric)!!
            val noEnd = RunJudge.guardVerdict(RunJudge.Result(model, storedReason, answered = true, absenceOk = true), events, goal, rubric)!!
            val why = RunJudge.notLearnable(strict, events).orEmpty()
            val reasonClass = if (strict.verdict == model) "" else strict.reason.substringBefore('：').substringBefore('(').take(24)
            rows += listOf(key, storedWire ?: "none", model.wire, strict.verdict.wire, noEnd.verdict.wire, ending?.kind?.name ?: "",
                official ?: "", why, reasonClass).joinToString("\t")
        }
        out.writeText(rows.joinToString("\n") + "\n")
        println("rejudged ${rows.size - 1} runs -> $out")
    }
}
