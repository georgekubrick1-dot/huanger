package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** 移植自上游 Mika 58c031215 的 ChatMoreMenuTest:闲晃的对话级操作在长按菜单里。 */
class ConversationMenuExportTest {
    @get:Rule val compose = createComposeRule()

    private val item = DrawerConversation("c1", "明天天气", "", running = false, current = false, enabled = true)

    @Test fun exportEntryOpensExportWhenTheConversationHasMessages() {
        var exports = 0
        compose.setContent {
            HuangerTheme { ConversationMenu(item, Rect(0f, 200f, 600f, 300f), { 1f }, {}, {}, {}, {}, onExport = { exports++ }) }
        }
        compose.onNodeWithTag("drawer-menu-export").performClick()
        compose.waitForIdle()
        assertEquals(1, exports)
    }

    @Test fun noExportEntryForAnEmptyConversation() {
        compose.setContent {
            HuangerTheme { ConversationMenu(item, Rect(0f, 200f, 600f, 300f), { 1f }, {}, {}, {}, {}, onExport = null) }
        }
        compose.onNodeWithTag("drawer-menu-rename").assertExists()
        compose.onAllNodesWithTag("drawer-menu-export").assertCountEquals(0)
    }
}
