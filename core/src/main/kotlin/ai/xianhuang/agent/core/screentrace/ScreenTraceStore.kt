package ai.xianhuang.agent.core.screentrace

import kotlinx.serialization.json.JsonObject
import java.io.File
import java.security.MessageDigest

/**
 * 屏图原料在本机的存放:只在 App 私有目录 [dir] 下(宿主给 `filesDir/screen-trace`,用户清数据时系统连它一起清),
 * 这个包里没有任何网络代码,只读写本机文件(0.7.2.2 起宿主在服务端开关打开时把这里的骨架原样传给服务端,
 * 那段代码在 app 模块,经下面几个只读方法取:[ids]、[read]、[metaLines]、[edgeLines])。目录结构和农场快照库一样(契约-快照库.md 第 2 节):
 *
 * ```
 * <dir>/<包名>/<App 版本名>/<品牌>/sdk<系统 API 级别>/<内容摘要 12 位>.json   去隐私后的界面骨架,内容相同只存一份
 * <dir>/meta.jsonl    每记一次读屏一行:编号、包名、版本、品牌、系统、所属运行和序号(见 [ScreenTraceRecorder])
 * <dir>/edges.jsonl   每个动作一行:从哪一屏点了哪个控件(不含输入的字)
 * ```
 *
 * 限量:骨架文件按份数 [maxFiles] 和总大小 [maxBytes] 封顶,超了先删最久没见过的;两份日志各自超过 [maxLogBytes] 时丢掉前一半。
 * 构造时不碰磁盘,第一次写才建目录。写盘出错一律吞掉:记不下来不能影响任务。
 */
class ScreenTraceStore(
    private val dir: File,
    private val maxBytes: Long = 24L * 1024 * 1024,
    private val maxFiles: Int = 3000,
    private val maxLogBytes: Long = 2L * 1024 * 1024,
) {
    private class Entry(val file: File, var size: Long, var seenAt: Long)

    private var index: LinkedHashMap<String, Entry>? = null
    private var bytes = 0L
    private var tick = 0L

    class Stats(val files: Int, val bytes: Long)

    /**
     * 存一份骨架,返回它的编号(库内相对路径去掉 `.json`);写不下来返回 null。同一个包、版本、品牌、系统下内容相同的只存一份,
     * 再见到时只把它记成「刚见过」。
     */
    @Synchronized fun put(packageName: String, versionName: String?, brand: String, sdk: Int?, body: String): String? = runCatching {
        val idx = load()
        val id = idOf(packageName, versionName, brand, sdk, body)
        val now = ++tick
        idx[id]?.let { it.seenAt = now; it.file.setLastModified(System.currentTimeMillis()); return@runCatching id }
        val data = body.toByteArray()
        if (data.size > maxBytes) return@runCatching null
        val f = File(dir, "$id.json")
        f.parentFile?.mkdirs()
        f.writeBytes(data)
        idx[id] = Entry(f, data.size.toLong(), now)
        bytes += data.size
        trim(idx, keep = id)
        id
    }.getOrNull()

    @Synchronized fun meta(line: JsonObject) = append(META, line)

    @Synchronized fun edge(line: JsonObject) = append(EDGES, line)

    /** 全部删掉(用户在 App 里清数据、关掉这项功能时调)。 */
    @Synchronized fun clear() {
        runCatching { dir.deleteRecursively() }
        index = null; bytes = 0
    }

    /** 现存骨架的编号,最近见过的在前。 */
    @Synchronized fun ids(): List<String> = runCatching { load().entries.sortedByDescending { it.value.seenAt }.map { it.key } }.getOrDefault(emptyList())

    /** 读一份骨架(落盘的那份原样);没有这份、编号不是这个库里的为 null。不算「刚见过」。 */
    @Synchronized fun read(id: String): String? = runCatching { load()[id]?.file?.readText() }.getOrNull()

    /** 读屏登记的全部行(只读;文件不在为空)。 */
    @Synchronized fun metaLines(): List<String> = runCatching { File(dir, META).takeIf { it.isFile }?.readLines().orEmpty() }.getOrDefault(emptyList())

    /** [lines] 从 [from] 起读到的整行;[next] 接着读的偏移;[rewound]:文件比 [from] 短(日志丢过前一半),这次是从头读的。 */
    class LogChunk(val lines: List<String>, val next: Long, val rewound: Boolean)

    /** 动作日志从字节偏移 [from] 起的整行,最多 [maxLines] 行(只读,增量取用)。没写完的半行留到下次。 */
    @Synchronized fun edgeLines(from: Long, maxLines: Int): LogChunk = runCatching {
        val f = File(dir, EDGES)
        if (!f.isFile) return@runCatching LogChunk(emptyList(), 0, from > 0)
        val all = f.readBytes()
        val rewound = from > all.size || from < 0
        var pos = if (rewound) 0 else from.toInt()
        val out = ArrayList<String>()
        while (out.size < maxLines) {
            val nl = (pos until all.size).firstOrNull { all[it] == '\n'.code.toByte() } ?: break
            out += String(all, pos, nl - pos, Charsets.UTF_8)
            pos = nl + 1
        }
        LogChunk(out, pos.toLong(), rewound)
    }.getOrElse { LogChunk(emptyList(), from.coerceAtLeast(0), false) }

    @Synchronized fun stats(): Stats = runCatching { load().let { Stats(it.size, bytes) } }.getOrElse { Stats(0, 0) }

    private fun load(): LinkedHashMap<String, Entry> {
        index?.let { return it }
        val found = if (!dir.isDirectory) emptyList() else dir.walkTopDown().filter { it.isFile && it.extension == "json" }
            .map { Entry(it, it.length(), it.lastModified()) }.sortedBy { it.seenAt }.toList()
        val idx = LinkedHashMap<String, Entry>()
        bytes = 0
        for (e in found) { e.seenAt = ++tick; idx[e.file.relativeTo(dir).invariantSeparatorsPath.removeSuffix(".json")] = e; bytes += e.size }
        index = idx
        return idx
    }

    private fun trim(idx: LinkedHashMap<String, Entry>, keep: String) {
        if (idx.size <= maxFiles && bytes <= maxBytes) return
        for ((id, e) in idx.entries.sortedBy { it.value.seenAt }) {
            if (idx.size <= maxFiles && bytes <= maxBytes) break
            if (id == keep) continue
            e.file.delete()
            // 空了的上级目录一起删,不留空壳
            var p = e.file.parentFile
            while (p != null && p != dir && p.list()?.isEmpty() == true) { p.delete(); p = p.parentFile }
            idx.remove(id); bytes -= e.size
        }
    }

    private fun append(name: String, line: JsonObject) {
        runCatching {
            dir.mkdirs()
            val f = File(dir, name)
            f.appendText(line.toString() + "\n")
            if (f.length() > maxLogBytes) {
                val lines = f.readLines()
                f.writeText(lines.drop((lines.size + 1) / 2).joinToString("") { it + "\n" })
            }
        }
    }

    companion object {
        const val META = "meta.jsonl"
        const val EDGES = "edges.jsonl"

        /** 一份骨架的编号:`<包>/<版本名>/<品牌>/sdk<N>/<正文摘要 12 位>`;正文变了只有最后一段变。 */
        fun idOf(packageName: String, versionName: String?, brand: String, sdk: Int?, body: String): String =
            listOf(safe(packageName), versionName?.let(::safe) ?: "ver-unknown", safe(brand), sdk?.let { "sdk$it" } ?: "sdk-unknown", sha12(body)).joinToString("/")

        /** 同一份骨架换了正文(比如再去一遍隐私)后的编号:前四段不变,最后一段换成新正文的摘要。 */
        fun reId(id: String, body: String): String = id.substringBeforeLast('/', "") .let { if (it.isEmpty()) sha12(body) else it + "/" + sha12(body) }

        /** 路径里只用 `A-Z a-z 0-9 . _ -`,其余换成 `_`(和农场一样)。 */
        fun safe(s: String): String = s.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40).trim('.').ifEmpty { "unknown" }

        fun sha12(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
    }
}
