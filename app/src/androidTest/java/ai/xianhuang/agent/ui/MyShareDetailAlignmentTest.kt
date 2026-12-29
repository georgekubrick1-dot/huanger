package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Verify actual dialog geometry, not just the presence of an End arrangement in source. */
class MyShareDetailAlignmentTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun detailActionsAreRightAlignedAndKeepWithdrawBeforeClose() {
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                MyShareDetailDialog(
                    MyShare("alignment-fixture", 1762400000000, "测试路书", "example.rail",
                        "铁路 App", 6, 186.0, status = "shared"),
                    appLabel = { "铁路 App" }, onDismiss = {}, onWithdraw = {},
                )
            }
        }
        compose.onNodeWithTag("rb-mine-detail-withdraw").assertIsDisplayed()
        compose.onNodeWithTag("rb-mine-detail-close").assertIsDisplayed()
        val group = compose.onNodeWithTag("rb-mine-detail-actions", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val withdraw = compose.onNodeWithTag("rb-mine-detail-withdraw")
            .fetchSemanticsNode().boundsInRoot
        val close = compose.onNodeWithTag("rb-mine-detail-close")
            .fetchSemanticsNode().boundsInRoot
        assertEquals("Last action must end at the group's right edge", group.right, close.right, 1f)
        assertTrue("Withdraw must precede close, including when wrapping",
            withdraw.top < close.top || withdraw.right <= close.left)
        if (kotlin.math.abs(withdraw.top - close.top) > 1f) {
            assertEquals("Wrapped first row must also align right", group.right, withdraw.right, 1f)
        }
    }
}
