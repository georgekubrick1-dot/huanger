package ai.xianhuang.agent.record

import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 晃儿代打电话的号码是**别人的**号码:用户主动上传给开发者的对话、开发版镜像到外部目录的运行记录里,把它中间几位记成 `*`。
 * 本机的记录照原样留(接着说、再拨一次要用;界面显示时另行打码,见 `CallRuntime.maskNumber`)。
 * 只遮这次对话里申报要拨的那几个号码(不管最后拨没拨),别的内容仍按 0721 的决定原样上报。
 *
 * 替换前后字节数一样,所以文件大小、原生轨迹(protobuf)里的长度都不用改。号码可以写成带空格、连字符的分组,
 * 也可以带或不带国家码、开头的 0:按最后 [KEY] 位认。
 */
internal class CalledNumbers(numbers: Collection<String>) {
    private val pattern: Regex? = numbers.map { n -> n.filter { it in '0'..'9' } }.filter { it.length >= MIN }
        .map { it.takeLast(KEY).toList().joinToString("[ -]?") }.distinct()
        .takeIf { it.isNotEmpty() }?.joinToString("|")?.toRegex()

    val isEmpty: Boolean get() = pattern == null

    fun mask(text: String): String = pattern?.replace(text) { m ->
        val digits = m.value.indices.filter { m.value[it] in '0'..'9' }
        val hidden = digits.dropLast(4).takeLast(4).toSet()
        String(CharArray(m.value.length) { if (it in hidden) '*' else m.value[it] })
    } ?: text

    private fun mask(bytes: ByteArray): ByteArray = mask(String(bytes, Charsets.ISO_8859_1)).toByteArray(Charsets.ISO_8859_1)

    /** 边读边遮;每次留 [HOLD] 字节到下一块再放出,号码跨在两块之间也认得出。 */
    fun mask(input: InputStream): InputStream = if (isEmpty) input else object : FilterInputStream(input) {
        private val chunk = ByteArray(CHUNK)
        private var held = ByteArray(0)
        private var ready = ByteArray(0)
        private var at = 0
        private var ended = false

        private fun fill(): Boolean {
            while (at >= ready.size) {
                if (ended) return false
                val n = super.`in`.read(chunk)
                if (n == 0) continue
                ended = n < 0
                val all = mask(if (ended) held else held + chunk.copyOf(n))
                val out = if (ended) all.size else (all.size - HOLD).coerceAtLeast(0)
                ready = all.copyOf(out); held = all.copyOfRange(out, all.size); at = 0
            }
            return true
        }

        override fun read(): Int = if (fill()) ready[at++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val n = minOf(len, ready.size - at)
            System.arraycopy(ready, at, b, off, n)
            at += n
            return n
        }
        override fun skip(n: Long): Long { var left = n; while (left > 0 && read() >= 0) left--; return n - left }
        override fun available(): Int = ready.size - at
        override fun markSupported() = false
    }

    /** 归档里的一个文件:图片和用户自己的附件原样,轨迹包(ZIP)逐个条目遮,其余边读边遮。 */
    fun mask(source: RecordSource): RecordSource = when {
        isEmpty || source.path.startsWith("attachments/") || source.path.substringAfterLast('.').lowercase() in IMAGES -> source
        source is RecordSource.Bytes -> RecordSource.Bytes(source.path, mask(source.data))
        source is RecordSource.Disk -> RecordSource.Disk(source.path, source.size, source.mtime) { mask(source.open()) }
        source is RecordSource.Generated -> RecordSource.Generated(source.path, source.key, streamTo = { out ->
            val tmp = File.createTempFile("called-numbers-", ".zip")
            try {
                val made = tmp.outputStream().buffered().use(source::writeTo)
                if (made) ZipInputStream(tmp.inputStream().buffered()).use { zin ->
                    val zout = ZipOutputStream(out)
                    generateSequence { zin.nextEntry }.forEach { e ->
                        zout.putNextEntry(ZipEntry(e.name).apply { time = 0L })
                        mask(object : FilterInputStream(zin) { override fun close() = Unit }).copyTo(zout)
                        zout.closeEntry()
                    }
                    zout.finish()
                }
                made
            } finally { tmp.delete() }
        })
        else -> source
    }

    /** 就地遮一个文本文件(镜像出去的 events.jsonl、run.json)。 */
    fun maskFile(file: File) {
        if (isEmpty || !file.isFile) return
        val out = ByteArrayOutputStream()
        mask(file.inputStream()).use { it.copyTo(out) }
        file.writeBytes(out.toByteArray())
    }

    companion object {
        private const val DIAL = "phone_call_dial"
        /** 按最后几位认:去掉国家码和开头的 0 之后,各地手机号都至少有这么多位。 */
        private const val KEY = 9
        private const val MIN = 7
        private const val HOLD = 32
        private const val CHUNK = 64 * 1024
        private val IMAGES = setOf("jpg", "jpeg", "png", "webp")

        /** 这些运行记录(events.jsonl)里申报要拨的号码。 */
        fun of(events: List<File>): CalledNumbers = CalledNumbers(events.filter { it.isFile }.flatMap { f ->
            f.useLines { lines -> lines.filter { DIAL in it }.mapNotNull(::number).toList() }
        }.distinct())

        private fun number(line: String): String? = runCatching {
            val e = RunEvent.decode(line) as? RunEvent.ModelReply ?: return null
            if (e.tool != DIAL) return null
            ((Json.parseToJsonElement(e.argsJson.orEmpty()) as? JsonObject)?.get("number") as? JsonPrimitive)?.contentOrNull
        }.getOrNull()
    }
}
