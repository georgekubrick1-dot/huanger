package ai.xianhuang.agent.account

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 按契约的请求形状与错误码,用本地假服务端,不连任何真实服务。 */
class RecordV2ApiTest {
    private val server = MockWebServer().apply { start() }
    private val oss = MockWebServer().apply { start() }
    /** 模拟 App 的令牌拦截器:发往后端根地址的请求带 Authorization。 */
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        chain.proceed(if (r.url.port == server.port && r.header("Authorization") == null) r.newBuilder().header("Authorization", "Bearer t").build() else r)
    }.build()
    private val api = OkHttpRecordV2Api(http, OkHttpClient(), { server.url("/v1/huanger$it").toString() }, "Huanger/test")

    @After fun stop() { server.shutdown(); oss.shutdown() }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Test fun missingPostsHashes() {
        server.enqueue(json(200, """{"missing":["b"]}"""))
        assertEquals(listOf("b"), api.missing(listOf("a", "b")))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/huanger/records/blobs/missing", req.path)
        assertEquals("""{"hashes":["a","b"]}""", req.body.readUtf8())
    }

    @Test fun missing404MeansNoV2() {
        server.enqueue(json(404, """{"error":{"code":"not_found","message":"x"}}"""))
        assertThrows(RecordV2Unavailable::class.java) { api.missing(listOf("a")) }
    }

    @Test fun putBlobSendsRawBytes() {
        val data = byteArrayOf(1, 2, 3)
        val h = RecordChunks.sha256(data)
        server.enqueue(json(200, """{"ok":true,"sha256":"$h","bytes":3}"""))
        api.putBlob(h, data)
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/v1/huanger/records/blobs/$h", req.path)
        assertEquals("application/octet-stream", req.getHeader("Content-Type"))
        assertArrayEquals(data, req.body.readByteArray())
    }

    @Test fun putPackPostsBinaryPackAndReadsEvicted() {
        val a = "x".toByteArray(); val b = "yy".toByteArray()
        server.enqueue(json(200, """{"ok":true,"stored":2,"skipped":0,"bytes":3,"evicted":1}"""))
        assertEquals(1, api.putPack(listOf(RecordChunks.sha256(a) to a, RecordChunks.sha256(b) to b), "conv-1"))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/huanger/records/blobs/pack?conversation=conv-1", req.path)
        assertEquals("application/octet-stream", req.getHeader("Content-Type"))
        assertEquals("HBP1", req.body.readUtf8(4))
    }

    @Test fun putPack404MeansUnavailable() {
        server.enqueue(json(404, """{"error":{"code":"not_found","message":""}}"""))
        val a = "x".toByteArray()
        assertThrows(BlobPackUnavailable::class.java) { api.putPack(listOf(RecordChunks.sha256(a) to a)) }
    }

    @Test fun manifestBodyFollowsContract() {
        server.enqueue(json(200, """{"ok":true,"id":"s","revision":4,"bytes":3}"""))
        val files = listOf(RecordFile("conversation.json", 3, listOf("h")), RecordFile("e", 0, emptyList()))
        assertEquals(4L, api.putManifest("s", "conv", 3, files))
        val req = server.takeRequest()
        assertEquals("/v1/huanger/records/backups/s/manifest", req.path)
        assertEquals("""{"schema":2,"consent":"private-backup-v1","conversation":"conv","baseRevision":3,"files":[{"path":"conversation.json","size":3,"chunks":["h"]},{"path":"e","size":0,"chunks":[]}]}""",
            req.body.readUtf8())
        server.enqueue(json(200, """{"ok":true,"id":"s","revision":1,"bytes":0}"""))
        api.putManifest("s", "conv", null, emptyList())
        assertTrue(server.takeRequest().body.readUtf8().contains(""""baseRevision":null"""))
    }

    @Test fun conflictCarriesRevision() {
        server.enqueue(json(409, """{"error":{"code":"revision_conflict","message":"x","details":{"revision":7}}}"""))
        assertEquals(7L, assertThrows(RevisionConflict::class.java) { api.putManifest("s", "c", 3, emptyList()) }.revision)
        server.enqueue(json(409, """{"error":{"code":"revision_conflict","message":"x","details":{"revision":null}}}"""))
        assertNull(assertThrows(RevisionConflict::class.java) { api.putManifest("s", "c", 3, emptyList()) }.revision)
    }

    @Test fun missingBlobsListed() {
        server.enqueue(json(400, """{"error":{"code":"missing_blobs","message":"x","details":{"missing":["a","b"]}}}"""))
        assertEquals(listOf("a", "b"), assertThrows(MissingBlobs::class.java) { api.putManifest("s", "c", null, emptyList()) }.missing)
    }

    @Test fun otherErrorsMapped() {
        server.enqueue(json(403, """{"error":{"code":"member_required","message":"x"}}"""))
        assertThrows(RecordCloud.MemberRequired::class.java) { api.putBlob("h", byteArrayOf(1)) }
        server.enqueue(json(400, """{"error":{"code":"invalid_record","message":"quota exceeded"}}"""))
        assertThrows(RecordCloud.QuotaExceeded::class.java) { api.putBlob("h", byteArrayOf(1)) }
        // 服务端的单条上限比本机以为的小:转成「超过云端单条上限」,不当成清单坏了反复重试
        server.enqueue(json(400, """{"error":{"code":"invalid_record","message":"record too large"}}"""))
        assertThrows(RecordCloud.RecordTooLarge::class.java) { api.putManifest("s", "c", null, emptyList()) }
        server.enqueue(json(429, """{"error":{"code":"rate_limited","message":"x"}}""").setHeader("Retry-After", "42"))
        assertEquals(42_000L, assertThrows(RecordCloud.RateLimited::class.java) { api.putManifest("s", "c", null, emptyList()) }.retryAfterMs)
        server.enqueue(json(400, """{"error":{"code":"hash_mismatch","message":"secret text","requestId":"rq-1"}}"""))
        val e = assertThrows(RecordHttpError::class.java) { api.putBlob("h", byteArrayOf(1)) }
        assertEquals("hash_mismatch", e.code); assertEquals("rq-1", e.requestId)
        assertFalse("不带响应原文", e.message!!.contains("secret"))
    }

    @Test fun getManifest404IsNull() {
        server.enqueue(json(404, """{"error":{"code":"not_found","message":"x"}}"""))
        assertNull(api.getManifest("s"))
        server.enqueue(json(200, """{"schema":2,"id":"s","conversation":"c1","revision":2,"updatedAt":1,"bytes":1,"files":[{"path":"a","size":1,"chunks":["h"]}]}"""))
        val m = api.getManifest("s")!!
        assertEquals(2L, m.revision); assertEquals("c1", m.conversation)
        assertEquals(listOf(RecordFile("a", 1, listOf("h"))), m.files)
    }

    @Test fun blobDownloadFollowsRedirectWithoutAuthorization() {
        val data = "chunk".toByteArray()
        val h = RecordChunks.sha256(data)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", oss.url("/bucket/$h?sig=1")))
        oss.enqueue(MockResponse().setBody(Buffer().write(data)))
        assertArrayEquals(data, api.getBlob(h))
        assertEquals("Bearer t", server.takeRequest().getHeader("Authorization"))
        val toOss = oss.takeRequest()
        assertEquals("/bucket/$h?sig=1", toOss.path)
        assertNull("不把令牌带去 OSS", toOss.getHeader("Authorization"))
    }

    @Test fun blobDownloadVerifiesHash() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", oss.url("/b")))
        oss.enqueue(MockResponse().setBody("other"))
        assertThrows(IllegalStateException::class.java) { api.getBlob(RecordChunks.sha256("chunk".toByteArray())) }
    }

    @Test fun blobTimeoutScalesWithSize() {
        assertEquals(30_000L, OkHttpRecordV2Api.blobTimeoutMs(0))
        assertTrue(OkHttpRecordV2Api.blobTimeoutMs(RecordChunks.CHUNK_BYTES.toLong()) in 60_000L..70_000L)
    }

    @Test fun explicitTokenIsUsed() {
        val scoped = OkHttpRecordV2Api(http, OkHttpClient(), { server.url("/v1/huanger$it").toString() }, "Huanger/test", token = "report")
        server.enqueue(json(200, """{"missing":[]}"""))
        scoped.missing(listOf("a"))
        assertEquals("Bearer report", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun retryAfterSecUsedWhenHeaderMissing() {
        server.enqueue(json(429, """{"error":{"code":"rate_limited","message":"x","details":{"retryAfterSec":12}}}"""))
        assertEquals(12_000L, assertThrows(RecordCloud.RateLimited::class.java) { api.putBlob("h", byteArrayOf(1)) }.retryAfterMs)
        assertEquals(5_000L, RecordCloud.retryAfterSecMs("""{"error":{"details":{"retryAfterSec":5}}}"""))
        assertNull(RecordCloud.retryAfterSecMs("nope"))
    }

    @Test fun emptyBlobNeverSent() {
        assertThrows(IllegalArgumentException::class.java) { api.putBlob(RecordChunks.sha256(ByteArray(0)), ByteArray(0)) }
        assertEquals(0, server.requestCount)
    }

    @Test fun putBlobSendsConversationAndReadsEvicted() {
        server.enqueue(json(200, """{"ok":true,"sha256":"h","bytes":1,"evicted":3}"""))
        assertEquals(3, api.putBlob("h", byteArrayOf(1), "conv-1"))
        assertEquals("/v1/huanger/records/blobs/h?conversation=conv-1", server.takeRequest().path)
        server.enqueue(json(200, """{"ok":true,"sha256":"h","bytes":1}"""))
        assertEquals(0, api.putBlob("h", byteArrayOf(1), "bad id/?"))
        assertEquals("/v1/huanger/records/blobs/h", server.takeRequest().path)
    }
}
