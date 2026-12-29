package ai.xianhuang.agent.account

import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * 开发者副本分块上传(0.7.3.10,后端 ADR 0072、docs/huanger-records.md「开发者副本分块上传」):
 * 归档 zip 按固定 8 MiB 切块,一块一个请求(原始字节),最后提交一份块哈希清单。内存里同一时刻只有读文件的小缓冲。
 *
 * 1. `POST /records/developer/<id>/upload` `{consent, conversation, bytes}` → `{partBytes, parts, received:[{index, sha256, bytes}]}`;
 *    后端没有这个接口(老后端,或运行开关关着)回 404 / 405,[upload] 返回 null,调用方退回整包上传(上限 40 MiB)。
 * 2. `PUT /records/developer/<id>/parts/<序号>?sha256=<十六进制>`:服务端已收到且哈希一样的块跳过(断了重来不用从头传)。
 * 3. `PUT /records/developer/<id>/manifest` `{schema: 2, consent, conversation, bytes, parts: [sha256…]}` → `{ok, stored, id, bytes}`;
 *    回 400 `missing_parts`(有块没收到或被回收了)时回到第 1 步补传,最多 [MAX_ROUNDS] 轮。
 *
 * 每个请求发出前向 [token] 要当前该用的令牌(调用方按这次上报的账号取、快过期先刷新);回 401 时用 [renew]
 * 换一个新令牌重发一次(拿不到新的就原样抛这次的 401)。失败抛 [ReportRequestException](界面已有对应提示)或
 * [DeveloperZipTooLarge]。不持久化任何状态:要续传的回执由调用方经 [upload] 的 `resume` / `onReceipt` 存取。
 */
internal class DeveloperChunkedUpload(
    private val client: OkHttpClient,
    /** 晃儿接口路径(如 `/records/developer/<id>/upload`)→ 完整地址。 */
    private val url: (String) -> String,
    private val userAgent: String,
    /** 这次请求要用的令牌(调用方负责确认还是发起上报的那个账号)。 */
    private val token: () -> String,
    /** 用 [token] 给的令牌回了 401:换一个新令牌,换不到或还是同一个返回 null。 */
    private val renew: (String) -> String? = { null },
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private class Part(val offset: Long, val bytes: Int, val sha256: String)

    /**
     * 上传 [zip],返回回执 id;后端不支持分块上传时返回 null(一个块都没传)。
     * [maxBytes]:这次最多能传多大(App 的 200 MiB 与服务端报的单条上限取小的),超过抛 [DeveloperZipTooLarge],一个请求都不发。
     * [resume]:上次没传完的回执(同一个对话),有就接着用;[onReceipt]:开始往某个回执传块之前告诉调用方记下来。
     * [checkActive] 在每个请求前调用(换账号、取消时抛出)。
     */
    suspend fun upload(
        zip: File, conversation: String, maxBytes: Long, resume: String? = null,
        onReceipt: (String) -> Unit = {}, checkActive: () -> Unit = {},
        onProgress: (DeveloperReportProgress) -> Unit = {},
    ): String? {
        val total = zip.length()
        if (total > maxBytes) throw DeveloperZipTooLarge(total, maxBytes)
        if (total <= 0) throw ReportRequestException(STAGE, null, "empty_archive", null)
        val parts = hash(zip, total, checkActive)
        var id = resume ?: newId()
        var renewed = false
        var round = 0
        while (true) {
            checkActive()
            val begun = try { begin(id, conversation, total) } catch (e: ReportRequestException) {
                when {
                    e.status == 404 || e.status == 405 -> return null
                    // 这个回执已经是一条提交好的副本(上次提交成功但回应丢了):内容一样的话再提交一次就是成功
                    e.status == 409 && !renewed -> {
                        onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Confirming))
                        try { commit(id, conversation, total, parts); return id } catch (again: ReportRequestException) {
                            // 那条副本是另一份内容(对话之后又变了):换一个新回执从头传;别的失败(断网等)照常抛
                            if (again.status != 409 && again.status != 400) throw again
                        }
                        id = newId(); renewed = true
                        continue
                    }
                    else -> throw e
                }
            }
            if (begun.partBytes != PART_BYTES.toLong() || begun.parts != parts.size) throw ReportRequestException(STAGE, null, "invalid_response", null)
            onReceipt(id)
            var sent = 0L
            onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Uploading, 0, total))
            parts.forEachIndexed { index, part ->
                if (begun.received[index] != part.sha256 to part.bytes.toLong()) {
                    val base = sent
                    putPart(id, index, zip, part, checkActive) { n -> onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Uploading, base + n, total)) }
                }
                sent += part.bytes
                onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Uploading, sent, total))
            }
            onProgress(DeveloperReportProgress(DeveloperReportProgress.Stage.Confirming))
            checkActive()
            try {
                commit(id, conversation, total, parts)
                return id
            } catch (e: ReportRequestException) {
                // 提交时发现缺块(传的途中被 24 小时回收,或同一回执被另一次上传改过):重新问一次、补传
                if (e.status == 400 && e.code == "missing_parts" && ++round < MAX_ROUNDS) continue
                throw e
            }
        }
    }

    private class Begun(val partBytes: Long, val parts: Int, val received: Map<Int, Pair<String, Long>>)

    private suspend fun begin(id: String, conversation: String, total: Long): Begun {
        val body = buildJsonObject { put("consent", CONSENT); put("conversation", conversation); put("bytes", total) }
        val r = send("/records/developer/$id/upload") { post(body.toString().toRequestBody(JSON)) }
        val received = (r["received"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val index = o["index"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val sha = o["sha256"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val bytes = o["bytes"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            index to (sha to bytes)
        }.toMap()
        return Begun(r["partBytes"]?.jsonPrimitive?.longOrNull ?: -1, r["parts"]?.jsonPrimitive?.intOrNull ?: -1, received)
    }

    private suspend fun commit(id: String, conversation: String, total: Long, parts: List<Part>) {
        val body = buildJsonObject {
            put("schema", 2); put("consent", CONSENT); put("conversation", conversation); put("bytes", total)
            putJsonArray("parts") { parts.forEach { add(it.sha256) } }
        }
        val r = send("/records/developer/$id/manifest") { put(body.toString().toRequestBody(JSON)) }
        // 以 stored + id + bytes 为准(都对得上才算存下了)
        if (r["stored"] != JsonPrimitive(true) || (r["id"] as? JsonPrimitive)?.contentOrNull != id ||
            r["bytes"]?.jsonPrimitive?.longOrNull != total) throw ReportRequestException(STAGE, null, "invalid_response", null)
    }

    private suspend fun putPart(id: String, index: Int, zip: File, part: Part, checkActive: () -> Unit, onSent: (Long) -> Unit) {
        val body = object : RequestBody() {
            override fun contentType() = OCTETS
            override fun contentLength() = part.bytes.toLong()
            override fun writeTo(sink: BufferedSink) {
                RandomAccessFile(zip, "r").use { file ->
                    if (file.length() < part.offset + part.bytes) throw IOException("归档临时文件长度在上传途中改变")
                    file.seek(part.offset)
                    val buffer = ByteArray(BUFFER_BYTES)
                    var left = part.bytes
                    while (left > 0) {
                        val n = file.read(buffer, 0, minOf(buffer.size, left))
                        if (n < 0) throw IOException("Unexpected EOF reading archive temp file")
                        sink.write(buffer, 0, n)
                        left -= n
                    }
                }
            }
        }
        send("/records/developer/$id/parts/$index?sha256=${part.sha256}", checkActive, onSent) { put(body) }
    }

    /** 发一个请求;网络断开、5xx、429 时退避重试(共 [ATTEMPTS] 次),其余失败原样抛。 */
    private suspend fun send(
        path: String, checkActive: () -> Unit = {}, onSent: ((Long) -> Unit)? = null, method: Request.Builder.() -> Request.Builder,
    ): JsonObject {
        var attempt = 0
        var renewed: String? = null
        while (true) {
            checkActive()
            val bearer = renewed ?: token()
            val request = Request.Builder().url(url(path)).header("User-Agent", userAgent).header("Authorization", "Bearer $bearer").method().build()
            try {
                return ReportRequest.execute(client, request, STAGE, onSent?.let { f -> { sent, _ -> f(sent) } })
            } catch (e: ReportRequestException) {
                val status = e.status
                // 令牌在长时间上传途中过期或被换掉:每个请求只换一次令牌重发,不算进重试次数
                if (status == 401) {
                    if (renewed != null) throw e
                    renewed = renew(bearer)?.takeIf { it != bearer } ?: throw e
                    continue
                }
                val transient = status == null && e.code == "network" || status == 429 || (status != null && status >= 500)
                if (!transient || ++attempt >= ATTEMPTS) throw e
                pause(if (status == 429) RATE_WAIT_MS * attempt else BACKOFF_MS shl (attempt - 1))
            }
        }
    }

    /** 逐块算 SHA-256(流式读,不把块放进内存)。 */
    private fun hash(zip: File, total: Long, checkActive: () -> Unit): List<Part> {
        val parts = ArrayList<Part>(((total + PART_BYTES - 1) / PART_BYTES).toInt())
        val buffer = ByteArray(BUFFER_BYTES)
        zip.inputStream().use { input ->
            var offset = 0L
            while (offset < total) {
                checkActive()
                val size = minOf(PART_BYTES.toLong(), total - offset).toInt()
                val digest = MessageDigest.getInstance("SHA-256")
                var left = size
                while (left > 0) {
                    val n = input.read(buffer, 0, minOf(buffer.size, left))
                    if (n < 0) throw IOException("Unexpected EOF reading archive temp file")
                    digest.update(buffer, 0, n)
                    left -= n
                }
                parts += Part(offset, size, digest.digest().joinToString("") { "%02x".format(it) })
                offset += size
            }
        }
        return parts
    }

    companion object {
        /** 固定块大小,与后端 `PART_BYTES` 一致(后端回的 `partBytes` 不是它就不传)。 */
        const val PART_BYTES = 8 * 1024 * 1024
        /** 缺块后重新补传的轮数上限(含第一轮)。 */
        const val MAX_ROUNDS = 3
        const val ATTEMPTS = 3
        private const val BACKOFF_MS = 1_000L
        private const val RATE_WAIT_MS = 5_000L
        private const val BUFFER_BYTES = 64 * 1024
        private const val STAGE = "upload_developer"
        private const val CONSENT = "developer-once-v1"
        private val JSON = "application/json".toMediaType()
        private val OCTETS = "application/octet-stream".toMediaType()
    }
}
