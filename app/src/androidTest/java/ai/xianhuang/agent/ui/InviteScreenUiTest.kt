package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 定稿「05 填写邀请码」:新账号登录后的邀请码页。没填码「进入闲晃」不可点;「返回登录页」回登录。 */
@RunWith(AndroidJUnit4::class)
class InviteScreenUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    @Test fun inviteScreen_matchesDesign_andGatesEntry() {
        var back = 0
        compose.setContent { InviteScreen("t-fake", null, onDone = {}, onBack = { back++ }) }
        compose.onNodeWithText("填个码，开晃").assertIsDisplayed()
        compose.onNodeWithText("闲晃正在邀请制内测。\n填个邀请码，和有趣的人一起出发。").assertIsDisplayed()
        compose.onNodeWithText("请输入邀请码").assertIsDisplayed()
        compose.onNodeWithTag("invite-grab").assertIsDisplayed()
        // 不填码进不了主页面
        compose.onNodeWithTag("invite-submit").assertIsNotEnabled()
        Thread.sleep(4000) // 留给真机截图
        compose.onNodeWithTag("invite-code").performTextInput("ab12cd")
        compose.onNodeWithText("AB12CD").assertIsDisplayed()
        compose.onNodeWithTag("invite-submit").assertIsEnabled()
        Thread.sleep(4000)
        compose.onNodeWithTag("invite-back").performClick()
        assertEquals(1, back)
    }
}
