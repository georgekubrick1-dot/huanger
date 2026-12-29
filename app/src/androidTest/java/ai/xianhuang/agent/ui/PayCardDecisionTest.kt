package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.action.PayCard
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 付款卡(0.7.2.0 验收返工):类型行是「付款卡·<任务名>」不是「决策卡·」;
 * 「确认付款」「不付了」是两颗一点即生效的按钮(没有选项小卡、没有「提交决定」),「暂停」留在最左。
 */
@RunWith(AndroidJUnit4::class)
class PayCardDecisionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val chinese = ChineseUi()

    private val card = PayCard(merchant = "茶百道(望京SOHO店)", items = listOf("杨枝甘露 ×2"), amount = "¥36.00", method = "免密支付")

    private fun show(onPick: (String) -> Unit, onPause: () -> Unit = {}) = compose.setContent {
        HuangerTheme {
            Box(Modifier.width(343.dp)) {
                PayCardDecision(card, "美团", listOf("确认付款", "不付了"), "点两杯杨枝甘露", onPick = onPick, onPause = onPause)
            }
        }
    }

    @Test fun titleIsPayCardWithTaskName() {
        show({})
        compose.onNodeWithText("付款卡·点两杯杨枝甘露").assertExists()
        compose.onAllNodesWithText("决策卡", substring = true).assertCountEquals(0)
    }

    @Test fun confirmIsOneTapPrimary() {
        var picked: String? = null
        show({ picked = it })
        compose.onAllNodesWithText("提交决定").assertCountEquals(0)
        compose.onNodeWithTag("$DECISION_ACTION-0").performClick()
        assertEquals("确认付款", picked)
    }

    @Test fun denyIsOneTapSecondaryAndPauseStays() {
        var picked: String? = null
        var paused = false
        show({ picked = it }, { paused = true })
        compose.onNodeWithTag("$DECISION_ACTION-1").performClick()
        assertEquals("不付了", picked)
        compose.onNodeWithText("暂停").performClick()
        assertEquals(true, paused)
    }
}
