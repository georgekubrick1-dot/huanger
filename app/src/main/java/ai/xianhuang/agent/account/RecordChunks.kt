package ai.xianhuang.agent.account

import ai.xianhuang.agent.record.RecordSource
import kotlinx.serialization.Serializable
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * 对话备份 v2(增量同步)的文件与块。
 * 文件按固定 [RecordChunks.CHUNK_BYTES] 切块,每块 SHA-256 小写十六进制;空文件没有块。
 */
@Serializable
internal data class RecordFile(val path: String, val size: Long, val chunks: List<String>)

/** 本机缓存的一项:同一路径大小和修改时间都没变([key] 对 [RecordSource.Generated] 是来源指纹),就沿用上次算的块哈希。 */
@Serializable
internal data class CachedHash(val size: Long, val mtime: Long, val chunks: List<String>, val key: String? = null)

/** 文件内容在算哈希和上传之间变了(例如运行记录又追加了一行):这次作废,等下一次同步。 */
internal class RecordChangedDuringSync(path: String) : IllegalStateException("记录在同步途中有变化：$path")

internal object RecordChunks {
    const val CHUNK_BYTES = 8 * 1024 * 1024
    /** 契约:清单 path 只允许这些字符组成的段。 */
    private val SEGMENT = Regex("[A-Za-z0-9._@+=-]+")
    val PATH = Regex("^[A-Za-z0-9._@+=-]+(/[A-Za-z0-9._@+=-]+)*$")
    const val MAX_PATH = 512
    const val MAX_FILES = 5000
    /**
     * 一个对话的备份上限(0.7.3.10 起 200 MiB,与后端 `HUANGER_RECORD_MAX_BYTES` 的最大值一致)。
     * 实际还要看服务端现在放到多少,见 [effectiveMaxTotal]。
     */
    const val MAX_TOTAL = 200L * 1024 * 1024
    /**
     * 服务端没报单条上限(老后端的 `/records/settings` 没有 `recordMaxBytes`)时按这个算;
     * 明文清单(v1/v2,旧版 App 传的,本来就不超过它)整份放内存里恢复也以它为限。
     */
    const val LEGACY_MAX_TOTAL = 64L * 1024 * 1024

    /** 这台设备现在能备份多大的对话:自己的上限与服务端报的上限([serverMax],没报为 null)取小的。 */
    fun effectiveMaxTotal(serverMax: Long?): Long = minOf(MAX_TOTAL, serverMax?.takeIf { it > 0 } ?: LEGACY_MAX_TOTAL)

    /** 超过上限时给用户看的原因(状态栏与上报失败提示共用)。 */
    fun tooLarge(maxTotal: Long): String = "此对话可用记录超过 ${maxTotal / (1024 * 1024)} MiB 上限"
    /** 修改时间离现在这么近的文件可能还在写:不信缓存,重算。 */
    const val FRESH_MS = 2_000L

    fun sha256(data: ByteArray, off: Int = 0, len: Int = data.size): String {
        val d = MessageDigest.getInstance("SHA-256"); d.update(data, off, len); return hex(d.digest())
    }
    private fun hex(b: ByteArray) = buildString(b.size * 2) { b.forEach { append("%02x".format(it.toInt() and 0xff)) } }

    /**
     * 本机路径 → 清单路径。每一段不满足契约字符集(例如中文附件名)、或以 `=` 开头的,写成 `=` + base64url(UTF-8,无补位);
     * 恢复时 [decodePath] 还原。不改合规的段,所以截图、轨迹等路径和整份归档里一样。
     */
    fun encodePath(path: String): String = path.split('/').joinToString("/") { seg ->
        if (SEGMENT.matches(seg) && !seg.startsWith("=") && seg != "." && seg != "..") seg
        else "=" + Base64.getUrlEncoder().withoutPadding().encodeToString(seg.toByteArray(Charsets.UTF_8))
    }

    fun decodePath(path: String): String = path.split('/').joinToString("/") { seg ->
        if (seg.startsWith("=")) String(Base64.getUrlDecoder().decode(seg.substring(1)), Charsets.UTF_8) else seg
    }

    fun validPath(path: String) = path.length <= MAX_PATH && PATH.matches(path) && path.split('/').none { it == ".." || it == "." }

    /** 字节内容按块算哈希。 */
    fun chunksOf(data: ByteArray): List<String> =
        (0 until data.size step CHUNK_BYTES).map { off -> sha256(data, off, minOf(CHUNK_BYTES, data.size - off)) }

    /** 从流里读恰好 [size] 字节按块算哈希;文件变短了抛 [RecordChangedDuringSync]。 */
    fun chunksOf(input: InputStream, size: Long, path: String): List<String> {
        val out = ArrayList<String>()
        val buf = ByteArray(minOf(CHUNK_BYTES.toLong(), maxOf(size, 1)).toInt())
        var left = size
        while (left > 0) {
            val want = minOf(left, CHUNK_BYTES.toLong()).toInt()
            readFully(input, buf, want, path)
            out += sha256(buf, 0, want)
            left -= want
        }
        return out
    }

    private fun readFully(input: InputStream, buf: ByteArray, want: Int, path: String) {
        var got = 0
        while (got < want) {
            val n = input.read(buf, got, want - got)
            if (n < 0) throw RecordChangedDuringSync(path)
            got += n
        }
    }

    /** 取 [source] 的第 [index] 块并核对哈希;对不上(内容变了)抛 [RecordChangedDuringSync]。 */
    fun readChunk(source: RecordSource, index: Int, expected: String): ByteArray {
        fun slice(data: ByteArray): ByteArray {
            val off = index.toLong() * CHUNK_BYTES
            if (off >= data.size) throw RecordChangedDuringSync(source.path)
            return data.copyOfRange(off.toInt(), minOf(data.size.toLong(), off + CHUNK_BYTES).toInt())
        }
        val bytes = when (source) {
            is RecordSource.Bytes -> slice(source.data)
            is RecordSource.Generated -> slice(source.bytes() ?: throw RecordChangedDuringSync(source.path))
            is RecordSource.Disk -> source.open().use { input ->
                val off = index.toLong() * CHUNK_BYTES
                var skipped = 0L
                while (skipped < off) {
                    val n = input.skip(off - skipped)
                    if (n <= 0) { if (input.read() < 0) throw RecordChangedDuringSync(source.path) else skipped++ } else skipped += n
                }
                val len = minOf(CHUNK_BYTES.toLong(), source.size - off).toInt()
                if (len <= 0) throw RecordChangedDuringSync(source.path)
                ByteArray(len).also { readFully(input, it, len, source.path) }
            }
        }
        if (sha256(bytes) != expected) throw RecordChangedDuringSync(source.path)
        return bytes
    }

    /**
     * 把要同步的文件算成清单:[cache] 是上次的 (路径 → 大小、修改时间、块哈希),命中且不是刚写的就不读文件。
     * 返回清单(按路径排序)和新的缓存(只留这次还在的路径)。
     */
    fun manifest(sources: List<RecordSource>, cache: Map<String, CachedHash>, now: Long): Pair<List<RecordFile>, Map<String, CachedHash>> {
        val next = HashMap<String, CachedHash>()
        val files = sources.mapNotNull { s ->
            when (s) {
                is RecordSource.Bytes -> RecordFile(s.path, s.data.size.toLong(), chunksOf(s.data))
                is RecordSource.Disk -> {
                    val hit = cache[s.path]?.takeIf { it.key == null && it.size == s.size && it.mtime == s.mtime && now - s.mtime >= FRESH_MS }
                    val chunks = hit?.chunks ?: s.open().use { chunksOf(it, s.size, s.path) }
                    next[s.path] = CachedHash(s.size, s.mtime, chunks)
                    RecordFile(s.path, s.size, chunks)
                }
                is RecordSource.Generated -> {
                    val hit = cache[s.path]?.takeIf { it.key == s.key }
                    if (hit != null) { next[s.path] = hit; RecordFile(s.path, hit.size, hit.chunks) }
                    else s.bytes()?.let { data ->
                        val chunks = chunksOf(data)
                        next[s.path] = CachedHash(data.size.toLong(), 0, chunks, s.key)
                        RecordFile(s.path, data.size.toLong(), chunks)
                    }
                }
            }
        }.sortedBy { it.path }
        return files to next
    }

    /** 两份清单内容是否一样(不看顺序)。 */
    fun same(a: List<RecordFile>, b: List<RecordFile>): Boolean = a.sortedBy { it.path } == b.sortedBy { it.path }

    /** 清单是否满足契约的上限([maxTotal] 是这次能传的总大小,见 [effectiveMaxTotal]);不满足时返回原因。 */
    fun problem(files: List<RecordFile>, maxTotal: Long = MAX_TOTAL): String? = when {
        files.size > MAX_FILES -> "文件超过 $MAX_FILES 个"
        files.sumOf { it.size } > maxTotal -> tooLarge(maxTotal)
        files.any { !validPath(it.path) } -> "路径不合规"
        files.map { it.path }.toSet().size != files.size -> "路径重复"
        else -> null
    }
}
