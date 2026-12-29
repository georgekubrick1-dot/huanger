package ai.xianhuang.agent.task

import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 后台屏的一段占用:任务 [goal](只留一行、截短)在屏上用 [app](显示名)从 [start] 到 [end](毫秒)。
 * 不记屏号:屏号每次重建都会变,对用户没有意义。
 */
@Serializable
data class ScreenUse(val app: String, val goal: String, val conversationId: String, val start: Long, val end: Long)

/**
 * 「后台屏」页的占用记录,只存本机(`files/screen-log-v1.json`),最近的在前,最多 [limit] 条。
 * 删对话时连带删掉它的那几条([forget]);读坏了就从空的开始(坏文件挪到一边)。
 */
class ScreenLog(private val file: File, private val limit: Int = LIMIT) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<ScreenUse>> = _entries.asStateFlow()

    @Synchronized fun add(use: ScreenUse) {
        _entries.value = (listOf(use) + _entries.value).sortedByDescending { it.end }.take(limit)
        persist()
    }

    @Synchronized fun forget(conversationId: String) {
        val kept = _entries.value.filter { it.conversationId != conversationId }
        if (kept.size == _entries.value.size) return
        _entries.value = kept
        persist()
    }

    private fun load(): List<ScreenUse> {
        if (!file.isFile) return emptyList()
        return runCatching { json.decodeFromString<List<ScreenUse>>(file.readText()) }
            .getOrElse { file.renameTo(File(file.parentFile, file.name + ".corrupt")); emptyList() }
            .sortedByDescending { it.end }.take(limit)
    }

    private fun persist() {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(temp).use { out -> out.write(json.encodeToString(_entries.value).toByteArray()); out.fd.sync() }
            check(temp.renameTo(file)) { "screen log rename failed" }
        }
    }

    companion object {
        const val LIMIT = 50
        /** 记录里的任务只留一行,最长这么多字。 */
        const val GOAL_MAX = 60

        fun goalLine(goal: String): String = goal.replace(Regex("\\s+"), " ").trim().let {
            if (it.length <= GOAL_MAX) it else it.take(GOAL_MAX - 1) + "…"
        }
    }
}

/**
 * 一个任务在它那块屏上用过哪些 App:换了 App 就把上一段交给 [sink],屏放掉时([close])交出最后一段。
 * 同一个 App 连着出现只算一段;不到 [minMs] 的一闪而过(打开就被换掉)不记。
 */
class ScreenUseTracker(
    goal: String,
    private val conversationId: String,
    private val minMs: Long = 1_000,
    private val sink: (ScreenUse) -> Unit,
) {
    private val goal = ScreenLog.goalLine(goal)
    private var current: Pair<String, Long>? = null

    @Synchronized fun using(app: String, at: Long) {
        if (current?.first == app) return
        close(at)
        current = app to at
    }

    @Synchronized fun close(at: Long) {
        val (app, start) = current ?: return
        current = null
        if (at - start >= minMs) sink(ScreenUse(app, goal, conversationId, start, at))
    }
}
