package ai.xianhuang.agent.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.voice.SpeechEngineSpec
import ai.xianhuang.agent.voice.SpeechEvent
import ai.xianhuang.agent.voice.SpeechFailure
import ai.xianhuang.agent.voice.SpeechSession
import ai.xianhuang.agent.voice.VoiceSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 决策卡输入框的话筒(0.7.0.0):点一下直接开始听(不开浮层),转写实时插进原框(不覆盖已有的字),再点停;
 * 录着时手打字就停;没有录音权限时不录、给提示。用假的语音来源(测试钩子喂识别结果),不用麦克风。
 * 截图写到 files/card-voice-shots/(真机证据用)。
 */
@RunWith(AndroidJUnit4::class)
class CardVoiceInputTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class FakeSession : SpeechSession {
        val out = Channel<SpeechEvent>(Channel.UNLIMITED)
        override val events: Flow<SpeechEvent> = out.receiveAsFlow()
        override val live = true
        @Volatile var cancelled = 0
        @Volatile var released = 0
        override fun release() { released++ }
        override fun cancel() { cancelled++; out.close() }
    }

    private class FakeVoice : VoiceSource {
        val sessions = mutableListOf<FakeSession>()
        override fun spec(): SpeechEngineSpec = SpeechEngineSpec.System(onDevice = true)
        override fun start(language: String?): SpeechSession = FakeSession().also { sessions += it }
    }

    private val voice = FakeVoice()
    private var mic = true
    private lateinit var state: DecisionCardState
    private val other get() = state.other

    private fun card(initial: String = "", dark: Boolean = false) {
        state = DecisionCardState(emptySet(), initial, "", false)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                CompositionLocalProvider(LocalCardVoice provides CardVoiceHost(voice, micGranted = { mic })) {
                    Box(Modifier.fillMaxSize().padding(16.dp)) {
                        Column(Modifier.testTag("shot")) {
                            DecisionCard(listOf(DecisionItem(
                                kind = "决策 · 订票", question = "选哪一班？", options = listOf("8:00", "10:30"),
                                onPick = {}, onFree = {},
                            )), states = listOf(state))
                        }
                    }
                }
            }
        }
    }

    private fun waitTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitNoTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }
    private fun micCount() = compose.onAllNodesWithTag("$CARD_VOICE-mic").fetchSemanticsNodes().size

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "card-voice-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun bothFieldsHaveAMic() {
        card()
        assertEquals(2, micCount())
        shot("01-mic-in-fields")
    }

    @Test fun tapListensRightAwayAndWordsGoStraightIntoTheField() {
        card()
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.waitForIdle()
        // 不开浮层:话筒变成录音中(橙色光圈),字直接进输入框
        assertTrue(compose.onAllNodesWithTag("$CARD_VOICE-panel").fetchSemanticsNodes().isEmpty())
        assertEquals(1, voice.sessions.size)
        waitTag("$CARD_VOICE-mic-on")
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Partial("明天上午", "十点")) }
        compose.waitUntil(5_000) { other == "明天上午十点" }
        shot("02-listening-inline")
    }

    @Test fun tapAgainStopsAndKeepsWhatWasThere() {
        card("先订")
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.waitForIdle()
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Partial("靠窗的座位", "")) }
        compose.waitUntil(5_000) { other == "先订靠窗的座位" }
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Final("靠窗的座位")) }
        waitTag("$CARD_VOICE-mic-off")
        compose.runOnIdle { assertEquals("先订靠窗的座位", other) }
        shot("03-stopped")
    }

    @Test fun emptySecondTapStopsBeforeFinalAndKeepsDraft() {
        card("原草稿")
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        waitTag("$CARD_VOICE-mic-on")
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        waitNoTag("$CARD_VOICE-mic-on")
        assertEquals(1, voice.sessions.single().released)
        compose.runOnIdle { assertEquals("原草稿", other) }
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        assertEquals(1, voice.sessions.size)
        assertEquals(1, voice.sessions.single().released)
        compose.runOnIdle { voice.sessions.single().out.trySend(SpeechEvent.Final("  ")) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("原草稿", other) }
        assertTrue(compose.onAllNodesWithTag("$CARD_VOICE-notice").fetchSemanticsNodes().isEmpty())
    }

    @Test fun typingWhileListeningStopsIt() {
        card()
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.waitForIdle()
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Partial("明天", "")) }
        compose.waitUntil(5_000) { other == "明天" }
        compose.onAllNodesWithTag(DECISION_FIELD_INPUT)[0].performTextReplacement("后天上午")
        waitTag("$CARD_VOICE-mic-off")
        compose.runOnIdle { assertEquals("后天上午", other) }
        assertEquals(1, voice.sessions[0].cancelled)
    }

    @Test fun noMicPermissionDoesNotListenAndSaysSo() {
        mic = false
        card()
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.waitForIdle()
        assertTrue(voice.sessions.isEmpty())
        // 在 App 里:和底部听写一样弹录音权限说明
        waitTag("voice-sheet")
        compose.runOnIdle { assertEquals("", other) }
    }

    @Test fun anErrorMidwayKeepsTheWordsAndSaysWhy() {
        card()
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            voice.sessions[0].out.trySend(SpeechEvent.Partial("帮我订两张", ""))
            voice.sessions[0].out.trySend(SpeechEvent.Failed(SpeechFailure.Network))
        }
        waitNoTag("$CARD_VOICE-mic-on")
        assertTrue(compose.onAllNodesWithTag("$CARD_VOICE-notice").fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { assertEquals("帮我订两张", other) }
        shot("04-error-kept")
    }

    @Test fun onlyOneFieldListensAtATime() {
        card()
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.waitForIdle()
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Partial("靠窗", "")) }
        compose.waitUntil(5_000) { other == "靠窗" }
        // 点备注的话筒:「其他」那段停掉(字留着),只有备注在录
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[1].performClick()
        compose.waitForIdle()
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Final("靠窗")) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("$CARD_VOICE-mic-on", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        assertEquals(2, voice.sessions.size)
        compose.runOnIdle { voice.sessions[1].out.trySend(SpeechEvent.Partial("少辣", "")) }
        compose.waitUntil(5_000) { state.note == "少辣" }
        compose.runOnIdle { assertEquals("靠窗", other) }
        shot("05-one-at-a-time")
    }

    @Test fun focusingTheOtherFieldStopsListening() {
        card()
        compose.onAllNodesWithTag("$CARD_VOICE-mic")[0].performClick()
        compose.waitForIdle()
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Partial("明天", "")) }
        compose.waitUntil(5_000) { other == "明天" }
        compose.onAllNodesWithTag(DECISION_FIELD_INPUT)[1].performClick()
        compose.waitForIdle()
        compose.runOnIdle { voice.sessions[0].out.trySend(SpeechEvent.Final("明天")) }
        waitNoTag("$CARD_VOICE-mic-on")
        compose.runOnIdle { assertEquals("明天", other) }
    }
}
