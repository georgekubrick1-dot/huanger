package ai.xianhuang.agent.ui

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.14.2「底栏不许停在半截」:每条会让 reveal 停在 0 和 1 之间的路径一个用例,最后都断言 reveal ∈ {0, 1}。
 * 动画在虚拟时间里真的一帧一帧放(16ms 一帧的帧时钟),所以能停在中间值上再取消、再收尾。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatTabsSnapTest {
    private val user = NestedScrollSource.UserInput

    /** 页面作用域:带帧时钟,可以单独取消(页面离开)。 */
    private fun TestScope.page(): CoroutineScope {
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                delay(16)
                return onFrame(testScheduler.currentTime * 1_000_000L)
            }
        }
        // 不挂在测试的 Job 下:测试结束时不等它,页面离开时可单独取消
        return CoroutineScope(coroutineContext.minusKey(Job) + clock + Job())
    }

    private class Tabs {
        val t = ChatTabs().apply { barHeight = 100f }
        val logs = mutableListOf<String>()
        init { t.log = { logs += it } }
    }

    private fun assertWhole(t: ChatTabs) {
        assertTrue("reveal=${t.reveal}", t.reveal == 0f || t.reveal == 1f)
        assertFalse(t.zoneDragging)
    }

    private fun assertHalf(t: ChatTabs) = assertTrue("reveal=${t.reveal}", t.reveal > 0f && t.reveal < 1f)

    /** 到底再上拉 [dy](负),不松手(不调 onPreFling)。 */
    private fun pull(c: NestedScrollConnection, dy: Float) {
        c.onPreScroll(Offset(0f, dy), user)
        c.onPostScroll(Offset.Zero, Offset(0f, dy), user)
    }

    // ---- 一、嵌套滚动(对话流到底上拉)----

    @Test fun nestedGestureCancelledWithoutFlingSnaps() = runTest {
        val s = page()
        val k = Tabs(); val t = k.t
        val c = t.connection(s) { true }
        t.fingerDown(1)
        pull(c, -100f)  // 弹性 55px,露出 0.55
        assertHalf(t)
        // 手势被取消(来电、系统手势抢走):Compose 不调 onPreFling,只有页面根看到手指没了
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertEquals(0f, t.stretch)
        assertWhole(t)
    }

    @Test fun nestedShortPullCancelledSnapsBack() = runTest {
        val s = page()
        val t = Tabs().t
        val c = t.connection(s) { true }
        t.fingerDown(1)
        pull(c, -40f)  // 0.22
        assertHalf(t)
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }

    @Test fun nestedListReplacedMidPullSnaps() = runTest {
        val s = page()
        val t = Tabs().t
        val c = t.connection(s) { true }
        t.fingerDown(1)
        pull(c, -100f)
        assertHalf(t)
        // 换了对话、列表重建:嵌套滚动被摘掉,页面根的监听也跟着重启
        t.fingersGone(s, reduceMotion = false)
        advanceUntilIdle()
        assertWhole(t)
        assertEquals(0f, t.stretch)
    }

    @Test fun nestedContentShrinksMidPullSnaps() = runTest {
        val s = page()
        val t = Tabs().t
        var atEnd = true
        val c = t.connection(s) { atEnd }
        t.fingerDown(1)
        pull(c, -100f)
        // 内容变短 / 不再在底部:后面的滚动都进不来了
        atEnd = false
        pull(c, -30f)
        assertHalf(t)
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertWhole(t)
    }

    @Test fun staleDragStartRevealDoesNotLeakIntoNextPull() = runTest {
        val s = page()
        val t = Tabs().t
        val c = t.connection(s) { true }
        // 第一下从完全出来开始(dragStartReveal = 1)、没走到 onPreFling 就断了
        t.show(s, reduceMotion = true)
        t.fingerDown(1)
        c.onPreScroll(Offset(0f, -10f), user)
        t.hide(s, reduceMotion = true)
        t.fingerUp(1, s, reduceMotion = true)
        // 第二下从藏着开始:残留的起点要已经清掉,否则会按「从完全出来开始」不跟手
        t.fingerDown(2)
        pull(c, -100f)
        assertHalf(t)
        t.fingerUp(2, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    @Test fun nestedFlingAfterFingerUpIsHarmless() = runTest {
        val s = page()
        val t = Tabs().t
        val c = t.connection(s) { true }
        t.fingerDown(1)
        pull(c, -100f)
        t.fingerUp(1, s, reduceMotion = false)
        // 正常顺序里 onPreFling 在手指抬起之后到:只吃掉甩动,不重复收尾
        c.onPreFling(Velocity(0f, -500f))
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    // ---- 二、输入框区域跟手拖 ----

    @Test fun zoneDragCancelledWithoutEndSnaps() = runTest {
        val s = page()
        val t = Tabs().t
        t.fingerDown(1)
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(-60f)
        assertHalf(t)
        // 手势被取消、zoneDragEnd 没来
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    @Test fun zoneListenerRemovedMidDragSnaps() = runTest {
        val s = page()
        val t = Tabs().t
        t.fingerDown(1)
        t.zoneDragStart()
        t.zoneDragBy(-30f)
        assertHalf(t)
        t.fingersGone(s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }

    // ---- 三、动画被取消停在中间 ----

    @Test fun showCancelledMidwayLandsOpen() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s)
        advanceTimeBy(100); runCurrent()
        assertHalf(t)
        s.cancel()  // 页面离开、作用域没了
        runCurrent()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    @Test fun hideCancelledMidwayLandsClosed() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s, reduceMotion = true)
        t.hide(s)
        advanceTimeBy(100); runCurrent()
        assertHalf(t)
        s.cancel()
        runCurrent()
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }

    @Test fun absorbCancelledMidwayLandsClosed() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s, reduceMotion = true)
        t.hide(s, fancy = true)
        advanceTimeBy(ChatTabs.ABSORB_LINE_MS + 120L); runCurrent()
        assertHalf(t)
        assertTrue(t.collapsing)
        s.cancel()
        runCurrent()
        assertEquals(0f, t.reveal)
        assertFalse(t.collapsing)
        assertWhole(t)
    }

    @Test fun collapseFromBizCancelledMidwayLandsClosed() = runTest {
        val s = page()
        val t = Tabs().t
        t.prepareCollapse()
        assertEquals(1f, t.reveal)
        assertTrue(t.pendingCollapse)
        t.collapse(s, reduceMotion = false)
        advanceTimeBy(ChatTabs.ABSORB_LINE_MS + 120L); runCurrent()
        assertHalf(t)
        // 收起放到一半进后台
        t.finishNow()
        assertEquals(0f, t.reveal)
        assertFalse(t.collapsing)
        assertFalse(t.pendingCollapse)
        advanceUntilIdle()
        assertWhole(t)
    }

    @Test fun pendingCollapseNeverPlayedStaysWhole() = runTest {
        val t = Tabs().t
        // 从业务页点「晃儿」,对话页还没来得及放收起就又离开:停在完全出来,不是半截
        t.prepareCollapse()
        t.finishNow()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    @Test fun backgroundMidShowFinishesOpen() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s)
        advanceTimeBy(80); runCurrent()
        assertHalf(t)
        t.finishNow()
        assertEquals(1f, t.reveal)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
    }

    @Test fun backgroundMidHideFinishesClosed() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s, reduceMotion = true)
        t.hide(s)
        advanceTimeBy(80); runCurrent()
        assertHalf(t)
        t.finishNow()
        advanceUntilIdle()
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }

    @Test fun interruptingAnimationHandsOverWithoutJumping() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s)
        advanceTimeBy(100); runCurrent()
        val mid = t.reveal
        // 动画中途手指接手:旧动画不再落终点(否则会从手指底下跳到 1)
        t.fingerDown(1)
        t.zoneDragStart()
        advanceUntilIdle()
        assertEquals(mid, t.reveal, 0f)
        t.zoneDragBy(40f)
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertWhole(t)
    }

    // ---- 三之二、重组 / 配置变化(页面 onDispose 走 finishNow)、reduceMotion ----

    @Test fun pageDisposedMidZoneDragSnaps() = runTest {
        val s = page()
        val k = Tabs(); val t = k.t
        t.fingerDown(1)
        t.zoneDragStart(); t.zoneDragBy(-60f)
        assertHalf(t)
        // 横竖屏等配置变化重建 Activity、或重组把页面换掉:手指还按着,但旧页面再也收不到抬起
        t.finishNow()
        assertEquals(1f, t.reveal)
        assertEquals(0, t.fingerCount)
        // 旧手势迟到的跟手和松手都不再起作用
        t.zoneDragBy(-10f)
        t.zoneDragEnd(s, 0f, 1000f)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    @Test fun pageDisposedMidNestedPullSnaps() = runTest {
        val s = page()
        val t = Tabs().t
        val c = t.connection(s) { true }
        t.fingerDown(1)
        pull(c, -40f)  // 0.22
        assertHalf(t)
        t.finishNow()
        assertEquals(0f, t.reveal)
        assertEquals(0f, t.stretch)
        // 下一下从头算,不带着上一下的起点
        t.fingerDown(2)
        pull(c, -100f)
        t.fingerUp(2, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    @Test fun reduceMotionGoesStraightToEndWithoutAnyFrame() = runTest {
        val s = page()
        val t = Tabs().t
        // 拉起、点「晃儿」收起、从业务页回来收起、手势取消后的收尾:都不放动画,当场到位,线条和光圈一帧都不画
        t.show(s, reduceMotion = true)
        assertEquals(1f, t.reveal); assertFalse(t.animating)
        t.hide(s, reduceMotion = true, fancy = true)
        assertEquals(0f, t.reveal); assertFalse(t.animating); assertFalse(t.collapsing)
        t.prepareCollapse()
        t.collapse(s, reduceMotion = true)
        assertEquals(0f, t.reveal); assertFalse(t.animating); assertFalse(t.collapsing)
        assertEquals(0f, t.dissolve); assertEquals(0f, t.scatter)
        val c = t.connection(s, reduceMotion = { true }) { true }
        t.fingerDown(1)
        pull(c, -100f)
        assertHalf(t)
        t.fingerUp(1, s, reduceMotion = true)
        assertEquals(1f, t.reveal); assertEquals(0f, t.stretch); assertFalse(t.animating)
        t.fingerDown(2)
        t.zoneDragStart(); t.zoneDragBy(70f)
        assertHalf(t)
        t.fingerUp(2, s, reduceMotion = true)
        assertEquals(0f, t.reveal); assertFalse(t.animating)
        assertWhole(t)
    }

    // ---- 三之三、收起动效从线条起:时间线 ----

    @Test fun absorbStartsOnTheWholeLineBeforeTabsMove() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s, reduceMotion = true)
        t.hide(s, fancy = true)
        // 起始段:底栏还完整露着(reveal=1),光只在晃儿身后的中心,还没往两边跑远,输入框外沿还没亮
        advanceTimeBy(40); runCurrent()
        assertEquals(1f, t.reveal)
        assertTrue(t.dissolve > 0f && t.dissolve < 0.1f)
        assertEquals(0f, t.scatter)
        assertTrue(LineSpread.origin(t.dissolve) > 0f)
        assertTrue(LineSpread.head(t.dissolve) < 0.05f)
        advanceUntilIdle()
        assertEquals(0f, t.reveal)
        assertFalse(t.collapsing)
        assertWhole(t)
    }

    @Test fun composerTraceTailIsOneContinuousRamp() {
        // 0.6.17「一节一节」:外沿光的尾巴用 N 层到端头为止的描边叠出来,叠到第 k 层的总透明度正好是 0.95·k/N,
        // 每往前一层只多一小步(没有 6 级跳变),端头 0.95,和原设计一样
        val n = TraceTail.LAYERS
        assertTrue(n >= 20)
        var prev = 0f
        for (k in 1..n) {
            val a = TraceTail.stacked(k, n)
            assertEquals(TraceTail.PEAK * k / n, a, 1e-4f)
            assertTrue(a - prev <= TraceTail.PEAK / n + 1e-4f)
            prev = a
        }
        for (i in 0 until n) assertTrue(TraceTail.layerAlpha(i, n) in 0f..1f)
    }

    @Test fun lineSpreadStartsBehindHuangerAndRunsOutward() {
        // 光从中心(晃儿身后)出发:开头外端在中心,一路单调往外跑到边缘;尾巴也从中心往外退,始终在外端里面;最后整段熄灭
        assertEquals(0f, LineSpread.head(0f)); assertEquals(0f, LineSpread.head(0.06f), 1e-4f)
        assertEquals(1f, LineSpread.head(0.75f), 1e-4f); assertEquals(1f, LineSpread.head(1f))
        assertEquals(0f, LineSpread.tail(0.3f), 1e-4f); assertEquals(1f, LineSpread.tail(0.92f), 1e-4f)
        var prevHead = 0f; var prevTail = 0f
        for (i in 0..100) {
            val d = i / 100f
            val h = LineSpread.head(d); val tl = LineSpread.tail(d)
            assertTrue(h >= prevHead - 1e-6f); assertTrue(tl >= prevTail - 1e-6f)
            assertTrue(tl <= h + 1e-6f)
            prevHead = h; prevTail = tl
        }
        // 起点光在开头亮、外扩开始后退掉
        assertEquals(0f, LineSpread.origin(0f)); assertEquals(1f, LineSpread.origin(0.12f), 1e-4f); assertEquals(0f, LineSpread.origin(0.5f), 1e-4f)
        assertEquals(1f, LineSpread.fade(0.5f), 1e-4f); assertEquals(0f, LineSpread.fade(1f), 1e-4f)
        assertFalse(LineSpread.running(0.03f)); assertTrue(LineSpread.running(0.4f)); assertFalse(LineSpread.running(0.9f))
    }

    // ---- 四、上滑提示 ----

    @Test fun hintNeverRevealsTabs() = runTest {
        val s = page()
        val t = Tabs().t
        t.playHint(s, reduceMotion = false)
        var lit = false
        repeat(300) {
            advanceTimeBy(16); runCurrent()
            assertEquals(0f, t.reveal)
            if (t.hintGlow > 0.5f && t.hintNudge > 0.5f) lit = true
        }
        assertTrue(lit)
        advanceUntilIdle()
        assertFalse(t.hinting)
        assertEquals(0f, t.hintGlow)
        assertEquals(0f, t.hintNudge)
        assertWhole(t)
    }

    @Test fun hintCancelledByPullHandsOver() = runTest {
        val s = page()
        val t = Tabs().t
        t.playHint(s, reduceMotion = false)
        advanceTimeBy(200); runCurrent()
        t.fingerDown(1)
        assertFalse(t.hinting)
        t.zoneDragStart(); t.zoneDragBy(-70f)
        t.zoneDragEnd(s, 0f, 1000f)
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertEquals(0f, t.hintGlow)
    }

    // ---- 五、兜底 ----

    @Test fun settleSnapsHalfStateOnceAndLogsOnce() {
        for ((pull, want) in listOf(-30f to 0f, -40f to 1f, -70f to 1f)) {
            val k = Tabs(); val t = k.t
            t.zoneDragStart(); t.zoneDragBy(pull)
            assertHalf(t)
            // 没有手指按着、没有动画:半截就是 bug,吸附
            assertTrue(t.settle())
            assertEquals(want, t.reveal)
            assertFalse(t.settle())
            assertEquals(1, k.logs.size)
            assertWhole(t)
        }
    }

    @Test fun settleLeavesLiveGesturesAndAnimationsAlone() = runTest {
        val s = page()
        val k = Tabs(); val t = k.t
        t.fingerDown(1)
        t.zoneDragStart(); t.zoneDragBy(-50f)
        assertFalse(t.settle())
        assertEquals(0.5f, t.reveal, 0.001f)
        t.zoneDragEnd(s, 0f, 1000f)
        t.fingerUp(1, s, reduceMotion = false)
        advanceTimeBy(60); runCurrent()
        assertHalf(t)
        assertFalse(t.settle())  // 补全动画在放
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertTrue(k.logs.isEmpty())
    }

    @Test fun pageWatcherSettlesHalfStateAfterDelay() = runTest {
        val s = page()
        val k = Tabs(); val t = k.t
        // 页面里的守望(ChatScreen 的 LaunchedEffect 同一逻辑):reveal 停住 SETTLE_CHECK_MS 还是半截就吸附
        val watcher = s.launch {
            androidx.compose.runtime.snapshotFlow { t.reveal to t.fingerCount }.collect { (r, f) ->
                if (f == 0 && r > 0f && r < 1f) { delay(ChatTabs.SETTLE_CHECK_MS); t.settle() }
            }
        }
        runCurrent()
        t.zoneDragStart(); t.zoneDragBy(-55f)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        advanceTimeBy(ChatTabs.SETTLE_CHECK_MS + 20); runCurrent()
        assertEquals(1f, t.reveal)
        assertEquals(1, k.logs.size)
        watcher.cancel()
        assertWhole(t)
    }

    // ---- 六、0.6.15 首页新增的手势入口:推荐卡片列表的那份嵌套滚动、推荐态整页手势区 ----

    /** 首页推荐卡片列表挂的那一份(甩到顶也收回)。 */
    private fun recommendList(t: ChatTabs, s: CoroutineScope, reduce: Boolean = false, enabled: () -> Boolean = { true }) =
        t.connection(s, reduceMotion = { reduce }, hideOnFlingToTop = true, enabled = enabled)

    @Test fun recommendListPullCancelledWithoutFlingSnaps() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s)
        t.fingerDown(1)
        // 列表还没到底:只滚列表,底栏不动
        c.onPreScroll(Offset(0f, -60f), user)
        c.onPostScroll(Offset(0f, -60f), Offset.Zero, user)
        assertEquals(0f, t.reveal)
        pull(c, -100f)  // 到底再上拉,露出 0.55
        assertHalf(t)
        // 手势被取消:没有 onPreFling,由页面根报的最后一根手指抬起收尾
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertEquals(0f, t.stretch)
        assertWhole(t)
    }

    @Test fun recommendListShortPullCancelledSnapsBack() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s)
        t.fingerDown(1)
        pull(c, -40f)  // 0.22,不到四成
        assertHalf(t)
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(0f, t.reveal)
        assertEquals(0f, t.stretch)
        assertWhole(t)
    }

    @Test fun recommendListRemovedMidPullSnaps() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s)
        t.fingerDown(1)
        pull(c, -100f)
        assertHalf(t)
        // 拉到一半来了第一条消息,推荐态结束、卡片列表连同它的嵌套滚动一起没了:手指抬起时照样收尾
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
        // 页面根的监听也被摘掉的情形
        val t2 = Tabs().t
        val c2 = recommendList(t2, s)
        t2.fingerDown(1)
        pull(c2, -40f)
        assertHalf(t2)
        t2.fingersGone(s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(0f, t2.reveal)
        assertWhole(t2)
    }

    @Test fun recommendListPullThenNormalFlingCompletes() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s)
        t.fingerDown(1)
        pull(c, -100f)
        // 正常松手:onPreFling 先到,手指抬起随后到,只收尾一次
        c.onPreFling(Velocity(0f, -400f))
        t.fingerUp(1, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertEquals(0f, t.stretch)
        assertWhole(t)
    }

    @Test fun recommendListFlingToTopHideCancelledMidwayLandsClosed() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s)
        t.show(s, reduceMotion = true)
        // 甩回顶还剩速度:收回动画起来
        c.onPostFling(Velocity(0f, 900f), Velocity(0f, 300f))
        advanceTimeBy(100); runCurrent()
        assertHalf(t)
        s.cancel()  // 收回放到一半页面离开
        runCurrent()
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }

    @Test fun recommendListFlingToTopDuringShowAnimationEndsClosed() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s)
        t.fingerDown(1)
        pull(c, -100f)
        c.onPreFling(Velocity.Zero)
        t.fingerUp(1, s, reduceMotion = false)
        advanceTimeBy(60); runCurrent()
        assertHalf(t)  // 补全动画在放
        // 这时甩到顶的剩余速度到了(弹性距离还没弹回时不收,弹回后才收):不管哪种,都不能两段动画各停一半
        c.onPostFling(Velocity.Zero, Velocity(0f, 300f))
        advanceUntilIdle()
        assertWhole(t)
        assertEquals(0f, t.stretch)
        // 弹回之后再甩到顶:收回
        c.onPostFling(Velocity.Zero, Velocity(0f, 300f))
        advanceTimeBy(60); runCurrent()
        // 收回放到一半又到底上拉:跟手接手,松手后仍然落整
        t.fingerDown(2)
        pull(c, -100f)
        t.fingerUp(2, s, reduceMotion = false)
        advanceUntilIdle()
        assertWhole(t)
    }

    @Test fun recommendListFlingToTopBackgroundedMidwayFinishesClosed() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s)
        t.show(s, reduceMotion = true)
        c.onPostFling(Velocity.Zero, Velocity(0f, 300f))
        advanceTimeBy(100); runCurrent()
        assertHalf(t)
        t.finishNow()  // 进后台
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }

    @Test fun recommendListReduceMotionGoesStraightToEnd() = runTest {
        val s = page()
        val t = Tabs().t
        val c = recommendList(t, s, reduce = true)
        t.fingerDown(1)
        pull(c, -100f)
        t.fingerUp(1, s, reduceMotion = true)
        assertEquals(1f, t.reveal)  // 不等任何一帧
        assertEquals(0f, t.stretch)
        c.onPostFling(Velocity.Zero, Velocity(0f, 300f))
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }

    @Test fun recommendListAndChatFlowDoNotLeakIntoEachOther() = runTest {
        val s = page()
        val t = Tabs().t
        val list = recommendList(t, s)
        val chat = t.connection(s) { true }
        // 推荐卡片列表上从完全出来开始的一下,没走到 onPreFling 就断了(起点 1 残留)
        t.show(s, reduceMotion = true)
        t.fingerDown(1)
        list.onPreScroll(Offset(0f, -10f), user)
        t.hide(s, reduceMotion = true)
        t.fingerUp(1, s, reduceMotion = true)
        // 发出第一条消息后换成对话流那一份:从藏着开始照常跟手、照常补全
        t.fingerDown(2)
        pull(chat, -100f)
        assertHalf(t)
        t.fingerUp(2, s, reduceMotion = false)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
    }

    @Test fun recommendListHalfStateWithoutFingerReportIsSettled() {
        // 极端情形:页面根没报上手指(监听还没挂好),嵌套滚动拉了一半就再没下文——兜底吸附
        val k = Tabs(); val t = k.t
        val c = t.connection(CoroutineScope(Job()), hideOnFlingToTop = true) { true }
        pull(c, -100f)
        assertHalf(t)
        assertTrue(t.settle())
        assertEquals(1f, t.reveal)
        assertEquals(1, k.logs.size)
        assertWhole(t)
        // 残留起点已清:下一下不带着上一下
        assertFalse(t.settle())
    }

    @Test fun homeFullPageZoneDragCancelledSnaps() = runTest {
        val s = page()
        // 推荐态整页手势区:从问候区按下,拉的距离可以远超底栏高度,reveal 仍只在 0..1 里
        for ((dy, want) in listOf(-900f to 1f, -45f to 1f, -20f to 0f)) {
            val t = Tabs().t
            t.fingerDown(1)
            assertTrue(t.zoneDragStart())
            t.zoneDragBy(dy)
            assertTrue(t.reveal in 0f..1f)
            // 手势被父级取消(开侧栏的边缘手势、系统手势),没走到 zoneDragEnd
            t.fingerUp(1, s, reduceMotion = false)
            advanceUntilIdle()
            assertEquals(want, t.reveal)
            assertWhole(t)
        }
    }

    @Test fun homeFullPageZoneDragOutlivesRecommendPage() = runTest {
        val s = page()
        val t = Tabs().t
        t.fingerDown(1)
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(-70f)
        assertHalf(t)
        // 拖到一半推荐态结束(手势区缩回输入框区域)、监听重启:当作手指都抬起,按 0.4 收尾
        t.fingersGone(s, reduceMotion = false)
        advanceTimeBy(60); runCurrent()
        assertHalf(t)  // 补全动画在放,不是静止
        assertTrue(t.animating)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
        assertWhole(t)
        // 旧手势迟到的跟手、松手不再起作用
        t.zoneDragBy(-10f)
        t.zoneDragEnd(s, 0f, 1000f)
        advanceUntilIdle()
        assertEquals(1f, t.reveal)
    }

    @Test fun homeFullPageZoneDragDownFromShownEndsClosedEvenIfDisposed() = runTest {
        val s = page()
        val t = Tabs().t
        t.show(s, reduceMotion = true)
        t.fingerDown(1)
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(80f)  // 问候区往下拉,收到 0.2
        assertHalf(t)
        t.zoneDragEnd(s, 0f, 1000f)
        t.fingerUp(1, s, reduceMotion = false)
        advanceTimeBy(60); runCurrent()
        s.cancel()  // 收回动画放到一半页面没了
        runCurrent()
        assertEquals(0f, t.reveal)
        assertWhole(t)
    }
}
