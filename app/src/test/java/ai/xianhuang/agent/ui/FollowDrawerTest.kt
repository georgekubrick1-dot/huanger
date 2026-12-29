package ai.xianhuang.agent.ui

import androidx.compose.material3.DrawerValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** 跟手抽屉(0.6.18):拖多少出来多少,松手按停的位置定开关。 */
class FollowDrawerTest {
    @Test fun dragFollowsFingerAndReleaseSettlesByPosition() = runTest {
        val d = FollowDrawerState(false)
        d.widthPx = 300f
        d.startDrag()
        d.drag(90f)
        assertEquals(0.3f, d.progress, 0.001f)
        assertEquals(DrawerValue.Closed, d.targetValue)
        d.drag(90f)
        assertEquals(0.6f, d.progress, 0.001f)
        assertEquals(DrawerValue.Open, d.targetValue)
        d.release(reduceMotion = true)
        assertEquals(DrawerValue.Open, d.currentValue)
        assertEquals(1f, d.progress, 0.001f)
        // 往回拖,没过一半就松手:关上
        d.startDrag(); d.drag(-200f)
        d.release(reduceMotion = true)
        assertEquals(DrawerValue.Closed, d.currentValue)
        assertEquals(0f, d.progress, 0.001f)
    }

    /** 0.7.3.19:系统把正在拖的一滑接走(返回手势)时停在原地、还算关着;返回到了从那里接着拉开,没等到就收回去。 */
    @Test fun parkedDrawerStaysWhereItIsAndCountsAsClosed() = runTest {
        val d = FollowDrawerState(false)
        d.widthPx = 300f
        // 拖过了一半才被接走:也不算开着(不然接着到的返回会把它当成开着的去关)
        d.startDrag(); d.drag(180f)
        assertEquals(DrawerValue.Open, d.targetValue)
        d.park()
        assertEquals(false, d.dragging)
        assertEquals(0.6f, d.progress, 0.001f)
        assertEquals(DrawerValue.Closed, d.targetValue)
        assertEquals(false, d.isOpen)
        d.open(reduceMotion = true)
        assertEquals(DrawerValue.Open, d.currentValue)
        // 没等到返回:收回去
        d.snapTo(DrawerValue.Closed)
        d.startDrag(); d.drag(60f)
        d.park()
        d.close(reduceMotion = true)
        assertEquals(DrawerValue.Closed, d.currentValue)
        assertEquals(0f, d.progress, 0.001f)
        // 没在拖:什么也不做
        d.park()
        assertEquals(0f, d.progress, 0.001f)
    }

    @Test fun progressClampedAndHalfwayOpens() = runTest {
        val d = FollowDrawerState(false)
        d.widthPx = 100f
        d.startDrag(); d.drag(-50f)
        assertEquals(0f, d.progress, 0.001f)
        d.drag(500f)
        assertEquals(1f, d.progress, 0.001f)
        assertEquals(DrawerValue.Open, FollowDrawerState.settleTarget(0.5f))
        assertEquals(DrawerValue.Closed, FollowDrawerState.settleTarget(0.49f))
    }

    @Test fun snapAndOpenWithoutMotion() = runTest {
        val d = FollowDrawerState(true)
        assertEquals(DrawerValue.Open, d.currentValue)
        d.snapTo(DrawerValue.Closed)
        assertEquals(0f, d.progress, 0.001f)
        d.open(reduceMotion = true)
        assertEquals(DrawerValue.Open, d.currentValue)
    }

    @Test fun flingOpensWithoutPassingHalf() = runTest {
        val d = FollowDrawerState(false)
        d.widthPx = 300f
        d.startDrag(nowMs = 0L)
        d.drag(30f, nowMs = 16L); d.drag(30f, nowMs = 32L); d.drag(30f, nowMs = 48L) // 0.3,每秒约 6 个宽
        d.release(reduceMotion = true, nowMs = 50L)
        assertEquals(DrawerValue.Open, d.currentValue)
    }

    @Test fun flingClosesWithoutPassingHalf() = runTest {
        val d = FollowDrawerState(true)
        d.widthPx = 300f
        d.startDrag(nowMs = 0L)
        d.drag(-40f, nowMs = 16L); d.drag(-40f, nowMs = 32L) // 停在 0.73,往回甩
        d.release(reduceMotion = true, nowMs = 34L)
        assertEquals(DrawerValue.Closed, d.currentValue)
    }

    @Test fun slowOrPausedReleaseFallsBackToPosition() = runTest {
        val d = FollowDrawerState(false)
        d.widthPx = 300f
        d.startDrag(nowMs = 0L)
        d.drag(90f, nowMs = 100L)
        // 停住 300ms 再松手:没有惯性,0.3 没过一半,关上
        d.release(reduceMotion = true, nowMs = 400L)
        assertEquals(DrawerValue.Closed, d.currentValue)
        // 慢慢拖过一半:打开
        d.startDrag(nowMs = 1000L)
        for (i in 1..20) d.drag(9f, nowMs = 1000L + i * 100L) // 每秒 0.3 个宽
        d.release(reduceMotion = true, nowMs = 3000L)
        assertEquals(DrawerValue.Open, d.currentValue)
    }

    @Test fun settleTargetVelocityRules() {
        assertEquals(DrawerValue.Open, FollowDrawerState.settleTarget(0.1f, FollowDrawerState.FLING_PER_SEC))
        assertEquals(DrawerValue.Closed, FollowDrawerState.settleTarget(0.9f, -FollowDrawerState.FLING_PER_SEC))
        assertEquals(DrawerValue.Closed, FollowDrawerState.settleTarget(0.4f, 0.5f))
        assertEquals(DrawerValue.Open, FollowDrawerState.settleTarget(0.6f, -0.5f))
    }

    @Test fun tinyReboundAtReleaseIsNotAFling() = runTest {
        val d = FollowDrawerState(false)
        d.widthPx = 300f
        d.startDrag(nowMs = 0L)
        for (i in 1..20) d.drag(9f, nowMs = i * 30L) // 慢慢拖到 0.6
        d.drag(-6f, nowMs = 620L) // 抬手前回弹 6 像素(0.02 宽)
        d.release(reduceMotion = true, nowMs = 625L)
        assertEquals(DrawerValue.Open, d.currentValue)
    }
}
