package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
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
 * 0.7.3.19(用户定的):对话页上从屏幕边缘滑的系统返回——左缘拉出左边侧栏,右缘拉出右边历史记录;同一边再滑一次离开 App,
 * 从另一边滑是把它推回去;不是返回拉出来的抽屉,返回只关上它。
 *
 * 系统返回手势在这里这样模拟:边缘带里按下、往里滑几步,然后取消触摸(系统认出返回后就是这样把这一滑从 App 手里接走的),
 * 再发一次返回(系统在抬手时发)。起手点放在系统手势区的内侧,这样抽屉会先跟着手指出来一截(系统不报手势区的手机上的情形)。
 */
@RunWith(AndroidJUnit4::class)
class ChatBackSwipeUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "chat-back-test-" + UUID.randomUUID()))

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
            HuangerTheme(dark = false) {
                ChatWithDrawer(
                    vm, Prerequisites.Check(emptyList()), reduceMotion = false,
                    conversations = { store.list() },
                    onMemory = {}, onBrowser = {}, onSettings = {},
                ) { _, _ -> Box(Modifier.fillMaxSize().background(Color.White).testTag("chat")) }
            }
        }
        compose.waitForIdle()
    }

    private fun rootWidth(): Dp = compose.onRoot().getUnclippedBoundsInRoot().right
    private fun drawerLeft(): Dp = compose.onNodeWithTag("drawer", useUnmergedTree = true).getUnclippedBoundsInRoot().left
    private fun historyRight(): Dp = compose.onNodeWithTag("history-drawer", useUnmergedTree = true).getUnclippedBoundsInRoot().right
    private fun drawerWidth(): Dp = compose.onNodeWithTag("drawer", useUnmergedTree = true).getUnclippedBoundsInRoot().let { it.right - it.left }
    private fun historyWidth(): Dp = compose.onNodeWithTag("history-drawer", useUnmergedTree = true).getUnclippedBoundsInRoot().let { it.right - it.left }

    private fun drawerOpen() = drawerLeft() == 0.dp
    private fun drawerClosed() = drawerLeft() <= -drawerWidth() + 1.dp
    private fun historyOpen() = historyRight() == rootWidth()
    private fun historyClosed() = historyRight() >= rootWidth() + historyWidth() - 1.dp

    /** 边缘带里起手往里滑,滑到一半被系统接走(取消触摸)。 */
    private fun swipeTakenBySystem(fromLeft: Boolean) {
        compose.onRoot().performTouchInput {
            down(Offset(if (fromLeft) width * 0.15f else width * 0.85f, centerY))
            repeat(5) { moveBy(Offset(if (fromLeft) width * 0.04f else -width * 0.04f, 0f)) }
            cancel()
        }
    }

    private fun systemBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    /** 一次完整的系统返回手势。 */
    private fun backSwipe(fromLeft: Boolean) {
        swipeTakenBySystem(fromLeft)
        systemBack()
        compose.waitForIdle()
    }

    private fun resumed() = compose.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    private fun awaitLeft() = compose.waitUntil(5_000) { !resumed() }

    @Test
    fun leftEdgeBackPullsOutTheSidebarAndTheSameSideAgainLeaves() {
        setUp()
        assertTrue(drawerClosed())
        backSwipe(fromLeft = true)
        assertTrue("左缘返回拉出侧栏,left=${drawerLeft()}", drawerOpen())
        assertTrue("历史记录没动", historyClosed())
        assertTrue(resumed())
        swipeTakenBySystem(fromLeft = true)
        systemBack()
        awaitLeft()
    }

    @Test
    fun rightEdgeBackPullsOutHistoryAndTheSameSideAgainLeaves() {
        setUp()
        backSwipe(fromLeft = false)
        assertTrue("右缘返回拉出历史记录,right=${historyRight()} root=${rootWidth()}", historyOpen())
        assertTrue("侧栏没动", drawerClosed())
        assertTrue(resumed())
        swipeTakenBySystem(fromLeft = false)
        systemBack()
        awaitLeft()
    }

    @Test
    fun backFromTheOtherSidePushesItBackInsteadOfLeaving() {
        setUp()
        backSwipe(fromLeft = true)
        assertTrue(drawerOpen())
        backSwipe(fromLeft = false)
        assertTrue("右缘返回把侧栏推回去,left=${drawerLeft()}", drawerClosed())
        assertTrue("没有离开 App", resumed())
        // 推回去之后那句提示作废:再从左缘滑是重新拉出来,不是离开
        backSwipe(fromLeft = true)
        assertTrue(drawerOpen())
        assertTrue(resumed())

        backSwipe(fromLeft = false)
        assertTrue(drawerClosed())
        backSwipe(fromLeft = false)
        assertTrue(historyOpen())
        backSwipe(fromLeft = true)
        assertTrue("左缘返回把历史记录推回去,right=${historyRight()}", historyClosed())
        assertTrue(resumed())
    }

    @Test
    fun aSwipeTakenBySystemParksTheDrawerThenRetractsWhenNoBackComes() {
        setUp()
        swipeTakenBySystem(fromLeft = true)
        compose.waitForIdle()
        // 跟着手指出来的那一截停在原地等返回:不甩开,也不算开着
        val parkedAt = drawerLeft()
        assertTrue("停在半路,left=$parkedAt width=${drawerWidth()}", parkedAt > -drawerWidth() + 1.dp && parkedAt < 0.dp)
        // 没等到返回(手势没放成返回):收回去
        compose.waitUntil(5_000) { drawerClosed() }
        // 之后按返回键(不知道哪边):照旧拉出侧栏
        systemBack()
        compose.waitForIdle()
        assertTrue(drawerOpen())
    }

    @Test
    fun aDrawerOpenedByHandIsOnlyClosedByBack() {
        setUp()
        // 手拖出来的(真抬手):返回只关上它
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.3f, centerY))
            repeat(8) { moveBy(Offset(width * 0.06f, 0f)) }
            up()
        }
        compose.waitForIdle()
        assertTrue("手拖能拉开侧栏,left=${drawerLeft()}", drawerOpen())
        systemBack()
        compose.waitForIdle()
        assertTrue(drawerClosed())
        assertTrue("没有离开 App", resumed())
    }

    @Test
    fun theBackKeyTwiceLeavesToo() {
        setUp()
        systemBack()
        compose.waitForIdle()
        assertTrue(drawerOpen())
        assertEquals(true, resumed())
        systemBack()
        awaitLeft()
    }
}
