package ai.xianhuang.agent.record

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.RunMetricsStore
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunRecords
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.record.RunSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

private const val TAG = "RunStore"
private const val MAX_WIDTH = 720
private const val JPEG_QUALITY = 70

/**
 * 运行记录落盘:`files/runs/<yyyyMMdd-HHmmss>-<6位>/` 下 run.json(概要)、events.jsonl(一行一个事件)、
 * screens/NNNN.jpg(读屏画面)。按本机存储上限清理(见 [prune]),不按天数。写盘出错只记日志,不影响任务。
 * 每次运行的小结([RunMetrics])另存在 `files/run-metrics.jsonl`([metrics]),不随记录清理。
 */
class RunStore internal constructor(
    filesDir: File,
    private val externalDir: () -> File?,
    private val keep: Int,
    private val clock: () -> Long,
    private val encode: (ByteArray) -> ByteArray?,
) {
    constructor(context: Context, keep: Int = 30) : this(
        context.applicationContext.filesDir,
        { context.applicationContext.getExternalFilesDir(null) },
        keep,
        System::currentTimeMillis,
        ::toJpeg,
    )

    init { require(keep > 0) { "keep must be positive" } }

    private val root = File(filesDir, "runs")

    /** 存储上限(见 [prune]);单测里调小。 */
    internal var maxBytes: Long = MAX_BYTES
    internal var maxKeep: Int = MAX_KEEP

    /** 每次运行的小结;运行记录关上时由写线程记一份(见 [RunHandle])。 */
    val metrics = RunMetricsStore(File(filesDir, RunMetricsStore.FILE_NAME))

    fun open(goal: String): RunHandle {
        val start = clock()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(start))
        val suffix = (1..6).map { ALPHABET[Random.nextInt(ALPHABET.length)] }.joinToString("")
        val id = "$stamp-$suffix"
        val dir = File(root, id)
        dir.mkdirs()
        // 在跑集合按目录在进程内共享:每个任务都新建 RunStore,别的实例清理时也要护住正在写的目录
        val live = liveIn(root)
        synchronized(live) { live += id }
        val handle = RunHandle(id, dir, RunSummary(id = id, goal = Redactor.text(goal), startedAtMs = start), encode, metrics::append) {
            synchronized(live) { live -= id }
        }
        prune()
        return handle
    }

    /** 新的在前。 */
    fun list(): List<RunSummary> = runDirs().reversed().mapNotNull { d ->
        runCatching { RunEvent.json.decodeFromString(RunSummary.serializer(), File(d, RUN_JSON).readText()) }.getOrNull()
    }

    /** 一次运行的概要;记录已被清掉或读不出为 null。 */
    fun summary(runId: String): RunSummary? = dirOf(runId)?.let { d ->
        runCatching { RunEvent.json.decodeFromString(RunSummary.serializer(), File(d, RUN_JSON).readText()) }.getOrNull()
    }

    /** 只读地交给核心(查这个对话之前几轮的记录,见 history_read);在 IO 线程上读。 */
    fun reader(): RunRecords = object : RunRecords {
        override suspend fun summary(runId: String) = withContext(Dispatchers.IO) { this@RunStore.summary(runId) }
        override suspend fun events(runId: String) = withContext(Dispatchers.IO) { this@RunStore.events(runId) }
    }

    fun events(runId: String): List<RunEvent> {
        val f = File(dirOf(runId) ?: return emptyList(), EVENTS)
        if (!f.isFile) return emptyList()
        return f.readLines().filter { it.isNotBlank() }.mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }
    }

    /** 从已有 JSONL 按原顺序取用量字段。旧记录的空值、同一步的多次回复和没有步号的压缩事件原样保留。 */
    fun usageLog(runId: String): String {
        val dir = dirOf(runId) ?: throw FileNotFoundException("Run is unavailable")
        return File(dir, EVENTS).useLines { lines ->
            buildString {
                for ((index, line) in lines.withIndex()) {
                    if (line.isBlank()) continue
                    val event = try {
                        RunEvent.json.parseToJsonElement(line) as? JsonObject
                    } catch (_: SerializationException) { null }
                    val type = event?.get("type") as? JsonPrimitive
                    if (event == null || type == null) {
                        // 进程中断可能留下一行没写完的记录。标出缺口，保留其余事件。
                        appendLine("""{"type":"unreadable_event","line":${index + 1}}""")
                        continue
                    }
                    val fields = USAGE_FIELDS[type.content] ?: continue
                    val metadata = event.filter { (key, value) ->
                        value is JsonPrimitive && (key == "type" || key == "atMs" || key in fields)
                    }
                    appendLine(JsonObject(metadata).toString())
                }
            }.ifEmpty { throw IOException("No run usage events") }
        }
    }

    /**
     * 运行记录关上之后补记一个事件(交出回答后判的结局):追加到 events.jsonl,并计入 run.json 的概要。
     * 记录已被清掉或写盘失败只记日志,不影响任务。
     */
    @Synchronized
    fun append(runId: String, e: RunEvent) {
        val dir = dirOf(runId) ?: return
        runCatching {
            File(dir, EVENTS).appendText(RunEvent.encode(e) + "\n")
            val summaryFile = File(dir, RUN_JSON)
            val summary = RunEvent.json.decodeFromString(RunSummary.serializer(), summaryFile.readText()).with(e)
            val tmp = File(dir, "$RUN_JSON.tmp")
            tmp.writeText(RunEvent.json.encodeToString(RunSummary.serializer(), summary))
            if (!tmp.renameTo(summaryFile)) error("rename failed")
            if (e is RunEvent.OutcomeJudged) metrics.update(runId) { it.copy(judged = e.outcome) }
        }.onFailure { runCatching { Log.w(TAG, "could not append to run $runId", it) } }
    }

    fun screen(runId: String, id: Int): File? = dirOf(runId)?.let { File(it, screenPath(id)) }?.takeIf { it.isFile }

    /** 复制到外部文件目录的 runs/ 下,便于拉到开发机(调试版和评测用);那边同样只留最近 [keep] 次。 */
    fun mirrorToExternal(runId: String) {
        val ext = File(externalDir() ?: return, "runs")
        val dest = File(ext, runId)
        if (copyTo(runId, dest)) runCatching {
            // 外部目录里的这份会被拉到开发机:代打电话的号码先遮住
            CalledNumbers.of(listOf(File(dest, EVENTS))).let { n -> n.maskFile(File(dest, EVENTS)); n.maskFile(File(dest, RUN_JSON)) }
            dirsIn(ext).dropLast(keep).forEach { it.deleteRecursively() } }
    }

    /** 把一次运行的整个目录复制到 [dest](评测把每题的记录放到自己的结果目录下)。 */
    fun copyTo(runId: String, dest: File): Boolean {
        val src = dirOf(runId) ?: return false
        return runCatching { src.copyRecursively(dest, overwrite = true) }
            .onFailure { runCatching { Log.w(TAG, "could not copy run $runId", it) } }
            .getOrDefault(false)
    }

    /** 只接受本目录下真实存在的运行,防止拼出别的路径。 */
    private fun dirOf(runId: String): File? =
        File(root, runId).takeIf { ID_RE.matches(runId) && it.isDirectory }

    private fun runDirs(): List<File> = dirsIn(root)

    private fun dirsIn(parent: File): List<File> =
        parent.listFiles { f -> f.isDirectory && ID_RE.matches(f.name) }.orEmpty().sortedBy { it.name }

    /**
     * 按本机存储上限清理,不按天数:旧对话隔多久再接着说,只要没超上限,前面的过程都还在。
     * 至少留最近 [keep] 次;再往前从新到旧累计,总占用超过 [maxBytes] 或总数超过 [maxKeep] 的(更旧的)删掉。
     * 目录名开头就是开始时间,删掉的总比留下的旧(见 [clearedBefore])。还在写的运行(任何实例开的)不删、不计大小缓存。
     */
    private fun prune() {
        val live = liveIn(root)
        val running = synchronized(live) { live.toSet() }
        val dirs = runDirs().reversed()
        var bytes = 0L
        var over = false
        val drop = mutableListOf<File>()
        dirs.forEachIndexed { i, d ->
            if (!over) {
                bytes += sizeOf(d, cache = d.name !in running)
                over = i >= keep && (bytes > maxBytes || i >= maxKeep)
            }
            if (over) drop += d
        }
        drop.filter { it.name !in running }.forEach { d ->
            d.deleteRecursively()
            synchronized(sizes) { sizes.remove(d.canonicalPath) }
        }
    }

    /**
     * 编号为 [runId] 的记录不在本机、又比本机现存最早的一次还早:是超过存储上限被清理的
     * (清理总是从最旧的删起)。本机一次都没有、或比最早的那次晚,说明不是在这台手机上跑的。
     */
    fun clearedBefore(runId: String): Boolean {
        if (!ID_RE.matches(runId) || dirOf(runId) != null) return false
        val oldest = runDirs().firstOrNull()?.name ?: return false
        return runId < oldest
    }

    companion object {
        /** 运行记录在本机的总占用上限(含截图);超过的从最旧的删起。普通用户够存几个月。 */
        internal const val MAX_BYTES = 300L * 1024 * 1024
        /** 条数上限:记录页、导出要逐个读概要,太多会慢。 */
        internal const val MAX_KEEP = 1000

        /** 已跑完的记录目录占用(按规范路径缓存;跑完后只会补记几行,误差可忽略)。 */
        private val sizes = mutableMapOf<String, Long>()

        private fun sizeOf(dir: File, cache: Boolean): Long {
            val key = dir.canonicalPath
            synchronized(sizes) { sizes[key] }?.let { return it }
            val n = runCatching { dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
            if (cache) synchronized(sizes) { sizes[key] = n }
            return n
        }
        internal const val RUN_JSON = "run.json"
        internal const val EVENTS = "events.jsonl"
        private val USAGE_FIELDS = mapOf(
            "task_started" to setOf("model"),
            "model_reply" to setOf("step", "model", "role", "tool", "inputTokens", "cachedTokens",
                "outputTokens", "repliedAtMs", "latencyMs", "retryWaitMs"),
            "compressed" to setOf("foldedSteps"),
            "model_calls" to setOf("calls", "unreported", "inputTokens", "cachedTokens", "outputTokens"),
            "task_ended" to setOf("outcome", "kind"),
        )
        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
        private val ID_RE = Regex("""\d{8}-\d{6}-[a-z0-9]{6}""")

        /** 各 runs/ 目录在这个进程里开着、还在写的运行(按规范路径);同一目录的所有 RunStore 实例共用。 */
        private val liveByDir = mutableMapOf<File, MutableSet<String>>()

        private fun liveIn(parent: File): MutableSet<String> {
            val key = runCatching { parent.canonicalFile }.getOrElse { parent.absoluteFile }
            return synchronized(liveByDir) { liveByDir.getOrPut(key) { mutableSetOf() } }
        }

        internal fun screenPath(id: Int) = "screens/%04d.jpg".format(Locale.US, id)
        internal fun treePath(seq: Int) = "screens/%04d.tree.json".format(Locale.US, seq)
    }
}

/**
 * 一次运行的记录;任务结束时 [close]。
 * 写盘和压图都在一个专用线程上做,[event]/[screen] 只入队、从不阻塞 Agent 循环;小结([RunMetrics])也在这个线程上边写边算,
 * 写完最后一个事件交给 [finished](跑起来过的运行才有);
 * 画面积压超过 [MAX_PENDING_FRAMES] 张时丢最旧的。[close] 会等队列写完(最多 [CLOSE_WAIT_MS])。
 */
class RunHandle internal constructor(
    val runId: String,
    private val dir: File,
    private var summary: RunSummary,
    private val encode: (ByteArray) -> ByteArray?,
    private val finished: (RunMetrics) -> Unit = {},
    /** 关上后调一次:从在跑集合里摘掉,之后清理才可以删它。 */
    private val released: () -> Unit = {},
) : RunSink, Closeable {
    private val lock = Object()
    private val events = ArrayDeque<RunEvent>()
    private val frames = ArrayDeque<Pair<Int, ByteArray>>()
    private var closing = false
    private var sinceSummary = 0
    private val metrics = RunMetrics.Builder(runId)
    private val writer = Thread(::drain, "huanger-run-$runId").apply { isDaemon = true }

    init {
        writeSummary()
        writer.start()
    }

    override fun event(e: RunEvent) {
        synchronized(lock) {
            if (closing) return
            events.addLast(e)
            lock.notifyAll()
        }
    }

    override fun media(mediaId: Int, png: ByteArray) {
        synchronized(lock) {
            if (closing) return
            if (frames.size >= MAX_PENDING_FRAMES) frames.removeFirst()
            frames.addLast(mediaId to png)
            lock.notifyAll()
        }
    }

    /** 读屏树直接写盘(只在评测模式调,量小);写失败只记日志。 */
    override fun tree(seq: Int, json: String) {
        if (synchronized(lock) { closing }) return
        safely("tree") {
            val f = File(dir, RunStore.treePath(seq))
            f.parentFile?.mkdirs()
            f.writeText(json)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closing) return
            closing = true
            lock.notifyAll()
        }
        writer.join(CLOSE_WAIT_MS)
        released()
    }

    private fun drain() {
        while (true) {
            var batch: List<RunEvent> = emptyList()
            var frame: Pair<Int, ByteArray>? = null
            var done = false
            synchronized(lock) {
                while (events.isEmpty() && frames.isEmpty() && !closing) lock.wait()
                if (events.isEmpty() && frames.isEmpty()) {
                    writeSummary()
                    done = true
                } else {
                    batch = events.toList().also { events.clear() }
                    // 事件优先;画面一次一张,中间回来看有没有新事件
                    frame = if (batch.isEmpty()) frames.removeFirstOrNull() else null
                }
            }
            if (done) {
                // 小结在锁外写:写的是另一个文件,不挡着别的线程
                metrics.build()?.let { m -> safely("metrics") { finished(m) } }
                return
            }
            batch.forEach(::write)
            frame?.let { (id, png) -> writeFrame(id, png) }
        }
    }

    private fun write(e: RunEvent) {
        // 先计入概要再追加,即使追加失败,结局也会写进 run.json
        summary = summary.with(e)
        metrics.add(e)
        safely("event") { File(dir, RunStore.EVENTS).appendText(RunEvent.encode(e) + "\n") }
        sinceSummary += 1
        // 定期刷新概要:进程被杀时 run.json 里也有大致的步数和用量
        if (e is RunEvent.TaskEnded || sinceSummary >= SUMMARY_EVERY) writeSummary()
    }

    private fun writeFrame(id: Int, png: ByteArray) {
        val jpg = safely("screen") { encode(png) } ?: return
        safely("screen") {
            val f = File(dir, RunStore.screenPath(id))
            f.parentFile?.mkdirs()
            f.writeBytes(jpg)
        }
    }

    private fun writeSummary() {
        sinceSummary = 0
        safely("summary") {
            val tmp = File(dir, "${RunStore.RUN_JSON}.tmp")
            tmp.writeText(RunEvent.json.encodeToString(RunSummary.serializer(), summary))
            if (!tmp.renameTo(File(dir, RunStore.RUN_JSON))) error("rename failed")
        }
    }

    private inline fun <T> safely(what: String, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        runCatching { Log.w(TAG, "could not write run $what", e) }
        null
    }

    internal companion object {
        const val MAX_PENDING_FRAMES = 4
        const val SUMMARY_EVERY = 10
        const val CLOSE_WAIT_MS = 10_000L
    }
}

/** 先只读尺寸,按 2 的幂降采样解码,再缩到宽 ≤ 720,JPEG 质量 70。 */
private fun toJpeg(png: ByteArray): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
    val src = BitmapFactory.decodeByteArray(png, 0, png.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val scaled = if (src.width <= MAX_WIDTH) src
    else Bitmap.createScaledBitmap(src, MAX_WIDTH, (src.height.toLong() * MAX_WIDTH / src.width).toInt().coerceAtLeast(1), true)
    return try {
        ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            out.toByteArray()
        }
    } finally {
        if (scaled !== src) scaled.recycle()
        src.recycle()
    }
}
