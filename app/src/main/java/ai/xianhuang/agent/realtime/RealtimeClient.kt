package ai.xianhuang.agent.realtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * 后端 `/ws` 的长连接(协议见 [RealtimeProtocol])。只管连接本身,不认识安卓:前台服务、网络回调由 [RealtimeHub] 接。
 *
 * - [start] 后一直保持连接,直到 [stop];
 * - 心跳:OkHttp 的 WebSocket ping(间隔 [pingIntervalMs]),对端一个周期不回 pong 就判断连接已死、走重连;
 *   服务端自己每 30 秒发的 ping 由 OkHttp 自动回;
 * - 握手 401、关闭码 4401:调 [RealtimeAuth.refreshAccessToken] 后马上重连;刷新失败(已退出登录)就停下;
 * - 关闭码 4400:协议错误,按封顶的间隔再连,不立即重连;
 * - 其他断开:退避 1s、2s、4s… 封顶 30s,收到 ready 后从头算;[networkAvailable] 让正在等的那一次马上重连;
 * - 连接内续期:收到 token_expiring 就刷新令牌并发 auth,连接不断;
 * - 每次收到 ready 发一个 [RealtimeEvent.Resync]。
 */
class RealtimeClient(
    private val http: OkHttpClient,
    private val auth: RealtimeAuth,
    private val scope: CoroutineScope,
    private val backoff: Backoff = Backoff(),
    pingIntervalMs: Long = 25_000,
    private val log: (String) -> Unit = {},
    /** 握手时额外带的请求头(本机认得的事件、versionCode 等,见 [RealtimeProtocol.EVENTS_HEADER])。 */
    private val handshakeHeaders: Map<String, String> = emptyMap(),
) {
    private val client = http.newBuilder().pingInterval(pingIntervalMs, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS).build()

    private val _events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<RealtimeEvent> = _events.asSharedFlow()

    private val _state = MutableStateFlow<RealtimeState>(RealtimeState.Off)
    val state: StateFlow<RealtimeState> = _state.asStateFlow()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    @Volatile private var socket: WebSocket? = null

    /** 已经在跑就什么也不做。 */
    @Synchronized fun start() {
        if (job?.isActive == true) return
        backoff.reset()
        job = scope.launch { loop() }
    }

    @Synchronized fun stop() {
        job?.cancel()
        job = null
        socket?.close(1000, "bye")
        socket = null
        _state.value = RealtimeState.Off
    }

    /** 网络恢复:正在等重连的话马上连。 */
    fun networkAvailable() { wake.trySend(Unit) }

    private sealed interface Outcome {
        /** 握手失败:[status] 是 HTTP 状态(没有响应为 0)。 */
        data class Failed(val status: Int, val error: Throwable?) : Outcome
        data class Closed(val code: Int, val reason: String) : Outcome
    }

    private suspend fun loop() {
        var refreshedFor401 = false
        while (scope.isActive) {
            val token = auth.accessToken()
            if (token == null) { _state.value = RealtimeState.Off; return }
            _state.value = RealtimeState.Connecting
            val outcome = connectOnce(token)
            log("realtime closed: $outcome")
            val unauthorized = (outcome is Outcome.Failed && outcome.status == 401) ||
                (outcome is Outcome.Closed && outcome.code == RealtimeProtocol.CLOSE_UNAUTHORIZED)
            if (unauthorized && !refreshedFor401) {
                // 刷新失败 = 登录态已被清掉:停下,等账号变化时 Hub 再 start
                if (auth.refreshAccessToken() == null) { _state.value = RealtimeState.Off; return }
                refreshedFor401 = true
                continue
            }
            refreshedFor401 = false
            val wait = if (outcome is Outcome.Closed && outcome.code == RealtimeProtocol.CLOSE_PROTOCOL) backoff.max() else backoff.next()
            _state.value = RealtimeState.Waiting(wait, outcome.toString())
            while (wake.tryReceive().isSuccess) Unit // 之前攒下的唤醒不算
            withTimeoutOrNull(wait) { wake.receive() }
        }
    }

    private suspend fun connectOnce(token: String): Outcome {
        val done = CompletableDeferred<Outcome>()
        val request = Request.Builder().url(RealtimeProtocol.wsUrl(auth.baseUrl))
            .header("Authorization", "Bearer $token")
            .apply { handshakeHeaders.forEach { (k, v) -> header(k, v) } }
            .build()
        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, RealtimeProtocol.parse(text))
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                done.complete(Outcome.Closed(code, reason))
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.complete(Outcome.Closed(code, reason)) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                done.complete(Outcome.Failed(response?.code ?: 0, t))
                response?.close()
            }
        })
        socket = ws
        return try {
            done.await()
        } finally {
            ws.cancel()
            if (socket === ws) socket = null
        }
    }

    private fun handle(ws: WebSocket, frame: ServerFrame) {
        when (frame) {
            is ServerFrame.Ready -> {
                backoff.reset()
                _state.value = RealtimeState.Connected
                _events.tryEmit(RealtimeEvent.Resync)
            }
            is ServerFrame.Event -> frame.event?.let { _events.tryEmit(it) }
            is ServerFrame.TokenExpiring -> scope.launch {
                val fresh = auth.refreshAccessToken() ?: return@launch
                ws.send(RealtimeProtocol.auth(fresh))
            }
            is ServerFrame.Error -> log("realtime error ${frame.code} ${frame.channel}")
            else -> Unit
        }
    }
}
