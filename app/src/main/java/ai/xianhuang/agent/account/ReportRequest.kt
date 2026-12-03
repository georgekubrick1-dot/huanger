package ai.xianhuang.agent.account

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import kotlin.coroutines.resumeWithException

internal enum class ReportRecordProblem { Consent, Conversation, Archive, TooLarge, Quota }

/** Safe diagnostics only: never include response messages, request bodies or credentials. */
internal class ReportRequestException(
    val stage: String, val status: Int?, val code: String?, val requestId: String?,
    val problem: ReportRecordProblem? = null,
) : IOException(listOfNotNull("stage=$stage", status?.let { "HTTP $it" }, code?.let { "code=$it" }, requestId?.let { "requestId=$it" }).joinToString(" "))

internal object ReportRequest {
    private fun safe(value: String?) = value?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) }

    suspend fun execute(
        client: OkHttpClient, request: Request, stage: String,
        onProgress: ((sent: Long, total: Long) -> Unit)? = null,
    ): JsonObject = suspendCancellableCoroutine { continuation ->
        val body = request.body
        val tracked = if (body == null || onProgress == null) request else {
            val total = body.contentLength()
            val progressBody = object : RequestBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = total
                override fun isOneShot() = body.isOneShot()
                override fun isDuplex() = body.isDuplex()
                override fun writeTo(sink: BufferedSink) {
                    var sent = 0L
                    if (continuation.isActive) onProgress(0, total)
                    val counting = object : ForwardingSink(sink) {
                        override fun write(source: Buffer, byteCount: Long) {
                            // JSON byte-array bodies can arrive in one write; count while the network sink drains chunks.
                            var remaining = byteCount
                            while (remaining > 0) {
                                if (!continuation.isActive) throw IOException("Canceled")
                                val chunk = minOf(remaining, 16 * 1024L)
                                super.write(source, chunk)
                                sent += chunk
                                remaining -= chunk
                                if (continuation.isActive) onProgress(sent, total)
                            }
                        }
                    }.buffer()
                    body.writeTo(counting)
                    counting.flush()
                }
            }
            request.newBuilder().method(request.method, progressBody).build()
        }
        // 上传记录按字节走,慢网络下 1 MB 也可能超过共用客户端 40 秒的整次上限(荣耀 Play7T 实测传到 54% 被切断,
        // 报「连接中断或超时」)。上传只靠连接/读/写各自的停顿超时判断卡死,不再限制整次时长;不带进度的请求照旧。
        val callClient = if (tracked === request) client else client.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).build()
        val call = callClient.newCall(tracked)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) continuation.resumeWithException(ReportRequestException(stage, null, "network", null))
            }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        val body = runCatching { Json.parseToJsonElement(it.body?.string().orEmpty()) as? JsonObject }.getOrNull()
                        if (!it.isSuccessful) {
                            val error = body?.get("error") as? JsonObject
                            throw ReportRequestException(stage, it.code,
                                safe((error?.get("code") as? JsonPrimitive)?.contentOrNull),
                                safe(it.header("X-Request-Id") ?: (error?.get("requestId") as? JsonPrimitive)?.contentOrNull
                                    ?: (body?.get("requestId") as? JsonPrimitive)?.contentOrNull),
                                when ((error?.get("message") as? JsonPrimitive)?.contentOrNull) {
                                    "consent required" -> ReportRecordProblem.Consent
                                    "bad conversation" -> ReportRecordProblem.Conversation
                                    "bad archive" -> ReportRecordProblem.Archive
                                    "record too large" -> ReportRecordProblem.TooLarge
                                    "quota exceeded" -> ReportRecordProblem.Quota
                                    else -> null
                                })
                        }
                        body ?: throw ReportRequestException(stage, it.code, "invalid_response", safe(it.header("X-Request-Id")))
                    }
                }
                continuation.resumeWith(result)
            }
        })
    }
}
