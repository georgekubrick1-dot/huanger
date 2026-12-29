package ai.xianhuang.agent.calls

import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.voice.SpeechEvent
import ai.xianhuang.agent.voice.SpeechFailure
import ai.xianhuang.agent.voice.SpeechSession
import ai.xianhuang.agent.voice.cascade.CascadeVoiceSession
import ai.xianhuang.agent.voice.cascade.CascadeVoiceSession.PcmAudioOut
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * 通话中途出错:先说一句道别再收场,对方不会说着说着突然断线;真的说不出来才直接收场(0.7.3.15 遗留)。
 * 用虚拟时钟跑真的 [CascadeVoiceSession];识别、模型、合成是假的。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallFaultGoodbyeTest {
    private val bye = "我这边出了点故障,再见。"
    private val nudge = "请问能听到吗?"

    /** 松手就给一个固定结果的识别。 */
    private class Listen(private val result: SpeechEvent) : SpeechSession {
        private val released = MutableSharedFlow<Unit>(replay = 1)
        override val events: Flow<SpeechEvent> = flow { released.first(); emit(result) }
        override val live = true
        override fun release() { released.tryEmit(Unit) }
        override fun cancel() { released.tryEmit(Unit) }
    }

    private class Brain(private val answer: suspend (suspend (String) -> Unit) -> Boolean) : CallBrainPort {
        var asked = 0
        override fun remember(text: String) = Unit
        override suspend fun reply(heard: String, say: suspend (String) -> Unit): Boolean { asked++; return answer(say) }
    }

    private inner class Call(
        val test: TestScope,
        val brain: Brain = Brain { say -> say("好的。"); false },
        heard: SpeechEvent = SpeechEvent.Final("可以,你说吧"),
        speak: suspend (String) -> PcmAudioOut = { PcmAudioOut(ByteArray(48_000), 24_000) },
        idleNudgeMs: Long = 0L,
    ) {
        val events = mutableListOf<CallVoiceEvent>()
        val session = CascadeVoiceSession(
            brain = brain, listen = { Listen(heard) }, speak = speak, silenceMs = 700, bargeIn = true,
            dispatcher = StandardTestDispatcher(test.testScheduler), clock = { test.testScheduler.currentTime },
            idleNudgeMs = idleNudgeMs, nudgeLine = nudge, silenceBye = "先不打扰了,再见。", faultBye = bye,
        )
        init { test.launch { session.events.collect { events += it } } }

        val spoken get() = events.filterIsInstance<CallVoiceEvent.AssistantTranscript>().joinToString("") { it.text }
        val failure get() = events.filterIsInstance<CallVoiceEvent.Failed>().firstOrNull()?.error as CallMediaFailure?

        /** 对方说一句(半秒),再静 [quietMs]。 */
        fun callee(quietMs: Int = 2_000) {
            val loud = ByteArray(640).also { b ->
                for (i in 0 until 320) { val v = (6_000 * sin(2 * PI * 200 * i / 16_000)).toInt(); b[i * 2] = v.toByte(); b[i * 2 + 1] = (v shr 8).toByte() }
            }
            repeat(25) { frame(loud) }
            repeat(quietMs / 20) { frame(ByteArray(640)) }
        }

        private fun frame(b: ByteArray) { session.sendPcm16(b); test.advanceTimeBy(20) }
    }

    @Test fun modelThatKeepsFailingSaysGoodbyeBeforeTheCallFails() = runTest {
        val call = Call(this, Brain { throw ModelError.Network(detail = "timeout") })
        call.callee(); call.callee()
        assertEquals("", call.spoken)
        assertEquals(null, call.failure)
        call.callee()
        advanceTimeBy(5_000)
        assertEquals(3, call.brain.asked)
        assertEquals(bye, call.spoken)
        assertEquals("model_failed", call.failure?.text?.code)
        // 道别播完才报失败:最后一块声音在它前面
        val last = call.events.indexOfLast { it is CallVoiceEvent.Audio }
        assertTrue(last in 0 until call.events.indexOfFirst { it is CallVoiceEvent.Failed })
        assertFalse(call.events.any { it is CallVoiceEvent.Finished })
        call.session.close()
    }

    @Test fun nudgesInBetweenDoNotHideAModelThatNeverAnswers() = runTest {
        val call = Call(this, Brain { throw ModelError.Network(detail = "timeout") }, idleNudgeMs = 3_000)
        repeat(3) { call.callee(quietMs = 5_000) }
        advanceTimeBy(5_000)
        assertTrue(nudge in call.spoken)
        assertTrue(call.spoken.endsWith(bye))
        assertEquals("model_failed", call.failure?.text?.code)
        call.session.close()
    }

    @Test fun recognitionWithoutQuotaSaysGoodbyeAtOnce() = runTest {
        val call = Call(this, heard = SpeechEvent.Failed(SpeechFailure.Provider(ModelError.PolicyRefused("insufficient_quota", "no credits"))))
        call.callee()
        advanceTimeBy(5_000)
        assertEquals(bye, call.spoken)
        assertEquals("speech_quota", call.failure?.text?.code)
        call.session.close()
    }

    @Test fun nothingLeftToSpeakWithFailsWithoutWaiting() = runTest {
        val call = Call(this, Brain { say -> say("第一句。第二句。第三句。"); false }, speak = { error("no voice") })
        call.callee()
        assertEquals("speech_tts", call.failure?.text?.code)
        assertEquals("", call.spoken)
        call.session.close()
    }

    @Test fun goodbyeThatCannotBeSpokenKeepsTheFirstReasonAndDoesNotHang() = runTest {
        val broken = Call(this, speak = { error("no voice") })
        broken.session.giveUp(CallMediaFailure(CallMsg.CARRIER_INPUT_STALLED()))
        advanceTimeBy(2_000)
        assertEquals("audio_stopped", broken.failure?.text?.code)
        broken.session.close()

        val stuck = Call(this, speak = { awaitCancellation() })
        stuck.session.giveUp(CallMediaFailure(CallMsg.CARRIER_INPUT_STALLED()))
        advanceTimeBy(9_000)
        assertEquals(null, stuck.failure)
        advanceTimeBy(2_000)
        assertEquals("audio_stopped", stuck.failure?.text?.code)
        stuck.session.close()
    }

    @Test fun answersThatComeBackKeepTheCallGoing() = runTest {
        var turn = 0
        val call = Call(this, Brain { say -> if (turn++ % 3 != 2) throw ModelError.Network(detail = "timeout"); say("好的。"); false })
        repeat(6) { call.callee() }
        assertEquals(null, call.failure)
        assertEquals("好的。好的。", call.spoken)
        call.session.close()
    }
}
