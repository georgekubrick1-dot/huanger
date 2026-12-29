package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.RECORDED_TOOLS
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 离线重放压缩(0.7.3.20):拿运行记录里存着的调用和结果原文,在当时压缩的那几步按现在的代码再压一次,看摘要里留下了什么、
 * 整份请求涨了多少。不调模型、不连手机。没设清单时跳过。
 *
 *   HUANGER_COMPACT_LIST=/path/list.tsv HUANGER_COMPACT_OUT=/path/outdir ./gradlew :core:test --tests '*CompactionReplayOffline*' --rerun
 *
 * 清单每行:`键 \t events.jsonl 路径`。输出目录里每次压缩一份摘要原文 `<键>.<第几次>.txt`,和一张汇总表 `sizes.tsv`
 * (键、第几次、当时折了几步、这次折了几步、压缩前后的粗估 token、摘要粗估 token、「已读到的值」字数)。粗估不含系统提示词、工具定义和图;
 * 触发点和目标照闲晃官方模型的设置(HuangerAccount.COMPACT_*),固定开销按 [OVERHEAD] 算。
 */
class CompactionReplayOffline {
    @Test fun replay() {
        val list = System.getenv("HUANGER_COMPACT_LIST")?.let(::File)
        assumeTrue("HUANGER_COMPACT_LIST not set", list != null && list.isFile)
        val out = File(System.getenv("HUANGER_COMPACT_OUT") ?: (list!!.path + ".out")).apply { mkdirs() }
        val rows = mutableListOf("key\tn\trecorded_folded\tfolded\tbefore\tafter\tsummary\tvalues_chars")
        list!!.readLines().filter { it.isNotBlank() }.forEach { line ->
            val (key, path) = line.split('\t')
            val events = File(path).readLines().mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }
            val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty()
            val history = mutableListOf(Message(Role.User, listOf(Part.Text(goal)), Author.User))
            val compressor = ContextCompressor(RECORDED_TOOLS, keepRecent = KEEP_RECENT_STEPS, structured = true, diffScreens = true,
                triggerOverride = 128_000, targetOverride = 28_000, minTrigger = 64_000)
            var n = 0
            events.forEachIndexed { i, e ->
                when (e) {
                    is RunEvent.ModelReply -> {
                        val tool = e.tool ?: return@forEachIndexed
                        // 一次多步的结果记在各小步之后:取这一轮里同名的最后一条
                        val result = events.drop(i + 1).takeWhile { it !is RunEvent.ModelReply }.filterIsInstance<RunEvent.ToolResult>()
                            .lastOrNull { it.tool == tool } ?: return@forEachIndexed
                        val id = "r$i"
                        history += Message(Role.Assistant, listOfNotNull(e.text.takeIf { it.isNotBlank() }?.let { Part.Text(it) }, Part.ToolCall(id, tool, e.argsJson ?: "{}")), Author.Huanger)
                        history += Message(Role.Tool, listOf(Part.ToolResult(id, result.resultJson.orEmpty(), isError = false)), Author.Huanger)
                    }
                    is RunEvent.Compressed -> {
                        n++
                        val before = TokenEstimate.of(compressor.current(history, 128_000))
                        val c = compressor.compress(history, 128_000, currentTokens = 1_000_000, fixedOverhead = OVERHEAD)
                        val summary = c.messages.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.lastOrNull { ContextCompressor.HEADER in it }.orEmpty()
                        val kept = AgentLoop.foldedEvidence(c.messages)
                        File(out, "$key.$n.txt").writeText(summary)
                        rows += listOf(key, n, e.foldedSteps, c.foldedSteps, before, c.estimate, TokenEstimate.of(listOf(Message(Role.User, listOf(Part.Text(summary)), Author.User))), kept.length).joinToString("\t")
                    }
                    else -> Unit
                }
            }
        }
        File(out, "sizes.tsv").writeText(rows.joinToString("\n") + "\n")
        println("replayed ${rows.size - 1} compactions -> $out")
    }

    private companion object { const val OVERHEAD = 20_000 }
}
