package ai.xianhuang.agent.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File

/**
 * 任务摘要的墓碑文件(id → 删除时刻,ADR 0048):用户删掉的摘要记在这里,云端同步合并时别的设备才不会把它并回来。
 *
 * 只有一把自己的锁,拿着它时不调任何外面的东西(只读写这一个文件),所以它在锁的顺序里永远排最后:
 * 删除回调(调用方已拿着 `MemoryRuntime` 的锁和摘要库的锁)和同步(调用方拿着 `CloudSync` 的锁)都可以放心调进来。
 * 以前它用的是 `CloudSync` 对象的锁,和同步互相等,进程整个卡死。
 */
internal class TaskTombs(private val file: File) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    /** 读不出(没有、坏了)按空表算。 */
    fun read(): Map<String, Long> = synchronized(lock) { load() }

    /** 记下这些 id 在 [at] 被删。 */
    fun add(ids: List<String>, at: Long) {
        if (ids.isEmpty()) return
        synchronized(lock) { save(load() + ids.associateWith { at }) }
    }

    /**
     * 读、算、写一次做完:[merge] 拿到当前墓碑,返回(要存的墓碑, 给调用方的结果)。
     * [merge] 里不要去拿别的锁(摘要库的写入放在外面做)。
     */
    fun <T> update(merge: (Map<String, Long>) -> Pair<Map<String, Long>, T>): T = synchronized(lock) {
        val (next, out) = merge(load())
        save(next)
        out
    }

    private fun load(): Map<String, Long> = runCatching {
        json.parseToJsonElement(file.readText()).jsonObject.mapValues { it.value.jsonPrimitive.long }
    }.getOrDefault(emptyMap())

    private fun save(t: Map<String, Long>) {
        file.parentFile?.mkdirs()
        file.writeText(JsonObject(t.mapValues { JsonPrimitive(it.value) }).toString())
    }
}
