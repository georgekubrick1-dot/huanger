package ai.xianhuang.agent.account

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * 增量同步的本机账本,按账号、按对话各一个文件(目录由调用方给,在 App 私有 files 下):
 * - `<对话>.hash`:路径 → (大小, 修改时间, 块哈希) 的缓存,只给新增或变化的文件重算;
 * - `<对话>.synced`:上次成功提交的清单与 revision([SyncedState]),和它一样就不发请求。
 * 写入先写临时文件再改名;读坏了当作没有(重算一次哈希、和服务端对一次)。
 */
internal class RecordSyncStore(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val cacheSerializer = MapSerializer(String.serializer(), CachedHash.serializer())

    private fun dir(account: String) = File(root, key(account))
    private fun file(account: String, conversation: String, ext: String) = File(dir(account), "${key(conversation)}.$ext")

    fun cache(account: String, conversation: String): Map<String, CachedHash> =
        read(file(account, conversation, "hash"))?.let { runCatching { json.decodeFromString(cacheSerializer, it) }.getOrNull() }.orEmpty()

    fun saveCache(account: String, conversation: String, cache: Map<String, CachedHash>) =
        write(file(account, conversation, "hash"), json.encodeToString(cacheSerializer, cache))

    fun synced(account: String, conversation: String): SyncedState? =
        read(file(account, conversation, "synced"))?.let { runCatching { json.decodeFromString(SyncedState.serializer(), it) }.getOrNull() }

    fun saveSynced(account: String, conversation: String, state: SyncedState) =
        write(file(account, conversation, "synced"), json.encodeToString(SyncedState.serializer(), state))

    /** 云端副本被删了或重开同步:忘掉提交记录(哈希缓存留着,省得重算)。 */
    fun forgetSynced(account: String, conversation: String? = null) {
        if (conversation != null) file(account, conversation, "synced").delete()
        else dir(account).listFiles { f -> f.name.endsWith(".synced") }?.forEach { it.delete() }
    }

    fun forget(account: String, conversation: String) {
        file(account, conversation, "hash").delete(); file(account, conversation, "synced").delete()
    }

    private fun read(f: File): String? = runCatching { f.takeIf { it.isFile }?.readText() }.getOrNull()
    private fun write(f: File, text: String) {
        f.parentFile!!.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "无法保存同步记录" } }
    }

    /** 文件名用编号的 SHA-256 前 32 位,账号或对话编号里有什么字符都安全。 */
    private fun key(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
}

/** 拉取别的设备的副本:下载失败也记下这个版本,按退避重试,不再每次都重下。 */
@Serializable
internal data class PullFailure(val version: String, val failures: Int, val retryAt: Long)
