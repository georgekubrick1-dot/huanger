package ai.xianhuang.agent.voice

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.net.NetProxy
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 晃儿网关的边说边识别:按下就连 `wss://…/asr/stream`,录音一边录一边发(16k/16bit 单声道 PCM 二进制帧),
 * 网关转给百炼实时识别,识别到的全文随时回来([SpeechEvent.Partial]);松开发 {"type":"end"},
 * 网关做口语整理后回 final。连不上流式接口或流式握手/中途异常时退回整段上传([fallback],原来的 /asr)。
 *
 * 隔离与容错保证:
 * 1. 先立刻收音频分片,WebSocket 建连与拿令牌异步并行,绝不因后台同步阻塞令牌刷新而撑爆 5 秒录音缓冲;
 * 2. 流式客户端使用独立 Dispatcher 与连接池并经过 [NetProxy],与后台云同步大量 HTTP/2 下载隔离;
 * 3. WebSocket 握手设独立超时([openTimeoutMs]):迟迟没 `onOpen` 时松手后不再傻等 12 秒,立即走整段 HTTP `/asr` 兜底;
 * 4. 整段录音优先用 [StreamingRecorder.stop] 返回的完整音频,流式通道中途溢出或建连失败也不丢后半段语音。
 */
internal class HuangerStreamSpeech(
    private val recorder: StreamingRecorder,
    private val connect: (WebSocketListener) -> WebSocket,
    private val fallback: suspend (ByteArray) -> String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val finalTimeoutMs: Long = FINAL_WAIT_MS,
    private val openTimeoutMs: Long = 5_000,
    private val online: () -> Boolean = { true },
) : SpeechSession {
    private val out = SessionEvents()
    override val events: Flow<SpeechEvent> = out.flow
    override val live = true
    private val json = Json { ignoreUnknownKeys = true }
    private var work: Job? = null
    private var levels: Job? = null
    private var stopping: Deferred<ShortArray>? = null
    private var released = false
    /** 计时(毫秒,从按下开始):连上、第一个字、松开、最终结果;写进 logcat「HgrAsr」,查延时用。 */
    private val t0 = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
    private val startedNano = System.nanoTime()
    private var tReleased = 0L
    private fun elapsedMs(): Long = (System.nanoTime() - startedNano) / 1_000_000
    private fun mark(what: String) = runCatching {
        val now = android.os.SystemClock.elapsedRealtime()
        val ms = if (now > 0 && t0 > 0) now - t0 else elapsedMs()
        android.util.Log.i("HgrAsr", "$what +${ms}ms" + if (tReleased > 0 && now >= tReleased) " (松开后 ${now - tReleased}ms)" else "")
    }

    private sealed interface Msg {
        data object Open : Msg
        data class Partial(val text: String) : Msg
        data class Final(val text: String) : Msg
        data class Error(val message: String, val auth: Boolean = false, val quota: Boolean = false) : Msg
        data class Closed(val reason: String = "") : Msg
        data object OpenTimedOut : Msg
        data object TimedOut : Msg
    }

    init {
        if (!recorder.start()) out.finish(SpeechEvent.Failed(SpeechFailure.MicUnavailable))
        else {
            levels = scope.launch { recorder.level.collect { out.send(SpeechEvent.Level(it)) } }
            work = scope.launch { run() }
        }
    }

    private suspend fun run() {
        val inbox = Channel<Msg>(Channel.UNLIMITED)
        // 录下来的分片留一份兜底;PcmRecorder.stop() 返回完整 PCM 时优先用完整 PCM(即使流式缓冲曾满也不丢后半段)
        val all = ArrayList<ShortArray>()
        val socketRef = AtomicReference<WebSocket?>(null)
        val pendingFrames = Channel<ShortArray>(Channel.UNLIMITED)
        val chunksDone = CompletableDeferred<Unit>()
        val streamActive = AtomicBoolean(true)
        var opened = false
        var lastText = ""
        var fallbackReason = "unknown"

        try {
            coroutineScope {
                // 1. 立即开始消费 recorder.chunks,绝不被 connect() / accessToken() 阻塞
                val collector = launch {
                    try {
                        for (chunk in recorder.chunks) {
                            synchronized(all) { all.add(chunk) }
                            if (streamActive.get()) pendingFrames.trySend(chunk)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        streamActive.set(false)
                        HuangerAsr.recordError("stream-capture", HuangerAsr.errorName(e), elapsedMs())
                    } finally {
                        pendingFrames.close()
                        chunksDone.complete(Unit)
                    }
                }

                // 2. 异步发起 WebSocket 建连(内部可能先刷一次即将过期的 accessToken)并发送音频帧
                val wsSender = launch {
                    val ws = try {
                        connect(object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                inbox.trySend(Msg.Open)
                            }
                            override fun onMessage(webSocket: WebSocket, text: String) {
                                val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                                val t = o["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                when (o["type"]?.jsonPrimitive?.contentOrNull) {
                                    "partial" -> inbox.trySend(Msg.Partial(t))
                                    "final" -> inbox.trySend(Msg.Final(t))
                                    "error" -> inbox.trySend(Msg.Error(o["message"]?.jsonPrimitive?.contentOrNull ?: "语音识别失败"))
                                }
                            }
                            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                                val code = response?.code
                                val detail = "ws-failure code=${code ?: "none"} err=${HuangerAsr.errorName(t)}"
                                HuangerAsr.recordError("stream-ws", detail, elapsedMs())
                                response?.close()
                                inbox.trySend(when (code) {
                                    401 -> Msg.Error("auth", auth = true)
                                    429 -> Msg.Error("quota", quota = true)
                                    else -> Msg.Closed(detail)
                                })
                            }
                            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                                inbox.trySend(Msg.Closed("ws-closed code=$code"))
                            }
                        }).also { socketRef.set(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        val detail = "connect-failed err=${HuangerAsr.errorName(e)}"
                        HuangerAsr.recordError("stream-connect", detail, elapsedMs())
                        if (e is ModelError.Auth) inbox.trySend(Msg.Error("auth", auth = true))
                        else inbox.trySend(Msg.Closed(detail))
                        return@launch
                    }

                    for (chunk in pendingFrames) {
                        if (!streamActive.get()) break
                        if (!ws.send(pcmBytes(chunk).toByteString())) {
                            streamActive.set(false)
                            inbox.trySend(Msg.Closed("ws-send-rejected"))
                            break
                        }
                    }
                    if (streamActive.get()) {
                        if (!ws.send("""{"type":"end"}""")) {
                            streamActive.set(false)
                            inbox.trySend(Msg.Closed("ws-end-rejected"))
                        }
                    }
                }

                // 3. 握手超时看门狗:超过 openTimeoutMs 还没收到 onOpen,通知状态机切入整段上传兜底,松手后不再白等 12s
                val openWatchdog = launch {
                    delay(openTimeoutMs)
                    if (!opened && streamActive.get()) inbox.trySend(Msg.OpenTimedOut)
                }

                try {
                    var deadline: Long? = null
                    var audioFinished = false
                    while (true) {
                        val msg = when {
                            deadline != null -> withTimeoutOrNull(maxOf(1L, deadline - System.currentTimeMillis())) { inbox.receive() }
                                ?: Msg.TimedOut
                            !audioFinished -> select<Msg?> {
                                inbox.onReceive { it }
                                chunksDone.onAwait { null }
                            }
                            else -> inbox.receive()
                        }
                        when (msg) {
                            Msg.TimedOut -> {
                                mark("final-timeout")
                                if (lastText.isNotBlank()) {
                                    out.finish(SpeechEvent.Final(lastText))
                                    return@coroutineScope
                                }
                                streamActive.set(false)
                                fallbackReason = "final-timeout"
                                break
                            }
                            null -> {
                                audioFinished = true
                                mark("audio-ended")
                                // 松手时若流式已收到服务端消息/已握手成功,等 finalTimeoutMs;
                                // 若连握手都没完成(如网络拥塞卡在建连),最多再等极短窗口(minOf(openTimeoutMs, 600ms))就立刻切 HTTP 整段兜底!
                                val waitMs = if (opened || lastText.isNotEmpty()) finalTimeoutMs else minOf(openTimeoutMs, 600L)
                                deadline = System.currentTimeMillis() + waitMs
                            }
                            Msg.Open -> {
                                opened = true
                                openWatchdog.cancel()
                                mark("open")
                            }
                            Msg.OpenTimedOut -> {
                                if (!opened && lastText.isEmpty()) {
                                    mark("open-timeout")
                                    HuangerAsr.recordError("stream-open", "handshake-timeout>${openTimeoutMs}ms", elapsedMs())
                                    streamActive.set(false)
                                    runCatching { socketRef.get()?.cancel() }
                                    fallbackReason = "open-timeout"
                                    break
                                }
                            }
                            is Msg.Partial -> {
                                opened = true
                                openWatchdog.cancel()
                                if (lastText.isEmpty()) mark("first-partial")
                                lastText = msg.text
                                out.send(SpeechEvent.Partial("", msg.text))
                            }
                            is Msg.Final -> {
                                openWatchdog.cancel()
                                mark("final")
                                out.finish(SpeechEvent.Final(msg.text))
                                return@coroutineScope
                            }
                            is Msg.Error -> {
                                openWatchdog.cancel()
                                when {
                                    msg.auth -> {
                                        // 握手 401 时若用户还没松手或已录下音频,也允许走整段 /asr(BizAuthInterceptor 会串行刷新一次 token);
                                        // 刷新也 401 时 fallback 会抛 ModelError.Auth
                                        streamActive.set(false)
                                        fallbackReason = "ws-401"
                                        break
                                    }
                                    msg.quota -> {
                                        out.finish(SpeechEvent.Failed(SpeechFailure.Provider(
                                            ModelError.PolicyRefused("quota_exceeded", ModelError.PolicyRefused.DAILY_REQUESTS_REACHED),
                                        )))
                                        return@coroutineScope
                                    }
                                    else -> {
                                        HuangerAsr.recordError("stream-error", msg.message.take(80), elapsedMs())
                                        streamActive.set(false)
                                        fallbackReason = "ws-error"
                                        break
                                    }
                                }
                            }
                            is Msg.Closed -> {
                                openWatchdog.cancel()
                                streamActive.set(false)
                                fallbackReason = msg.reason.ifEmpty { "ws-closed" }
                                break
                            }
                        }
                    }
                } finally {
                    openWatchdog.cancel()
                }

                // 4. 流式断了或握手超时:取消挂起的 WebSocket,继续等用户松开并收完完整录音,走 HTTP /asr 整段补转
                streamActive.set(false)
                runCatching { socketRef.get()?.cancel() }
                wsSender.cancelAndJoin()
                chunksDone.await()
                collector.join()

                val stoppedPcm = stoppingAfterFallback()
                val chunkTotal = synchronized(all) { all.sumOf { it.size } }
                val pcm = if (stoppedPcm.size >= chunkTotal) {
                    stoppedPcm
                } else {
                    synchronized(all) {
                        val merged = ShortArray(chunkTotal)
                        var o = 0
                        for (c in all) { c.copyInto(merged, o); o += c.size }
                        merged
                    }
                }
                if (pcm.isEmpty() && lastText.isBlank()) {
                    out.finish(SpeechEvent.Final(""))
                    return@coroutineScope
                }
                val wav = Wav.encode(pcm)
                mark("fallback-start($fallbackReason,samples=${pcm.size})")
                val text = runCatching { fallback(wav) }.getOrElse { e ->
                    HuangerAsr.recordError("fallback-failed", "reason=$fallbackReason err=${HuangerAsr.errorName(e)}", elapsedMs())
                    if (lastText.isNotBlank()) lastText
                    else {
                        out.finish(SpeechEvent.Failed(HuangerAsr.classifyFailure(e, online())))
                        return@coroutineScope
                    }
                }
                mark("fallback-ok")
                out.finish(SpeechEvent.Final(text))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            HuangerAsr.recordError("stream-unhandled", HuangerAsr.errorName(e), elapsedMs())
            out.finish(SpeechEvent.Failed(
                if (e is java.io.IOException || e is ModelError) HuangerAsr.classifyFailure(e, online())
                else SpeechFailure.Provider(ModelError.BadResponse(e.message ?: "语音识别失败")),
            ))
        } finally {
            runCatching { socketRef.get()?.close(1000, null) }
            levels?.cancel()
            recorder.cancel()
        }
    }

    private suspend fun stoppingAfterFallback(): ShortArray {
        val deferred = synchronized(this) { stopping }
        return if (deferred != null) runCatching { deferred.await() }.getOrDefault(ShortArray(0))
        else withContext(Dispatchers.IO) { runCatching { recorder.stop() }.getOrDefault(ShortArray(0)) }
    }

    @Synchronized override fun release() {
        if (released || out.finished || out.cancelled) return
        released = true
        tReleased = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(1L); mark("released")
        out.send(SpeechEvent.Converting)
        levels?.cancel()
        stopping = scope.async { recorder.stop() }
    }

    @Synchronized override fun cancel() {
        if (!out.cancel()) return
        work?.cancel(); levels?.cancel(); stopping?.cancel()
        recorder.cancel()
    }

    companion object {
        /** 专供流式语音 WebSocket 的客户端:独立 Dispatcher 与连接池,走 NetProxy,不被后台云同步阻塞。 */
        internal fun newStreamClient(proxy: NetProxy = NetProxy.shared): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 16
                maxRequestsPerHost = 8
            }
            return proxy.client(
                OkHttpClient.Builder()
                    .dispatcher(dispatcher)
                    .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .pingInterval(15, TimeUnit.SECONDS)
                    .addInterceptor(HuangerAccount.upgradeWatch)
                    .addInterceptor(HuangerAccount.deviceInterceptor),
            )
        }

        internal val http: OkHttpClient by lazy { newStreamClient() }

        /** 按住说话松手后等最终识别结果的上限。 */
        private const val FINAL_WAIT_MS = 12_000L

        /**
         * AI 电话里一句话送完后等最终识别结果的上限:对方说完在那头干等,真机上出过最终结果迟迟不来、
         * 白等 10 到 12 秒才接话(平时 0.3 到 0.7 秒就到)。
         */
        const val CALL_FINAL_WAIT_MS = 2_500L

        fun pcmBytes(s: ShortArray): ByteArray =
            ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(s) }.array()

        /** App 里用的那个:连闲晃网关,带登录令牌;连不上退回整段 /asr。 */
        /** [recorder]:默认从麦克风录;AI 电话传一个由通话声音喂的录音器(见 [ai.xianhuang.agent.voice.cascade.FeedRecorder])。 */
        /** [lang] 为 en 时只认英语(英语电话);不给按中文为主、夹英文。 */
        /** [finalWaitMs]:声音送完后最多等最终结果多久,等不到就用已收到的中间结果,一个字都没有才走整段 /asr。 */
        fun create(
            context: Context, recorder: StreamingRecorder = PcmRecorder(streaming = true), lang: String? = null, finalWaitMs: Long = FINAL_WAIT_MS,
        ): SpeechSession {
            val appContext = context.applicationContext
            val account = HuangerAccount.get(appContext)
            if (!account.signedIn) return FailedSession(SpeechFailure.Provider(ModelError.Auth()))
            val url = HuangerAccount.endpoints.ws(ai.xianhuang.agent.core.biz.BizEndpoints.HUANGER + "/asr/stream") + if (lang == "en") "?lang=en" else ""
            return HuangerStreamSpeech(
                recorder,
                connect = { listener ->
                    // 先优先看手里的未过期令牌,避免每次建连被后台请求锁住;确实快到期时在独立协程里刷新,失败也有整段 /asr 兜底
                    val token = account.session.accessToken().orEmpty()
                    http.newWebSocket(Request.Builder().url(url)
                        .header("Authorization", "Bearer $token")
                        .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}").build(), listener)
                },
                fallback = { wav -> HuangerAsr.transcribe(appContext, wav) },
                finalTimeoutMs = finalWaitMs,
                online = { HuangerAsr.isDeviceOnline(appContext) },
            )
        }
    }
}
