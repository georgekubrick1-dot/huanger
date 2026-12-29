package ai.xianhuang.agent.record

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 上传给开发者的副本、镜像到外部目录的运行记录:晃儿代打电话的号码中间几位遮住,别的原样。号码都是虚构的示例号。 */
class CalledNumbersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val called = CalledNumbers(listOf("13800138000"))

    private fun events(): File = tmp.newFile().apply {
        writeText(listOf(
            """{"type":"task_started","atMs":1,"goal":"给张同学打电话，电话 138 0013 8000","model":"m"}""",
            """{"type":"model_reply","atMs":2,"step":1,"text":"","tool":"phone_call_dial","argsJson":"{\"number\":\"13800138000\",\"goal\":\"确认到岗时间\"}","inputTokens":1,"outputTokens":1,"cachedTokens":0}""",
            """{"type":"confirmation","atMs":3,"action":"other","target":"13800138000","content":"确认到岗时间"}""",
            """{"type":"model_reply","atMs":4,"step":2,"text":"客服电话 13900139000","tool":"phone_type_text","argsJson":"{\"text\":\"13900139000\"}","inputTokens":1,"outputTokens":1,"cachedTokens":0}""",
        ).joinToString("\n") + "\n")
    }

    @Test fun everyWayOfWritingTheCalledNumberIsMaskedAndNothingElse() {
        assertEquals("138****8000", called.mask("13800138000"))
        assertEquals("138 **** 8000", called.mask("138 0013 8000"))
        assertEquals("+86138-****-8000", called.mask("+86138-0013-8000"))
        assertEquals("客服电话 13900139000", called.mask("客服电话 13900139000"))
        val au = CalledNumbers(listOf("+61 412 345 678"))
        assertEquals("04****5678", au.mask("0412345678"))
        assertEquals("+61 4** **5 678", au.mask("+61 412 345 678"))
        assertTrue("没有要拨的号码就什么都不动", CalledNumbers(emptyList()).isEmpty)
    }

    @Test fun numbersComeFromTheDialRequestsOfTheRun() {
        val f = events()
        val n = CalledNumbers.of(listOf(f, File(tmp.root, "missing.jsonl")))
        n.maskFile(f)
        val text = f.readText()
        assertFalse(text, "13800138000" in text || "138 0013 8000" in text)
        assertTrue("别的号码按 0721 的决定原样", "13900139000" in text)
        assertEquals(4, f.readLines().size)
    }

    @Test fun numberAcrossTwoReadsIsStillMaskedAndLengthsStay() {
        for (pad in listOf(0, 65_536 - 5, 65_536 - 11, 65_536 - 33, 131_072 - 3)) {
            val raw = ("x".repeat(pad) + "13800138000" + "y".repeat(40)).toByteArray()
            val masked = called.mask(raw.inputStream()).readBytes()
            assertEquals("x".repeat(pad) + "138****8000" + "y".repeat(40), String(masked))
        }
    }

    @Test fun archiveFilesAreMaskedButPicturesAndAttachmentsAreLeftAlone() {
        val shot = RecordSource.Bytes("runs/r1/screens/0001.jpg", byteArrayOf(1))
        assertSame(shot, called.mask(shot))
        val file = RecordSource.Bytes("attachments/名单.txt", "13800138000".toByteArray())
        assertSame(file, called.mask(file))
        val disk = called.mask(RecordSource.Disk("native-traces/r1/calls/00001.json", 11, 0) { "13800138000".byteInputStream() }) as RecordSource.Disk
        assertEquals("138****8000", disk.open().use { it.readBytes().decodeToString() })
        // 轨迹包:里面的条目逐个遮,非文本字节不动
        val binary = ByteArray(256) { it.toByte() }
        val zip = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { z ->
                z.putNextEntry(ZipEntry("trace.pb")); z.write(binary); z.write("13800138000".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("requests/a.json")); z.write("138-0013-8000".toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        val made = called.mask(RecordSource.Generated("traces/r1.zip", "k", streamTo = { it.write(zip); true })) as RecordSource.Generated
        ZipInputStream(made.bytes()!!.inputStream()).use { z ->
            assertEquals("trace.pb", z.nextEntry!!.name)
            assertArrayEquals(binary + "138****8000".toByteArray(), z.readBytes())
            z.nextEntry
            assertEquals("138-****-8000", z.readBytes().decodeToString())
        }
    }
}
