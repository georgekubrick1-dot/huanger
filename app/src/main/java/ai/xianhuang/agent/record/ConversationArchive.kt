package ai.xianhuang.agent.record

import ai.xianhuang.agent.HuangerApp
import kotlinx.serialization.json.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 来源指纹的短哈希(只作缓存键)。 */
internal object RecordChunksKey {
    fun of(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Read-only snapshot. Never contains account preferences, authentication stores or execution state. */
class ConversationArchive(private val app: HuangerApp) {

    fun conversationFor(runId: String): String? = app.taskState.runs.value.firstOrNull { it.runId.value == runId }?.conversationId
        ?: app.conversations.list().firstOrNull { c ->
            app.conversations.turns(c.id, includeRunning = true).any { it.runId == runId || it.runId?.let { r -> RunRecordLink.recordId(r, app.runStore) } == runId || runId in it.stageRuns }
        }?.id

    fun save(
        id: String,
        output: OutputStream,
        points: List<Pair<Long, Double>>? = null,
        maxBytes: Long = MAX_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        maskCalled: Boolean = false,
    ) {
        val files = sources(id, points, capturedAt = System.currentTimeMillis()).let { all -> if (maskCalled) maskCalled(all) else all }
        writeArchive(files, output, maxBytes = maxBytes, maxEntries = maxEntries, tempDir = app.cacheDir)
    }

    /** 给开发者的副本:晃儿代打电话的号码是别人的,中间几位遮住(见 [CalledNumbers])。用户自己导出、备份的不遮。 */
    private fun maskCalled(files: List<RecordSource>): List<RecordSource> {
        val events = files.filter { it.path.startsWith("runs/") && it.path.endsWith("/events.jsonl") }
        val numbers = CalledNumbers.of(events.map { File(app.filesDir, it.path) })
        return files.map(numbers::mask)
    }

    /** 流式写出到目标文件,一旦中途超限或异常立即关闭并删除不完整文件。 */
    fun saveToFile(
        id: String,
        dest: File,
        points: List<Pair<Long, Double>>? = null,
        maxBytes: Long = MAX_BYTES,
        maxEntries: Int = MAX_ENTRIES,
    ) {
        val files = sources(id, points, capturedAt = System.currentTimeMillis())
        writeArchiveToFile(files, dest, maxBytes = maxBytes, maxEntries = maxEntries, tempDir = app.cacheDir)
    }

    /**
     * 这个对话归档里的全部文件,顺序与路径同 [save] 打出的 ZIP:整份导出和云端增量同步(v2)用同一集合,恢复时路径一致。
     * [points] 为 null 且 [includePoints] 为真时 `points.json` 记成不可用;增量同步先不带点数比对,有变化再补上。
     * [capturedAt] 为 null 时清单里不写快照时刻(增量同步要求内容没变时字节不变)。
     */
    fun sources(id: String, points: List<Pair<Long, Double>>? = null, capturedAt: Long? = null, includePoints: Boolean = true): List<RecordSource> {
        val live = app.taskState.run(id)
        val persisted = app.conversations.rawJson(id)
        val stored = persisted?.first?.let { Json.parseToJsonElement(it).jsonArray }.orEmpty()
        val turns = stored.map { e -> if (live != null && runningFor(e, live.key)) liveEntry(live, e.jsonObject) else e }
        val snapshot = if (live != null && turns.none { it.jsonObject["runKey"]?.jsonPrimitive?.contentOrNull == live.key ||
                (live.runId.value != null && it.jsonObject["runId"]?.jsonPrimitive?.contentOrNull == live.runId.value) }) {
            JsonArray(turns.map(::closed) + liveEntry(live, null))
        } else JsonArray(turns.map(::closed))
        check(snapshot.isNotEmpty()) { "对话不存在" }
        val out = ArrayList<RecordSource>()
        out += RecordSource.Bytes("conversation.json", snapshot.toString().toByteArray(Charsets.UTF_8))
        app.conversations.sidecars(id).forEach { (kind, text) -> out += RecordSource.Bytes("meta/$kind", text.toByteArray(Charsets.UTF_8)) }
        val workspace = ai.xianhuang.agent.cap.sandbox.SandboxDirs(app)
        val root = workspace.workspace(id)
        for (name in workspace.gate.list(root, "inbox")) {
            // 大小取过闸门核实时的;修改时间只用来判断缓存,内容仍从闸门读
            val size = workspace.gate.openRead(root, "inbox/$name", under = "inbox").use { it.size }
            out += RecordSource.Disk("attachments/$name", size, File(root, "inbox/$name").lastModified()) {
                val file = workspace.gate.openRead(root, "inbox/$name", under = "inbox")
                object : java.io.FilterInputStream(file.input()) { override fun close() = file.close() }
            }
        }
        if (includePoints) out += RecordSource.Bytes("points.json", pointsJson(points))
        val runs = RunRecordLink.recordIds(app.conversations.turns(id, includeRunning = true).flatMap { listOfNotNull(it.runId) + it.stageRuns } + listOfNotNull(live?.runId?.value), app.runStore)
        out += RecordSource.Bytes("manifest.json", buildJsonObject {
            put("schema", 1); put("conversationId", id); capturedAt?.let { put("capturedAt", it) }
            // 别的设备拉下来时据此写「在 <这台> 上运行」;只是型号,不含任何标识
            put("device", DEVICE)
            put("title", app.conversations.title(id).orEmpty())
            put("runs", JsonArray(runs.map(::JsonPrimitive)))
            put("limitations", LIMITATIONS)
        }.toString().toByteArray(Charsets.UTF_8))
        runs.forEach { run ->
            if (!Regex("[A-Za-z0-9_-]{1,80}").matches(run)) return@forEach
            out += disk(File(app.filesDir, "runs/$run"), "runs/$run")
            val nativeTrace = File(app.detailedTraces.directory, run)
            val traceFiles = disk(nativeTrace, "native-traces/$run")
            out += traceFiles
            if (traceFiles.isNotEmpty()) {
                // OTLP 轨迹包由原生轨迹现算:来源文件(路径、大小、修改时间)没变就沿用上次的哈希,不重新打包;
                // 落临时文件流式转写固定时间戳,避免几十上百 MiB 轨迹在堆上双份驻留。
                val key = traceFiles.joinToString("\n") { "${it.path}:${it.size}:${it.mtime}" }
                out += RecordSource.Generated("traces/$run.zip", RecordChunksKey.of(key), streamTo = { outStream ->
                    val trace = app.detailedTraces.store.archive(run) ?: return@Generated false
                    streamStableTraceZip(app.cacheDir, outStream) { rawOut -> trace.save(rawOut, true) }
                    true
                })
            }
        }
        return out
    }

    private fun disk(dir: File, prefix: String): List<RecordSource.Disk> =
        dir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.map { file ->
            RecordSource.Disk("$prefix/${file.relativeTo(dir).invariantSeparatorsPath}", file.length(), file.lastModified()) { file.inputStream() }
        }.toList()

    private fun pointsJson(points: List<Pair<Long, Double>>?) = buildJsonObject {
        put("available", points != null)
        put("items", points?.let { JsonArray(it.map { (at, charge) -> buildJsonObject { put("at", at); put("points", charge) } }) } ?: JsonNull)
    }.toString().toByteArray(Charsets.UTF_8)

    private fun runningFor(e: JsonElement, key: String) =
        (e as? JsonObject)?.let { it["status"]?.jsonPrimitive?.contentOrNull == RUNNING && it["runKey"]?.jsonPrimitive?.contentOrNull == key } == true

    /**
     * 原设备上还在跑的那一轮:按此刻的插话和来回写成「interrupted」(和以前一样,不代表执行权转移);
     * 存下的进行中那条([base])的其余字段照留。
     */
    private fun liveEntry(live: ai.xianhuang.agent.task.TaskRun, base: JsonObject?): JsonObject = buildJsonObject {
        base?.forEach { (k, v) -> if (k !in LIVE_FIELDS) put(k, v) }
        put("userText", live.goal); put("outcome", LIVE_OUTCOME)
        put("status", "interrupted"); live.runId.value?.let { put("runId", it) }; put("runKey", live.key)
        // 拉到别的设备时认得出这一轮此刻还在这台上跑(见 RecordArchiveReader.localize)
        put(RecordArchiveReader.LIVE_ON, DEVICE)
        put("steers", JsonArray(live.steers.value.map { JsonPrimitive(it.text) }))
        put("interactions", Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.core.agent.Interaction.serializer()), live.interactions))
        live.replies().takeIf { it.isNotEmpty() }?.let { r ->
            put("replies", JsonArray(r.map { JsonPrimitive(it.text) })); put("replyTimes", JsonArray(r.map { JsonPrimitive(it.at) }))
        }
    }

    /** 本机已经不在跑、还没善后的进行中的轮(善后前备份的):备份里写成中断,恢复到别处不会成一条永远看不见的轮。 */
    private fun closed(e: JsonElement): JsonElement {
        val o = e as? JsonObject ?: return e
        if (o["status"]?.jsonPrimitive?.contentOrNull != RUNNING) return e
        return buildJsonObject {
            o.forEach { (k, v) -> if (k != "status" && k != "outcome") put(k, v) }
            put("status", "interrupted"); put("outcome", LIVE_OUTCOME)
        }
    }

    companion object {
        /**
         * manifest 里的说明,和实际记录的一致(0721 起开发者记录不再去隐私、不截断,见 TracePayload、ModelCallLog)。
         */
        const val LIMITATIONS = "本文件为可用记录的时间点快照，不是可重放执行检查点。" +
            "每次模型调用（主循环与结局判定、方向核对、压缩、记忆提取、轻量模型、比价子任务等旁路调用）的完整请求与回复在 " +
            "native-traces/<run>/calls/：system 提示词全文、tools 定义、messages 全文、模型名、回复、token、耗时；" +
            "主循环另有 OTLP 轨迹（native-traces/<run>/requests、traces/<run>.zip）。内容不去隐私、不截断，" +
            "用户原话、正文、卡片与用户的选择、工具参数与结果原样记录；图片只记指纹与截图编号（截图见 runs/<run>/screens）。" +
            "不记录的只有：密码箱里的密钥、支付密码、输入框标为密码的文字（本来就不经过模型），加密的隐藏推理，请求头里的认证串，" +
            "以及读到的别的 App 通知原文（本机只留两天）。上传给开发者的副本里，晃儿代打电话的对方号码中间几位记成 *。每次运行上限 64 MiB，超出时先丢重复的读屏树，丢了什么见 calls/manifest.json 的 dropped；" +
            "仍超出则停记（stopped）。旧记录、关掉详细记录、存储清理或限额会导致缺失。点数未取得时标为不可用，不以零替代未知。"
        private const val RUNNING = ai.xianhuang.agent.core.agent.Conversation.RUNNING
        private const val LIVE_OUTCOME = RecordArchiveReader.LIVE_OUTCOME
        const val MAX_BYTES = 512L * 1024 * 1024
        const val MAX_ENTRIES = 10_000
        const val STREAM_BUFFER_BYTES = 8 * 1024
        const val LIMIT_NOTE = "此对话可用记录超过 512 MiB 解压上限"
        const val ENTRIES_LIMIT_NOTE = "此对话归档文件数超过 10000 上限"
        private val DEVICE: String get() = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim()
        private val LIVE_FIELDS = setOf("userText", "outcome", "status", "runId", "runKey", "steers", "interactions", "replies", "replyTimes", RecordArchiveReader.LIVE_ON)

        fun limitNote(maxBytes: Long): String =
            if (maxBytes == MAX_BYTES) LIMIT_NOTE
            else if (maxBytes >= 1024L * 1024 && maxBytes % (1024L * 1024) == 0L) "此对话可用记录超过 ${maxBytes / (1024L * 1024)} MiB 解压上限"
            else "此对话可用记录超过 $maxBytes 字节解压上限"

        /**
         * 8 KiB 缓冲流式写出归档 ZIP,实时统计累计未压缩字节数与条目数:
         * 绝不把大文件整块读进 `ByteArray`,一旦累计字节超过 [maxBytes] 或条目数超过 [maxEntries] 立即抛异常中止。
         */
        internal fun writeArchive(
            files: List<RecordSource>,
            output: OutputStream,
            maxBytes: Long = MAX_BYTES,
            maxEntries: Int = MAX_ENTRIES,
            tempDir: File? = null,
        ) {
            require(maxBytes >= 0 && maxEntries >= 0)
            val buf = ByteArray(STREAM_BUFFER_BYTES)
            val seen = HashSet<String>()
            var entries = 0
            var total = 0L

            fun checkBytes(nextTotal: Long, path: String) {
                check(nextTotal <= maxBytes) {
                    if (path.startsWith("attachments/")) "附件超过归档上限" else limitNote(maxBytes)
                }
            }

            fun beginEntry(zip: ZipOutputStream, path: String) {
                check(RecordArchiveReader.safePath(path)) { "不安全的归档路径" }
                check(seen.add(path)) { "归档条目重复" }
                entries++
                check(entries <= maxEntries) {
                    if (maxEntries == MAX_ENTRIES) ENTRIES_LIMIT_NOTE else "此对话归档文件数超过 $maxEntries 上限"
                }
                zip.putNextEntry(ZipEntry(path))
            }

            fun copyBounded(input: InputStream, zip: ZipOutputStream, path: String) {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    total += n
                    checkBytes(total, path)
                    zip.write(buf, 0, n)
                }
            }

            ZipOutputStream(output).use { zip ->
                for (source in files) {
                    when (source) {
                        is RecordSource.Bytes -> {
                            checkBytes(total + source.data.size, source.path)
                            beginEntry(zip, source.path)
                            var off = 0
                            while (off < source.data.size) {
                                val chunk = minOf(STREAM_BUFFER_BYTES, source.data.size - off)
                                total += chunk
                                checkBytes(total, source.path)
                                zip.write(source.data, off, chunk)
                                off += chunk
                            }
                            zip.closeEntry()
                        }
                        is RecordSource.Disk -> {
                            checkBytes(total + source.size, source.path)
                            source.open().use { input ->
                                beginEntry(zip, source.path)
                                copyBounded(input, zip, source.path)
                                zip.closeEntry()
                            }
                        }
                        is RecordSource.Generated -> {
                            val opened = source.openStream(tempDir) ?: continue
                            val (knownSize, input) = opened
                            input.use { stream ->
                                checkBytes(total + knownSize, source.path)
                                beginEntry(zip, source.path)
                                copyBounded(stream, zip, source.path)
                                zip.closeEntry()
                            }
                        }
                    }
                }
            }
        }

        /** 流式写出到文件;失败或超限时立即关闭并删除不完整的目标文件。 */
        internal fun writeArchiveToFile(
            files: List<RecordSource>,
            dest: File,
            maxBytes: Long = MAX_BYTES,
            maxEntries: Int = MAX_ENTRIES,
            tempDir: File? = dest.parentFile,
        ) {
            var succeeded = false
            try {
                dest.parentFile?.mkdirs()
                dest.outputStream().buffered(STREAM_BUFFER_BYTES).use { out ->
                    writeArchive(files, out, maxBytes = maxBytes, maxEntries = maxEntries, tempDir = tempDir)
                }
                succeeded = true
            } finally {
                if (!succeeded) dest.delete()
            }
        }

        /**
         * 同样内容每次打出同样字节:先把原始轨迹 ZIP 流式写到临时文件,再以 8 KiB 缓冲流式重打包并将条目时间统一设为 0,
         * 增量同步的块哈希不会因为打包时刻不同而变,且全程不在堆内存持有整个轨迹 ZIP。
         */
        internal fun streamStableTraceZip(tempDir: File, output: OutputStream, writeRawZip: (OutputStream) -> Unit) {
            tempDir.mkdirs()
            val raw = File.createTempFile("trace-raw-", ".zip", tempDir)
            try {
                raw.outputStream().buffered(STREAM_BUFFER_BYTES).use(writeRawZip)
                val buf = ByteArray(STREAM_BUFFER_BYTES)
                ZipInputStream(raw.inputStream().buffered(STREAM_BUFFER_BYTES)).use { zin ->
                    val zout = ZipOutputStream(output)
                    while (true) {
                        val e = zin.nextEntry ?: break
                        zout.putNextEntry(ZipEntry(e.name).apply { time = 0L })
                        while (true) {
                            val n = zin.read(buf)
                            if (n < 0) break
                            if (n > 0) zout.write(buf, 0, n)
                        }
                        zout.closeEntry()
                    }
                    zout.finish()
                }
            } finally {
                raw.delete()
            }
        }
    }
}
