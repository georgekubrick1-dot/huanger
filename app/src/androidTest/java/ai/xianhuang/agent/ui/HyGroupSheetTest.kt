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
import org.junit.runner.RunWith

/** 侧栏「晃友群」浮层内容:二维码、说明、两个按钮都在,点按钮回调各走各的。 */
@RunWith(AndroidJUnit4::class)
class HyGroupSheetTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun bodyShowsQrAndButtons() {
        val calls = mutableListOf<String>()
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Column { HyGroupSheetBody(onJoin = { calls += "join" }, onSave = { calls += "save" }) }
            }
        }
        compose.onNodeWithTag("hy-group-qr").assertIsDisplayed()
        compose.onNodeWithText("微信扫码或点下方按钮加入晃友群").assertIsDisplayed()
        compose.onNodeWithText("打开微信加群").performClick()
        compose.onNodeWithText("保存二维码").performClick()
        assertEquals(listOf("join", "save"), calls)
    }
}
