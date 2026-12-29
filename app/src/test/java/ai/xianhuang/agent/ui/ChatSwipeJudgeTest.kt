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

/** 0.7.3.3 用户反馈:在输入框里左右拖光标、拖选区会拉出左右抽屉。起手落在登记的输入框里(四周多算一圈)整段不拉抽屉。 */
class ChatSwipeFieldTest {
    // 1080 宽的手势层,输入框在底部:左 230、右 960,上 2000、下 2060(单行)
    private val field = androidx.compose.ui.geometry.Rect(230f, 2000f, 960f, 2060f)
    private val sx = 24f
    private val sy = 36f

    private fun at(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x, y)

    @Test fun dragStartingOnTheTextIsLeftToTheField() {
        // 在字中间、光标所在的那一头、输入框左右两端起手
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(500f, 2030f), listOf(field), sx, sy))
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(230f, 2000f), listOf(field), sx, sy))
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(960f, 2060f), listOf(field), sx, sy))
    }

    @Test fun fingerJustOutsideTheLineStillCounts() {
        // 手指压在字的上下一点(选区手柄挂在字下面)、左右边上一点
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(500f, 2060f + sy), listOf(field), sx, sy))
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(500f, 2000f - sy), listOf(field), sx, sy))
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(230f - sx, 2030f), listOf(field), sx, sy))
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(960f + sx, 2030f), listOf(field), sx, sy))
    }

    @Test fun swipesOutsideTheFieldStillOpenDrawers() {
        // 对话流中间、输入框正上方的对话流、输入框左边的话筒/加号、右边的发送键往外
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(540f, 1200f), listOf(field), sx, sy))
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(500f, 2000f - sy - 1f), listOf(field), sx, sy))
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(230f - sx - 1f, 2030f), listOf(field), sx, sy))
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(960f + sx + 1f, 2030f), listOf(field), sx, sy))
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(500f, 2060f + sy + 1f), listOf(field), sx, sy))
    }

    @Test fun multiLineFieldCountsItsWholeHeight() {
        // 打了几行字输入框长高了:登记的位置跟着变,上面几行也算
        val tall = androidx.compose.ui.geometry.Rect(230f, 1780f, 960f, 2060f)
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(400f, 1800f), listOf(tall), sx, sy))
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(400f, 1800f), listOf(field), sx, sy))
    }

    @Test fun anyRegisteredFieldCounts() {
        // 对话流里询问卡的自由输入框也登记了
        val card = androidx.compose.ui.geometry.Rect(60f, 900f, 1020f, 1040f)
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(300f, 950f), listOf(field, card), sx, sy))
        org.junit.Assert.assertTrue(ChatSwipe.startsInField(at(300f, 2030f), listOf(field, card), sx, sy))
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(300f, 1400f), listOf(field, card), sx, sy))
    }

    @Test fun nothingRegisteredMeansNoExemption() {
        // 输入框还没摆好或已离开界面:照旧按方向拉抽屉
        org.junit.Assert.assertFalse(ChatSwipe.startsInField(at(500f, 2030f), emptyList(), sx, sy))
    }
}
