package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * XIAN-433「好友对话框发图片不支持点击查看」:私聊页(真实 [ChatThreadPage])里点图片气泡进全屏大图,
 * 能左右翻、发送中/失败的有状态;点关闭、点一下图都收起。数据是 [FriendChatFixture] 的本机图,不发网络。
 */
@RunWith(AndroidJUnit4::class)
class FriendChatImageViewerTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private fun show() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val thread = FriendChatFixture.thread(ctx)
        compose.setContent { HuangerTheme(reduceMotion = true) { ChatThreadPage(thread, onBack = {}, open = {}, pickImage = {}) } }
    }

    private fun tapBubble(key: String) {
        val tag = "chat-image-bubble:$key"
        compose.onNodeWithTag("chat-thread-list").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
    }

    private fun awaitFull() = compose.waitUntil(5_000) { compose.onAllNodesWithTag("chat-image-full").fetchSemanticsNodes().isNotEmpty() }

    @Test fun tapPeerImage_opensFullScreenViewer_swipes_andCloses() {
        show()
        compose.onAllNodesWithTag("chat-image-viewer").assertCountEquals(0)
        tapBubble("i1")
        compose.onNodeWithTag("chat-image-viewer").assertIsDisplayed()
        awaitFull()
        compose.onNodeWithTag("chat-image-counter").assertTextEquals("1 / 5")
        compose.onNodeWithTag("chat-image-viewer").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("chat-image-counter").assertTextEquals("2 / 5")
        compose.onNodeWithTag("chat-image-close").performClick()
        compose.onAllNodesWithTag("chat-image-viewer").assertCountEquals(0)
    }

    @Test fun failedImage_opensWithStatus_tapCloses() {
        show()
        tapBubble("c:cid-failed")
        compose.onNodeWithTag("chat-image-viewer").assertIsDisplayed()
        compose.onNodeWithText("发送失败").assertIsDisplayed()
        compose.onNodeWithTag("chat-image-counter").assertTextEquals("5 / 5")
        awaitFull()
        // 点一下图收起
        compose.onNodeWithTag("chat-image-page:c:cid-failed").performClick()
        // 单击要等过双击判定时间才算数
        compose.mainClock.advanceTimeBy(600)
        Thread.sleep(600)
        compose.waitForIdle()
        compose.onAllNodesWithTag("chat-image-viewer").assertCountEquals(0)
    }

    @Test fun sendingImage_showsSendingStatus() {
        show()
        tapBubble("c:cid-sending")
        compose.onNodeWithTag("chat-image-status").assertIsDisplayed()
        compose.onNodeWithText("发送中…").assertIsDisplayed()
        compose.onNodeWithTag("chat-image-counter").assertTextEquals("4 / 5")
    }
}
