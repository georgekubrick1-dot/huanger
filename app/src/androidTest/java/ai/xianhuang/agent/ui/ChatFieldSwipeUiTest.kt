package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 0.7.3.3 用户反馈:对话页输入框里左右拖光标、长按后拖着选字,会拉出左侧栏或右边的历史记录。
 * 输入框用 chatSwipeExempt 登记后,起手落在输入框里的横滑整段不拉抽屉;输入框外面横滑照旧拉得出来。
 * 页面用占位内容代替真对话页:上面一块空白当对话流,底下一个带字的 BasicTextField 当输入框。
 */
@RunWith(AndroidJUnit4::class)
class ChatFieldSwipeUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "chat-field-swipe-test-" + UUID.randomUUID()))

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

    private fun setUp() {
        val vm = ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
        )
        compose.setContent {
            HuangerTheme {
                ChatWithDrawer(
                    vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                    conversations = { store.list() },
                    onMemory = {}, onBrowser = {}, onSettings = {},
                ) { _, _ ->
                    Column(Modifier.fillMaxSize().background(Color.White)) {
                        Box(Modifier.fillMaxWidth().weight(1f).testTag("chat-blank"))
                        var value by remember { mutableStateOf(TextFieldValue("在输入框里左右拖光标不该拉出抽屉,长按选字往两边拖也一样")) }
                        BasicTextField(
                            value, { value = it },
                            Modifier.fillMaxWidth().padding(horizontal = 80.dp, vertical = 24.dp).chatSwipeExempt().testTag("field"),
                            maxLines = 5,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun drawerLeft(): Dp = compose.onNodeWithTag("drawer", useUnmergedTree = true).getUnclippedBoundsInRoot().left

    /** 历史记录的左边;关着时可能不在树里(null)。 */
    private fun historyLeft(): Dp? = compose.onAllNodesWithTag("history-drawer", useUnmergedTree = true).fetchSemanticsNodes()
        .firstOrNull()?.let { with(compose.density) { it.boundsInRoot.left.toDp() } }

    @Test fun horizontalSwipeStartingInTheFieldOpensNeitherDrawer() {
        setUp()
        val closed = drawerLeft()
        val historyClosed = historyLeft()
        // 在字上往右拖(拖光标):不拉左侧栏
        compose.onNodeWithTag("field").performTouchInput {
            swipe(Offset(width * 0.1f, height / 2f), Offset(width * 0.9f, height / 2f), durationMillis = 400)
        }
        compose.waitForIdle()
        assertEquals("在输入框里往右拖误开了侧栏", closed, drawerLeft())
        // 在字上往左拖:不拉历史记录
        compose.onNodeWithTag("field").performTouchInput {
            swipe(Offset(width * 0.9f, height / 2f), Offset(width * 0.1f, height / 2f), durationMillis = 400)
        }
        compose.waitForIdle()
        assertEquals("在输入框里往左拖误开了历史记录", historyClosed, historyLeft())
        assertEquals(closed, drawerLeft())
    }

    @Test fun longPressThenDragInTheFieldOpensNoDrawer() {
        setUp()
        val closed = drawerLeft()
        val historyClosed = historyLeft()
        // 长按选字,再往右、往左拖着改选区
        compose.onNodeWithTag("field").performTouchInput {
            down(Offset(width * 0.3f, height / 2f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            repeat(10) { moveBy(Offset(width * 0.05f, 0f)) }
            repeat(16) { moveBy(Offset(-width * 0.05f, 0f)) }
            up()
        }
        compose.waitForIdle()
        assertEquals("长按后拖选区误开了侧栏", closed, drawerLeft())
        assertEquals("长按后拖选区误开了历史记录", historyClosed, historyLeft())
    }

    @Test fun swipeOutsideTheFieldStillOpensDrawers() {
        setUp()
        val closed = drawerLeft()
        // 输入框外面(对话流那一块)往右滑:照旧拉出左侧栏
        compose.onNodeWithTag("chat-blank").performTouchInput {
            swipe(Offset(width * 0.2f, height / 2f), Offset(width * 0.9f, height / 2f), durationMillis = 300)
        }
        compose.waitForIdle()
        assertTrue("输入框外面往右滑没拉出侧栏($closed → ${drawerLeft()})", drawerLeft() > closed)
    }

    @Test fun leftSwipeOutsideTheFieldStillOpensHistory() {
        setUp()
        val before = historyLeft()
        compose.onNodeWithTag("chat-blank").performTouchInput {
            swipe(Offset(width * 0.8f, height / 2f), Offset(width * 0.1f, height / 2f), durationMillis = 300)
        }
        compose.waitForIdle()
        val after = historyLeft()
        assertTrue("输入框外面往左滑没拉出历史记录($before → $after)", after != null && (before == null || after < before))
    }
}
