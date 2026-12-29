package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 独立临时会话目录，不登录、不联网、不修改真实对话。 */
@RunWith(AndroidJUnit4::class)
class BodyMessagesUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun progressSurvivesCompletionAndBodyOnlyDeletion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "body-fixture-${System.nanoTime()}")
        val store = ConversationStore(dir)
        store.startTurn("fixture", Turn("比较两家配送时间", "", "running", runKey = "producer", at = 1))
        store.publishBody(RunEvent.BodyMessage(2, "received", 1, "fixture", "producer", "received", "已收到你的选择：先看配送时间"))
        store.publishBody(RunEvent.BodyMessage(3, "progress", 2, "fixture", "producer", "progress", "两家已查到，第一家预计二十分钟送达。"))
        val messages = mutableStateOf(store.bodyMessages("fixture"))
        val ended = mutableStateOf(false)
        val confirmed = mutableStateOf(false)
        compose.setContent {
            HuangerTheme {
                Column {
                    Text(if (ended.value) "工作进度 · 已完成" else "工作进度 · 正在比较")
                    messages.value.forEach { BodyMessageBubble(it, "fixture") }
                    NeedCard("晃儿请你确认", "正文隐藏后仍能选择", buttons = {
                        androidx.compose.material3.TextButton(onClick = { confirmed.value = true }) { Text("继续比较") }
                    })
                    if (confirmed.value) Text("选择已提交")
                }
            }
        }
        compose.onNodeWithText("已收到你的选择：先看配送时间").assertIsDisplayed()
        compose.runOnIdle {
            store.finishTurn("fixture", "producer", Turn("比较两家配送时间", "选择第一家", "succeeded", runKey = "producer", at = 1, endedAt = 4))
            store.publishBody(RunEvent.BodyMessage(4, "result", 3, "fixture", "producer", "result", "选择第一家，尚未付款。"))
            ended.value = true
            messages.value = ConversationStore(dir).bodyMessages("fixture")
        }
        compose.onNodeWithText("两家已查到，第一家预计二十分钟送达。").assertIsDisplayed()
        compose.onNodeWithText("选择第一家，尚未付款。").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
            File(context.getExternalFilesDir(null), "bodymessages-completed.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        compose.runOnIdle {
            store.hideBody("fixture", "producer:user")
            store.hideBody("fixture", "progress")
            store.publishBody(RunEvent.BodyMessage(3, "progress", 2, "fixture", "producer", "progress", "两家已查到，第一家预计二十分钟送达。"))
            messages.value = ConversationStore(dir).bodyMessages("fixture")
        }
        compose.onNodeWithText("比较两家配送时间").assertDoesNotExist()
        compose.onNodeWithText("两家已查到，第一家预计二十分钟送达。").assertDoesNotExist()
        compose.onNodeWithText("继续比较").performClick()
        compose.onNodeWithText("选择已提交").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
            File(context.getExternalFilesDir(null), "bodymessages-hidden.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        org.junit.Assert.assertEquals("比较两家配送时间", store.turns("fixture").single().userText)
        dir.deleteRecursively()
    }
}
