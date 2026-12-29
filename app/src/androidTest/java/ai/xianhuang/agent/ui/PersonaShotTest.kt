package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.settings.PersonaStore
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.voice.ReadAloud
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.1 人格与朗读(参考上游 Mika 370ad6689 / e5dfe650d):
 * 1) 设置 › 人格与朗读:默认人格打勾、内置预设、自己写的人格带编辑按钮、自动朗读开关默认关;
 * 2) 对话里换人格的选择框;点一项回调对应 id。
 * 浅深色各截一张存外部文件目录 persona-tts/。
 */
@RunWith(AndroidJUnit4::class)
class PersonaShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private var dark by mutableStateOf(false)
    private var body by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var hosted = false

    private fun show(content: @Composable () -> Unit) {
        body = content
        if (!hosted) {
            hosted = true
            compose.setContent {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    Box(Modifier.width(360.dp).height(760.dp).background(HuangerTheme.colors.bg).testTag("shot")) {
                        body?.invoke()
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String, bmp: Bitmap) {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "persona-tts").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun bothThemes(name: String, capture: () -> Bitmap) {
        for (d in listOf(false, true)) {
            compose.runOnIdle { dark = d }
            compose.waitForIdle()
            save("$name-${if (d) "dark" else "light"}", capture())
        }
    }

    private fun store(): PersonaStore {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "persona-shot").apply { deleteRecursively() }
        return PersonaStore(dir).apply { add("小管家", "说话简洁,称呼我为老板。").getOrThrow() }
    }

    @Test fun settingsPageAndChatPickerLightAndDark() {
        val s = store()
        show { PersonaScreen(store = s, autoRead = false, onAutoRead = {}, onBack = {}) }
        compose.onNodeWithTag("persona-default-default", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("persona-auto-read-switch", useUnmergedTree = true).assertIsOff()
        bothThemes("01-persona-settings") { compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap() }

        var picked: String? = null
        show {
            PersonaPickerDialog(store = s, current = "warm", onPick = { picked = it }, onDismiss = {})
        }
        compose.onNodeWithTag("persona-picker", useUnmergedTree = true).assertExists()
        bothThemes("02-persona-picker") { compose.onNode(isDialog()).captureToImage().asAndroidBitmap() }
        compose.onNodeWithText("小管家").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(s.custom.value.single().id, picked) }
    }

    /** 长按晃儿的回复 › 朗读:真用这台手机的系统语音引擎念,菜单再打开换成「停止朗读」,点了就停。 */
    @Test fun longPressReplyReadsAloudAndStops() {
        val tts = ReadAloud.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val menu = mutableStateOf<MessageTarget?>(null)
        val text = "好的，明天早上八点提醒你带伞。今天下午有雨，出门记得看一下天气。"
        show {
            val speaking by tts.speaking.collectAsState()
            CompositionLocalProvider(LocalMessageMenu provides MessageMenuHost(null) { menu.value = it }) {
                Column(Modifier.padding(16.dp)) {
                    MessageArea("a1", QuoteMessage.From.Huanger, text, "sel-a1", lifted = { Text(text) }) { Text(text) }
                }
                menu.value?.let { target ->
                    MessageMenu(target, { 1f }, {}, {}, {}, { menu.value = null },
                        onReadAloud = {
                            if (speaking == "msg:a1") tts.stop() else tts.read("msg:a1", target.text)
                            menu.value = null
                        },
                        reading = speaking == "msg:a1")
                }
            }
        }
        fun open() = compose.onNodeWithTag("message-a1").performSemanticsAction(SemanticsActions.OnLongClick)
        open()
        compose.onNodeWithTag("message-menu-read-aloud").assertExists()
        save("03-reply-menu-read-aloud", screen())
        val failedBefore = tts.failed.value
        compose.onNodeWithTag("message-menu-read-aloud").performClick()
        compose.waitUntil(15_000) { tts.speaking.value == "msg:a1" || tts.failed.value > failedBefore }
        if (tts.speaking.value != "msg:a1") {
            // 这台手机没有系统语音引擎:要报失败(界面提示),菜单仍是「朗读」,不能卡在「停止朗读」
            open()
            compose.onNodeWithTag("message-menu-read-aloud").assertExists()
            compose.onNodeWithTag("message-menu-stop-reading").assertDoesNotExist()
            save("04-no-tts-engine-still-read-aloud", screen())
            return
        }
        open()
        compose.onNodeWithTag("message-menu-stop-reading").assertExists()
        save("04-reply-menu-stop-reading", screen())
        compose.onNodeWithTag("message-menu-stop-reading").performClick()
        compose.waitUntil(5_000) { tts.speaking.value == null }
    }

    private fun screen(): Bitmap {
        compose.waitForIdle()
        SystemClock.sleep(300)
        return InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
    }
}
