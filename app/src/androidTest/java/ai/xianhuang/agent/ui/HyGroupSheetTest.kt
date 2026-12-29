package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import org.junit.runner.RunWith

/** 侧栏「晃友群」浮层内容:二维码、说明、只有「保存二维码」一个按钮(0.7.3.4 去掉了拉不起微信的「打开微信加群」),点按钮回调各走各的。 */
@RunWith(AndroidJUnit4::class)
class HyGroupSheetTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun bodyShowsQrAndButtons() {
        val calls = mutableListOf<String>()
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Column { HyGroupSheetBody(onSave = { calls += "save" }) }
            }
        }
        compose.onNodeWithTag("hy-group-qr").assertIsDisplayed()
        compose.onNodeWithText("用微信扫码，或保存二维码后在微信「扫一扫」里从相册选取").assertIsDisplayed()
        compose.onAllNodesWithText("打开微信加群").assertCountEquals(0)
        compose.onNodeWithText("保存二维码").performClick()
        assertEquals(listOf("save"), calls)
    }
}
