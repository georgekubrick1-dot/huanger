package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 对话页上按返回(0.6.14 RC1 vivo Y37:侧栏开着时按返回整个闲晃退到桌面)。 */
class ChatBackTest {
    @Test fun backClosesAnOpenDrawerInsteadOfLeavingTheApp() {
        assertEquals(ChatBack.CloseDrawer, chatBack(historyOpen = false, hasQuery = false, drawerOpen = true, hasSource = false, closedByBack = false))
        assertEquals(ChatBack.CloseDrawer, chatBack(historyOpen = false, hasQuery = false, drawerOpen = true, hasSource = true, closedByBack = false))
    }

    @Test fun historyComesFirst() {
        assertEquals(ChatBack.ClearQuery, chatBack(historyOpen = true, hasQuery = true, drawerOpen = true, hasSource = false, closedByBack = false))
        assertEquals(ChatBack.CloseHistory, chatBack(historyOpen = true, hasQuery = false, drawerOpen = false, hasSource = false, closedByBack = false))
    }

    @Test fun closedDrawerOpensFirstThenLeavesAfterBackClosedIt() {
        // 没有来源:第一次返回打开侧栏;用返回关上侧栏后再返回才离开 App
        assertEquals(ChatBack.OpenDrawer, chatBack(historyOpen = false, hasQuery = false, drawerOpen = false, hasSource = false, closedByBack = false))
        assertEquals(ChatBack.LeaveApp, chatBack(historyOpen = false, hasQuery = false, drawerOpen = false, hasSource = false, closedByBack = true))
        // 有来源页:回来源页
        assertEquals(ChatBack.Source, chatBack(historyOpen = false, hasQuery = false, drawerOpen = false, hasSource = true, closedByBack = false))
    }
}
