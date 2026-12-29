package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.DrawerEdgeSwipe.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 业务页左边缘右滑开侧栏的判断(0.6.16.1),手势本身见 androidTest 的 BizDrawerSwipeUiTest。 */
class DrawerEdgeSwipeTest {
    private val slop = 8f
    private val claim = slop * DrawerEdgeSwipe.ClaimSlops

    @Test fun onlyLeftEdgeStarts() {
        // 三键导航:系统手势区为 0,边缘区 0..48
        assertTrue(DrawerEdgeSwipe.startsAtEdge(0f, 0f, 48f))
        assertTrue(DrawerEdgeSwipe.startsAtEdge(48f, 0f, 48f))
        assertFalse(DrawerEdgeSwipe.startsAtEdge(49f, 0f, 48f))
        // 手势导航:系统返回手势占最左 30,边缘区往里再 48
        assertTrue(DrawerEdgeSwipe.startsAtEdge(70f, 30f, 48f))
        assertFalse(DrawerEdgeSwipe.startsAtEdge(200f, 30f, 48f))
        // XH8-023:系统返回手势那一条里起手是系统返回,不拉侧栏
        assertFalse(DrawerEdgeSwipe.startsAtEdge(10f, 30f, 48f))
        assertTrue(DrawerEdgeSwipe.startsAtEdge(30f, 30f, 48f))
    }

    @Test fun rightwardDragIsClaimedAfterTwoSlops() {
        assertEquals(Verdict.Pending, DrawerEdgeSwipe.judge(slop, 0f, slop, claim))
        assertEquals(Verdict.Claim, DrawerEdgeSwipe.judge(claim, 2f, slop, claim))
    }

    @Test fun verticalOrLeftwardIsRejected() {
        assertEquals(Verdict.Reject, DrawerEdgeSwipe.judge(4f, 20f, slop, claim))
        assertEquals(Verdict.Reject, DrawerEdgeSwipe.judge(-12f, 0f, slop, claim))
        // 斜着走、竖直分量太大:不认
        assertEquals(Verdict.Pending, DrawerEdgeSwipe.judge(claim, claim * 0.6f, slop, claim))
    }

    @Test fun opensOnlyPastSameDistanceAsChat() {
        assertFalse(DrawerEdgeSwipe.shouldOpen(63f, 64f))
        assertTrue(DrawerEdgeSwipe.shouldOpen(64f, 64f))
        assertEquals(64f, DrawerEdgeSwipe.OpenDistanceDp)
    }

    @Test fun followsFromTheFirstRightwardMove() {
        // 0.6.18.1:不用等过阈值,第一下往右就跟手
        assertTrue(DrawerEdgeSwipe.startsFollowing(1f, 0f))
        assertTrue(DrawerEdgeSwipe.startsFollowing(3f, 3f))
        assertFalse(DrawerEdgeSwipe.startsFollowing(-1f, 0f))
        assertFalse(DrawerEdgeSwipe.startsFollowing(2f, 5f))
        assertFalse(DrawerEdgeSwipe.startsFollowing(0f, 0f))
    }
}

/** 副屏接管期间横滑不拉侧栏 / 历史记录(0.7.2.7),交回后恢复;没接管时不变。 */
class TakeoverSwipeLockTest {
    @Test fun notOperatingKeepsDrawerSwipe() {
        val op = TakeoverSwipeLock.userOperating(handControl = false, screenHandControl = false, payOnPip = false)
        assertFalse(op)
        assertTrue(TakeoverSwipeLock.swipeEnabled(op))
    }

    @Test fun anyKindOfTakeoverDisablesDrawerSwipe() {
        listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true)).forEach { (h, s, p) ->
            val op = TakeoverSwipeLock.userOperating(h, s, p)
            assertTrue(op)
            assertFalse(TakeoverSwipeLock.swipeEnabled(op))
        }
    }

    @Test fun handBackRestoresDrawerSwipe() {
        assertFalse(TakeoverSwipeLock.swipeEnabled(TakeoverSwipeLock.userOperating(true, false, false)))
        assertTrue(TakeoverSwipeLock.swipeEnabled(TakeoverSwipeLock.userOperating(false, false, false)))
    }
}
