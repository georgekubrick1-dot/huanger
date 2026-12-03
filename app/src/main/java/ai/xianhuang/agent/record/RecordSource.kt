package ai.xianhuang.agent.record

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * 对话归档里的一个文件(整份 ZIP 导出与 v2 增量同步共用同一集合,路径一样)。
 * - [Bytes]:现生成的小内容(正文、元数据、清单),每次直接用;
 * - [Disk]:盘上的文件(截图、运行事件、原生轨迹、附件),按 (路径, 大小, 修改时间) 缓存哈希;
 * - [Generated]:由别的文件现算出来的(OTLP 轨迹包),[key] 是来源文件的指纹,来源没变就沿用缓存的哈希;
 *   整份导出直接经 [writeTo] 或 [openStream] 流式写出,不把大体积字节数组常驻堆内存;
 *   增量同步在缓存未命中时按需调用 [bytes] 生成一次,算哈希和上传用同一份。
 */
sealed interface RecordSource {
    val path: String
    class Bytes(override val path: String, val data: ByteArray) : RecordSource
    class Disk(override val path: String, val size: Long, val mtime: Long, val open: () -> InputStream) : RecordSource
    class Generated(
        override val path: String,
        val key: String,
        private val streamTo: ((OutputStream) -> Boolean)? = null,
        private val produce: (() -> ByteArray?)? = null,
    ) : RecordSource {
        constructor(path: String, key: String, produce: () -> ByteArray?) : this(path, key, null, produce)

        private var memo: ByteArray? = null
        private var made = false

        /** 流式写出内容到 [output];来源已不在时返回 false 且不写入任何字节。 */
        fun writeTo(output: OutputStream): Boolean {
            synchronized(this) { if (made) { val b = memo ?: return false; output.write(b); return true } }
            if (streamTo != null) return streamTo.invoke(output)
            val b = bytes() ?: return false
            output.write(b)
            return true
        }

        /**
         * 打开流式读取视图(附带精确字节数);当尚未缓存在内存且提供了 [tempDir] 时落临时文件再流式读回並自动删除,
         * 避免大轨迹包整块驻留堆内存。来源已不在时返回 null。
         */
        fun openStream(tempDir: File? = null): Pair<Long, InputStream>? {
            synchronized(this) { if (made) return memo?.let { it.size.toLong() to it.inputStream() } }
            if (streamTo != null && tempDir != null) {
                tempDir.mkdirs()
                val tmp = File.createTempFile("record-gen-", ".tmp", tempDir)
                var ok = false
                try {
                    ok = tmp.outputStream().use { streamTo.invoke(it) }
                    if (!ok) return null
                    val len = tmp.length()
                    val raw = tmp.inputStream()
                    return len to object : FilterInputStream(raw) {
                        override fun close() {
                            try { super.close() } finally { tmp.delete() }
                        }
                    }
                } finally {
                    if (!ok) tmp.delete()
                }
            }
            return bytes()?.let { it.size.toLong() to it.inputStream() }
        }

        /** 生成的内容;来源已不在时为 null。 */
        @Synchronized fun bytes(): ByteArray? {
            if (!made) {
                memo = when {
                    produce != null -> produce.invoke()
                    streamTo != null -> {
                        val out = ByteArrayOutputStream()
                        if (streamTo.invoke(out)) out.toByteArray() else null
                    }
                    else -> null
                }
                made = true
            }
            return memo
        }

        @Synchronized fun produced(): Boolean = made
    }
}
