package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.QuoteMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * 草稿里一个待发送的附件:内容地址、名字、大小、是不是照片。[local] 是系统分享进来时复制的私有副本
 * (相对 [ChatDraftStore] 的 `files/` 的路径);普通选来的附件为 null。
 */
data class DraftAttachment(val uri: String, val name: String, val size: Long, val photo: Boolean, val local: String? = null)

/** 一个对话还没发出去的输入:文字、引用、附件,以及最后改动的时间(历史记录按它排)。 */
data class SavedDraft(
    val text: String,
    val quote: QuoteMessage.Quote? = null,
    val attachments: List<DraftAttachment> = emptyList(),
    val updatedAt: Long = 0L,
) {
    val isEmpty: Boolean get() = text.isEmpty() && quote == null && attachments.isEmpty()
}

/**
 * 对话页输入草稿的落盘点(`files/chat_drafts/`):按对话编号各存一份,退到后台、进程被杀后重开都还在。
 * 元数据 `drafts.json` 先写临时文件再改名,读回核对后才算写成;写不成时旧文件原样不动。
 * 系统分享进来的文件先完整复制成 `files/<随机编号>/<文件名>` 的私有副本([stash]),外部授权失效后照样能看、能发;
 * 副本只在不再被任何草稿引用时(发送、去掉附件、删对话之后的那次写入)删除。
 */
class ChatDraftStore(private val dir: File) {
    private val metadata: File get() = File(dir, METADATA)
    private val files: File get() = File(dir, FILES)

    @Synchronized
    fun readAll(): Map<String, SavedDraft> = runCatching { parse(metadata.readText()) }.getOrDefault(emptyMap())

    /**
     * 整份换成 [drafts](空的不存)。先写临时文件、改名、读回核对;成功后删掉旧草稿引用而新草稿不再引用的私有副本。
     * 失败返回 false,旧文件和副本都不动。
     */
    @Synchronized
    fun write(drafts: Map<String, SavedDraft>): Boolean {
        val next = drafts.filter { (id, d) -> id.matches(ID) && !d.isEmpty }
        val old = readAll()
        if (next == old && (next.isNotEmpty() || !metadata.exists())) return true
        dir.mkdirs()
        if (next.isEmpty()) {
            if (metadata.exists() && !metadata.delete()) return false
        } else {
            val json = encode(next)
            val tmp = File(dir, "$METADATA.tmp")
            val written = runCatching {
                tmp.writeText(json)
                tmp.renameTo(metadata) && metadata.isFile && metadata.readText() == json
            }.getOrDefault(false)
            if (!written) {
                tmp.delete()
                return false
            }
        }
        val kept = locals(next)
        (locals(old) - kept).forEach(::deleteLocal)
        return true
    }

    /**
     * 把 [input] 完整复制成私有副本 `files/<随机编号>/<name>`,返回相对路径;名字不安全、超过 [maxBytes] 或复制失败返回 null,
     * 不留半个文件。先写 `.tmp` 再改名,进程中途被杀只会留下临时文件,下次 [cleanup] 删掉。
     * 还没挂到草稿上的副本也会被 [cleanup] 删掉,所以复制完要尽快 [write] 进草稿。
     */
    fun stash(name: String, input: InputStream, maxBytes: Long): String? {
        if (!safeName(name)) return null
        val folder = UUID.randomUUID().toString()
        val target = File(File(files, folder), name)
        val tmp = File(target.parentFile, "$name.tmp")
        val ok = runCatching {
            target.parentFile!!.mkdirs()
            input.use { src ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val r = src.read(buf)
                        if (r < 0) break
                        total += r
                        if (total > maxBytes) return@runCatching false
                        out.write(buf, 0, r)
                    }
                }
            }
            tmp.renameTo(target)
        }.getOrDefault(false)
        if (!ok) {
            tmp.delete()
            target.parentFile?.delete()
            return null
        }
        return "$folder/$name"
    }

    /** 还没挂到任何草稿上的私有副本(分享取消了、挂上前进程被杀)和写到一半的临时文件;启动时清一次。 */
    @Synchronized
    fun cleanup() {
        File(dir, "$METADATA.tmp").delete()
        val kept = locals(readAll()).map { it.substringBefore('/') }.toSet()
        files.listFiles()?.forEach { f -> if (f.name !in kept) f.deleteRecursively() }
    }

    /** 私有副本 [local] 对应的文件;路径不合规、跑出 `files/` 时为 null。 */
    fun localFile(local: String): File? {
        val folder = local.substringBefore('/', "")
        val name = local.substringAfter('/', "")
        if (!folder.matches(FOLDER) || !safeName(name)) return null
        val f = File(File(files, folder), name)
        return f.takeIf { runCatching { it.canonicalFile.parentFile?.parentFile == files.canonicalFile }.getOrDefault(false) }
    }

    private fun deleteLocal(local: String) {
        val f = localFile(local) ?: return
        f.delete()
        f.parentFile?.delete()
    }

    private fun locals(drafts: Map<String, SavedDraft>): Set<String> =
        drafts.values.flatMap { d -> d.attachments.mapNotNull { it.local } }.toSet()

    private fun encode(drafts: Map<String, SavedDraft>): String = buildJsonObject {
        put("version", 1)
        put("drafts", JsonArray(drafts.map { (id, d) ->
            buildJsonObject {
                put("conversation", id)
                put("text", d.text.take(MAX_TEXT_CHARS))
                put("at", d.updatedAt)
                d.quote?.let { q -> put("quote", buildJsonObject { put("from", q.from.name); put("text", q.text) }) }
                put("attachments", JsonArray(d.attachments.map { a ->
                    buildJsonObject {
                        put("uri", a.uri); put("name", a.name); put("size", a.size); put("photo", a.photo)
                        a.local?.let { put("local", it) }
                    }
                }))
            }
        }))
    }.toString()

    private fun parse(text: String): Map<String, SavedDraft> {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: return emptyMap()
        val entries = root["drafts"] as? JsonArray ?: return emptyMap()
        fun str(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        return entries.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = str(o, "conversation")?.takeIf { it.matches(ID) } ?: return@mapNotNull null
            val quote = (o["quote"] as? JsonObject)?.let { q ->
                val from = str(q, "from")?.let { f -> QuoteMessage.From.entries.firstOrNull { it.name == f } }
                val t = str(q, "text")
                if (from != null && t != null) QuoteMessage.Quote(from, t) else null
            }
            val attachments = (o["attachments"] as? JsonArray).orEmpty().mapNotNull { a ->
                val ao = a as? JsonObject ?: return@mapNotNull null
                val local = str(ao, "local")
                // 私有副本不在了(被清理、被删):这一项不再恢复,别的照旧
                if (local != null && localFile(local)?.isFile != true) return@mapNotNull null
                DraftAttachment(
                    str(ao, "uri") ?: return@mapNotNull null,
                    str(ao, "name") ?: return@mapNotNull null,
                    (ao["size"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    (ao["photo"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    local,
                )
            }
            val d = SavedDraft(str(o, "text").orEmpty(), quote, attachments, (o["at"] as? JsonPrimitive)?.longOrNull ?: 0L)
            if (d.isEmpty) null else id to d
        }.toMap()
    }

    companion object {
        private const val METADATA = "drafts.json"
        private const val FILES = "files"
        private const val MAX_TEXT_CHARS = 100_000
        private val ID = Regex("[A-Za-z0-9_-]{1,80}")
        private val FOLDER = Regex("[a-f0-9-]{36}")

        /** 私有副本的名字:不含路径分隔符、不是 `.`/`..`、不以 `.tmp` 结尾、不超过 255 字节。 */
        fun safeName(name: String): Boolean =
            name.isNotBlank() && '/' !in name && '\\' !in name && name != "." && name != ".." &&
                !name.endsWith(".tmp") && name.toByteArray().size <= 255 && name.none { it.code < 0x20 }
    }
}
