package ai.xianhuang.agent.account

import ai.xianhuang.agent.record.RecordSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.InputStream

/**
 * 对话备份 schema 3(契约第 5 节):文件按 [E2eCodec.CHUNK_PLAIN] 切块,每块确定性加密(块钥 = HMAC(K_chunk, 明文)),
 * 块 id = 密文块的 SHA-256;整份清单(路径、大小、块钥)用 `K_obj` 加密。服务端只看到块 id 集合、写入时刻和置顶标记。
 */
@Serializable
internal data class E2eChunkRef(val id: String, val k: String, val n: Int)

@Serializable
internal data class E2eFile(val path: String, val size: Long, val chunks: List<E2eChunkRef>)

@Serializable
internal data class E2eManifest(val v: Int = 1, val conversation: String, val device: String? = null, val liveOn: String? = null, val files: List<E2eFile>) {
    fun blobIds(): List<String> = files.flatMap { f -> f.chunks.map { it.id } }.distinct()
    /** 与 [SyncedState] 比较用:只看路径、大小、块 id(块 id 由内容和 K 决定,相同就是同一份)。 */
    fun plainFiles(): List<RecordFile> = files.map { f -> RecordFile(f.path, f.size, f.chunks.map { it.id }) }.sortedBy { it.path }
}

/** 本机缓存的一项:路径大小修改时间都没变就沿用上次算好的块(含块钥)。整个缓存文件由 `huanger-sync` 钥包着。 */
@Serializable
internal data class E2eCachedFile(val size: Long, val mtime: Long, val chunks: List<E2eChunkRef>, val key: String? = null, val kid: String)

internal object RecordE2e {
    const val SCHEMA = 3
    const val CONSENT = "private-backup-e2e-v1"
    const val MAX_BLOBS = 6000
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    fun validPath(p: String) = p.isNotEmpty() && p.length <= RecordChunks.MAX_PATH && !p.startsWith("/") &&
        p.split('/').none { it.isEmpty() || it == "." || it == ".." } && '\n' !in p && '\u0000' !in p

    /** [maxTotal]:这次能传的总大小([RecordChunks.effectiveMaxTotal])。 */
    fun problem(m: E2eManifest, maxTotal: Long = RecordChunks.MAX_TOTAL): String? = when {
        m.files.size > RecordChunks.MAX_FILES -> "文件超过 ${RecordChunks.MAX_FILES} 个"
        m.files.sumOf { it.size } > maxTotal -> RecordChunks.tooLarge(maxTotal)
        m.files.any { !validPath(it.path) } -> "路径不合规"
        m.files.map { it.path }.toSet().size != m.files.size -> "路径重复"
        m.blobIds().size > MAX_BLOBS -> "块超过 $MAX_BLOBS 个"
        else -> null
    }

    fun encodeInner(m: E2eManifest): ByteArray = json.encodeToString(E2eManifest.serializer(), m).toByteArray(Charsets.UTF_8)

    /** 解开的内层清单:`conversation` 必须等于外层,每个文件 `size = Σ n`、除最后一块外 n = 块上限,否则 [E2eFormat]。 */
    fun parseInner(text: String, conversation: String): E2eManifest {
        val m = runCatching { json.decodeFromString(E2eManifest.serializer(), text) }.getOrNull() ?: throw E2eFormat("manifest json")
        if (m.v != 1) throw E2eFormat("manifest version")
        if (m.conversation != conversation) throw E2eFormat("manifest conversation")
        for (f in m.files) {
            if (!validPath(f.path)) throw E2eFormat("manifest path")
            if (f.chunks.sumOf { it.n.toLong() } != f.size) throw E2eFormat("manifest size")
            if (f.chunks.dropLast(1).any { it.n != E2eCodec.CHUNK_PLAIN }) throw E2eFormat("manifest chunk size")
            if (f.chunks.any { !Regex("^[0-9a-f]{64}$").matches(it.id) }) throw E2eFormat("manifest chunk id")
        }
        return m
    }

    fun requestBody(conversation: String, baseRevision: Long?, writtenAt: Long, pinned: Boolean, blobs: List<String>, enc: E2eCodec.Enc): JsonObject = buildJsonObject {
        put("schema", SCHEMA); put("consent", CONSENT); put("conversation", conversation)
        put("baseRevision", baseRevision?.let(::JsonPrimitive) ?: JsonNull)
        put("writtenAt", writtenAt); put("pinned", pinned)
        put("blobs", JsonArray(blobs.map(::JsonPrimitive)))
        put("enc", enc.json())
    }

    /** 从流里读恰好 [size] 字节,按块加密;文件变短了抛 [RecordChangedDuringSync]。 */
    fun chunksOf(keys: E2eCodec.Keys, account: String, input: InputStream, size: Long, path: String): List<E2eChunkRef> {
        val out = ArrayList<E2eChunkRef>()
        val buf = ByteArray(minOf(E2eCodec.CHUNK_PLAIN.toLong(), maxOf(size, 1)).toInt())
        var left = size
        while (left > 0) {
            val want = minOf(left, E2eCodec.CHUNK_PLAIN.toLong()).toInt()
            readFully(input, buf, want, path)
            out += ref(E2eCodec.sealChunk(keys, account, buf, 0, want))
            left -= want
        }
        buf.fill(0)
        return out
    }

    fun chunksOf(keys: E2eCodec.Keys, account: String, data: ByteArray): List<E2eChunkRef> =
        (0 until data.size step E2eCodec.CHUNK_PLAIN).map { off -> ref(E2eCodec.sealChunk(keys, account, data, off, minOf(E2eCodec.CHUNK_PLAIN, data.size - off))) }

    private fun ref(c: E2eCodec.Chunk) = E2eChunkRef(c.id, E2eCodec.b64(c.key), c.plainLen)

    private fun readFully(input: InputStream, buf: ByteArray, want: Int, path: String) {
        var got = 0
        while (got < want) {
            val n = input.read(buf, got, want - got)
            if (n < 0) throw RecordChangedDuringSync(path)
            got += n
        }
    }

    /** 取 [source] 第 [index] 块的明文。 */
    fun plainChunk(source: RecordSource, index: Int): ByteArray {
        val size = E2eCodec.CHUNK_PLAIN
        fun slice(data: ByteArray): ByteArray {
            val off = index.toLong() * size
            if (off >= data.size) throw RecordChangedDuringSync(source.path)
            return data.copyOfRange(off.toInt(), minOf(data.size.toLong(), off + size).toInt())
        }
        return when (source) {
            is RecordSource.Bytes -> slice(source.data)
            is RecordSource.Generated -> slice(source.bytes() ?: throw RecordChangedDuringSync(source.path))
            is RecordSource.Disk -> source.open().use { input ->
                val off = index.toLong() * size
                var skipped = 0L
                while (skipped < off) {
                    val n = input.skip(off - skipped)
                    if (n <= 0) { if (input.read() < 0) throw RecordChangedDuringSync(source.path) else skipped++ } else skipped += n
                }
                val len = minOf(size.toLong(), source.size - off).toInt()
                if (len <= 0) throw RecordChangedDuringSync(source.path)
                ByteArray(len).also { readFully(input, it, len, source.path) }
            }
        }
    }

    /** 重新算出第 [index] 块的密文块并核对 id(确定性加密,同一明文同一块);对不上说明内容变了。 */
    fun block(keys: E2eCodec.Keys, account: String, source: RecordSource, index: Int, expected: String): ByteArray {
        val plain = plainChunk(source, index)
        try {
            val c = E2eCodec.sealChunk(keys, account, plain)
            if (c.id != expected) throw RecordChangedDuringSync(source.path)
            c.key.fill(0)
            return c.block
        } finally { plain.fill(0) }
    }

    /**
     * 算这次要提交的内层清单文件;[cache] 命中且不是刚写的就不读文件。返回(文件, 新缓存)。
     * 缓存只认同一 kid 的(重置换了 K 后全部重算)。
     */
    fun files(keys: E2eCodec.Keys, account: String, sources: List<RecordSource>, cache: Map<String, E2eCachedFile>, now: Long): Pair<List<E2eFile>, Map<String, E2eCachedFile>> {
        val next = HashMap<String, E2eCachedFile>()
        val files = sources.mapNotNull { s ->
            when (s) {
                is RecordSource.Bytes -> E2eFile(s.path, s.data.size.toLong(), chunksOf(keys, account, s.data))
                is RecordSource.Disk -> {
                    val hit = cache[s.path]?.takeIf { it.kid == keys.kid && it.key == null && it.size == s.size && it.mtime == s.mtime && now - s.mtime >= RecordChunks.FRESH_MS }
                    val chunks = hit?.chunks ?: s.open().use { chunksOf(keys, account, it, s.size, s.path) }
                    next[s.path] = E2eCachedFile(s.size, s.mtime, chunks, kid = keys.kid)
                    E2eFile(s.path, s.size, chunks)
                }
                is RecordSource.Generated -> {
                    val hit = cache[s.path]?.takeIf { it.kid == keys.kid && it.key == s.key }
                    if (hit != null) { next[s.path] = hit; E2eFile(s.path, hit.size, hit.chunks) }
                    else s.bytes()?.let { data ->
                        val chunks = chunksOf(keys, account, data)
                        next[s.path] = E2eCachedFile(data.size.toLong(), 0, chunks, s.key, keys.kid)
                        E2eFile(s.path, data.size.toLong(), chunks)
                    }
                }
            }
        }.sortedBy { it.path }
        return files to next
    }

    val cacheSerializer = kotlinx.serialization.builtins.MapSerializer(String.serializer(), E2eCachedFile.serializer())
    val filesSerializer = ListSerializer(E2eFile.serializer())
}

/** 服务端的 schema 3 清单(`GET /backups/:id/manifest`)。 */
internal data class RemoteE2eManifest(val revision: Long, val conversation: String, val writtenAt: Long, val enc: E2eCodec.Enc)
