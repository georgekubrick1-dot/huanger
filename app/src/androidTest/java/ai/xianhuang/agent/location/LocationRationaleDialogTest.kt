package ai.xianhuang.agent.location

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 弹系统定位授权框之前的说明框(0.7.3.5 真机回归 R7):按用途说一句,给「继续」「不用」两个按钮。 */
@RunWith(AndroidJUnit4::class)
class LocationRationaleDialogTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    @Test
    fun saysWhatTheLocationIsForAndOffersContinueOrDecline() {
        val calls = mutableListOf<String>()
        compose.setContent {
            HuangerTheme { LocationRationaleDialog(LocationPurpose.Places, onContinue = { calls += "continue" }, onDecline = { calls += "decline" }) }
        }
        compose.onNodeWithText("要用一下你的位置").assertIsDisplayed()
        compose.onNodeWithTag("location-ask-why")
            .assertTextEquals("闲晃用你的位置定所在的城市，算店和机位离你多远、把近的排在前面。不给也能逛，城市可以自己选。")
        compose.onNodeWithTag("location-ask-decline").assertTextEquals("不用").performClick()
        compose.onNodeWithTag("location-ask-continue").assertTextEquals("继续").performClick()
        assertEquals(listOf("decline", "continue"), calls)
    }

    @Test
    fun taskPurposeSpeaksOfTheTask() {
        compose.setContent { HuangerTheme { LocationRationaleDialog(LocationPurpose.Task, onContinue = {}, onDecline = {}) } }
        compose.onNodeWithTag("location-ask-why")
            .assertTextEquals("你交给晃儿的事要知道你现在在哪（附近、路线、天气这类）。不给也行，直接告诉晃儿你在哪就可以。")
    }
}
