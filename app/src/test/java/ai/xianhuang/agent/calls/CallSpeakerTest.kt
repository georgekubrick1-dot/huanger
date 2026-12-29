package ai.xianhuang.agent.calls

import ai.xianhuang.agent.voice.cascade.CascadeVoiceSession.PcmAudioOut
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 电话里的「说」:后端合成优先;没出声就失败的那句退到系统朗读,连着失败后整通改用系统朗读;记下各用了几句。 */
class CallSpeakerTest {
    private class FakeSystem(private val available: Boolean = true) : SystemVoice {
        var opened: Locale? = null
        val said = mutableListOf<String>()
        override suspend fun open(locale: Locale): Boolean { opened = locale; return available }
        override suspend fun synthesize(text: String): PcmAudioOut { said += text; return PcmAudioOut(byteArrayOf(9, 9), 22_050) }
        override fun close() {}
    }

    /** 立刻应答的假后端:[behave] 决定每句怎么回(audio 出声后完成、error 直接失败、half 出一半后失败)。 */
    private class FakeBackend(private val up: Boolean = true, private val behave: (String) -> String) {
        var connects = 0
        fun connect(l: WebSocketListener): WebSocket {
            connects++
            val ws = object : WebSocket {
                override fun request(): Request = Request.Builder().url("http://localhost/").build()
                override fun queueSize() = 0L
                override fun send(text: String): Boolean {
                    if ("\"type\":\"say\"" !in text) return true
                    val id = Regex("\"id\":\"(\\w+)\"").find(text)!!.groupValues[1]
                    val said = Regex("\"text\":\"(.*?)\"").find(text)!!.groupValues[1]
                    when (behave(said)) {
                        "audio" -> { l.onMessage(this, """{"type":"start","id":"$id"}"""); l.onMessage(this, byteArrayOf(1, 2).toByteString())
                            l.onMessage(this, """{"type":"done","id":"$id"}""") }
                        "half" -> { l.onMessage(this, """{"type":"start","id":"$id"}"""); l.onMessage(this, byteArrayOf(1, 2).toByteString())
                            l.onMessage(this, """{"type":"error","id":"$id","message":"cut"}""") }
                        else -> l.onMessage(this, """{"type":"error","id":"$id","message":"failed"}""")
                    }
                    return true
                }
                override fun send(bytes: ByteString) = true
                override fun close(code: Int, reason: String?) = true
                override fun cancel() {}
            }
            if (up) l.onMessage(ws, """{"type":"ready","model":"m1","voice":"Aiden","lang":"en","sampleRate":24000}""")
            else l.onFailure(ws, java.io.IOException("refused"), null)
            return ws
        }
    }

    private suspend fun CallSpeaker.rates(text: String): List<Int> = mutableListOf<Int>().also { out -> stream(text) { out += it.sampleRate } }

    @Test fun backendIsUsedWhenItWorks() = runBlocking {
        val system = FakeSystem()
        val speaker = CallSpeaker(HuangerTtsStream(FakeBackend { "audio" }::connect), system, Locale.US)
        assertTrue(speaker.open())
        assertEquals(listOf(24_000), speaker.rates("Hello."))
        assertEquals(24_000, speaker.synthesize("Opening line.").sampleRate)
        assertEquals(CallSpeaker.BACKEND, speaker.engine)
        assertEquals("m1/Aiden", speaker.backendVoice)
        assertEquals(2 to 0, speaker.backendSentences to speaker.systemSentences)
        assertEquals("没用到系统朗读就不去开它", null, system.opened)
    }

    @Test fun aFailedSentenceFallsBackAndRepeatedFailuresSwitchTheWholeCall() = runBlocking {
        val system = FakeSystem()
        val backend = FakeBackend { if (it.startsWith("ok")) "audio" else "error" }
        val speaker = CallSpeaker(HuangerTtsStream(backend::connect), system, Locale.US)
        assertTrue(speaker.open())
        assertEquals(listOf(24_000), speaker.rates("ok one"))
        assertEquals("失败的这句由系统朗读说", listOf(22_050), speaker.rates("bad one"))
        assertEquals("一次失败不放弃后端", listOf(24_000), speaker.rates("ok two"))
        speaker.rates("bad two"); speaker.rates("bad three")
        assertEquals("连着两次失败后,这通剩下的都用系统朗读", listOf(22_050), speaker.rates("ok three"))
        assertEquals(CallSpeaker.MIXED, speaker.engine)
        assertEquals(2 to 4, speaker.backendSentences to speaker.systemSentences)
        assertEquals(Locale.US, system.opened)
        assertEquals(listOf("bad one", "bad two", "bad three", "ok three"), system.said)
    }

    @Test fun aSentenceCutHalfwayIsNotRepeated() = runBlocking {
        val system = FakeSystem()
        val speaker = CallSpeaker(HuangerTtsStream(FakeBackend { "half" }::connect), system, Locale.US)
        assertEquals(listOf(24_000), speaker.rates("half said"))
        assertTrue("出过声的不用系统朗读重说", system.said.isEmpty())
        assertEquals(1, speaker.cutSentences)
        // 整句合成(没人听到过)则用系统朗读重来
        assertEquals(22_050, speaker.synthesize("whole").sampleRate)
    }

    @Test fun unreachableBackendUsesSystemVoiceForTheWholeCall() = runBlocking {
        val system = FakeSystem()
        val backend = FakeBackend(up = false) { "audio" }
        val speaker = CallSpeaker(HuangerTtsStream(backend::connect), system, Locale.SIMPLIFIED_CHINESE)
        assertTrue(speaker.open())
        assertEquals(listOf(22_050), speaker.rates("你好"))
        assertEquals(listOf(22_050), speaker.rates("再见"))
        assertEquals("拨号前一次、第一句再试一次,之后不再每句去连", 2, backend.connects)
        assertEquals(CallSpeaker.SYSTEM, speaker.engine)
        assertTrue(speaker.problem.isNotBlank())
    }

    @Test fun noVoiceAtAllIsReportedBeforeDialling() = runBlocking {
        assertFalse(CallSpeaker(null, FakeSystem(available = false), Locale.US).open())
        assertTrue(CallSpeaker(null, FakeSystem(), Locale.US).open())
    }
}
