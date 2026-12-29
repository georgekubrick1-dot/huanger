package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.remote.RemoteTask
import ai.xianhuang.agent.core.remote.RunExportLookup
import ai.xianhuang.agent.core.remote.RunExportRecord
import ai.xianhuang.agent.core.remote.RunExportSource
import ai.xianhuang.agent.core.remote.RunRecordExport
import ai.xianhuang.agent.record.RunStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/** 电脑任务编号和它的运行记录怎么对上。只认 [RemoteTaskHub] 里登记过的任务。 */
interface RemoteRunIndex {
    fun task(id: String): RemoteTask?
    /** 运行记录编号;还没开记录时为 null。进行中的任务也会从还活着的那次运行上取。 */
    fun rememberedRunId(taskId: String): String?
    /** 这条运行记录属于哪个电脑任务;没有对应(手机上发起的、对话已删)为 null。 */
    fun taskForRun(runId: String): RemoteTask?
}

/**
 * 给电脑连接(任务 API 的 export、MCP 的 huanger_task_trace)的运行记录出口:按任务编号或运行记录编号读 [RunStore]
 * 里已经落盘的 run.json 和 events.jsonl。手机上发起的运行不导出;不读截图文件。脱敏在 [RunRecordExport.of] 里做。
 */
class RemoteRunExport(
    private val index: RemoteRunIndex,
    private val store: () -> RunStore,
) : RunExportSource {
    override fun load(id: String): RunExportLookup {
        val clean = id.trim()
        if (clean.isEmpty()) return RunExportLookup.Missing
        index.task(clean)?.let { return forTask(it) }
        if (!RunRecordExport.RUN_ID.matches(clean)) return RunExportLookup.Missing
        // 运行记录编号只在能对回电脑任务时才导出:origin 只是运行元数据,不是归属
        val known = index.taskForRun(clean) ?: return RunExportLookup.Missing
        val runs = store()
        val summary = runs.summary(clean) ?: return RunExportLookup.Gone(known.id, clean)
        return RunExportLookup.Found(RunExportRecord(known.id, known.conversation, clean, summary, runs.events(clean)))
    }

    private fun forTask(task: RemoteTask): RunExportLookup {
        val runId = index.rememberedRunId(task.id)
            ?: return RunExportLookup.Found(RunExportRecord(task.id, task.conversation, null, null, emptyList()))
        val runs = store()
        val summary = runs.summary(runId) ?: return RunExportLookup.Gone(task.id, runId)
        return RunExportLookup.Found(RunExportRecord(task.id, task.conversation, runId, summary, runs.events(runId)))
    }
}

/**
 * 电脑任务编号 → 运行记录编号,单独存一个小文件(`remote-task-runs.json`),不改收件库的表结构
 * (上游的收件库 v2 迁移一次加了附件、归属等好几列,这里先不跟,免得以后移植时版本号对不上)。
 * 只留最近 [keep] 条;写盘失败不影响任务,查询时还会从活着的运行上补。
 */
internal class RemoteRunIds(private val file: File, private val keep: Int = RemoteTaskReceipts.KEEP) {
    private val map: LinkedHashMap<String, String> by lazy { load() }

    @Synchronized fun put(taskId: String, runId: String) {
        if (!RunRecordExport.RUN_ID.matches(runId) || map[taskId] == runId) return
        map.remove(taskId); map[taskId] = runId
        while (map.size > keep) map.remove(map.keys.first())
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(JsonObject(map.mapValues { JsonPrimitive(it.value) }).toString())
            if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
        }
    }

    @Synchronized fun runOf(taskId: String): String? = map[taskId]
    @Synchronized fun taskOf(runId: String): String? = map.entries.lastOrNull { it.value == runId }?.key

    private fun load(): LinkedHashMap<String, String> = runCatching {
        val o = Json.parseToJsonElement(file.readText()) as JsonObject
        LinkedHashMap(o.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap())
    }.getOrElse { LinkedHashMap() }
}
