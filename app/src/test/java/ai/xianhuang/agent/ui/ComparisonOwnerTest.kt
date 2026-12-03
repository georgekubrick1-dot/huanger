package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 多屏小窗只在开多屏的那段对话里出:切到别的对话、新建对话时不跟过去(0.7.0.3 用户反馈)。 */
class ComparisonOwnerTest {
    private val screens = listOf("淘宝", "京东", "拼多多")

    @Test fun ownConversationShowsScreens() {
        assertEquals(screens, ComparisonOwner.screensFor(screens, owner = "c1", current = "c1"))
    }

    @Test fun otherConversationHidesScreens() {
        assertEquals(emptyList<String>(), ComparisonOwner.screensFor(screens, owner = "c1", current = "c2"))
    }

    @Test fun newConversationWithoutIdHidesScreens() {
        assertEquals(emptyList<String>(), ComparisonOwner.screensFor(screens, owner = "c1", current = null))
    }

    @Test fun unknownOwnerHidesScreens() {
        assertEquals(emptyList<String>(), ComparisonOwner.screensFor(screens, owner = null, current = "c1"))
    }

    @Test fun notWiredKeepsOldBehaviour() {
        assertEquals(screens, ComparisonOwner.screensFor(screens, owner = null, current = "c2", known = false))
    }
}
