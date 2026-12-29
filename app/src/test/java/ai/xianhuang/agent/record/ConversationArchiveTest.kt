package ai.xianhuang.agent.record

import ai.xianhuang.agent.account.DeveloperArchiveUncompressedTooLarge
import ai.xianhuang.agent.account.DeveloperZipTooLarge
import ai.xianhuang.agent.account.RecordCloud
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.util.Base64
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ConversationArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 流式按固定模式生成 [totalBytes] 字节数据,全程不分配大数组。 */
    private class PatternInputStream(private val totalBytes: Long) : InputStream() {
        private var pos = 0L
        private val line = "{\"event\":\"step\",\"index\":123456,\"message\":\"synthetic-trace-line-for-streaming-archive-test\"}\n".toByteArray()

        override fun read(): Int {
            if (pos >= totalBytes) return -1
            val b = line[(pos % line.size).toInt()].toInt() and 0xff
            pos++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= totalBytes) return -1
            val toRead = minOf(len.toLong(), totalBytes - pos).toInt()
            var written = 0
            while (written < toRead) {
                val idx = (pos % line.size).toInt()
                val chunk = minOf(toRead - written, line.size - idx)
                System.arraycopy(line, idx, b, off + written, chunk)
                pos += chunk
                written += chunk
            }
            return toRead
        }
    }

    private fun baseSources(extra: List<RecordSource>): List<RecordSource> = listOf(
        RecordSource.Bytes("conversation.json", """[{"userText":"长对话回归","outcome":"完成","status":"succeeded"}]""".toByteArray()),
        RecordSource.Bytes("manifest.json", """{"schema":1,"conversationId":"conv-75m","title":"75MiB测试"}""".toByteArray()),
    ) + extra

    @Test fun constantsMatch512MiBAnd10000Entries() {
        assertEquals(512L * 1024 * 1024, ConversationArchive.MAX_BYTES)
        assertEquals(10_000, ConversationArchive.MAX_ENTRIES)
        assertEquals(8 * 1024, ConversationArchive.STREAM_BUFFER_BYTES)
        assertEquals("此对话可用记录超过 512 MiB 解压上限", ConversationArchive.LIMIT_NOTE)
    }

    @Test fun streamsOver64MiBArchiveExportAndReadsBackSuccessfully() {
        // 75 MiB 高可压缩运行事件与嵌套轨迹(超过旧 64 MiB 解压上限,但在新 512 MiB 内,且压缩后远小于 40 MiB)
        val eventsBytes = 50L * 1024 * 1024
        val generatedTraceBytes = 25L * 1024 * 1024
        val sources = baseSources(listOf(
            RecordSource.Disk("runs/run-1/events.jsonl", eventsBytes, 1000L) { PatternInputStream(eventsBytes) },
            RecordSource.Generated("traces/run-1.zip", "trace-key-1", streamTo = { out ->
                ConversationArchive.streamStableTraceZip(tmp.root, out) { rawOut ->
                    ZipOutputStream(rawOut).use { z ->
                        z.putNextEntry(ZipEntry("requests/span1.txt"))
                        val buf = ByteArray(8192)
                        val src = PatternInputStream(generatedTraceBytes)
                        while (true) {
                            val n = src.read(buf)
                            if (n < 0) break
                            z.write(buf, 0, n)
                        }
                        z.closeEntry()
                    }
                }
                true
            }),
        ))

        val destZip = File(tmp.root, "export-75m.zip")
        ConversationArchive.writeArchiveToFile(sources, destZip, tempDir = tmp.root)
        assertTrue(destZip.isFile && destZip.length() > 0)
        // 75 MiB JSON 压缩后小于 2 MiB,因此单次问题上报的 40 MiB 压缩上限完全放行!
        RecordCloud.checkCompressedZipSize(destZip)
        assertTrue("75 MiB 可压缩记录压缩包应远小于 40 MiB: actual=${destZip.length()}", destZip.length() < 5L * 1024 * 1024)
        // 临时目录中无残留的中间文件
        assertTrue(tmp.root.listFiles().orEmpty().none { it.name.startsWith("record-gen-") || it.name.startsWith("trace-raw-") })

        // 验证 RecordArchiveReader 默认上限(512 MiB)可正常读取该 >64 MiB 归档
        val restored = destZip.inputStream().buffered().use { RecordArchiveReader.read(it) }
        assertEquals("conv-75m", restored.id)
        assertEquals("75MiB测试", restored.title)
        assertEquals(eventsBytes, restored.files.getValue("runs/run-1/events.jsonl").size.toLong())

        // 验证嵌套 traces/run-1.zip 条目时间戳已稳定归零
        ZipInputStream(destZip.inputStream().buffered()).use { zin ->
            var foundNested = false
            while (true) {
                val e = zin.nextEntry ?: break
                if (e.name == "traces/run-1.zip") {
                    foundNested = true
                    val inner = ZipInputStream(zin)
                    val innerEntry = inner.nextEntry
                    assertNotNull(innerEntry)
                    assertEquals("requests/span1.txt", innerEntry!!.name)
                    assertEquals(0L, innerEntry.time)
                }
            }
            assertTrue(foundNested)
        }
    }

    @Test fun blocksExactUncompressedByteOverflowDuringStreamAndCleansUpOutputFile() {
        val declared = 128 * 1024L
        // 故意构造流实际吐出字节数超过声明长度(或累计超过 maxBytes)的场景,验证流式计数即时阻断并清理残缺文件
        val lyingStreamSource = RecordSource.Disk("runs/run-1/events.jsonl", 1024L, 0L) { PatternInputStream(declared) }
        val outZip = File(tmp.root, "overflow.zip")
        val ex = assertThrows(IllegalStateException::class.java) {
            ConversationArchive.writeArchiveToFile(baseSources(listOf(lyingStreamSource)), outZip, maxBytes = 64 * 1024L, tempDir = tmp.root)
        }
        assertTrue(ex.message!!.contains("解压上限"))
        assertFalse("超限中止后不得残留不完整的 zip 文件", outZip.exists())

        // 超过默认 512 MiB 常量声明时直接拦截并给出 512 MiB 提示
        val over512m = RecordSource.Disk("runs/run-1/events.jsonl", ConversationArchive.MAX_BYTES + 1, 0L) {
            error("预先发现超过 512 MiB 时不应再打开文件流")
        }
        val ex512 = assertThrows(IllegalStateException::class.java) {
            ConversationArchive.writeArchiveToFile(baseSources(listOf(over512m)), outZip, tempDir = tmp.root)
        }
        assertEquals(ConversationArchive.LIMIT_NOTE, ex512.message)
        assertFalse(outZip.exists())

        // 附件超限时保持原有附件提示语义
        val hugeAttachment = RecordSource.Disk("attachments/video.mp4", ConversationArchive.MAX_BYTES + 1, 0L) {
            error("不应打开超限附件")
        }
        val exAtt = assertThrows(IllegalStateException::class.java) {
            ConversationArchive.writeArchiveToFile(baseSources(listOf(hugeAttachment)), outZip, tempDir = tmp.root)
        }
        assertEquals("附件超过归档上限", exAtt.message)
    }

    @Test fun enforcesMaxEntriesAndPathSafetyWhenWritingArchive() {
        val many = (0 until 12).map { RecordSource.Bytes("runs/run-1/screens/$it.jpg", byteArrayOf(1)) }
        val outZip = File(tmp.root, "many.zip")
        val ex = assertThrows(IllegalStateException::class.java) {
            ConversationArchive.writeArchiveToFile(baseSources(many), outZip, maxEntries = 10, tempDir = tmp.root)
        }
        assertTrue(ex.message!!.contains("上限"))
        assertFalse(outZip.exists())

        val unsafe = baseSources(listOf(RecordSource.Bytes("../escape.txt", byteArrayOf(1))))
        assertThrows(IllegalStateException::class.java) {
            ConversationArchive.writeArchiveToFile(unsafe, outZip, tempDir = tmp.root)
        }
        assertFalse(outZip.exists())
    }

    @Test fun developerUploadTempArchiveDistinguishesUncompressed512MiBFromCompressed40MiBAndStreamsCanonicalBase64() {
        val cache = File(tmp.root, "cache")

        // 1) 未压缩超过上限:createArchiveTempFile 抛 DeveloperArchiveUncompressedTooLarge 且不留临时文件
        assertThrows(DeveloperArchiveUncompressedTooLarge::class.java) {
            RecordCloud.createArchiveTempFile(cache) { out ->
                ConversationArchive.writeArchive(
                    baseSources(listOf(RecordSource.Disk("runs/r/events.jsonl", ConversationArchive.MAX_BYTES + 1, 0L) { PatternInputStream(1) })),
                    out,
                )
            }
        }
        assertTrue("失败后 cacheDir 不得残留 devreport-*.zip", cache.listFiles().orEmpty().isEmpty())

        // 2) 未压缩在 512 MiB 内但不可压缩数据使 zip 超过上限:checkCompressedZipSize 抛 DeveloperZipTooLarge
        //    整包上传(老后端)的上限是 40 MiB;分块上传(0.7.3.10)是 200 MiB,40 MiB 多一点的在它那里放行
        val fakeBigZip = File(tmp.root, "incompressible.zip")
        java.io.RandomAccessFile(fakeBigZip, "rw").use { it.setLength(RecordCloud.LEGACY_DEVELOPER_ZIP_MAX_BYTES + 1) }
        val zipEx = assertThrows(DeveloperZipTooLarge::class.java) {
            RecordCloud.checkCompressedZipSize(fakeBigZip, RecordCloud.LEGACY_DEVELOPER_ZIP_MAX_BYTES)
        }
        assertTrue(zipEx.message!!.contains("40 MiB"))
        assertEquals(RecordCloud.LEGACY_DEVELOPER_ZIP_MAX_BYTES, zipEx.maxZipBytes)
        RecordCloud.checkCompressedZipSize(fakeBigZip)
        java.io.RandomAccessFile(fakeBigZip, "rw").use { it.setLength(RecordCloud.DEVELOPER_ZIP_MAX_BYTES + 1) }
        val chunkedEx = assertThrows(DeveloperZipTooLarge::class.java) { RecordCloud.checkCompressedZipSize(fakeBigZip) }
        assertTrue(chunkedEx.message!!.contains("200 MiB"))
        fakeBigZip.delete()

        // 3) 校验流式 Base64 JSON 请求体字节级精确性与解码一致性(覆盖跨 12 KiB 块的随机长度)
        val rawPayload = ByteArray(25_007).also { Random(42).nextBytes(it) }
        val okZip = RecordCloud.createArchiveTempFile(cache) { it.write(rawPayload) }
        try {
            RecordCloud.checkCompressedZipSize(okZip)
            val body = RecordCloud.streamingArchiveJsonBody(okZip, "developer-once-v1", "conv-123")
            val sink = Buffer()
            body.writeTo(sink)
            assertEquals("contentLength 必须与实际流式写出的字节数完全一致", body.contentLength(), sink.size)
            val json = Json.parseToJsonElement(sink.readUtf8()).jsonObject
            assertEquals(1, json["schema"]!!.jsonPrimitive.content.toInt())
            assertEquals("developer-once-v1", json["consent"]!!.jsonPrimitive.content)
            assertEquals("conv-123", json["conversation"]!!.jsonPrimitive.content)
            val b64 = json["archive"]!!.jsonPrimitive.content
            assertArrayEquals(rawPayload, Base64.getDecoder().decode(b64))
        } finally {
            okZip.delete()
        }
        assertFalse(okZip.exists())
    }
}
