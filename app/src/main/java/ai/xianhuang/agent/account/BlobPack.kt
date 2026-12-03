package ai.xianhuang.agent.account

import java.nio.ByteBuffer

/**
 * 块打包上传的二进制格式(0.6.16.1,后端 `apps/api/src/modules/huanger/records/blob-pack.ts`,大端):
 * `"HBP1"` + 块数 uint32 + 每块(sha256 32 字节原始摘要 + 大小 uint32) + 按顺序拼接的内容。
 * 一包最多 [MAX_ITEMS] 块、内容合计不超过 [MAX_DATA_BYTES]。
 */
internal object BlobPack {
    const val MAX_ITEMS = 1000
    const val MAX_DATA_BYTES = RecordChunks.CHUNK_BYTES
    /** 小于这个大小的块才打包;更大的块本身已经能跑满上行,照旧单块 PUT。 */
    const val SMALL_BYTES = 1024 * 1024
    private val MAGIC = "HBP1".toByteArray(Charsets.US_ASCII)

    fun encode(items: List<Pair<String, ByteArray>>): ByteArray {
        require(items.size in 1..MAX_ITEMS)
        val data = items.sumOf { it.second.size.toLong() }
        require(data <= MAX_DATA_BYTES) { "pack too large" }
        val buf = ByteBuffer.allocate(8 + items.size * 36 + data.toInt())
        buf.put(MAGIC).putInt(items.size)
        for ((hash, bytes) in items) {
            require(hash.length == 64 && bytes.isNotEmpty())
            for (i in 0 until 32) buf.put(hash.substring(i * 2, i * 2 + 2).toInt(16).toByte())
            buf.putInt(bytes.size)
        }
        for ((_, bytes) in items) buf.put(bytes)
        return buf.array()
    }

    /** 把要传的块按顺序分成若干包:每包 ≤ [MAX_ITEMS] 块、≤ [MAX_DATA_BYTES] 字节。[size] 给出每块大小。 */
    fun <T> batches(todo: List<T>, size: (T) -> Long, maxItems: Int = MAX_ITEMS, maxBytes: Long = MAX_DATA_BYTES.toLong()): List<List<T>> {
        val out = ArrayList<List<T>>()
        var cur = ArrayList<T>(); var bytes = 0L
        for (t in todo) {
            val n = size(t)
            if (cur.isNotEmpty() && (cur.size >= maxItems || bytes + n > maxBytes)) { out += cur; cur = ArrayList(); bytes = 0 }
            cur += t; bytes += n
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }
}
