package ai.xianhuang.agent.realtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 对着 MockWebServer 的 WebSocket 跑连接、心跳、退避重连、4401 刷新令牌。 */
class RealtimeClientTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).build()

    private class FakeAuth(override val baseUrl: String, var token: String = "t1", private val refreshTo: String? = "t2") : RealtimeAuth {
        override val accountId: StateFlow<String?> = MutableStateFlow("me")
        val refreshes = AtomicInteger()
        override suspend fun accessToken(): String? = token
        override suspend fun refreshAccessToken(): String? {
            refreshes.incrementAndGet()
            return refreshTo?.also { token = it }
        }
    }

    /** 服务端:接受升级,发 ready,再执行 [then]。 */
    private fun accept(then: (WebSocket) -> Unit = {}) = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type":"ready","accountId":"me"}""")
            then(webSocket)
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        override fun onMessage(webSocket: WebSocket, text: String) {
            received.add(text)
            if (text.contains("\"ping\"")) webSocket.send("""{"type":"pong"}""")
        }
    })

    private val received: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Before fun setUp() = server.start()

    @After fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun base() = server.url("/huanger/api").toString().trimEnd('/')

    private fun client(auth: RealtimeAuth) = RealtimeClient(http, auth, scope, Backoff(baseMs = 50, maxMs = 400), pingIntervalMs = 1_000)

    @Test
    fun connectsWithBearerToWsPathAndBroadcastsResyncAndEvents() = runBlocking {
        server.enqueue(accept { ws ->
            ws.send("""{"type":"event","channel":"account:me","event":"inbox.changed","data":{}}""")
        })
        val auth = FakeAuth(base())
        val c = client(auth)
        val got = Collections.synchronizedList(mutableListOf<RealtimeEvent>())
        val collector = scope.launch { c.events.collect { got.add(it) } }
        c.start()
        withTimeout(5_000) { while (got.size < 2) kotlinx.coroutines.delay(20) }
        assertEquals(listOf(RealtimeEvent.Resync, RealtimeEvent.InboxChanged), got.toList())
        val req = server.takeRequest()
        assertEquals("/huanger/api/ws", req.path)
        assertEquals("Bearer t1", req.getHeader("Authorization"))
        assertEquals(RealtimeState.Connected, c.state.value)
        c.stop()
        collector.cancel()
        assertEquals(RealtimeState.Off, c.state.value)
    }

    @Test
    fun close4401RefreshesTokenAndReconnectsImmediately() = runBlocking {
        server.enqueue(accept { ws -> ws.close(4401, "access token expired") })
        server.enqueue(accept())
        val auth = FakeAuth(base())
        val c = client(auth)
        val resyncs = AtomicInteger()
        val collector = scope.launch { c.events.collect { if (it == RealtimeEvent.Resync) resyncs.incrementAndGet() } }
        c.start()
        withTimeout(5_000) { while (resyncs.get() < 2) kotlinx.coroutines.delay(20) }
        assertEquals(1, auth.refreshes.get())
        assertEquals("Bearer t1", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer t2", server.takeRequest().getHeader("Authorization"))
        c.stop()
        collector.cancel()
    }

    @Test
    fun handshake401WithFailedRefreshStops() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"ACCESS_TOKEN_EXPIRED"}}"""))
        val auth = FakeAuth(base(), refreshTo = null)
        val c = client(auth)
        c.start()
        withTimeout(5_000) { while (auth.refreshes.get() == 0 || c.state.value != RealtimeState.Off) kotlinx.coroutines.delay(20) }
        kotlinx.coroutines.delay(300)
        assertEquals(1, server.requestCount)
        assertEquals(RealtimeState.Off, c.state.value)
    }

    @Test
    fun dropsBackOffThenReconnectAndResetAfterReady() = runBlocking {
        // 前两次服务端直接 500(握手失败),第三次连上
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(accept())
        val c = client(FakeAuth(base()))
        val waits = Collections.synchronizedList(mutableListOf<Long>())
        val watcher = scope.launch { c.state.collect { if (it is RealtimeState.Waiting) waits.add(it.retryInMs) } }
        c.start()
        withTimeout(5_000) { c.state.first { it == RealtimeState.Connected } }
        assertEquals(listOf(50L, 100L), waits.toList())
        assertEquals(3, server.requestCount)
        c.stop()
        watcher.cancel()
    }

    @Test
    fun networkAvailableSkipsTheWait() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(accept())
        val c = RealtimeClient(http, FakeAuth(base()), scope, Backoff(baseMs = 60_000, maxMs = 60_000), pingIntervalMs = 1_000)
        c.start()
        withTimeout(5_000) { c.state.first { it is RealtimeState.Waiting } }
        c.networkAvailable()
        withTimeout(5_000) { c.state.first { it == RealtimeState.Connected } }
        c.stop()
    }

    @Test
    fun tokenExpiringRenewsInsideTheConnection() = runBlocking {
        server.enqueue(accept { ws -> ws.send("""{"type":"token_expiring","expiresAt":"2026-11-06T10:00:00Z"}""") })
        val auth = FakeAuth(base())
        val c = client(auth)
        c.start()
        withTimeout(5_000) { while (received.none { it.contains("\"auth\"") }) kotlinx.coroutines.delay(20) }
        assertTrue(received.contains("""{"type":"auth","accessToken":"t2"}"""))
        assertEquals(1, server.requestCount)
        c.stop()
    }
}
