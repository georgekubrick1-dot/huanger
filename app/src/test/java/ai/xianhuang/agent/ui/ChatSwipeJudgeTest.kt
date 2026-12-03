package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatSwipeJudgeTest {
    private val slop = 22f

    @Test fun tinyMovesStayPending() {
        assertEquals(ChatSwipe.Verdict.Pending, ChatSwipe.judge(3f, 2f, slop))
    }

    @Test fun diagonalHorizontalFlickIsTakenBeforeTheListClaimsIt() {
        // 斜着往右甩:横为主,竖向快到阈值 → 抽屉抢先锁定
        assertEquals(ChatSwipe.Verdict.PreemptVertical, ChatSwipe.judge(20f, 14f, slop))
    }

    @Test fun clearlyVerticalScrollIsLeftAlone() {
        assertEquals(ChatSwipe.Verdict.Vertical, ChatSwipe.judge(5f, 30f, slop))
        assertEquals(ChatSwipe.Verdict.Vertical, ChatSwipe.judge(-8f, -40f, slop))
    }

    @Test fun pureHorizontalWaitsForSlopInMainPass() {
        assertEquals(ChatSwipe.Verdict.Pending, ChatSwipe.judge(30f, 2f, slop))
    }
}

class FlingTrackerTest {
    @Test fun sparseFramesStillGiveFlingVelocity() {
        // 主线程忙:按下后 58ms 才来下一帧,180px 在 150ms 内
        val f = FlingTracker()
        f.add(0, 0f); f.add(60, 55f); f.add(118, 140f); f.add(150, 180f)
        val v = f.velocity(150)
        org.junit.Assert.assertTrue("v=$v", v > 1000f)
    }
    @Test fun pausedBeforeReleaseIsNoFling() {
        val f = FlingTracker()
        f.add(0, 0f); f.add(50, 100f)
        org.junit.Assert.assertEquals(0f, f.velocity(300), 0f)
    }
    @Test fun reverseAtEndGivesNegative() {
        val f = FlingTracker()
        f.add(0, 0f); f.add(100, 200f); f.add(130, 150f); f.add(160, 90f)
        org.junit.Assert.assertTrue(f.velocity(160) < 0f)
    }
}

class FlingTrackerStallTest {
    @Test fun stalledFrameInTheMiddleStillReadsAsFling() {
        // 真机日志:0, 35ms→51, 136ms→199, 174ms→220(中间卡了 101ms)
        val f = FlingTracker()
        f.add(0, 0f); f.add(35, 51f); f.add(136, 199f); f.add(174, 220f)
        val v = f.velocity(174)
        org.junit.Assert.assertTrue("v=$v", v > 1000f)
    }
}

class FlingTrackerQuickTest {
    @Test fun quickSwipeWithFlattenedTailStillFlings() {
        // 150ms 内往左 176px,但最后 100ms 几乎没动(帧卡住后一次性到位)
        val f = FlingTracker()
        f.add(0, 0f); f.add(40, -170f); f.add(90, -174f); f.add(150, -176f)
        org.junit.Assert.assertTrue(f.velocity(150) < -800f)
    }
    @Test fun slowDragIsNotRescuedByAverage() {
        val f = FlingTracker()
        f.add(0, 0f); f.add(200, 20f); f.add(400, 40f); f.add(600, 40f)
        org.junit.Assert.assertTrue(kotlin.math.abs(f.velocity(600)) < 100f)
    }
}

class ChatSwipeReleaseTest {
    private val w = 836f
    @Test fun draggedFarEnoughOpensEvenIfTailFlattened() {
        // 真机:往左 180px,卡帧后尾速只剩 263px/s → 仍应打开
        val v = ChatSwipe.releaseVelocity(180f, 263f, 176f, w)
        org.junit.Assert.assertEquals(DrawerValueOpen, FollowDrawerState.settleTarget(180f / w, v / w))
    }
    @Test fun shortNudgeStaysClosed() {
        val v = ChatSwipe.releaseVelocity(40f, 60f, 176f, w)
        org.junit.Assert.assertEquals(DrawerValueClosed, FollowDrawerState.settleTarget(40f / w, v / w))
    }
    @Test fun pullingBackCloses() {
        val v = ChatSwipe.releaseVelocity(200f, -900f, 176f, w)
        org.junit.Assert.assertEquals(DrawerValueClosed, FollowDrawerState.settleTarget(200f / w, v / w))
    }
    /** XH8-023:左右系统返回手势区起手的这一滑归系统返回,抽屉不跟;三键导航两侧为 0 都可以拉。 */
    @Test fun systemBackZoneIsLeftToTheSystem() {
        org.junit.Assert.assertTrue(ChatSwipe.inSystemBackZone(10f, 1080f, 60f, 60f))
        org.junit.Assert.assertTrue(ChatSwipe.inSystemBackZone(1070f, 1080f, 60f, 60f))
        org.junit.Assert.assertFalse(ChatSwipe.inSystemBackZone(60f, 1080f, 60f, 60f))
        org.junit.Assert.assertFalse(ChatSwipe.inSystemBackZone(500f, 1080f, 60f, 60f))
        org.junit.Assert.assertFalse(ChatSwipe.inSystemBackZone(0f, 1080f, 0f, 0f))
    }

    private companion object {
        val DrawerValueOpen = androidx.compose.material3.DrawerValue.Open
        val DrawerValueClosed = androidx.compose.material3.DrawerValue.Closed
    }
}
