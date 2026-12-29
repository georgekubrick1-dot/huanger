package ai.xianhuang.agent.calls

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.biz.BizEndpoints
import ai.xianhuang.agent.voice.HuangerStreamSpeech
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 后端合成没成:[gotAudio] 为 true 表示这一句已经出过声(再用别的办法重说会重复)。 */
internal class TtsFailure(message: String, val gotAudio: Boolean = false, val code: Int = 0) : Exception(message)

/**
 * 后端流式语音合成的一条连接(`wss://…/tts/stream`,协议见后端 docs/huanger-tts.md):一通电话开一条,
 * 一句一句地送文本([say]),音频(PCM16 单声道,[Ready.sampleRate])一块块回来。几句可以同时在等,服务端按送到的顺序合成;
 * 协程被取消(对方插话)时只取消那一句。连接断了下一句自动重连。
 */
internal class HuangerTtsStream(
    private val connect: (WebSocketListener) -> WebSocket,
    private val openTimeoutMs: Long = 6_000,
    /** 服务端开始合成这一句后,等第一块声音最多这么久。 */
    private val firstAudioMs: Long = 8_000,
    /** 出声以后两块之间最多隔这么久。 */
    private val idleMs: Long = 6_000,
    /** 送出去到服务端开始合成(前面还排着别的句子)最多等这么久。 */
    private val queueMs: Long = 30_000,
) {
    data class Ready(val model: String, val voice: String, val sampleRate: Int)

    private sealed interface Item {
        class Chunk(val pcm: ByteArray) : Item
        data object Started : Item
        data object Done : Item
        class Failed(val message: String) : Item
    }

    private class Link(val ready: CompletableDeferred<Ready>) {
        /** 连接建好后才有;回调可能在它赋值前就来(连不上时立刻失败),用之前都包着 runCatching。 */
        lateinit var ws: WebSocket
        val jobs = ConcurrentHashMap<String, Channel<Item>>()
        @Volatile var current: String? = null
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val serial = AtomicLong(0)
    @Volatile private var link: Link? = null
    @Volatile private var closed = false
    /** 最近一次连上时服务端报的模型、音色、采样率。 */
    @Volatile var info: Ready? = null
        private set

    /** 连上并等服务端就绪;连不上抛 [TtsFailure]。 */
    suspend fun open(): Ready {
        val l = ensure()
        return withTimeoutOrNull(openTimeoutMs) { l.ready.await() } ?: run {
            drop(l, "connect timeout")
            throw TtsFailure("tts connect timeout")
        }
    }

    /** 合成一句,音频按到达顺序交给 [onChunk];这一句失败抛 [TtsFailure]。 */
    suspend fun say(text: String, onChunk: suspend (ByteArray) -> Unit) {
        open()
        // 刚等到就绪的那条;恰好这时断了就再连一条,它没就绪时下面的发送会失败,按这一句失败算
        val l = ensure()
        val id = "s" + serial.incrementAndGet()
        val events = Channel<Item>(Channel.UNLIMITED)
        l.jobs[id] = events
        var got = false
        var started = false
        var carry: Byte? = null
        try {
            if (!l.ws.send(buildJsonObject { put("type", "say"); put("id", id); put("text", text) }.toString())) throw TtsFailure("tts send failed")
            while (true) {
                // 几句同时在等时服务端按顺序合成:排队的时间不算在「等第一块声音」里
                val wait = if (got) idleMs else if (started) firstAudioMs else queueMs
                val item = withTimeoutOrNull(wait) { events.receive() } ?: throw TtsFailure("tts timeout", got)
                when (item) {
                    Item.Started -> started = true
                    is Item.Chunk -> {
                        // 一个采样两个字节:上游偶尔把一个采样拆在两块里,零头留给下一块
                        var pcm = item.pcm
                        carry?.let { pcm = byteArrayOf(it) + pcm; carry = null }
                        if (pcm.size % 2 == 1) { carry = pcm[pcm.size - 1]; pcm = pcm.copyOf(pcm.size - 1) }
                        if (pcm.isNotEmpty()) { got = true; onChunk(pcm) }
                    }
                    Item.Done -> if (got) return else throw TtsFailure("tts returned no audio")
                    is Item.Failed -> throw TtsFailure(item.message, got)
                }
            }
        } catch (e: CancellationException) {
            runCatching { l.ws.send(buildJsonObject { put("type", "cancel"); put("id", id) }.toString()) }
            throw e
        } catch (e: TtsFailure) {
            // 等不到的那句别留在服务端排着
            runCatching { l.ws.send(buildJsonObject { put("type", "cancel"); put("id", id) }.toString()) }
            throw e
        } finally {
            l.jobs.remove(id)
        }
    }

    /** 断开当前连接(下一句会重连);只给仿真和测试模拟掉线用。 */
    internal fun dropConnection() {
        link?.let { drop(it, "connection dropped") }
    }

    fun close() {
        closed = true
        val l = synchronized(lock) { link.also { link = null } } ?: return
        runCatching { l.ws.send("""{"type":"end"}""") }
        runCatching { l.ws.close(1000, null) }
        fail(l, "closed")
    }

    private fun ensure(): Link = synchronized(lock) {
        if (closed) throw TtsFailure("tts closed")
        link?.let { return it }
        val ready = CompletableDeferred<Ready>()
        val mine = Link(ready)
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                val id = m.s("id")
                when (m.s("type")) {
                    "ready" -> {
                        val r = Ready(m.s("model"), m.s("voice"), (m["sampleRate"] as? JsonPrimitive)?.intOrNull ?: 24_000)
                        info = r
                        ready.complete(r)
                    }
                    "start" -> { mine.current = id; mine.jobs[id]?.trySend(Item.Started) }
                    "done" -> { if (mine.current == id) mine.current = null; mine.jobs[id]?.trySend(Item.Done) }
                    "error" -> {
                        if (mine.current == id) mine.current = null
                        mine.jobs[id]?.trySend(Item.Failed(m.s("message").ifBlank { "tts failed" }))
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val id = mine.current ?: return
                mine.jobs[id]?.trySend(Item.Chunk(bytes.toByteArray()))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code ?: 0
                ready.completeExceptionally(TtsFailure(if (code > 0) "tts handshake $code" else "tts connection failed", code = code))
                drop(mine, "connection failed")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = drop(mine, "connection closed")
        }
        mine.ws = connect(listener)
        // 建连时当场失败的不留着:下一句重新连
        if (!ready.isCancelled && runCatching { ready.getCompletionExceptionOrNull() }.getOrNull() == null) link = mine
        mine
    }

    private fun drop(l: Link, why: String) {
        synchronized(lock) { if (link === l) link = null }
        runCatching { l.ws.cancel() }
        if (!l.ready.isCompleted) l.ready.completeExceptionally(TtsFailure("tts $why"))
        fail(l, why)
    }

    private fun fail(l: Link, why: String) {
        l.jobs.values.forEach { it.trySend(Item.Failed("tts $why")) }
    }

    private fun JsonObject.s(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()

    companion object {
        /** 晃儿后端的 `/tts/stream` 路径。 */
        const val PATH = "/tts/stream"

        /**
         * App 里用的那个:连闲晃后端,带登录令牌。[language] 是 zh 或 en;[voice] 为空用后端这种语言的默认音色。
         * 没登录为 null。
         */
        fun create(context: Context, language: String, voice: String, speed: Float = 1f): HuangerTtsStream? {
            val account = HuangerAccount.get(context.applicationContext)
            if (!account.signedIn) return null
            val url = HuangerAccount.endpoints.ws(BizEndpoints.HUANGER + PATH).replaceFirst("ws", "http").toHttpUrl().newBuilder()
                .addQueryParameter("lang", if (language == "en") "en" else "zh")
                .apply { if (voice.isNotBlank()) addQueryParameter("voice", voice) }
                .addQueryParameter("rate", CallAudioFormat.OUTPUT_RATE.toString())
                .apply { if (speed != 1f) addQueryParameter("speed", speed.toString()) }
                .build().toString().replaceFirst("http", "ws")
            return HuangerTtsStream(connect = { listener ->
                val token = account.session.accessToken().orEmpty()
                HuangerStreamSpeech.http.newWebSocket(Request.Builder().url(url)
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}").build(), listener)
            })
        }
    }
}
