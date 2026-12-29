package ai.xianhuang.agent.ui

import ai.xianhuang.agent.voice.SpeechEvent
import ai.xianhuang.agent.voice.SpeechFailure
import ai.xianhuang.agent.voice.SpeechSession
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 卡片输入框语音输入:确定后字怎么插回原输入框(不覆盖)、浮层里一次听写的状态(实时填字、手改、出错留字、取消)。 */
@OptIn(ExperimentalCoroutinesApi::class)
class CardVoiceTextTest {
    @Test fun insertsAtTheEndWhenTheCursorIsAtTheEnd() {
        val v = CardVoiceText.insert(TextFieldValue("先订", TextRange(2)), "明天的票")
        assertEquals("先订明天的票", v.text)
        assertEquals(TextRange(6), v.selection)
    }

    @Test fun insertsAtTheCursorWithoutOverwriting() {
        val v = CardVoiceText.insert(TextFieldValue("订票，靠窗", TextRange(3)), "明天上午")
        assertEquals("订票，明天上午靠窗", v.text)
        assertEquals(TextRange(7), v.selection)
    }

    @Test fun aSelectionIsKeptAndTheWordsGoInFrontOfIt() {
        val v = CardVoiceText.insert(TextFieldValue("abc def", TextRange(4, 7)), "xyz")
        assertEquals("abc xyz def", v.text)
    }

    @Test fun latinWordsGetASpace() {
        assertEquals("hello world", CardVoiceText.append("hello", "world"))
        assertEquals("world", CardVoiceText.append("", " world "))
    }

    @Test fun blankSpeechChangesNothing() {
        val f = TextFieldValue("原来的", TextRange(1))
        assertEquals(f, CardVoiceText.insert(f, "  "))
    }

    private class FakeSession(override val live: Boolean = true) : SpeechSession {
        val out = Channel<SpeechEvent>(Channel.UNLIMITED)
        override val events: Flow<SpeechEvent> = out.receiveAsFlow()
        var released = 0
        var cancelled = 0
        override fun release() { released++ }
        override fun cancel() { cancelled++; out.close() }
    }

    @Test fun partialsFillTheBoxLiveAndConfirmHandsTheTextOver() = runTest(UnconfinedTestDispatcher()) {
        val d = CardDictation(clock = { 0L })
        val s = FakeSession()
        d.start(s, backgroundScope)
        assertTrue(d.listening)
        s.out.send(SpeechEvent.Partial("明天", "上午"))
        assertEquals("明天上午", d.text)
        s.out.send(SpeechEvent.Partial("明天上午十点", ""))
        assertEquals("明天上午十点", d.text)
        var got: String? = null
        d.confirm(live = true) { got = it }
        assertEquals("明天上午十点", got)
        assertEquals(1, s.cancelled)
        assertFalse(d.listening)
    }

    @Test fun anErrorMidwayKeepsWhatWasHeard() = runTest(UnconfinedTestDispatcher()) {
        val d = CardDictation(clock = { 0L })
        val s = FakeSession()
        d.start(s, backgroundScope)
        s.out.send(SpeechEvent.Partial("帮我订", "两张"))
        s.out.send(SpeechEvent.Failed(SpeechFailure.Network))
        assertEquals("帮我订两张", d.text)
        assertEquals(SpeechFailure.Network, d.failure)
        assertFalse(d.listening)
    }

    @Test fun editingStopsListeningAndKeepsTheEdit() = runTest(UnconfinedTestDispatcher()) {
        val d = CardDictation(clock = { 0L })
        val s = FakeSession()
        d.start(s, backgroundScope)
        s.out.send(SpeechEvent.Partial("明天", ""))
        d.edit("后天")
        assertEquals(1, s.cancelled)
        assertFalse(d.listening)
        s.out.trySend(SpeechEvent.Partial("明天下午", ""))
        assertEquals("后天", d.text)
        // 接着说:接在手改的字后面
        val s2 = FakeSession()
        d.start(s2, backgroundScope)
        s2.out.send(SpeechEvent.Final("下午"))
        assertEquals("后天下午", d.text)
    }

    @Test fun noMatchLeavesTheTextAndSaysSo() = runTest(UnconfinedTestDispatcher()) {
        val d = CardDictation(clock = { 0L })
        val s = FakeSession()
        d.start(s, backgroundScope)
        s.out.send(SpeechEvent.Final(""))
        assertEquals("", d.text)
        assertTrue(d.noMatch)
        assertNull(d.failure)
    }

    @Test fun aNonLiveEngineTranscribesBeforeConfirming() = runTest(UnconfinedTestDispatcher()) {
        val d = CardDictation(clock = { 0L })
        val s = FakeSession(live = false)
        d.start(s, backgroundScope)
        var got: String? = null
        d.confirm(live = false) { got = it }
        assertEquals(1, s.released)
        assertNull(got)
        s.out.send(SpeechEvent.Converting)
        s.out.send(SpeechEvent.Final("整段转写"))
        assertEquals("整段转写", got)
    }

    @Test fun stopsAtTheMinuteLimit() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        val d = CardDictation(clock = { now }, maxMs = 1_000)
        val s = FakeSession()
        d.start(s, backgroundScope)
        now = 999; d.tick()
        assertEquals(0, s.released)
        now = 1_000; d.tick()
        assertEquals(1, s.released)
    }

    @Test fun disposeDropsTheSession() = runTest(UnconfinedTestDispatcher()) {
        val d = CardDictation(clock = { 0L })
        val s = FakeSession()
        d.start(s, backgroundScope)
        d.dispose()
        assertEquals(1, s.cancelled)
        assertFalse(d.listening)
    }
}
