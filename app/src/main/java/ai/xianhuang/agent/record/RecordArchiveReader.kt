package ai.xianhuang.agent.record

import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * [device]:写这份快照的设备(型号),旧版本的快照没有为 null。
 * [spilled]:拉取大对话时没放进内存、先落在临时文件里的条目(名字 → 临时文件;只会是 [RecordArchiveReader.restorable] 的文件),
 * 恢复时按流写到本机,临时文件由下载它的一方删。
 */
internal data class RestoredArchive(
    val id: String, val title: String?, val conversation: String, val files: Map<String, ByteArray>,
    val meta: Map<String, String> = emptyMap(), val device: String? = null, val spilled: Map<String, java.io.File> = emptyMap(),
)

/** Bounded, validate-before-write parser shared by restore and JVM regression tests. */
internal object RecordArchiveReader {
    const val MAX_BYTES = ConversationArchive.MAX_BYTES
    const val MAX_ENTRIES = ConversationArchive.MAX_ENTRIES
    /** 单个条目解压上限(附件单文件上限 200 MiB,详细轨迹与运行记录单文件远小于此)。 */
    const val MAX_ENTRY_BYTES = 200L * 1024 * 1024
    private val idPattern = Regex("[A-Za-z0-9_-]{1,80}")

    fun read(
        input: InputStream,
        maxBytes: Long = MAX_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        maxEntryBytes: Long = MAX_ENTRY_BYTES,
    ): RestoredArchive {
        require(maxBytes >= 0 && maxEntries >= 0 && maxEntryBytes >= 0)
        var total = 0L
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            val buffer = ByteArray(ConversationArchive.STREAM_BUFFER_BYTES)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                require(!entry.isDirectory && safePath(name)) { "不安全的归档路径" }
                require(!entries.containsKey(name) && entries.size < maxEntries) { "归档条目重复或过多" }
                val output = ByteArrayOutputStream()
                var entrySize = 0L
                while (true) {
                    val n = zip.read(buffer); if (n < 0) break
                    if (n == 0) continue
                    entrySize += n
                    total += n
                    require(entrySize <= maxEntryBytes && total <= maxBytes) { "解压记录过大" }
                    output.write(buffer, 0, n)
                }
                entries[name] = output.toByteArray()
            }
        }
        return fromFiles(entries, maxBytes = maxBytes, maxEntries = maxEntries, maxEntryBytes = maxEntryBytes)
    }

    /** 增量同步(v2)按清单取回的文件:与 ZIP 里的条目同名同内容,校验规则一样。 */
    fun fromFiles(
        entries: Map<String, ByteArray>,
        maxBytes: Long = MAX_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        maxEntryBytes: Long = MAX_ENTRY_BYTES,
        spilled: Map<String, java.io.File> = emptyMap(),
    ): RestoredArchive {
        // 落在临时文件里的条目:只收恢复时会写的文件(正文、清单、元数据必须在内存里),名字同样要安全、不与内存里的重名
        for ((name, file) in spilled) {
            require(safePath(name) && restorable(name) && name !in entries) { "不安全的归档路径" }
            require(file.length() <= maxEntryBytes) { "解压记录过大" }
        }
        require(entries.size + spilled.size <= maxEntries) { "归档条目重复或过多" }
        require(entries.values.sumOf { it.size.toLong() } + spilled.values.sumOf { it.length() } <= maxBytes) { "解压记录过大" }
        var conversation: String? = null
        var id: String? = null
        var title: String? = null
        var device: String? = null
        val files = linkedMapOf<String, ByteArray>()
        val meta = linkedMapOf<String, String>()
        require(entries.size <= maxEntries) { "归档条目重复或过多" }
        require(entries.values.sumOf { it.size.toLong() } <= maxBytes) { "解压记录过大" }
        for ((name, data) in entries) {
            require(safePath(name)) { "不安全的归档路径" }
            require(data.size.toLong() <= maxEntryBytes) { "解压记录过大" }
            when (name) {
                "conversation.json" -> conversation = data.toString(Charsets.UTF_8)
                "manifest.json" -> {
                    val m = Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject
                    require(m["schema"]?.jsonPrimitive?.intOrNull == 1) { "不支持的归档版本" }
                    id = m["conversationId"]?.jsonPrimitive?.content
                    title = m["title"]?.jsonPrimitive?.content
                    device = (m["device"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(DEVICE_MAX)?.ifBlank { null }
                }
                // 旁文件种类以 ConversationStore.SIDECARS 为准(含 turn-topics),免得新加一种只备份不恢复
                else -> if (name.startsWith("meta/") && name.removePrefix("meta/") in ai.xianhuang.agent.chat.ConversationStore.SIDECARS)
                    meta[name.removePrefix("meta/")] = data.toString(Charsets.UTF_8)
                else if (restorable(name)) files[name] = data
            }
        }
        val target = requireNotNull(id) { "归档缺少对话编号" }
        require(idPattern.matches(target)) { "对话编号不合法" }
        val text = requireNotNull(conversation) { "归档缺少对话正文" }
        val turns = Json.parseToJsonElement(text) as? JsonArray
        require(!turns.isNullOrEmpty() && turns.all { item ->
            val turn = item as? JsonObject
            listOf("userText", "outcome", "status").all { field -> (turn?.get(field) as? JsonPrimitive)?.isString == true }
        }) { "对话正文损坏或为空" }
        return RestoredArchive(target, title, text, files, meta, device, spilled)
    }

    /** 快照里「此刻还在原设备上跑」的那一轮带这个字段,值是那台设备的型号(见 ConversationArchive.liveEntry)。 */
    const val LIVE_ON = "liveOn"
    /** 原设备在跑的那一轮写进快照的结局(旧版本只靠它认)。 */
    const val LIVE_OUTCOME = "任务仍在原设备执行；本记录不代表执行权转移。"
    /** 拉到本机后那一轮的结局说明:只是给模型上文和导出看的,界面按 [ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE] 另写。 */
    const val ELSEWHERE_OUTCOME = "这一轮在同一账号的另一台设备上运行，结果还没同步过来；本机没有执行它。"
    private const val DEVICE_MAX = 60

    /**
     * 别的设备同步上来的对话正文落到本机之前改写一遍:原设备上还没结局的轮(此刻在跑、或进行中没善后就备份了)
     * 改成 [ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE],记下那台设备([Turn.elsewhere]),去掉运行账本编号
     * (`runKey` 只在原设备的 runs-v3.json 里有意义,留着会被本机的善后、收尾当成自己的运行)。
     * 本机因此不会把它显示成「进行中」、当成在跑的任务、也不会续跑或重放;原设备之后同步上来最终结局时整轮被换掉。
     * 已有结局的轮原样保留。[device] 是快照里写的设备,没有时用每轮自己的 [LIVE_ON]。
     */
    fun localize(conversation: String, device: String?): String {
        val turns = Json.parseToJsonElement(conversation) as? JsonArray ?: return conversation
        return JsonArray(turns.map { e ->
            val o = e as? JsonObject ?: return@map e
            val status = (o["status"] as? JsonPrimitive)?.contentOrNull
            val outcome = (o["outcome"] as? JsonPrimitive)?.contentOrNull
            val liveOn = (o[LIVE_ON] as? JsonPrimitive)?.contentOrNull
            val unfinished = liveOn != null || status == ai.xianhuang.agent.core.agent.Conversation.RUNNING ||
                status == ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE || (status == "interrupted" && outcome == LIVE_OUTCOME)
            if (!unfinished) return@map JsonObject(o - LIVE_ON)
            val where = (liveOn ?: (o["elsewhere"] as? JsonPrimitive)?.contentOrNull ?: device).orEmpty().trim().take(DEVICE_MAX)
            buildJsonObject {
                o.forEach { (k, v) -> if (k !in setOf("status", "outcome", "runKey", LIVE_ON, "elsewhere")) put(k, v) }
                put("status", ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE)
                put("outcome", ELSEWHERE_OUTCOME)
                put("elsewhere", where)
            }
        }).toString()
    }

    internal fun safePath(name: String) =
        !name.startsWith('/') && name.split('/').none { it == ".." || it.isEmpty() } && '\\' !in name && '\u0000' !in name

    /** 恢复时会写到本机的文件(其余条目,如 OTLP 轨迹包、点数,只在导出里看)。 */
    fun restorable(name: String) = Regex("runs/[A-Za-z0-9_-]{1,80}/(?:run\\.json|events\\.jsonl|screens/[A-Za-z0-9_.-]+)").matches(name) ||
        Regex("native-traces/[A-Za-z0-9_-]{1,80}/(?:root\\.pb|(?:spans|requests|blocks|calls)/[A-Za-z0-9_.-]+)").matches(name) ||
        (name.startsWith("attachments/") && name.split('/').size == 2)

    /** 恢复需要读的文件(不管本机有没有):正文、清单、元数据。 */
    fun essential(name: String) = name == "conversation.json" || name == "manifest.json" || name.startsWith("meta/")
}
