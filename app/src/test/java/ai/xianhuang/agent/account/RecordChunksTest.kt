package ai.xianhuang.agent.account

import ai.xianhuang.agent.record.RecordSource
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class RecordChunksTest {
    private val mib = RecordChunks.CHUNK_BYTES

    @Test fun splitsAtEightMiB() {
        val data = ByteArray(mib + 1) { (it % 251).toByte() }
        val chunks = RecordChunks.chunksOf(data)
        assertEquals(2, chunks.size)
        assertEquals(RecordChunks.sha256(data, 0, mib), chunks[0])
        assertEquals(RecordChunks.sha256(byteArrayOf(data[mib])), chunks[1])
        assertEquals(chunks, RecordChunks.chunksOf(ByteArrayInputStream(data), data.size.toLong(), "x"))
        assertTrue(chunks.all { Regex("[0-9a-f]{64}").matches(it) })
    }

    @Test fun emptyFileHasNoChunks() {
        assertEquals(emptyList<String>(), RecordChunks.chunksOf(ByteArray(0)))
        val (files, _) = RecordChunks.manifest(listOf(RecordSource.Bytes("a", ByteArray(0))), emptyMap(), 0)
        assertEquals(listOf(RecordFile("a", 0, emptyList())), files)
    }

    @Test fun exactMultipleHasNoEmptyTail() = assertEquals(1, RecordChunks.chunksOf(ByteArray(mib)).size)

    @Test fun readChunkChecksHash() {
        val data = ByteArray(mib + 10) { it.toByte() }
        val src = RecordSource.Disk("f", data.size.toLong(), 0) { ByteArrayInputStream(data) }
        val chunks = RecordChunks.chunksOf(data)
        assertArrayEquals(data.copyOfRange(mib, data.size), RecordChunks.readChunk(src, 1, chunks[1]))
        assertThrows(RecordChangedDuringSync::class.java) { RecordChunks.readChunk(src, 1, chunks[0]) }
        val shorter = RecordSource.Disk("f", data.size.toLong(), 0) { ByteArrayInputStream(data.copyOf(mib)) }
        assertThrows(RecordChangedDuringSync::class.java) { RecordChunks.readChunk(shorter, 1, chunks[1]) }
    }

    @Test fun cacheHitDoesNotReadFile() {
        var opened = 0
        val bytes = "screen".toByteArray()
        fun src(mtime: Long) = RecordSource.Disk("runs/r/screens/1.jpg", bytes.size.toLong(), mtime) { opened++; ByteArrayInputStream(bytes) }
        val now = 100_000L
        val (first, cache) = RecordChunks.manifest(listOf(src(1_000)), emptyMap(), now)
        assertEquals(1, opened)
        val (second, cache2) = RecordChunks.manifest(listOf(src(1_000)), cache, now)
        assertEquals(1, opened)
        assertEquals(first, second)
        assertEquals(cache, cache2)
        // 修改时间变了:重算
        RecordChunks.manifest(listOf(src(2_000)), cache, now)
        assertEquals(2, opened)
    }

    @Test fun freshFilesAreRehashed() {
        var opened = 0
        val bytes = "x".toByteArray()
        val src = RecordSource.Disk("f", 1, 99_000) { opened++; ByteArrayInputStream(bytes) }
        val (_, cache) = RecordChunks.manifest(listOf(src), emptyMap(), 100_000)
        RecordChunks.manifest(listOf(src), cache, 100_000)
        assertEquals("刚写(2 秒内)的文件不信缓存", 2, opened)
    }

    @Test fun cacheDropsRemovedPaths() {
        val a = RecordSource.Disk("a", 1, 0) { ByteArrayInputStream(byteArrayOf(1)) }
        val b = RecordSource.Disk("b", 1, 0) { ByteArrayInputStream(byteArrayOf(2)) }
        val (_, cache) = RecordChunks.manifest(listOf(a, b), emptyMap(), 10_000)
        val (_, next) = RecordChunks.manifest(listOf(a), cache, 10_000)
        assertEquals(setOf("a"), next.keys)
    }

    @Test fun generatedUsesKey() {
        var made = 0
        fun gen(key: String) = RecordSource.Generated("traces/r.zip", key) { made++; byteArrayOf(1, 2, 3) }
        val (f1, cache) = RecordChunks.manifest(listOf(gen("k1")), emptyMap(), 0)
        RecordChunks.manifest(listOf(gen("k1")), cache, 0)
        assertEquals(1, made)
        val (f3, _) = RecordChunks.manifest(listOf(gen("k2")), cache, 0)
        assertEquals(2, made)
        assertEquals(f1, f3)
    }

    @Test fun compareIgnoresOrder() {
        val a = RecordFile("a", 1, listOf("h1")); val b = RecordFile("b", 2, listOf("h2"))
        assertTrue(RecordChunks.same(listOf(a, b), listOf(b, a)))
        assertFalse(RecordChunks.same(listOf(a, b), listOf(a, b.copy(chunks = listOf("h3")))))
        assertFalse(RecordChunks.same(listOf(a), listOf(a, b)))
    }

    @Test fun pathsKeepArchiveNamesAndEncodeOthers() {
        for (p in listOf("conversation.json", "meta/topics", "runs/r1/screens/0001.jpg", "native-traces/r1/spans/ab.pb", "traces/r1.zip")) {
            assertEquals(p, RecordChunks.encodePath(p))
        }
        val odd = "attachments/报价 单(1).pdf"
        val enc = RecordChunks.encodePath(odd)
        assertTrue(enc, RecordChunks.validPath(enc))
        assertTrue(enc.startsWith("attachments/="))
        assertEquals(odd, RecordChunks.decodePath(enc))
        assertEquals("=x", RecordChunks.decodePath(RecordChunks.encodePath("=x")))
    }

    @Test fun limits() {
        assertNull(RecordChunks.problem(listOf(RecordFile("a", 1, listOf("h")))))
        assertNotNull(RecordChunks.problem(listOf(RecordFile("a", RecordChunks.MAX_TOTAL + 1, emptyList()))))
        // 0.7.3.10:App 自己的上限 200 MiB,实际按服务端报的单条上限取小的;老后端不报按 64 MiB
        val mib = 1024L * 1024
        assertEquals(200 * mib, RecordChunks.MAX_TOTAL)
        assertEquals(64 * mib, RecordChunks.effectiveMaxTotal(null))
        assertEquals(64 * mib, RecordChunks.effectiveMaxTotal(0))
        assertEquals(64 * mib, RecordChunks.effectiveMaxTotal(64 * mib))
        assertEquals(200 * mib, RecordChunks.effectiveMaxTotal(200 * mib))
        assertEquals(200 * mib, RecordChunks.effectiveMaxTotal(512 * mib))
        assertEquals(100 * mib, RecordChunks.effectiveMaxTotal(100 * mib))
        val seventy = listOf(RecordFile("a", 70 * mib, emptyList()))
        assertNull(RecordChunks.problem(seventy))
        assertEquals("此对话可用记录超过 64 MiB 上限", RecordChunks.problem(seventy, RecordChunks.effectiveMaxTotal(null)))
        assertEquals("此对话可用记录超过 200 MiB 上限", RecordChunks.problem(listOf(RecordFile("a", 200 * mib + 1, emptyList()))))
        val e2e = E2eManifest(conversation = "c", device = "d", files = listOf(E2eFile("a", 70 * mib, emptyList())))
        assertNull(RecordE2e.problem(e2e))
        assertEquals("此对话可用记录超过 64 MiB 上限", RecordE2e.problem(e2e, 64 * mib))
        assertNotNull(RecordChunks.problem(List(RecordChunks.MAX_FILES + 1) { RecordFile("f$it", 0, emptyList()) }))
        assertNotNull(RecordChunks.problem(listOf(RecordFile("../a", 0, emptyList()))))
        assertNotNull(RecordChunks.problem(listOf(RecordFile("/a", 0, emptyList()))))
    }

    /** 后端收紧:chunks 个数 = ⌈size / 8 MiB⌉,除最后一块外每块正好 8 MiB(否则 400 bad chunks / size mismatch)。 */
    @Test fun strictFixedChunking() {
        for (size in listOf(1, mib - 1, mib, mib + 1, 2 * mib + 5)) {
            val data = ByteArray(size) { (it * 31).toByte() }
            val src = RecordSource.Disk("f", size.toLong(), 0) { ByteArrayInputStream(data) }
            val (files, _) = RecordChunks.manifest(listOf(src), emptyMap(), 10_000)
            val f = files.single()
            assertEquals(size.toLong(), f.size)
            assertEquals("size=$size", (size + mib - 1) / mib, f.chunks.size)
            val parts = f.chunks.mapIndexed { i, h -> RecordChunks.readChunk(src, i, h) }
            parts.dropLast(1).forEach { assertEquals(mib, it.size) }
            assertEquals(size.toLong(), parts.sumOf { it.size.toLong() })
            assertArrayEquals(data, parts.reduce { a, b -> a + b })
        }
    }
}
