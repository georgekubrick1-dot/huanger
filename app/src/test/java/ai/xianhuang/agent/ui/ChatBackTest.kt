package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 对话页上按返回。0.6.14 RC1 vivo Y37:侧栏开着时按返回整个闲晃退到桌面。
 * 0.7.3.19 用户定的:从哪边滑的返回拉出哪边的抽屉,同一边再滑一次回桌面。
 */
class ChatBackTest {
    private fun back(
        historyOpen: Boolean = false, hasQuery: Boolean = false, drawerOpen: Boolean = false, hasSource: Boolean = false,
        edge: BackEdge? = null, armed: BackEdge? = null,
    ) = chatBack(historyOpen, hasQuery, drawerOpen, hasSource, edge, armed)

    @Test fun backPullsOutTheDrawerOnTheSideItWasSwipedFrom() {
        assertEquals(ChatBack.OpenDrawer, back(edge = BackEdge.Start))
        assertEquals(ChatBack.OpenHistory, back(edge = BackEdge.End))
        // 三键导航的返回键不知道哪边:拉侧栏(和以前一样)
        assertEquals(ChatBack.OpenDrawer, back(edge = null))
    }

    @Test fun theSameSideAgainLeavesTheApp() {
        assertEquals(ChatBack.LeaveApp, back(drawerOpen = true, edge = BackEdge.Start, armed = BackEdge.Start))
        assertEquals(ChatBack.LeaveApp, back(historyOpen = true, edge = BackEdge.End, armed = BackEdge.End))
        // 返回键:提示说的就是「再返回一次」
        assertEquals(ChatBack.LeaveApp, back(drawerOpen = true, edge = null, armed = BackEdge.Start))
        assertEquals(ChatBack.LeaveApp, back(historyOpen = true, edge = null, armed = BackEdge.End))
    }

    @Test fun theOtherSidePushesItBackInsteadOfLeaving() {
        assertEquals(ChatBack.CloseDrawer, back(drawerOpen = true, edge = BackEdge.End, armed = BackEdge.Start))
        assertEquals(ChatBack.CloseHistory, back(historyOpen = true, edge = BackEdge.Start, armed = BackEdge.End))
    }

    @Test fun aDrawerNotPulledOutByBackIsJustClosed() {
        // 菜单按钮点开、手拖出来的:没提示过,返回只关上它,不离开 App(vivo Y37 那次的问题)
        for (edge in listOf(null, BackEdge.Start, BackEdge.End)) {
            assertEquals(ChatBack.CloseDrawer, back(drawerOpen = true, edge = edge))
            assertEquals(ChatBack.CloseDrawer, back(drawerOpen = true, hasSource = true, edge = edge))
            assertEquals(ChatBack.CloseHistory, back(historyOpen = true, edge = edge))
        }
        // 提示的是另一个抽屉(那个已经关了):这一个照样只是关上
        assertEquals(ChatBack.CloseDrawer, back(drawerOpen = true, edge = BackEdge.Start, armed = BackEdge.End))
    }

    @Test fun historyComesFirst() {
        assertEquals(ChatBack.ClearQuery, back(historyOpen = true, hasQuery = true, drawerOpen = true))
        // 返回拉出来的历史记录里搜了东西:先清搜索词,不离开
        assertEquals(ChatBack.ClearQuery, back(historyOpen = true, hasQuery = true, edge = BackEdge.End, armed = BackEdge.End))
        assertEquals(ChatBack.CloseHistory, back(historyOpen = true))
    }

    @Test fun aChatOpenedFromAnotherPageGoesBackThere() {
        for (edge in listOf(null, BackEdge.Start, BackEdge.End)) assertEquals(ChatBack.Source, back(hasSource = true, edge = edge))
    }

    @Test fun edgeIsReadFromWhereTheCancelledSwipeStarted() {
        assertEquals(BackEdge.Start, BackSwipeEdge.edgeOf(10f, 1080f, ltr = true))
        assertEquals(BackEdge.End, BackSwipeEdge.edgeOf(1070f, 1080f, ltr = true))
        assertNull(BackSwipeEdge.edgeOf(540f, 1080f, ltr = true))
        // 从右到左排版:侧栏在右边
        assertEquals(BackEdge.End, BackSwipeEdge.edgeOf(10f, 1080f, ltr = false))
        assertEquals(BackEdge.Start, BackSwipeEdge.edgeOf(1070f, 1080f, ltr = false))
        assertNull(BackSwipeEdge.edgeOf(10f, 0f, ltr = true))
    }

    @Test fun theEdgeIsUsedOnceAndOnlyForTheBackThatFollows() {
        val t = BackSwipeEdge()
        assertNull(t.take(0))
        t.down(); t.cancelled(1070f, 1080f, ltr = true, nowMs = 1_000)
        assertEquals(BackEdge.End, t.take(1_300))
        assertNull("用掉了", t.take(1_400))
        // 取消之后很久才到的返回不是这一滑的
        t.down(); t.cancelled(10f, 1080f, ltr = true, nowMs = 5_000)
        assertNull(t.take(5_000 + BackSwipeEdge.MaxGapMs + 1))
        // 被接走之后又有新的按下(正常抬手的):旧的作废
        t.down(); t.cancelled(10f, 1080f, ltr = true, nowMs = 9_000)
        t.down()
        assertNull(t.take(9_100))
        // 中间起手被取消的(比如下拉通知栏):不算返回手势
        t.down(); t.cancelled(540f, 1080f, ltr = true, nowMs = 10_000)
        assertNull(t.take(10_100))
    }
}
