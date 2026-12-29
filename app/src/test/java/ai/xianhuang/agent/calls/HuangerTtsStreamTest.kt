package ai.xianhuang.agent.calls

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 后端流式合成的连接:按句收音频、失败与超时、取消只取消那一句、断线后重连。 */
class HuangerTtsStreamTest {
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

    private class Server {
        val sockets = mutableListOf<FakeSocket>()
        val listeners = mutableListOf<WebSocketListener>()
        val sock get() = sockets.last()
        val listener get() = listeners.last()
        fun connect(l: WebSocketListener): WebSocket = FakeSocket().also { sockets += it; listeners += l }
        fun ready() = listener.onMessage(sock, """{"type":"ready","model":"m1","voice":"Jennifer","lang":"en","sampleRate":24000}""")
        fun text(s: String) = listener.onMessage(sock, s)
        fun audio(vararg b: Byte) = listener.onMessage(sock, b.toByteString())
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(5_000) { block() } }
    private fun id(sent: String) = Regex("\"id\":\"(\\w+)\"").find(sent)!!.groupValues[1]

    @Test fun audioArrivesInOrderAndOddBytesAreCarried() = test {
        val server = Server()
        val tts = HuangerTtsStream(server::connect)
        val got = mutableListOf<ByteArray>()
        val job = async { tts.say("Hello there.") { got += it } }
        while (server.sockets.isEmpty()) kotlinx.coroutines.yield()
        server.ready()
        val sent = server.sock.texts.receive()
        assertTrue(sent, "\"type\":\"say\"" in sent && "Hello there." in sent)
        val id = id(sent)
        server.text("""{"type":"start","id":"$id"}""")
        server.audio(1, 2, 3)      // 一个半采样:零头留给下一块
        server.audio(4, 5, 6)
        server.text("""{"type":"done","id":"$id","ms":{"first":200,"total":900},"bytes":6}""")
        job.await()
        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(3, 4, 5, 6)), got.map { it.toList() })
        assertEquals(HuangerTtsStream.Ready("m1", "Jennifer", 24000), tts.info)
        tts.close()
    }

    @Test fun errorBeforeAudioCanBeRetriedElsewhere() = test {
        val server = Server()
        val tts = HuangerTtsStream(server::connect)
        val job = async { runCatching { tts.say("x") {} }.exceptionOrNull() }
        while (server.sockets.isEmpty()) kotlinx.coroutines.yield()
        server.ready()
        val id = id(server.sock.texts.receive())
        server.text("""{"type":"error","id":"$id","message":"upstream failed"}""")
        val e = job.await() as TtsFailure
        assertFalse("还没出声:可以换系统朗读重说", e.gotAudio)
        assertEquals("upstream failed", e.message)
    }

    @Test fun noAudioInTimeFailsAndCancelsThatSentence() = test {
        val server = Server()
        val tts = HuangerTtsStream(server::connect, firstAudioMs = 60)
        val job = async { runCatching { tts.say("x") {} }.exceptionOrNull() }
        while (server.sockets.isEmpty()) kotlinx.coroutines.yield()
        server.ready()
        val id = id(server.sock.texts.receive())
        server.text("""{"type":"start","id":"$id"}""")
        assertTrue(job.await() is TtsFailure)
        val cancel = server.sock.texts.receive()
        assertTrue(cancel, "\"type\":\"cancel\"" in cancel && id in cancel)
    }

    @Test fun timeWaitingBehindOtherSentencesDoesNotCountAsNoAudio() = test {
        val server = Server()
        val tts = HuangerTtsStream(server::connect, firstAudioMs = 80, queueMs = 2_000)
        val job = async { tts.say("queued behind a long one") {} }
        while (server.sockets.isEmpty()) kotlinx.coroutines.yield()
        server.ready()
        val id = id(server.sock.texts.receive())
        kotlinx.coroutines.delay(250)   // 前面的句子还在合成:比 firstAudioMs 久,不算超时
        server.text("""{"type":"start","id":"$id"}""")
        server.audio(1, 2)
        server.text("""{"type":"done","id":"$id"}""")
        job.await()
    }

    @Test fun neverStartedSentenceFailsAfterTheQueueLimit() = test {
        val server = Server()
        val tts = HuangerTtsStream(server::connect, queueMs = 80)
        val job = async { runCatching { tts.say("x") {} }.exceptionOrNull() }
        while (server.sockets.isEmpty()) kotlinx.coroutines.yield()
        server.ready()
        assertTrue(job.await() is TtsFailure)
    }

    @Test fun cancellingTheCoroutineCancelsOnlyThatSentence() = test {
        val server = Server()
        val tts = HuangerTtsStream(server::connect)
        val job = launch { tts.say("first") {} }
        while (server.sockets.isEmpty()) kotlinx.coroutines.yield()
        server.ready()
        val id = id(server.sock.texts.receive())
        job.cancelAndJoin()
        val cancel = server.sock.texts.receive()
        assertTrue(cancel, "\"type\":\"cancel\"" in cancel && id in cancel)
        assertFalse("连接留着给下一句用", server.sock.cancelled)
    }

    @Test fun rejectedHandshakeCarriesTheStatusAndNextSentenceReconnects() = test {
        val server = Server()
        val tts = HuangerTtsStream(server::connect)
        val first = async { runCatching { tts.say("x") {} }.exceptionOrNull() }
        while (server.sockets.isEmpty()) kotlinx.coroutines.yield()
        server.listener.onFailure(server.sock, java.io.IOException("closed"), null)
        assertTrue(first.await() is TtsFailure)
        val second = async { tts.say("y") {} }
        while (server.sockets.size < 2) kotlinx.coroutines.yield()
        server.ready()
        val id = id(server.sock.texts.receive())
        server.text("""{"type":"start","id":"$id"}""")
        server.audio(1, 2)
        server.text("""{"type":"done","id":"$id"}""")
        second.await()
        assertEquals(2, server.sockets.size)
    }

    @Test fun closedStreamRefusesNewSentences() = test {
        val tts = HuangerTtsStream(Server()::connect)
        tts.close()
        try { tts.say("x") {}; fail("关掉以后不该再连") } catch (_: TtsFailure) {}
    }
}
