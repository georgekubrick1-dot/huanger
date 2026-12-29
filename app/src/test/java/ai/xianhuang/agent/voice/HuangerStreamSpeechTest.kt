package ai.xianhuang.agent.voice

import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.net.NetProxy
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 晃儿流式语音识别与整段 HTTP `/asr` 兜底回归单测:
 * - 云同步占满连接池或阻塞 `connect()` 时不阻塞音频收集、不因 5s 流式缓冲满直接报断网;
 * - WebSocket 握手卡住或抛 `IOException` 时迅速回退到整段 HTTP `/asr`;
 * - 区分真离线(`SpeechFailure.Network`)与在线网络拥塞超时(`ModelError.Network` 带慢网说明);
 * - 语音识别客户端使用独立 Dispatcher/ConnectionPool 并经过 `NetProxy`。
 */
class HuangerStreamSpeechTest {
    private class Capture(
        channelCap: Int = 100,
        private val stopOverride: ShortArray? = null,
    ) : StreamingRecorder {
        override val level = MutableStateFlow(0f)
        override val chunks = Channel<ShortArray>(channelCap)
        private val recorded = ArrayList<ShortArray>()
        @Synchronized fun emit(samples: ShortArray): Boolean {
            recorded.add(samples)
            return chunks.trySend(samples).isSuccess
        }
        override fun start() = true
        @Synchronized override fun stop(): ShortArray {
            chunks.close()
            if (stopOverride != null) return stopOverride
            val total = recorded.sumOf { it.size }
            val out = ShortArray(total)
            var o = 0
            for (c in recorded) { c.copyInto(out, o); o += c.size }
            return out
        }
        override fun cancel() { chunks.cancel() }
    }

    private class FakeSocket : WebSocket {
        val texts = Channel<String>(32)
        var cancelled = false
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun queueSize() = 0L
        override fun send(text: String): Boolean { texts.trySend(text); return true }
        override fun send(bytes: ByteString) = true
        override fun close(code: Int, reason: String?) = true
        override fun cancel() { cancelled = true }
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(5_000) { block() } }
    private fun CoroutineScope.collect(s: SpeechSession) = Channel<SpeechEvent>(32).also { o ->
        launch { s.events.filter { it !is SpeechEvent.Level }.collect { o.send(it) }; o.close() }
    }

    @Test fun finalTimeoutUsesLatestPartial() = test {
        val cap = Capture(); val sock = FakeSocket(); var listener: WebSocketListener? = null
        var uploaded = false
        val s = HuangerStreamSpeech(cap, { l -> listener = l; sock }, { uploaded = true; "整段" }, this, finalTimeoutMs = 50)
        val events = collect(s)
        cap.emit(ShortArray(160))
        while (listener == null) yield()
        listener!!.onMessage(sock, """{"type":"partial","text":"帮我订明天的票"}""")
        assertEquals(SpeechEvent.Partial("", "帮我订明天的票"), events.receive())
        s.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        assertEquals("""{"type":"end"}""", sock.texts.receive())
        assertEquals(SpeechEvent.Final("帮我订明天的票"), events.receive())
        assertFalse(uploaded)
    }

    @Test fun finalTimeoutWithoutPartialFallsBackToUpload() = test {
        val cap = Capture(); val sock = FakeSocket(); var listener: WebSocketListener? = null
        val s = HuangerStreamSpeech(cap, { l -> listener = l; sock }, { "整段补转" }, this, finalTimeoutMs = 50)
        val events = collect(s)
        cap.emit(ShortArray(160))
        while (listener == null) yield()
        s.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        assertEquals(SpeechEvent.Final("整段补转"), events.receive())
    }

    @Test fun serverFinalStillWins() = test {
        val cap = Capture(); val sock = FakeSocket(); var listener: WebSocketListener? = null
        val s = HuangerStreamSpeech(cap, { l -> listener = l; sock }, { "整段" }, this, finalTimeoutMs = 5_000)
        val events = collect(s)
        while (listener == null) yield()
        listener!!.onMessage(sock, """{"type":"partial","text":"你好"}""")
        assertEquals(SpeechEvent.Partial("", "你好"), events.receive())
        s.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        sock.texts.receive()
        listener!!.onMessage(sock, """{"type":"final","text":"你好！"}""")
        assertEquals(SpeechEvent.Final("你好！"), events.receive())
    }

    @Test fun blockedConnectDrainsAudioWithoutOverflowAndFallsBackQuickly() = test {
        // 模拟后台云同步占满网络导致 connect() 内的令牌刷新阻塞且流式通道缓冲很小(仅 2 块)
        val cap = Capture(channelCap = 2)
        val unblockConnect = CountDownLatch(1)
        var fallbackWavBytes = 0
        val s = HuangerStreamSpeech(
            cap,
            connect = {
                unblockConnect.await(2, TimeUnit.SECONDS)
                throw IOException("token refresh timed out")
            },
            fallback = { wav ->
                fallbackWavBytes = wav.size
                "云同步阻塞下兜底成功"
            },
            scope = this,
            finalTimeoutMs = 5_000,
            openTimeoutMs = 80,
        )
        val events = collect(s)
        // 连续喂 10 块音频(> channelCap = 2):因为 collector 立即并行消费 chunks,一块都不会溢出!
        repeat(10) {
            delay(5)
            assertTrue("音频块不应因 connect 阻塞而溢出", cap.emit(ShortArray(800) { 7 }))
        }
        s.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        unblockConnect.countDown()
        assertEquals(SpeechEvent.Final("云同步阻塞下兜底成功"), events.receive())
        // 10 * 800 samples * 2 bytes + 44 header = 16044 bytes,完整保留全部语音
        assertEquals(44 + 10 * 800 * 2, fallbackWavBytes)
    }

    @Test fun stalledHandshakeDoesNotWaitFull12SecondsOnRelease() = test {
        // 模拟 WebSocket 卡在 TLS/Upgrade 握手(既不调 onOpen 也不调 onFailure),松手后不应傻等 12s finalTimeoutMs
        val cap = Capture()
        val sock = FakeSocket()
        val t0 = System.nanoTime()
        val s = HuangerStreamSpeech(
            cap,
            connect = { sock },
            fallback = { "快速走HTTP兜底" },
            scope = this,
            finalTimeoutMs = 12_000,
            openTimeoutMs = 120,
        )
        val events = collect(s)
        cap.emit(ShortArray(800))
        s.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        assertEquals(SpeechEvent.Final("快速走HTTP兜底"), events.receive())
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("未握手成功时松手应快速回退而非等满 12s,实际耗时=${elapsedMs}ms", elapsedMs < 2_000)
        assertTrue(sock.cancelled)
    }

    @Test fun streamOverflowStillTranscribesFullStopAudio() = test {
        // 即使流式通道中途因异常关闭,只要 stop() 返回完整本地录音(模拟 PcmRecorder 不停录主数组),兜底仍用完整音频
        val fullSamples = ShortArray(2_400) { 12 }
        val cap = Capture(stopOverride = fullSamples)
        var wavSize = 0
        val s = HuangerStreamSpeech(
            cap,
            connect = { FakeSocket() },
            fallback = { wav -> wavSize = wav.size; "完整录音转写" },
            scope = this,
            openTimeoutMs = 50,
        )
        val events = collect(s)
        cap.chunks.close(IOException("Audio stream buffer exceeded"))
        s.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        assertEquals(SpeechEvent.Final("完整录音转写"), events.receive())
        assertEquals(44 + fullSamples.size * 2, wavSize)
    }

    @Test fun distinguishesOfflineFromOnlineCongestion() = test {
        // 1. 手机在线但流式+HTTP 兜底均超时 -> 报慢网(Provider(ModelError.Network)),不误报「网络断了」
        val capOnline = Capture()
        val onlineSession = HuangerStreamSpeech(
            capOnline,
            connect = { throw SocketTimeoutException("connect timed out") },
            fallback = { throw SocketTimeoutException("asr http timeout") },
            scope = this,
            online = { true },
        )
        val evOnline = collect(onlineSession)
        capOnline.emit(ShortArray(800))
        onlineSession.release()
        assertEquals(SpeechEvent.Converting, evOnline.receive())
        val failedOnline = evOnline.receive() as SpeechEvent.Failed
        assertTrue("在线超时应归为 Provider 慢网而非真断网: $failedOnline", failedOnline.why is SpeechFailure.Provider)
        val onlineErr = (failedOnline.why as SpeechFailure.Provider).error
        assertTrue(onlineErr is ModelError.Network)
        assertTrue(onlineErr.message.orEmpty().contains("网络不太好"))
        assertNotNull(HuangerAsr.lastErrorSummary)

        // 2. 手机真无网络(offline=false + UnknownHostException) -> 报 SpeechFailure.Network（「网络断了，没能转成文字」）
        val capOffline = Capture()
        val offlineSession = HuangerStreamSpeech(
            capOffline,
            connect = { throw UnknownHostException("Unable to resolve host") },
            fallback = { throw UnknownHostException("Unable to resolve host") },
            scope = this,
            online = { false },
        )
        val evOffline = collect(offlineSession)
        capOffline.emit(ShortArray(800))
        offlineSession.release()
        assertEquals(SpeechEvent.Converting, evOffline.receive())
        assertEquals(SpeechEvent.Failed(SpeechFailure.Network), evOffline.receive())
    }

    @Test fun dedicatedHttpClientsAreIsolatedFromSharedAccountPoolAndUseNetProxy() {
        val proxy = NetProxy { "http://127.0.0.1:18888" }
        val asrHttp = HuangerAsr.newClient(proxy)
        val streamHttp = HuangerStreamSpeech.newStreamClient(proxy)
        assertNotSame(HuangerAccount.plainHttp.dispatcher, asrHttp.dispatcher)
        assertNotSame(HuangerAccount.plainHttp.connectionPool, asrHttp.connectionPool)
        assertNotSame(HuangerAccount.plainHttp.dispatcher, streamHttp.dispatcher)
        assertNotSame(HuangerAccount.plainHttp.connectionPool, streamHttp.connectionPool)
        assertSame(proxy, NetProxy.of(asrHttp))
        assertSame(proxy, NetProxy.of(streamHttp))
    }

    @Test fun httpAsrRetriesOnceWhenOnlineAndSucceedsEvenWhileAnotherPoolIsSaturated() {
        MockWebServer().use { server ->
            // 第一次响应模拟连接瞬断,第二次正常返回识别文字
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"重试后转出来了"}"""))
            val client = NetProxy { "" }.client(
                okhttp3.OkHttpClient.Builder()
                    .connectTimeout(2, TimeUnit.SECONDS)
                    .readTimeout(2, TimeUnit.SECONDS),
            )
            val wav = Wav.encode(ShortArray(800))
            val text = HuangerAsr.transcribeWith(
                client = client,
                url = server.url("/v1/huanger/asr").toString(),
                wav = wav,
                online = { true },
                slowMessage = { "网络不太好，请稍后再试" },
            )
            assertEquals("重试后转出来了", text)
            assertEquals(2, server.requestCount)
        }
    }
}
