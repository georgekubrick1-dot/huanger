package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.DeleteImpact
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * 0.7.0.0 回归 g5-B:侧栏(历史记录)里的删除确认框整体偏左、右边被屏幕裁掉。
 * 深色、历史记录侧栏开着时弹删除确认框:框在屏幕上左右留白一样、整框都在屏内;整屏截图存到 App 外部目录 deletedialog0701/。
 */
@RunWith(AndroidJUnit4::class)
class DrawerDeleteDialogShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "delete-dialog-shot-" + UUID.randomUUID()))

    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) {}
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) {}
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }

    private fun show(dark: Boolean) {
        store.append("a", Turn("查天气", "晴", "succeeded"))
        store.setTitle("a", "上海周末露营指南")
        val vm = ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
            deletionImpact = { DeleteImpact.NONE }, removeConversation = { store.delete(it) },
        )
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                ChatWithDrawer(
                    vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                    conversations = { store.list() }, conversationChanges = store.changes, conversationTitle = store::title,
                    onMemory = {}, onBrowser = {}, onSettings = {},
                ) { open, history ->
                    ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = true,
                        onOpenDrawer = open, onOpenHistory = history, openSettings = {})
                }
            }
        }
        compose.waitForIdle()
        // 0.7.0.0 起对话列在「历史记录」侧栏里(侧栏不再列对话):从对话页的按钮打开
        compose.onNodeWithContentDescription("历史记录").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("上海周末露营指南").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun checkCentredAndSave(name: String) {
        compose.waitForIdle()
        val node = compose.onNode(isDialog()).fetchSemanticsNode()
        val screenW = context.resources.displayMetrics.widthPixels
        // 对话框窗口里那张卡片:用确认按钮往上找到的卡片边界
        val card = compose.onNodeWithText("删除这个对话？").fetchSemanticsNode().let { title ->
            generateSequence(title) { it.parent }.last { it.size.width > title.size.width }
        }
        val left = card.positionOnScreen.x
        val right = screenW - (left + card.size.width)
        Thread.sleep(400)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val dir = File(context.getExternalFilesDir(null), "deletedialog0701").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(dir, "$name.txt").writeText("screen=$screenW dialogRoot=${node.size} card.left=$left card.width=${card.size.width} right=$right\n")
        assertTrue("卡片左边出了屏幕: $left", left >= 0f)
        assertTrue("卡片右边被裁掉: $right", right >= 0f)
        assertTrue("没有水平居中: 左 $left 右 $right", abs(left - right) <= 3 * context.resources.displayMetrics.density)
    }

    @Test fun deleteConfirmIsCentredInDark() {
        show(dark = true)
        compose.onNodeWithText("上海周末露营指南").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-delete").performClick()
        checkCentredAndSave("delete-dark")
        compose.onNodeWithText("取消").performClick()
    }

    @Test fun deleteConfirmIsCentredInLight() {
        show(dark = false)
        compose.onNodeWithText("上海周末露营指南").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-delete").performClick()
        checkCentredAndSave("delete-light")
        compose.onNodeWithText("取消").performClick()
    }
}
