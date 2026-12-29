package ai.xianhuang.agent.ui

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.voice.SpeechEngineSpec
import ai.xianhuang.agent.voice.SpeechEvent
import ai.xianhuang.agent.voice.SpeechSession
import ai.xianhuang.agent.voice.VoiceSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import ai.xianhuang.agent.voice.SpeechFailure
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 对话输入栏按住说话:长按输入框浮起「在听」卡片,松开后字直接发出(接在输入框已有的字后面);上滑进取消区松开什么都不发,滑回来恢复发送;没认出字不发。用假的语音来源,不用麦克风。 */
@RunWith(AndroidJUnit4::class)
class VoiceHoldTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule(order = Int.MIN_VALUE + 1) val noCapsule = ai.xianhuang.agent.NoCapsuleOverlay()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** 假会话:事件由测试喂;记下松开、取消的次数。 */
    private class FakeSession : SpeechSession {
        val out = Channel<SpeechEvent>(Channel.UNLIMITED)
        override val events: Flow<SpeechEvent> = out.receiveAsFlow()
        override val live = true
        @Volatile var released = 0
        @Volatile var cancelled = 0
        override fun release() { released++ }
        override fun cancel() { cancelled++; out.close() }
    }

    private class FakeVoice : VoiceSource {
        val sessions = mutableListOf<FakeSession>()
        override fun spec(): SpeechEngineSpec = SpeechEngineSpec.System(onDevice = true)
        override fun start(language: String?): SpeechSession = FakeSession().also { sessions += it }
    }

    private val voice = FakeVoice()
    /** 发出去的话(和发送键同一条路:输入框里的字连同说的话)。 */
    private val sent = mutableListOf<String>()

    @Before fun grantMic() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val permission = Manifest.permission.RECORD_AUDIO
        val granted = android.content.pm.PackageManager.PERMISSION_GRANTED
        if (context.checkSelfPermission(permission) != granted) {
            inst.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        assertEquals("麦克风权限必须已授权", granted, context.checkSelfPermission(permission))
    }

    private fun composer(text: String = "", dark: Boolean = false) = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            var t by remember { mutableStateOf(text) }
            Box(Modifier.fillMaxSize()) {
                Composer(
                    Modifier.align(androidx.compose.ui.Alignment.BottomCenter), t, { t = it }, ComposerMode.Idle, hasHistory = false, onSend = {}, onStop = {},
                    // 和主题一样关掉动画:按住时输入栏的流动渐变(voiceMotion)每帧都在走,不关的话 Compose 永远不空闲
                    reduceMotion = true,
                    voice = voice,
                    onVoiceSend = { sent += ai.xianhuang.agent.voice.HoldToTalk.join(t, it); t = "" },
                )
            }
        }
    }

    private fun waitTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitNoTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }

    @Test fun micTapDictatesDraftAndSecondTapStopsWithoutSending() {
        composer("帮我")
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        compose.waitUntil(5_000) { voice.sessions.size == 1 }
        waitTag("composer-mic-on")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("订", "明天"))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("帮我订明天").fetchSemanticsNodes().isNotEmpty()
        }
        session.out.trySend(SpeechEvent.Partial("订明天", "的票"))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("帮我订明天的票").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("订明天的机票"))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("帮我订明天的机票").fetchSemanticsNodes().isNotEmpty()
        }
        waitTag("composer-mic-off")
        assertEquals(1, voice.sessions.size)
        assertEquals(0, sent.size)
        compose.onNodeWithTag("voice-listen").assertDoesNotExist()
    }

    /**
     * 单点开始时输入框会拿焦点,输入法随后异步回一次光标/组合区(字没变)。这次回传不能把听写停掉,
     * 否则之后的字都丢了(OPPO 全量里偶发的 micTap 超时就是输入法回传落在第一段字之前)。
     */
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun micTapSurvivesSelectionOnlyEchoFromTheKeyboard() {
        composer("帮我")
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        compose.waitUntil(5_000) { voice.sessions.size == 1 }
        waitTag("composer-mic-on")
        val session = voice.sessions.single()
        compose.onNodeWithTag("composer-field").performTextInputSelection(androidx.compose.ui.text.TextRange(0))
        compose.waitForIdle()
        assertEquals(0, session.cancelled)
        session.out.trySend(SpeechEvent.Partial("订", "明天"))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("帮我订明天").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        compose.waitUntil(5_000) { session.released == 1 }
        assertEquals(0, sent.size)
    }

    /** 听写中自己打了字:这一段停掉,以手打的为准。 */
    @Test fun micTapStopsWhenTheUserTypes() {
        composer("帮我")
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        compose.waitUntil(5_000) { voice.sessions.size == 1 }
        waitTag("composer-mic-on")
        val session = voice.sessions.single()
        compose.onNodeWithTag("composer-field").performTextInput("看")
        compose.waitUntil(5_000) { session.cancelled == 1 }
        waitTag("composer-mic-off")
        assertEquals(0, sent.size)
    }

    @Test fun micTapEmptySecondTapStopsImmediatelyAndKeepsDraft() {
        composer("原草稿")
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        compose.waitUntil(5_000) { voice.sessions.size == 1 }
        waitTag("composer-mic-on")
        val session = voice.sessions.single()
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        waitTag("composer-mic-off") // 尚未发送Final，也必须退出录音态
        assertEquals(1, session.released)
        compose.onNodeWithTag("composer-field").assertTextEquals("原草稿")
        compose.onNodeWithTag("composer-mic").performTouchInput { click() }
        assertEquals(1, voice.sessions.size) // 收尾中不能重开麦
        assertEquals(1, session.released)
        session.out.trySend(SpeechEvent.Final("  "))
        compose.waitForIdle()
        compose.onNodeWithTag("composer-field").assertTextEquals("原草稿")
        compose.onNodeWithTag("composer-voice-notice").assertDoesNotExist()
        compose.onNodeWithTag("voice-toast").assertDoesNotExist()
        assertEquals(0, sent.size)
    }

    @Test fun micLongPressDoesNotAlsoStartTapDictation() {
        composer()
        compose.onNodeWithTag("composer-mic").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        Thread.sleep(700)
        compose.onNodeWithTag("composer-mic").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("测试长按"))
        compose.waitUntil(5_000) { sent.isNotEmpty() }
        assertEquals(listOf("测试长按"), sent)
        assertEquals(1, voice.sessions.size)
        waitTag("composer-mic-off")
    }

    @Test fun holdShowsTheListenCardAndReleaseSends() {
        composer("帮我")
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        compose.onNodeWithTag("voice-cancel-hint").assertTextEquals("松开发送，上滑到文字框编辑，框外取消")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("订明天", "的票"))
        // 按满半秒以上才不算误触
        Thread.sleep(700)
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        // 松开后等结果:输入框里写着识别完就发出
        waitTag("voice-sending")
        compose.onNodeWithText("识别完就发出…").assertExists()
        compose.onNodeWithText("识别中，仅填草稿，不发送…").assertDoesNotExist()
        assertEquals(0, sent.size)
        session.out.trySend(SpeechEvent.Final("订明天的票"))
        session.out.close()
        compose.waitUntil(5_000) { sent.isNotEmpty() }
        assertEquals(listOf("帮我订明天的票"), sent)
        waitNoTag("voice-sending")
        compose.onNodeWithTag("composer-field").assertTextEquals("")
    }

    @Test fun blankResultSendsNothingAndSaysSo() {
        composer()
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        Thread.sleep(700)
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("  "))
        session.out.close()
        waitTag("voice-toast")
        compose.onNodeWithText("没听清，再按住说一次").assertExists()
        assertEquals(0, sent.size)
    }

    @Test fun focusedFieldKeepsLongPressForTheSystem() {
        composer("帮我订票")
        // 点一下:聚焦打字
        compose.onNodeWithTag("composer-field").performClick()
        compose.onNodeWithTag("composer-field").assertIsFocused()
        // 聚焦后长按是系统的选字、粘贴,不开始听
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        Thread.sleep(800)
        compose.waitForIdle()
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(0, voice.sessions.size)
        assertEquals(0, compose.onAllNodesWithTag("voice-listen").fetchSemanticsNodes().size)
    }

    @Test fun focusedMicButtonSends() {
        composer("帮我")
        compose.onNodeWithTag("composer-field").performClick()
        compose.onNodeWithTag("composer-field").assertIsFocused()
        waitTag("composer-mic")
        Thread.sleep(1_000)
        compose.waitForIdle()
        compose.onNodeWithTag("composer-mic").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("订明天", "的票"))
        Thread.sleep(700)
        compose.onNodeWithTag("composer-mic").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("订明天的票"))
        session.out.close()
        compose.waitUntil(5_000) { sent.isNotEmpty() }
        assertEquals(listOf("帮我订明天的票"), sent)
    }

    /** 已允许录音,识别服务仍报录音出错:弹说明(麦克风总开关、权限管理);别的麦克风起不来照旧只提示一句。 */
    @Test fun audioErrorExplainsWhereToCheckButClientErrorKeepsTheOldHint() {
        composer()
        fun failWith(why: SpeechFailure) {
            compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
            waitTag("voice-listen")
            voice.sessions.last().out.trySend(SpeechEvent.Failed(why))
            compose.onNodeWithTag("composer-field").performTouchInput { up() }
        }
        failWith(SpeechFailure.MicUnavailable)
        waitTag("voice-toast")
        compose.onNodeWithText("麦克风用不了，可能正被别的 App 占着").assertExists()
        assertEquals(0, compose.onAllNodesWithTag("voice-sheet").fetchSemanticsNodes().size)
        failWith(SpeechFailure.AudioError)
        waitTag("voice-sheet")
        compose.onNodeWithText("麦克风还是用不了").assertExists()
    }

    private fun capture(name: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val dir = java.io.File(inst.targetContext.getExternalFilesDir(null), "voice-proof").apply { mkdirs() }
        val bitmap = inst.uiAutomation.takeScreenshot()
        java.io.File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun assertButtonHasNoText() {
        val root = compose.onNodeWithTag("voice-bar", useUnmergedTree = true).fetchSemanticsNode()
        fun check(node: androidx.compose.ui.semantics.SemanticsNode) {
            org.junit.Assert.assertFalse("held button must not contain Text", node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Text))
            org.junit.Assert.assertFalse("held button must not contain EditableText", node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.EditableText))
            node.children.forEach(::check)
        }
        check(root)
    }

    private fun editProof(dark: Boolean) {
        composer("帮我", dark)
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("订明天", "的票"))
        Thread.sleep(700)
        assertButtonHasNoText()
        capture(if (dark) "dark-send" else "light-send")
        val card = compose.onNodeWithTag("voice-listen").fetchSemanticsNode().boundsInRoot
        val field = compose.onNodeWithTag("composer-field").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("composer-field").performTouchInput { moveTo(card.center - field.topLeft) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("松开 编辑").fetchSemanticsNodes().isNotEmpty() }
        assertButtonHasNoText()
        capture(if (dark) "dark-edit" else "light-edit")
        compose.onNodeWithTag("composer-field").performTouchInput {
            moveTo(androidx.compose.ui.geometry.Offset(card.right + 200f, card.center.y) - field.topLeft)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("松开 取消").fetchSemanticsNodes().isNotEmpty() }
        assertButtonHasNoText()
        capture(if (dark) "dark-cancel" else "light-cancel")
        compose.onNodeWithTag("composer-field").performTouchInput { moveTo(card.center - field.topLeft) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("松开 编辑").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        waitTag("voice-sending")
        compose.onNodeWithText("识别中，仅填草稿，不发送…").assertExists()
        compose.onNodeWithText("识别完就发出…").assertDoesNotExist()
        compose.onNodeWithTag("composer-field").assertTextEquals("帮我")
        assertEquals(emptyList<String>(), sent)
        session.out.trySend(SpeechEvent.Final("订明天的票"))
        session.out.close()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voice-sending").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("composer-field").assertTextEquals("帮我订明天的票").assertIsFocused()
        val config = compose.onNodeWithTag("composer-field").fetchSemanticsNode().config
        assertEquals(androidx.compose.ui.text.TextRange(7), config[androidx.compose.ui.semantics.SemanticsProperties.TextSelectionRange])
        assertEquals(emptyList<String>(), sent)
        capture(if (dark) "dark-draft" else "light-draft")
    }

    @Test fun editReleaseWritesDraftNotSendLight() = editProof(false)
    @Test fun editReleaseWritesDraftNotSendDark() = editProof(true)

    @Test fun slidingUpCancels() {
        composer()
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        Thread.sleep(700)
        compose.onNodeWithTag("composer-field").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(800f, -120f)) }
        waitTag("voice-cancel-hint")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("松开 取消").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.cancelled == 1 }
        assertEquals(0, session.released)
        waitNoTag("voice-listen")
        compose.onNodeWithTag("composer-field").assertTextEquals("")
        assertEquals(0, sent.size)
    }

    @Test fun slidingBackOutOfTheCancelZoneSendsAgain() {
        composer()
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("还是", "发吧"))
        Thread.sleep(700)
        compose.onNodeWithTag("composer-field").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(800f, -120f)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("松开 取消").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("composer-field").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(-800f, 120f)) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("松开 取消").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        assertEquals(0, session.cancelled)
        session.out.trySend(SpeechEvent.Final("还是发吧"))
        session.out.close()
        compose.waitUntil(5_000) { sent.isNotEmpty() }
        assertEquals(listOf("还是发吧"), sent)
    }

    /**
     * 0.6.13 vivo 回归:手势层只有字那一行高,点在胶囊里字的上下方(手指最常落的地方)落空,不聚焦也不开始听。
     * 手势层要和输入栏的圆键一样高,点在它的上沿、下沿附近也照常聚焦/开始听。
     */
    @Test fun tapAndHoldWorkAcrossTheWholePillHeight() {
        composer()
        val hold = compose.onNodeWithTag(COMPOSER_HOLD).fetchSemanticsNode().size
        val line = compose.onNodeWithTag("composer-field").fetchSemanticsNode().size
        val minPx = with(compose.density) { HomeComposer.Send.roundToPx() }
        assert(hold.height >= minPx) { "手势层高 ${hold.height}px,应不少于圆键 ${minPx}px" }
        assert(hold.height > line.height) { "手势层(${hold.height}px)应高过一行字(${line.height}px)" }
        // 字那一行上方点一下:聚焦打字
        compose.onNodeWithTag(COMPOSER_HOLD).performTouchInput { click(androidx.compose.ui.geometry.Offset(centerX, 2f)) }
        compose.onNodeWithTag("composer-field").assertIsFocused()
        assertEquals(0, voice.sessions.size)
    }

    @Test fun holdNearThePillEdgeStartsListening() {
        composer()
        compose.onNodeWithTag(COMPOSER_HOLD).performTouchInput { down(androidx.compose.ui.geometry.Offset(centerX, 2f)) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        Thread.sleep(700)
        compose.onNodeWithTag(COMPOSER_HOLD).performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
    }
}
