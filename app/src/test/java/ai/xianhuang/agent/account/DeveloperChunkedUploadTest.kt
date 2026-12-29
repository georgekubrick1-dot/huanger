package ai.xianhuang.agent.account

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * 0.7.3.10 开发者副本分块上传(后端 ADR 0072)。假后端照契约实现:
 * `POST …/upload`、`PUT …/parts/<序号>?sha256=`(核对哈希)、`PUT …/manifest`(缺块回 400 missing_parts)。
 */
class DeveloperChunkedUploadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val part = DeveloperChunkedUpload.PART_BYTES

    /** 假后端的状态与开关。 */
    private val staged = HashMap<String, HashMap<Int, ByteArray>>()
    private val committed = HashMap<String, ByteArray>()
    private val log = CopyOnWriteArrayList<String>()
    private var supported = true
    private var maxBytes = 200L * 1024 * 1024
    /** 这些「方法 路径」的请求先失败几次(回 503)。 */
    private val failFirst = HashMap<String, Int>()
    /** 第一次提交前丢掉这个序号的块(模拟被回收)。 */
    private var dropBeforeCommit: Int? = null
    private var loseCommitResponse = false

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun error(code: Int, name: String, message: String, details: String = "{}") =
        json(code, """{"error":{"code":"$name","message":"$message","details":$details}}""")

    private val dispatcher = object : Dispatcher() {
        @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            val key = "${request.method} $path"
            log += key
            if (request.getHeader("Authorization") != "Bearer tok") return error(401, "unauthorized", "x")
            failFirst[key]?.takeIf { it > 0 }?.let { failFirst[key] = it - 1; return error(503, "unavailable", "x") }
            val m = Regex("/v1/huanger/records/developer/([A-Za-z0-9_-]+)/(upload|manifest|parts/(\\d+))").matchEntire(path)
                ?: return error(404, "not_found", "x")
            if (!supported) return error(404, "not_found", "x")
            val id = m.groupValues[1]
            return when {
                m.groupValues[2] == "upload" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val bytes = body["bytes"]!!.jsonPrimitive.long
                    if (body["consent"]?.jsonPrimitive?.content != "developer-once-v1") return error(400, "invalid_record", "consent required")
                    if (bytes > maxBytes) return error(400, "invalid_record", "record too large")
                    if (id in committed) return error(409, "conflict", "record exists")
                    val parts = ((bytes + part - 1) / part).toInt()
                    val received = staged[id].orEmpty().filterKeys { it < parts }.toSortedMap().map { (i, b) -> """{"index":$i,"sha256":"${sha(b)}","bytes":${b.size}}""" }
                    json(200, """{"ok":true,"id":"$id","partBytes":$part,"parts":$parts,"received":[${received.joinToString(",")}]}""")
                }
                m.groupValues[2] == "manifest" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val hashes = body["parts"]!!.jsonArray.map { it.jsonPrimitive.content }
                    committed[id]?.let { done ->
                        val same = done.size.toLong() == body["bytes"]!!.jsonPrimitive.long && hashes == done.toList().chunked(part).map { sha(it.toByteArray()) }
                        return if (same) json(200, """{"ok":true,"stored":true,"id":"$id","bytes":${done.size}}""") else error(409, "conflict", "record exists")
                    }
                    dropBeforeCommit?.let { staged[id]?.remove(it); dropBeforeCommit = null }
                    val have = staged[id].orEmpty()
                    val missing = hashes.indices.filter { have[it]?.let(::sha) != hashes[it] }
                    if (missing.isNotEmpty()) return error(400, "missing_parts", "missing parts", """{"missing":[${missing.joinToString(",")}]}""")
                    val all = hashes.indices.fold(ByteArray(0)) { acc, i -> acc + have.getValue(i) }
                    if (all.size.toLong() != body["bytes"]!!.jsonPrimitive.long) return error(400, "invalid_record", "size mismatch")
                    committed[id] = all; staged.remove(id)
                    if (loseCommitResponse) { loseCommitResponse = false; return error(503, "unavailable", "x") }
                    json(200, """{"ok":true,"stored":true,"id":"$id","bytes":${all.size}}""")
                }
                else -> {
                    val data = request.body.readByteArray()
                    if (request.getHeader("Content-Type")?.startsWith("application/octet-stream") != true) return error(400, "invalid_record", "bad content type")
                    if (sha(data) != request.requestUrl!!.queryParameter("sha256")) return error(400, "hash_mismatch", "x")
                    staged.getOrPut(id) { HashMap() }[m.groupValues[3].toInt()] = data
                    json(200, """{"ok":true}""")
                }
            }
        }
    }

    init { server.dispatcher = dispatcher; server.start() }
    @After fun stop() { server.shutdown() }

    private var ids = 0
    private fun uploader() = DeveloperChunkedUpload(OkHttpClient(), { server.url("/v1/huanger$it").toString() }, "Huanger/test", { "tok" },
        newId = { "rcpt-${++ids}" }, pause = { })

    private fun zip(bytes: Int, seed: Int = 1): File = tmp.newFile().also { it.writeBytes(Random(seed).nextBytes(bytes)) }
    private fun puts() = log.count { it.startsWith("PUT") && "/parts/" in it }

    @Test fun uploadsEveryPartThenCommits() = runBlocking {
        val file = zip(2 * part + 12_345)
        val progress = ArrayList<DeveloperReportProgress>()
        val receipts = ArrayList<String>()
        val id = uploader().upload(file, "conv-1", 200L * 1024 * 1024, onReceipt = { receipts += it }, onProgress = { progress += it })
        assertEquals("rcpt-1", id)
        assertEquals(listOf("rcpt-1"), receipts)
        assertArrayEquals(file.readBytes(), committed["rcpt-1"])
        assertEquals(3, puts())
        // 进度按整个归档累计、不回退,传完后进入「确认」
        val sent = progress.filter { it.stage == DeveloperReportProgress.Stage.Uploading }.map { it.sentBytes }
        assertEquals(sent.sorted(), sent)
        assertEquals(file.length(), sent.last())
        assertTrue(progress.all { it.stage != DeveloperReportProgress.Stage.Uploading || it.totalBytes == file.length() })
        assertEquals(DeveloperReportProgress.Stage.Confirming, progress.last().stage)
    }

    @Test fun oldBackendOrSwitchOffReturnsNullWithoutSendingAnyPart() = runBlocking {
        supported = false
        assertNull(uploader().upload(zip(part + 1), "conv-1", 200L * 1024 * 1024))
        assertEquals(listOf("POST /v1/huanger/records/developer/rcpt-1/upload"), log.toList())
    }

    @Test fun tooLargeIsRejectedLocallyWithTheLimitInUse() {
        val file = tmp.newFile()
        java.io.RandomAccessFile(file, "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
        val e = assertThrows(DeveloperZipTooLarge::class.java) { runBlocking { uploader().upload(file, "conv-1", 64L * 1024 * 1024) } }
        assertEquals(64L * 1024 * 1024, e.maxZipBytes)
        assertTrue(e.message!!.contains("64 MiB"))
        assertTrue("一个请求都不发", log.isEmpty())
    }

    @Test fun serverSideTooLargeSurfacesAsRecordProblem() {
        maxBytes = 1024
        val e = assertThrows(ReportRequestException::class.java) { runBlocking { uploader().upload(zip(4096), "conv-1", 200L * 1024 * 1024) } }
        assertEquals(ReportRecordProblem.TooLarge, e.problem)
        assertEquals(0, puts())
    }

    @Test fun resumeSkipsPartsTheServerAlreadyHas() = runBlocking {
        val file = zip(2 * part + 7)
        val bytes = file.readBytes()
        staged["rcpt-old"] = hashMapOf(0 to bytes.copyOfRange(0, part), 1 to ByteArray(part) { 9 })
        val id = uploader().upload(file, "conv-1", 200L * 1024 * 1024, resume = "rcpt-old")
        assertEquals("rcpt-old", id)
        assertArrayEquals(bytes, committed["rcpt-old"])
        // 第 0 块服务端已有且哈希一样:不重传;第 1 块内容不同、第 2 块没有:传
        assertEquals(listOf("PUT /v1/huanger/records/developer/rcpt-old/parts/1", "PUT /v1/huanger/records/developer/rcpt-old/parts/2"),
            log.filter { "/parts/" in it })
    }

    @Test fun transientFailuresAreRetriedPerRequest() = runBlocking {
        val file = zip(part + 5)
        failFirst["PUT /v1/huanger/records/developer/rcpt-1/parts/1"] = 2
        failFirst["POST /v1/huanger/records/developer/rcpt-1/upload"] = 1
        assertEquals("rcpt-1", uploader().upload(file, "conv-1", 200L * 1024 * 1024))
        assertArrayEquals(file.readBytes(), committed["rcpt-1"])
        assertEquals(3, log.count { it.endsWith("/parts/1") })
        assertEquals(1, log.count { it.endsWith("/parts/0") })
    }

    @Test fun givesUpAfterThreeAttempts() {
        failFirst["PUT /v1/huanger/records/developer/rcpt-1/parts/0"] = 99
        val e = assertThrows(ReportRequestException::class.java) { runBlocking { uploader().upload(zip(100), "conv-1", 200L * 1024 * 1024) } }
        assertEquals(503, e.status)
        assertEquals(DeveloperChunkedUpload.ATTEMPTS, log.count { it.endsWith("/parts/0") })
        assertTrue(committed.isEmpty())
    }

    @Test fun missingPartsAtCommitAreReuploadedOnce() = runBlocking {
        val file = zip(2 * part + 1)
        dropBeforeCommit = 1
        assertEquals("rcpt-1", uploader().upload(file, "conv-1", 200L * 1024 * 1024))
        assertArrayEquals(file.readBytes(), committed["rcpt-1"])
        // 三块各传一次,被回收的第 1 块补传一次;提交两次
        assertEquals(4, puts())
        assertEquals(2, log.count { it.endsWith("/parts/1") })
        assertEquals(2, log.count { it.endsWith("/manifest") })
    }

    @Test fun committedReceiptWithSameContentIsReused() = runBlocking {
        val file = zip(part + 9)
        // 第一次:提交其实成功了,但回应丢了(503 三次都失败 → 抛出);回执已交给调用方记下
        loseCommitResponse = true
        var saved: String? = null
        uploader().upload(file, "conv-1", 200L * 1024 * 1024, onReceipt = { saved = it })
        // 重试提交时服务端按同样内容幂等返回成功
        assertEquals("rcpt-1", saved)
        assertArrayEquals(file.readBytes(), committed["rcpt-1"])
        // 再来一次(调用方带着同一个回执):开始上传回 409,同样内容再提交一次就是成功,一块都不重传
        val before = puts()
        assertEquals("rcpt-1", uploader().upload(file, "conv-1", 200L * 1024 * 1024, resume = "rcpt-1"))
        assertEquals(before, puts())
    }

    @Test fun committedReceiptWithOtherContentGetsANewReceipt() = runBlocking {
        committed["rcpt-old"] = ByteArray(10) { 1 }
        val file = zip(300, seed = 7)
        val receipts = ArrayList<String>()
        val id = uploader().upload(file, "conv-1", 200L * 1024 * 1024, resume = "rcpt-old", onReceipt = { receipts += it })
        assertEquals("rcpt-1", id)
        assertEquals(listOf("rcpt-1"), receipts)
        assertArrayEquals(file.readBytes(), committed["rcpt-1"])
        assertEquals(10, committed["rcpt-old"]!!.size)
    }

    @Test fun stopsWhenTheAccountChangesMidUpload() {
        val file = zip(2 * part + 1)
        val e = assertThrows(IllegalStateException::class.java) {
            runBlocking { uploader().upload(file, "conv-1", 200L * 1024 * 1024, checkActive = { check(puts() < 1) { "账号已切换" } }) }
        }
        assertEquals("账号已切换", e.message)
        assertTrue(committed.isEmpty())
        assertEquals(1, puts())
    }

    @Test fun expiredTokenIsRenewedOncePerRequest() = runBlocking {
        // 令牌在上传途中过期:手里的旧令牌回 401,换到新令牌重发;之后的请求都用新令牌
        var current = "old"
        val renewedFrom = ArrayList<String>()
        val up = DeveloperChunkedUpload(OkHttpClient(), { server.url("/v1/huanger$it").toString() }, "Huanger/test", { current },
            renew = { used -> renewedFrom += used; current = "tok"; "tok" }, newId = { "rcpt-${++ids}" }, pause = { })
        val file = zip(part + 7)
        assertEquals("rcpt-1", up.upload(file, "conv-1", 200L * 1024 * 1024))
        assertEquals(listOf("old"), renewedFrom)
        assertArrayEquals(file.readBytes(), committed["rcpt-1"])
    }

    @Test fun unauthorizedWithoutANewTokenFails() {
        // 换不到新令牌(或换来还是同一个):原样抛这次的 401,不再重发
        val up = DeveloperChunkedUpload(OkHttpClient(), { server.url("/v1/huanger$it").toString() }, "Huanger/test", { "old" },
            renew = { it }, newId = { "rcpt-${++ids}" }, pause = { })
        val e = assertThrows(ReportRequestException::class.java) { runBlocking { up.upload(zip(part + 7), "conv-1", 200L * 1024 * 1024) } }
        assertEquals(401, e.status)
        assertEquals(1, log.size)
    }
}
