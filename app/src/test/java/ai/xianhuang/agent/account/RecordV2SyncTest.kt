package ai.xianhuang.agent.account

import ai.xianhuang.agent.record.RecordSource
import org.junit.Assert.*
import org.junit.Test

class RecordV2SyncTest {
    /** 假服务端:按契约记块、清单和 revision,并记下每个请求。 */
    private class FakeApi : RecordV2Api {
        val blobs = HashMap<String, ByteArray>()
        var revision: Long? = null
        var files: List<RecordFile> = emptyList()
        val calls = ArrayList<String>()
        var failPutAfter = Int.MAX_VALUE
        var hideOnce: List<String> = emptyList()
        var missing404 = false
        /** 每次上传块时后端回的 evicted;记下每次带的 conversation。 */
        var evictPerPut = 0
        val conversations = ArrayList<String?>()

        override fun missing(hashes: List<String>): List<String> {
            calls += "missing"
            if (missing404) throw RecordV2Unavailable()
            return hashes.distinct().filter { it !in blobs }
        }
        override fun putBlob(hash: String, data: ByteArray, conversation: String?): Int {
            calls += "put:$hash"
            conversations += conversation
            if (failPutAfter-- <= 0) throw java.io.IOException("network")
            assertEquals(hash, RecordChunks.sha256(data))
            blobs[hash] = data
            return evictPerPut
        }
        /** null = 后端没有打包接口(404);否则按契约收下,记下每包块数。 */
        var packSupported: Boolean = false
        val packs = java.util.Collections.synchronizedList(ArrayList<Int>())
        override fun putPack(items: List<Pair<String, ByteArray>>, conversation: String?): Int {
            synchronized(calls) { calls += "pack:${items.size}" }
            if (!packSupported) throw BlobPackUnavailable()
            if (failPutAfter-- <= 0) throw java.io.IOException("network")
            packs += items.size
            synchronized(blobs) { items.forEach { (h, d) -> assertEquals(h, RecordChunks.sha256(d)); blobs[h] = d } }
            return evictPerPut
        }
        override fun putManifest(id: String, conversation: String, baseRevision: Long?, files: List<RecordFile>): Long {
            calls += "manifest:$baseRevision"
            if (baseRevision != revision) throw RevisionConflict(revision)
            if (hideOnce.isNotEmpty()) { val m = hideOnce; hideOnce = emptyList(); m.forEach(blobs::remove); throw MissingBlobs(m) }
            val gone = files.flatMap { it.chunks }.filter { it !in blobs }
            if (gone.isNotEmpty()) throw MissingBlobs(gone)
            revision = (revision ?: 0) + 1; this.files = files
            return revision!!
        }
        override fun getManifest(id: String): RemoteManifest? { calls += "get"; return revision?.let { RemoteManifest(it, files) } }
        override fun getBlob(hash: String): ByteArray = blobs.getValue(hash)
    }

    private fun sources(vararg pairs: Pair<String, String>) = pairs.map { (p, t) -> RecordSource.Bytes(p, t.toByteArray()) }
    private fun files(s: List<RecordSource>) = RecordChunks.manifest(s, emptyMap(), 0).first
    private fun run(api: FakeApi, s: List<RecordSource>, last: SyncedState?, force: Boolean = false) =
        RecordV2Sync(api).sync("snap", "conv", s.associateBy { it.path }, files(s), last, force)

    @org.junit.Before fun resetPack() = RecordV2Sync.resetPackRoute()

    private fun many(n: Int) = (0 until n).map { RecordSource.Bytes("runs/r/f$it.json", "body-$it".toByteArray()) }

    @Test fun smallChunksGoInPacksNotOneRequestEach() {
        val api = FakeApi().apply { packSupported = true }
        val s = many(2500) + RecordSource.Bytes("big.zip", ByteArray(BlobPack.SMALL_BYTES + 1) { 7 })
        var last = 0L to 0L
        val r = RecordV2Sync(api).sync("snap", "conv", s.associateBy { it.path }, files(s), null) { a, b -> last = a to b } as RecordV2Sync.Result.Committed
        assertEquals(1L, r.revision)
        // 2500 个小块 → 3 包(每包 ≤1000);大块单独 PUT
        assertEquals(listOf(1000, 1000, 500), api.packs.sorted().reversed())
        assertEquals(1, api.calls.count { it.startsWith("put:") })
        assertEquals(last.second, last.first)
        assertEquals(r.uploadedBytes, last.first)
        assertEquals(2501, api.blobs.size)
    }

    @Test fun packRespectsByteLimit() {
        val sizes = listOf(5L * 1024 * 1024, 2L * 1024 * 1024, 2L * 1024 * 1024, 10L)
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), BlobPack.batches(sizes.indices.toList(), { sizes[it] }))
        assertEquals(listOf(listOf(0, 1), listOf(2)), BlobPack.batches(listOf(0, 1, 2), { 1L }, maxItems = 2))
    }

    @Test fun pack404FallsBackToSingleBlobsAndStopsTrying() {
        val api = FakeApi()
        val s = many(5)
        run(api, s, null) as RecordV2Sync.Result.Committed
        assertEquals(1, api.calls.count { it.startsWith("pack:") })
        assertEquals(5, api.calls.count { it.startsWith("put:") })
        api.calls.clear()
        // 一小时内不再试打包
        api.revision = null
        run(api, many(8), null)
        assertEquals(0, api.calls.count { it.startsWith("pack:") })
    }

    @Test fun packFailurePropagatesAndRetryOnlySendsMissing() {
        val api = FakeApi().apply { packSupported = true; failPutAfter = 0 }
        val s = many(30)
        assertThrows(java.io.IOException::class.java) { run(api, s, null) }
        api.failPutAfter = Int.MAX_VALUE
        run(api, s, null) as RecordV2Sync.Result.Committed
        assertEquals(30, api.blobs.size)
    }

    @Test fun packEncodingMatchesBackendFormat() {
        val a = "a".toByteArray(); val b = "bb".toByteArray()
        val bytes = BlobPack.encode(listOf(RecordChunks.sha256(a) to a, RecordChunks.sha256(b) to b))
        assertEquals("HBP1", String(bytes, 0, 4))
        assertEquals(2, java.nio.ByteBuffer.wrap(bytes, 4, 4).int)
        assertEquals(RecordChunks.sha256(a), bytes.copyOfRange(8, 40).joinToString("") { "%02x".format(it) })
        assertEquals(1, java.nio.ByteBuffer.wrap(bytes, 40, 4).int)
        assertEquals(2, java.nio.ByteBuffer.wrap(bytes, 76, 4).int)
        assertEquals(8 + 72 + 3, bytes.size)
        assertEquals("abb", String(bytes, 80, 3))
    }

    @Test fun unchangedSendsNothing() {
        val api = FakeApi()
        val s = sources("conversation.json" to "[1]", "runs/r/screens/1.jpg" to "img")
        assertEquals(RecordV2Sync.Result.Unchanged, run(api, s, SyncedState(3, files(s))))
        assertTrue(api.calls.isEmpty())
    }

    @Test fun firstSyncUploadsAllThenOnlyNewChunks() {
        val api = FakeApi()
        val s1 = sources("conversation.json" to "[1]", "runs/r/screens/1.jpg" to "img1")
        val r1 = run(api, s1, null) as RecordV2Sync.Result.Committed
        assertEquals(1L, r1.revision)
        // 旧后端没有打包接口:先试一次 pack(404),再逐块 PUT
        assertEquals(listOf("missing", "pack:2", "put:${files(s1)[0].chunks[0]}", "put:${files(s1)[1].chunks[0]}", "manifest:null").sorted(), api.calls.sorted())
        api.calls.clear()
        // 新一步:多一张截图,正文变了;旧截图不再上传
        val s2 = sources("conversation.json" to "[1,2]", "runs/r/screens/1.jpg" to "img1", "runs/r/screens/2.jpg" to "img2")
        val r2 = run(api, s2, SyncedState(1, r1.files)) as RecordV2Sync.Result.Committed
        assertEquals(2L, r2.revision)
        assertEquals(2, api.calls.count { it.startsWith("put:") })
        assertEquals(4L + 5L, r2.uploadedBytes)
        assertEquals("manifest:1", api.calls.last())
    }

    @Test fun conflictRefetchesAndResubmits() {
        val api = FakeApi()
        run(api, sources("conversation.json" to "[0]"), null)
        api.revision = 5 // 另一处提交过
        api.calls.clear()
        val s = sources("conversation.json" to "[1]")
        val r = run(api, s, SyncedState(1, files(sources("conversation.json" to "[0]")))) as RecordV2Sync.Result.Committed
        assertEquals(6L, r.revision)
        assertEquals(listOf("manifest:1", "get", "manifest:5"), api.calls.filter { !it.startsWith("put") && it != "missing" })
    }

    @Test fun conflictWithSameContentIsDone() {
        val api = FakeApi()
        val s = sources("conversation.json" to "[1]")
        run(api, s, null)
        api.calls.clear()
        val r = run(api, s, SyncedState(null, emptyList())) as RecordV2Sync.Result.Committed
        assertEquals(1L, r.revision)
        assertEquals(listOf("missing", "manifest:null", "get"), api.calls)
    }

    @Test fun missingBlobsAreUploadedThenRecommitted() {
        val api = FakeApi()
        val s = sources("conversation.json" to "[1]", "meta/topics" to "t")
        val hashes = files(s).flatMap { it.chunks }
        api.blobs[hashes[0]] = "[1]".toByteArray(); api.blobs[hashes[1]] = "t".toByteArray()
        api.hideOnce = listOf(hashes[1]) // 服务端说有,提交时却缺(例如被清理任务回收)
        val r = run(api, s, null) as RecordV2Sync.Result.Committed
        assertEquals(1L, r.revision)
        assertEquals(listOf("missing", "manifest:null", "put:${hashes[1]}", "manifest:null"), api.calls)
    }

    @Test fun retryOnlyUploadsMissingChunks() {
        val api = FakeApi()
        val s = sources("a" to "1", "b" to "2", "c" to "3")
        api.failPutAfter = 1
        assertThrows(java.io.IOException::class.java) { run(api, s, null) }
        api.failPutAfter = Int.MAX_VALUE
        api.calls.clear()
        run(api, s, null)
        assertEquals("第一次已传的那块不再传", 2, api.calls.count { it.startsWith("put:") })
    }

    @Test fun v2MissingPropagates() {
        val api = FakeApi().apply { missing404 = true }
        assertThrows(RecordV2Unavailable::class.java) { run(api, sources("a" to "1"), null) }
        assertEquals(listOf("missing"), api.calls)
    }

    @Test fun forceChecksServerFirst() {
        val api = FakeApi()
        val s = sources("a" to "1")
        run(api, s, null)
        api.calls.clear()
        val r = run(api, s, SyncedState(1, files(s)), force = true) as RecordV2Sync.Result.Committed
        assertEquals(listOf("get"), api.calls)
        assertEquals(0L, r.uploadedBytes)
    }

    @Test fun tooLargeIsRejectedLocally() {
        val api = FakeApi()
        val big = listOf(RecordFile("a", RecordChunks.MAX_TOTAL + 1, emptyList()))
        assertThrows(RecordTooLargeLocal::class.java) { RecordV2Sync(api).sync("s", "c", emptyMap(), big, null) }
        assertTrue(api.calls.isEmpty())
    }

    @Test fun duplicateChunksUploadOnce() {
        val api = FakeApi()
        run(api, sources("a" to "same", "b" to "same"), null)
        assertEquals(1, api.calls.count { it.startsWith("put:") })
    }

    /** 旧版整份上传同一 id 会删掉 v2 清单:本机记的 revision 作废,409(revision null)后按 null 重新提交。 */
    @Test fun v1OverwriteDroppedManifest() {
        val api = FakeApi()
        val s1 = sources("conversation.json" to "[1]")
        val r1 = run(api, s1, null) as RecordV2Sync.Result.Committed
        api.revision = null; api.files = emptyList()
        api.calls.clear()
        val s2 = sources("conversation.json" to "[1,2]")
        val r2 = run(api, s2, SyncedState(r1.revision, r1.files)) as RecordV2Sync.Result.Committed
        assertEquals(1L, r2.revision)
        assertEquals(listOf("manifest:1", "get", "manifest:null"), api.calls.filter { it.startsWith("manifest") || it == "get" })
    }

    @Test fun pacerRunsBeforeEachBlob() {
        val api = FakeApi()
        var paced = 0
        val s = sources("a" to "1", "b" to "2")
        RecordV2Sync(api) { paced++ }.sync("snap", "conv", s.associateBy { it.path }, files(s), null)
        // 每个上传请求前都过一次限速:试打包(404)1 次 + 逐块 2 次
        assertEquals(3, paced)
        paced = 0
        val packed = FakeApi().apply { packSupported = true }
        RecordV2Sync.resetPackRoute()
        RecordV2Sync(packed) { paced++ }.sync("snap", "conv", s.associateBy { it.path }, files(s), null)
        assertEquals(1, paced)
    }

    @Test fun pacerWaitsWhenWindowFull() {
        var t = 0L
        val waits = ArrayList<Long>()
        val pacer = BlobPacer({ t }, { waits += it; t += it }, limit = 3, windowMs = 60_000)
        repeat(3) { pacer.acquire(); t += 1_000 }
        pacer.acquire()
        assertEquals(listOf(57_000L), waits)
    }

    @Test fun evictedCountAddsUpAndConversationIsSent() {
        val api = FakeApi().apply { evictPerPut = 1 }
        val s = sources("conversation.json" to "[1]", "runs/r/screens/1.jpg" to "img")
        val r = run(api, s, null) as RecordV2Sync.Result.Committed
        assertEquals(2, r.evicted)
        assertEquals(listOf("conv", "conv"), api.conversations)
        api.evictPerPut = 0
        val r2 = run(api, sources("conversation.json" to "[1,2]", "runs/r/screens/1.jpg" to "img"), SyncedState(r.revision, r.files)) as RecordV2Sync.Result.Committed
        assertEquals(0, r2.evicted)
    }
}
