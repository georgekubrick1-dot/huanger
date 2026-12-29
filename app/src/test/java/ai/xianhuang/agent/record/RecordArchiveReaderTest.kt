package ai.xianhuang.agent.record

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RecordArchiveReaderTest {
    private fun zip(extra: Map<String, String> = emptyMap(), manifest: String = """{"schema":1,"conversationId":"chat-1","title":"测试"}""", conversation: String = """[{"userText":"测试","outcome":"完成","status":"succeeded"}]"""): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, text) in mapOf("manifest.json" to manifest, "conversation.json" to conversation) + extra) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    @Test fun defaultLimitsMatch512MiBAnd10000Entries() {
        assertEquals(512L * 1024 * 1024, RecordArchiveReader.MAX_BYTES)
        assertEquals(10_000, RecordArchiveReader.MAX_ENTRIES)
        assertEquals(200L * 1024 * 1024, RecordArchiveReader.MAX_ENTRY_BYTES)
    }

    @Test fun restoresOnlyAllowedRecordsNotExecutionState() {
        val r = RecordArchiveReader.read(zip(mapOf("runs/run-1/events.jsonl" to "event", "native-traces/run-1/root.pb" to "trace", "attachments/图.png" to "image", "outbox-v3.json" to "never replay")).inputStream())
        assertEquals("chat-1", r.id)
        assertEquals("测试", r.title)
        assertEquals(3, r.files.size)
        assertFalse(r.files.containsKey("outbox-v3.json"))
    }
    @Test fun rejectsTraversalAbsoluteAndBackslash() {
        for (name in listOf("../secret", "/secret", "attachments/../secret", "attachments\\secret", "attachments//secret", "attachments/\u0000secret")) {
            assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.read(zip(mapOf(name to "x")).inputStream()) }
        }
    }
    @Test fun rejectsFutureSchemaUnsafeIdAndBrokenConversation() {
        assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.read(zip(manifest = """{"schema":2,"conversationId":"chat"}""").inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.read(zip(manifest = """{"schema":1,"conversationId":"../chat"}""").inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.read(zip(conversation = "[]").inputStream()) }
    }
    @Test fun limitsUncompressedBytes() {
        assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.read(zip(mapOf("attachments/big" to "a".repeat(10_000))).inputStream(), maxBytes = 1024) }
    }

    @Test fun stopsDecompressingZipBombImmediatelyAtLimit() {
        // 构造 40 MiB 全零的高压缩比 zip-bomb(压缩后仅几十 KiB),设置 maxBytes = 64 KiB 验证流式截断
        val bombUncompressed = 40 * 1024 * 1024
        val compressedOut = ByteArrayOutputStream()
        ZipOutputStream(compressedOut).apply { setLevel(Deflater.BEST_COMPRESSION) }.use { zout ->
            zout.putNextEntry(ZipEntry("manifest.json"))
            zout.write("""{"schema":1,"conversationId":"chat-1","title":"bomb"}""".toByteArray())
            zout.closeEntry()
            zout.putNextEntry(ZipEntry("conversation.json"))
            zout.write("""[{"userText":"测试","outcome":"完成","status":"succeeded"}]""".toByteArray())
            zout.closeEntry()
            zout.putNextEntry(ZipEntry("attachments/bomb.bin"))
            val zeros = ByteArray(64 * 1024)
            repeat(bombUncompressed / zeros.size) { zout.write(zeros) }
            zout.closeEntry()
        }
        val bombZip = compressedOut.toByteArray()
        assertTrue("高压缩比 zip 应小于 200 KiB: actual=${bombZip.size}", bombZip.size < 200 * 1024)

        var compressedBytesRead = 0L
        val countingInput: InputStream = object : FilterInputStream(bombZip.inputStream()) {
            override fun read(): Int = super.read().also { if (it >= 0) compressedBytesRead++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) compressedBytesRead += it }
        }
        val ex = assertThrows(IllegalArgumentException::class.java) {
            RecordArchiveReader.read(countingInput, maxBytes = 64 * 1024L)
        }
        assertEquals("解压记录过大", ex.message)
        // 触达 64 KiB 未压缩上限即抛错中止,不会把整个压缩流读到底
        assertTrue("应在读取远少于整包压缩流时立即阻断: read=$compressedBytesRead total=${bombZip.size}", compressedBytesRead < bombZip.size / 2)
    }

    @Test fun rejectsTooManyEntriesAndSingleEntryOverflow() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zout ->
            zout.putNextEntry(ZipEntry("manifest.json"))
            zout.write("""{"schema":1,"conversationId":"chat-1","title":"t"}""".toByteArray())
            zout.closeEntry()
            zout.putNextEntry(ZipEntry("conversation.json"))
            zout.write("""[{"userText":"测试","outcome":"完成","status":"succeeded"}]""".toByteArray())
            zout.closeEntry()
            for (i in 0 until 5) {
                zout.putNextEntry(ZipEntry("runs/run-1/screens/$i.jpg"))
                zout.write(byteArrayOf(1))
                zout.closeEntry()
            }
        }
        val ex = assertThrows(IllegalArgumentException::class.java) {
            RecordArchiveReader.read(out.toByteArray().inputStream(), maxEntries = 6)
        }
        assertEquals("归档条目重复或过多", ex.message)

        val singleTooBig = assertThrows(IllegalArgumentException::class.java) {
            RecordArchiveReader.read(zip(mapOf("attachments/item" to "x".repeat(4096))).inputStream(), maxBytes = 1024 * 1024, maxEntryBytes = 2048)
        }
        assertEquals("解压记录过大", singleTooBig.message)
    }

    @Test fun readsConversationMetadataSeparately() {
        val r = RecordArchiveReader.read(zip(mapOf("meta/pin" to "123", "meta/topics" to "[]", "meta/turn-topics" to """{"0":0}""", "meta/body" to """{"messages":[]}""", "meta/archive" to "456", "meta/other" to "x")).inputStream())
        assertEquals(mapOf("pin" to "123", "topics" to "[]", "turn-topics" to """{"0":0}""", "body" to """{"messages":[]}""", "archive" to "456"), r.meta)
        assertTrue(r.files.isEmpty())
    }
    @Test fun filesFromManifestFollowSameRules() {
        val conv = """[{"userText":"测试","outcome":"完成","status":"succeeded"}]"""
        val r = RecordArchiveReader.fromFiles(mapOf("manifest.json" to """{"schema":1,"conversationId":"chat-1","title":"t"}""".toByteArray(),
            "conversation.json" to conv.toByteArray(), "runs/run-1/screens/1.jpg" to byteArrayOf(1), "traces/run-1.zip" to byteArrayOf(2),
            "meta/pin" to "1".toByteArray(), "meta/body" to """{"messages":[]}""".toByteArray(), "meta/archive" to "9".toByteArray()))
        assertEquals("chat-1", r.id)
        assertEquals(setOf("runs/run-1/screens/1.jpg"), r.files.keys)
        assertEquals("1", r.meta["pin"])
        assertEquals("""{"messages":[]}""", r.meta["body"])
        assertEquals("9", r.meta["archive"])
        assertThrows(IllegalArgumentException::class.java) {
            RecordArchiveReader.fromFiles(mapOf("../x" to byteArrayOf(1), "conversation.json" to conv.toByteArray()))
        }
    }

    /** 0.7.3.10:大对话拉取时没进内存的文件以临时文件给出;只收恢复时会写的文件,名字与大小照样校验。 */
    @Test fun spilledFilesAreValidatedLikeInMemoryOnes() {
        val dir = java.nio.file.Files.createTempDirectory("spill").toFile()
        try {
            val conv = """[{"userText":"测试","outcome":"完成","status":"succeeded"}]"""
            val base = mapOf("manifest.json" to """{"schema":1,"conversationId":"chat-1","title":"t"}""".toByteArray(), "conversation.json" to conv.toByteArray(),
                "runs/run-1/run.json" to byteArrayOf(1))
            val big = java.io.File(dir, "0").also { it.writeBytes(ByteArray(100) { 7 }) }
            val r = RecordArchiveReader.fromFiles(base, spilled = mapOf("attachments/big.mp4" to big))
            assertEquals(setOf("runs/run-1/run.json"), r.files.keys)
            assertEquals(mapOf("attachments/big.mp4" to big), r.spilled)
            for (bad in listOf("../x", "conversation.json", "meta/pin", "traces/run-1.zip", "runs/run-1/run.json")) {
                assertThrows(bad, IllegalArgumentException::class.java) { RecordArchiveReader.fromFiles(base, spilled = mapOf(bad to big)) }
            }
            assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.fromFiles(base, maxBytes = 150, spilled = mapOf("attachments/big.mp4" to big)) }
            assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.fromFiles(base, maxEntryBytes = 99, spilled = mapOf("attachments/big.mp4" to big)) }
            assertThrows(IllegalArgumentException::class.java) { RecordArchiveReader.fromFiles(base, maxEntries = 3, spilled = mapOf("attachments/big.mp4" to big)) }
        } finally { dir.deleteRecursively() }
    }
}
