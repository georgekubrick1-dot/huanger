package ai.xianhuang.agent.account

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** 服务端当前的清单(`GET /backups/:id/manifest`)。 */
internal data class RemoteManifest(val revision: Long, val files: List<RecordFile>, val conversation: String? = null)

/** `POST /blobs/missing` 回 404:后端还没上 v2,这次退回 v1 整份上传。 */
internal class RecordV2Unavailable : IllegalStateException("云端暂不支持增量同步")
/** `POST /blobs/pack` 回 404:后端没上打包接口或运行开关关着,这次及之后一段时间逐块上传。 */
internal class BlobPackUnavailable : IllegalStateException("blob pack unavailable")
/** 409 revision_conflict:库里的 revision 是 [revision](null 表示还没有)。 */
internal class RevisionConflict(val revision: Long?) : IllegalStateException("revision_conflict")
/** 400 missing_blobs:清单引用了服务端还没有的块。 */
internal class MissingBlobs(val missing: List<String>) : IllegalStateException("missing_blobs")
/** 409 e2e_not_ready:账号还没建密钥包,不收密文(先 PUT /sync/keys)。 */
internal class E2eNotReady : IllegalStateException("e2e_not_ready")
/** 409 e2e_required:加密账号收到了明文写入(本机没拿到 K)。 */
internal class E2eRequired : IllegalStateException("e2e_required")
/** 其余 HTTP 失败:只带状态码、网关码和 requestId,不带响应原文。 */
internal class RecordHttpError(val stage: String, val status: Int, val code: String?, val requestId: String?) :
    IllegalStateException(listOfNotNull("HTTP $status", code, requestId?.let { "requestId=$it" }).joinToString(" "))

/** 对话备份 v2 的接口。单测用假实现。 */
internal interface RecordV2Api {
    fun missing(hashes: List<String>): List<String>
    /**
     * 上传一块。[conversation] 是正在同步的对话(0.6.16.1 起带,后端腾空间时不删它的备份);
     * 返回后端为放下这一块替换掉的最早的云端备份条数(`evicted`,没有为 0)。
     */
    fun putBlob(hash: String, data: ByteArray, conversation: String? = null): Int
    /**
     * 一次上传一包小块(0.6.16.1,`POST /blobs/pack`,格式见 [BlobPack]):[items] 是 (哈希, 内容)。
     * 返回 evicted;后端还没有这个接口或开关关着(404)抛 [BlobPackUnavailable],调用方退回逐块 [putBlob]。
     */
    fun putPack(items: List<Pair<String, ByteArray>>, conversation: String? = null): Int = throw BlobPackUnavailable()
    fun putManifest(id: String, conversation: String, baseRevision: Long?, files: List<RecordFile>): Long
    fun getManifest(id: String): RemoteManifest?
    fun getBlob(hash: String): ByteArray
    /** schema 3 加密清单(契约 5.2):[body] 由 [RecordE2e.requestBody] 生成;返回新 revision。 */
    fun putManifest3(id: String, body: JsonObject): Long = throw UnsupportedOperationException("schema 3")
    /** schema 3 清单;不存在为 null;是 schema 1/2 的明文清单时也为 null(加密账号读不到明文的就当没有)。 */
    fun getManifest3(id: String): RemoteE2eManifest? = throw UnsupportedOperationException("schema 3")
}

/**
 * 走 OkHttp 的实现。[http] 发 JSON 小请求(沿用 App 的令牌与设备头);块读写各自设超时([blobTimeoutMs]),
 * 不受整份备份 40 秒 callTimeout 限制。[token] 非空时显式带这个令牌(上报流程要求用发起时的会话)。
 * 下载块时自己跟随 302,跳到 OSS 的那一跳用不带任何拦截器的客户端,不会把 Authorization 带过去。
 */
internal class OkHttpRecordV2Api(
    private val http: OkHttpClient,
    private val ossHttp: OkHttpClient,
    private val url: (String) -> String,
    private val userAgent: String,
    private val token: String? = null,
) : RecordV2Api {
    private val json = "application/json".toMediaType()
    private val octet = "application/octet-stream".toMediaType()
    private val blobClient = http.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()

    private fun request(path: String) = Request.Builder().url(url(path)).header("User-Agent", userAgent)
        .apply { token?.let { header("Authorization", "Bearer $it") } }

    override fun missing(hashes: List<String>): List<String> {
        require(hashes.size in 1..MAX_HASHES)
        val body = buildJsonObject { put("hashes", JsonArray(hashes.map(::JsonPrimitive))) }.toString().toRequestBody(json)
        return http.newCall(request("/records/blobs/missing").post(body).build()).execute().use { r ->
            if (r.code == 404) throw RecordV2Unavailable()
            val o = ok(r, "blobs_missing")
            (o["missing"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
        }
    }

    override fun putBlob(hash: String, data: ByteArray, conversation: String?): Int {
        // 后端:空体或不是 application/octet-stream 回 400 invalid_record;空文件没有块,不会走到这里
        require(data.isNotEmpty() && data.size <= RecordChunks.CHUNK_BYTES) { "块大小不合法" }
        val conv = conversation?.takeIf { RECORD_ID.matches(it) }?.let { "?conversation=$it" }.orEmpty()
        val call = blobClient.newCall(request("/records/blobs/$hash$conv").put(data.toRequestBody(octet)).build())
        call.timeout().timeout(blobTimeoutMs(data.size.toLong()), TimeUnit.MILLISECONDS)
        return call.execute().use { r -> evicted(ok(r, "upload_blob")) }
    }

    override fun putPack(items: List<Pair<String, ByteArray>>, conversation: String?): Int {
        require(items.isNotEmpty() && items.size <= BlobPack.MAX_ITEMS)
        val conv = conversation?.takeIf { RECORD_ID.matches(it) }?.let { "?conversation=$it" }.orEmpty()
        val body = BlobPack.encode(items)
        val call = blobClient.newCall(request("/records/blobs/pack$conv").post(body.toRequestBody(octet)).build())
        call.timeout().timeout(blobTimeoutMs(body.size.toLong()), TimeUnit.MILLISECONDS)
        return call.execute().use { r ->
            if (r.code == 404) throw BlobPackUnavailable()
            evicted(ok(r, "upload_pack"))
        }
    }

    override fun putManifest(id: String, conversation: String, baseRevision: Long?, files: List<RecordFile>): Long {
        val body = manifestBody(conversation, baseRevision, files).toString().toRequestBody(json)
        return http.newCall(request("/records/backups/$id/manifest").put(body).build()).execute().use { r ->
            if (r.code == 409) {
                val e = error(r.peekBody(65536).string())
                if (e.code == "revision_conflict") throw RevisionConflict(e.details?.get("revision")?.jsonPrimitive?.longOrNull)
            }
            if (r.code == 400) {
                val e = error(r.peekBody(1 shl 20).string())
                if (e.code == "missing_blobs") throw MissingBlobs((e.details?.get("missing") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty())
            }
            ok(r, "commit_manifest")["revision"]!!.jsonPrimitive.long
        }
    }

    override fun getManifest(id: String): RemoteManifest? =
        http.newCall(request("/records/backups/$id/manifest").get().build()).execute().use { r ->
            if (r.code == 404) return null
            parseManifest(ok(r, "get_manifest"))
        }

    override fun putManifest3(id: String, body: JsonObject): Long =
        http.newCall(request("/records/backups/$id/manifest").put(body.toString().toRequestBody(json)).build()).execute().use { r ->
            if (r.code == 409) {
                val e = error(r.peekBody(65536).string())
                when (e.code) {
                    "revision_conflict" -> throw RevisionConflict(e.details?.get("revision")?.jsonPrimitive?.longOrNull)
                    "key_changed" -> throw E2eKeyMismatch((e.details?.get("kid") as? JsonPrimitive)?.contentOrNull ?: "")
                    "e2e_not_ready" -> throw E2eNotReady()
                }
            }
            if (r.code == 400) {
                val e = error(r.peekBody(1 shl 20).string())
                if (e.code == "missing_blobs") throw MissingBlobs((e.details?.get("missing") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty())
            }
            ok(r, "commit_manifest")["revision"]!!.jsonPrimitive.long
        }

    override fun getManifest3(id: String): RemoteE2eManifest? =
        http.newCall(request("/records/backups/$id/manifest").get().build()).execute().use { r ->
            if (r.code == 404) return null
            parseManifest3(ok(r, "get_manifest"))
        }

    override fun getBlob(hash: String): ByteArray {
        val first = blobClient.newCall(request("/records/blobs/$hash").get().build())
        first.timeout().timeout(blobTimeoutMs(RecordChunks.CHUNK_BYTES.toLong()), TimeUnit.MILLISECONDS)
        val bytes = first.execute().use { r ->
            if (r.code in 300..399) {
                val location = r.header("Location") ?: throw RecordHttpError("download_blob", r.code, null, null)
                val target = r.request.url.resolve(location) ?: location.toHttpUrlOrNull() ?: throw RecordHttpError("download_blob", r.code, null, null)
                val oss = ossHttp.newCall(Request.Builder().url(target).get().build())
                oss.timeout().timeout(blobTimeoutMs(RecordChunks.CHUNK_BYTES.toLong()), TimeUnit.MILLISECONDS)
                oss.execute().use { o ->
                    if (!o.isSuccessful) throw RecordHttpError("download_blob_oss", o.code, null, null)
                    o.body!!.bytes()
                }
            } else {
                if (!r.isSuccessful) ok(r, "download_blob")
                r.body!!.bytes()
            }
        }
        check(RecordChunks.sha256(bytes) == hash) { "下载的块与哈希不符" }
        return bytes
    }

    private class ErrorBody(val code: String?, val message: String?, val requestId: String?, val details: JsonObject?)
    private fun error(body: String): ErrorBody {
        val e = runCatching { Json.parseToJsonElement(body).jsonObject["error"] as? JsonObject }.getOrNull()
        return ErrorBody((e?.get("code") as? JsonPrimitive)?.contentOrNull, (e?.get("message") as? JsonPrimitive)?.contentOrNull,
            (e?.get("requestId") as? JsonPrimitive)?.contentOrNull, e?.get("details") as? JsonObject)
    }

    private fun ok(r: Response, stage: String): JsonObject {
        if (r.isSuccessful) return Json.parseToJsonElement(r.body!!.string()).jsonObject
        val e = error(r.peekBody(65536).string())
        if (r.code == 409 && e.code == "e2e_required") throw E2eRequired()
        if (r.code == 409 && e.code == "key_changed") throw E2eKeyMismatch((e.details?.get("kid") as? JsonPrimitive)?.contentOrNull ?: "")
        if (r.code == 403 && e.code == "member_required") throw RecordCloud.MemberRequired()
        if (r.code == 400 && e.code == "invalid_record" && e.message?.contains("quota exceeded", ignoreCase = true) == true) throw RecordCloud.QuotaExceeded()
        // 服务端的单条上限比本机以为的小(刚调小、或还没对过 /records/settings):内容不变就不再传,不当成清单坏了反复重试
        if (r.code == 400 && e.code == "invalid_record" && e.message?.contains("record too large", ignoreCase = true) == true) throw RecordCloud.RecordTooLarge()
        if (r.code == 429) throw RecordCloud.RateLimited(RecordCloud.retryAfterMs(r.header("Retry-After"))
            ?: e.details?.get("retryAfterSec")?.jsonPrimitive?.longOrNull?.takeIf { it >= 0 }?.let { it * 1000 })
        throw RecordHttpError(stage, r.code, e.code?.takeIf { SAFE.matches(it) }, (r.header("X-Request-Id") ?: e.requestId)?.takeIf { SAFE.matches(it) })
    }

    companion object {
        const val MAX_HASHES = 1000
        private val SAFE = Regex("[A-Za-z0-9_.:-]{1,128}")
        private val RECORD_ID = Regex("[A-Za-z0-9_-]{1,80}")

        /** 写入回包里的 `evicted`:后端空间满了为放下这次写入替换掉的最早的云端备份条数;没有、不认得为 0。 */
        fun evicted(o: JsonObject): Int = (o["evicted"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0

        /** 每块的总超时:30 秒起,另按 256 KiB/s 给传输时间(8 MiB 一块约 62 秒)。 */
        fun blobTimeoutMs(bytes: Long): Long = 30_000L + bytes * 1000 / (256 * 1024)

        fun manifestBody(conversation: String, baseRevision: Long?, files: List<RecordFile>): JsonObject = buildJsonObject {
            put("schema", 2); put("consent", "private-backup-v1"); put("conversation", conversation)
            put("baseRevision", baseRevision?.let(::JsonPrimitive) ?: JsonNull)
            put("files", Json.encodeToJsonElement(ListSerializer(RecordFile.serializer()), files))
        }

        /** schema 3 回包;不是 schema 3(明文 v2)为 null。 */
        fun parseManifest3(o: JsonObject): RemoteE2eManifest? {
            if ((o["schema"] as? JsonPrimitive)?.intOrNull != RecordE2e.SCHEMA) return null
            return RemoteE2eManifest(
                o["revision"]!!.jsonPrimitive.long,
                (o["conversation"] as? JsonPrimitive)?.contentOrNull ?: throw E2eFormat("manifest conversation"),
                (o["writtenAt"] as? JsonPrimitive)?.longOrNull ?: throw E2eFormat("manifest writtenAt"),
                E2eCodec.Enc.parse(o["enc"] as? JsonObject ?: throw E2eFormat("manifest enc")),
            )
        }

        fun parseManifest(o: JsonObject): RemoteManifest = RemoteManifest(
            o["revision"]!!.jsonPrimitive.long,
            Json { ignoreUnknownKeys = true }.decodeFromJsonElement(ListSerializer(RecordFile.serializer()), o["files"]!!),
            (o["conversation"] as? JsonPrimitive)?.contentOrNull?.takeIf { Regex("[A-Za-z0-9_-]{1,80}").matches(it) },
        )
    }
}

/** 本机记下的、这个对话上次成功提交的清单。[format] 1 表示那次退回了 v1 整份上传;[skipped] 表示超过上限没传。 */
@Serializable
internal data class SyncedState(val revision: Long?, val files: List<RecordFile>, val format: Int = 2, val skipped: Boolean = false)

/**
 * 块上传的本机节流:后端按账号每分钟最多收 600 次块上传(超出 429),这里自己按每 [windowMs] 最多 [limit] 次放行,
 * 留出余量给同账号的其他设备。到了上限就等到最早那次滑出窗口。时钟和等待可注入(单测)。
 */
internal class BlobPacer(
    private val now: () -> Long,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val limit: Int = 500,
    private val windowMs: Long = 60_000L,
) {
    private val sent = ArrayDeque<Long>()
    @Synchronized fun acquire() {
        while (true) {
            val t = now()
            while (sent.isNotEmpty() && t - sent.first() >= windowMs) sent.removeFirst()
            if (sent.size < limit) { sent.addLast(t); return }
            sleep(windowMs - (t - sent.first()))
        }
    }
}
