package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunPhase
import ai.xianhuang.agent.core.run.RunStore
import ai.xianhuang.agent.core.run.StoredRun
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import android.util.Log

/** App 私有目录里的运行账本；每次转阶段后原子替换，异常重启不会把半份 JSON 当成记录。 */
class FileRunStateStore(
    private val file: File,
    /** 终态记录最多保留的条数；未结束的记录一律保留。 */
    private val maxEnded: Int = LEDGER_MAX_ENDED,
) : RunStore {
    private val records = linkedMapOf<RunId, StoredRun>()

    init {
        require(maxEnded >= 0) { "maxEnded must not be negative" }
        if (file.isFile) runCatching {
            Json.parseToJsonElement(file.readText()).jsonArray.forEach { item ->
                val o = item.jsonObject
                val id = RunId(o.getValue("id").jsonPrimitive.content)
                records[id] = StoredRun(
                    id, o.getValue("threadId").jsonPrimitive.content, o.getValue("goal").jsonPrimitive.content,
                    phase(o.getValue("phase").jsonPrimitive.content),
                    o["reply"]?.jsonPrimitive?.contentOrNull, o["deliveryId"]?.jsonPrimitive?.contentOrNull,
                    o["roundInProgress"]?.jsonPrimitive?.content == "true",
                    o["triggerWindowKey"]?.jsonPrimitive?.contentOrNull,
                    o["runSucceeded"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull(),
                    o["recordId"]?.jsonPrimitive?.contentOrNull,
                    // 旧格式没有代次:按 0 读,和从没删过的对话一致
                    o["epoch"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                )
            }
        }.onFailure {
            Log.e("HuangerRunStore", "run store could not be read; preserving damaged file", it)
            file.keepCorruptCopy()
            records.clear()
        }
    }

    @Synchronized override fun save(record: StoredRun) {
        // 先写盘再改内存(和送达账本一样):写失败时内存仍和盘上一致(移植 Mika b33ab3d82)
        val next = LinkedHashMap(records).apply { put(record.id, record) }
        // 未结束的记录不能丢；终态只留最近的，账本才不会随使用无限增长
        val retained = retainRecent(next, maxEnded, listOf(record.id)) { it.phase.isTerminal() }
        file.parentFile?.mkdirs()
        val json = JsonArray(retained.values.map { r -> buildJsonObject {
            put("id", r.id.value); put("threadId", r.threadId); put("goal", r.goal)
            put("phase", code(r.phase)); put("reply", r.reply)
            put("deliveryId", r.deliveryId)
            put("roundInProgress", r.roundInProgress)
            put("triggerWindowKey", r.triggerWindowKey)
            put("runSucceeded", r.runSucceeded)
            put("recordId", r.recordId)
            put("epoch", r.epoch)
        } }).toString()
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { out -> out.write(json.toByteArray(Charsets.UTF_8)); out.fd.sync() }
        check(temp.renameTo(file)) { "run store rename failed" }
        // 盘上已经是裁剪后的账本，内存跟着换，get/all 才不会拿到盘上没有的记录
        records.clear()
        records.putAll(retained)
    }

    @Synchronized override fun get(id: RunId): StoredRun? = records[id]
    @Synchronized override fun all(): List<StoredRun> = records.values.toList()

    private fun code(phase: RunPhase): String = when (phase) {
        RunPhase.Queued -> "queued"
        RunPhase.Preparing -> "preparing"
        RunPhase.Running -> "running"
        is RunPhase.WaitingUser -> "waiting_user"
        is RunPhase.Parked -> "parked"
        is RunPhase.Paused -> "paused"
        RunPhase.Finishing -> "finishing"
        RunPhase.Aftercare -> "aftercare"
        RunPhase.Ended -> "ended"
        RunPhase.Interrupted -> "interrupted"
    }

    private fun phase(code: String): RunPhase = when (code) {
        "queued" -> RunPhase.Queued
        "preparing" -> RunPhase.Preparing
        "running" -> RunPhase.Running
        "waiting_user" -> RunPhase.WaitingUser()
        "parked" -> RunPhase.Parked("")
        "paused" -> RunPhase.Paused("")
        "finishing" -> RunPhase.Finishing
        "aftercare" -> RunPhase.Aftercare
        "ended" -> RunPhase.Ended
        else -> RunPhase.Interrupted
    }
}

private fun RunPhase.isTerminal(): Boolean = this == RunPhase.Ended || this == RunPhase.Interrupted
