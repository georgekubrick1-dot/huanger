package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.voice.HoldToTalk
import ai.xianhuang.agent.voice.SpeechEvent
import ai.xianhuang.agent.voice.SpeechSession
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class VoiceWaitingCopyTest {
    @Test fun delayedFinalKeepsEditAndSendCopyDistinctForLiveAndProvider() {
        for (live in listOf(true, false)) {
            for (destination in listOf(HoldToTalk.Destination.Edit, HoldToTalk.Destination.Send)) {
                var now = 0L
                var releases = 0
                var cancels = 0
                val hold = HoldToTalk(clock = { now })
                hold.press(object : SpeechSession {
                    override val live = live
                    override val events = emptyFlow<SpeechEvent>()
                    override fun release() { releases++ }
                    override fun cancel() { cancels++ }
                })
                hold.aim(destination)
                hold.onEvent(SpeechEvent.Partial("订明天", "的票"))
                // 和 VoiceHold.end 一样，在 Converting 丢失落点之前保留纯展示状态。
                val waitingDestination = (hold.state.value as HoldToTalk.State.Listening).destination
                now = 1_000
                hold.release()
                val expectedCopy = if (destination == HoldToTalk.Destination.Edit) R.string.voice_editing else R.string.voice_sending
                assertEquals(expectedCopy, voiceWaitingCopy(waitingDestination))
                assertNotEquals(voiceWaitingCopy(HoldToTalk.Destination.Edit), voiceWaitingCopy(HoldToTalk.Destination.Send))
                assertEquals(1, releases)
                assertEquals(0, cancels)
                if (live) {
                    assertEquals(destination, (hold.state.value as HoldToTalk.State.Listening).destination)
                } else {
                    assertEquals(HoldToTalk.State.Converting, hold.state.value)
                    hold.onEvent(SpeechEvent.Converting)
                    assertEquals(expectedCopy, voiceWaitingCopy(waitingDestination))
                }
                hold.onEvent(SpeechEvent.Final("订明天的票"))
                assertEquals(HoldToTalk.State.Done("订明天的票", destination), hold.state.value)
                // 编辑只交付 Edit 结果，不能因等待文案变为 Send。
                assertEquals("帮我订明天的票", HoldToTalk.join("帮我", (hold.state.value as HoldToTalk.State.Done).text))
            }
        }
    }
}
