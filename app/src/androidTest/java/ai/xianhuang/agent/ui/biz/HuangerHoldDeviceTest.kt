package ai.xianhuang.agent.ui.biz

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import ai.xianhuang.agent.ui.theme.HuangerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 业务页底栏晃儿:点一下照旧选 Tab,按住走 onHuangerHold;情境气泡显示文案、点了回调(见 docs/dev/hold-to-talk.md)。 */
class HuangerHoldDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tapSelectsAndHoldStartsVoice() {
        val selected = mutableListOf<BizTab>()
        val holds = mutableListOf<Offset>()
        compose.setContent {
            HuangerTheme(dark = false) {
                BizTabBar(BizTab.Plan, unread = 0, onHuangerHold = { holds += it }) { selected += it }
            }
        }
        compose.onNodeWithTag("biz-tab-huanger").performClick()
        compose.runOnIdle { assertEquals(listOf(BizTab.Huanger), selected); assertTrue(holds.isEmpty()) }
        compose.onNodeWithTag("biz-tab-huanger").performTouchInput { longClick(durationMillis = 800) }
        compose.runOnIdle { assertEquals(1, holds.size); assertEquals(1, selected.size) }
    }

    @Test fun nudgeBubbleShowsAndClicks() {
        var text by mutableStateOf<String?>(HuangerNudgeRules.text(HuangerNudgeRules.PLAN_DEFAULT))
        var clicks = 0
        compose.setContent { HuangerTheme(dark = false) { HuangerNudgeBubble(text, onClick = { clicks++; text = null }) } }
        compose.onNodeWithText("要记日程、设提醒，按住直接说").assertIsDisplayed()
        compose.onNodeWithTag("huanger-nudge-bubble").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, clicks) }
        compose.onNodeWithTag("huanger-nudge-bubble").assertDoesNotExist()
    }
}
