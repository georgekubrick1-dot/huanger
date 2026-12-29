package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 临时fixture，生产投影/气泡/长按菜单；无账号、网络或真实任务。 */
@RunWith(AndroidJUnit4::class)
class SteerBodyUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun pendingMenuHasNoEditOrWithdrawAndHideSurvivesReplay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "steer-fixture-${System.nanoTime()}")
        val store = ConversationStore(dir)
        val note = SteerNote("fixture-id", "先看看配送时间", SteerState.Pending, at = 10)
        val ex = Exchange("task", emptyList(), ExchangeStatus.Working, true, steers = listOf(note))
        val ui = mutableStateOf(ChatUi(conversationId = "c", exchanges = listOf(ex)))
        val menu = mutableStateOf<MessageTarget?>(null)
        compose.setContent {
            HuangerTheme {
                CompositionLocalProvider(LocalMessageMenu provides MessageMenuHost(null) { menu.value = it }) {
                    Column {
                        Text("分类/等待开始中的插话")
                        displayedBody(ui.value).forEach { BodyMessageBubble(it, "c") }
                    }
                    menu.value?.let { target ->
                        MessageMenu(target, { 1f }, {}, {}, {}, { menu.value = null },
                            onDelete = { store.hideBody("c", "steer:${note.id}"); ui.value = ui.value.copy(hiddenBodyIds = store.hiddenBodyIds("c")); menu.value = null })
                    }
                }
            }
        }
        fun open() = compose.onNodeWithTag("message-body-steer:fixture-id").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        open()
        compose.onNodeWithTag("message-menu-copy").assertIsDisplayed()
        compose.onNodeWithTag("message-menu-quote").assertIsDisplayed()
        compose.onNodeWithTag("message-menu-edit").assertDoesNotExist()
        compose.onNodeWithTag("message-menu-withdraw").assertDoesNotExist()
        shot("steer-menu.png")
        compose.onNodeWithTag("message-menu-delete").performClick()
        compose.onNodeWithText(note.text).assertDoesNotExist()
        compose.runOnIdle {
            store.startTurn("c", Turn("task", "", "running", runKey = "run", at = 1,
                interactions = listOf(Interaction("steer", answer = note.text, at = 10, messageId = note.id))))
            val reopened = ConversationStore(dir)
            ui.value = ui.value.copy(bodyMessages = reopened.bodyMessages("c"), hiddenBodyIds = reopened.hiddenBodyIds("c"))
        }
        compose.onNodeWithText(note.text).assertDoesNotExist()
        assertEquals(note.text, store.turns("c", includeRunning = true).single().interactions.single().answer)
        dir.deleteRecursively()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        android.os.SystemClock.sleep(200)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { image ->
            File(context.getExternalFilesDir(null), name).outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        }
    }
}
