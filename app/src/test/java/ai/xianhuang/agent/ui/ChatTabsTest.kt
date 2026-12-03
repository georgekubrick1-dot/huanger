package ai.xianhuang.agent.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底 Tab:新手提示钩子(只有完全出来的 Tab 被收回才算一次「隐藏」,提示冒头不算),
 * 以及 0.6.13 的手势规则:输入框区域上滑拉出、下滑收回;对话流到底上拉拉出、到顶下拉收回,中间段不动。走 reduceMotion,不放动画。
 */
class ChatTabsTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Test fun hidingShownTabsReportsOnce() {
        val t = ChatTabs()
        var hidden = 0
        t.onHidden = { hidden++ }
        t.show(scope, reduceMotion = true)
        t.hide(scope, reduceMotion = true, fancy = true)
        assertEquals(0f, t.reveal)
        assertEquals(1, hidden)
        // 已经藏着:再点不算
        t.hide(scope, reduceMotion = true)
        assertEquals(1, hidden)
    }

    @Test fun collapseFromBizPageReportsAndSettles() {
        val t = ChatTabs()
        var hidden = 0
        t.onHidden = { hidden++ }
        t.prepareCollapse()
        t.collapse(scope, reduceMotion = true)
        assertEquals(1, hidden)
        assertEquals(0f, t.reveal)
        assertFalse(t.collapsing)
        assertFalse(t.pendingCollapse)
    }

    @Test fun reducedHintGlowsWithoutRevealingTabs() {
        val t = ChatTabs()
        var hidden = 0
        t.onHidden = { hidden++ }
        t.playHint(scope, reduceMotion = true)
        // 0.6.14.2:提示只亮输入框上方的把手,底栏一点都不露
        assertEquals(0f, t.reveal)
        assertEquals(1f, t.hintGlow)
        assertEquals(true, t.hinting)
        // 提示中途用户一碰:让掉,不弹「第一次隐藏」
        t.fingerDown(1)
        assertEquals(0f, t.reveal)
        assertFalse(t.hinting)
        assertEquals(0f, t.hintGlow)
        assertEquals(0, hidden)
    }

    private fun tabs() = ChatTabs().apply { barHeight = 100f }
    private val user = NestedScrollSource.UserInput

    @Test fun zoneSwipeUpRevealsAndDownHides() {
        val t = tabs()
        var hidden = 0
        t.onHidden = { hidden++ }
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(-50f)
        assertEquals(0.5f, t.reveal, 0.001f)
        t.zoneDragEnd(scope, velocity = 0f, flingThreshold = 1000f, reduceMotion = true)
        assertEquals(1f, t.reveal)
        // 下滑一点就松手,但甩得快:收回,算一次隐藏
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(20f)
        t.zoneDragEnd(scope, velocity = 2000f, flingThreshold = 1000f, reduceMotion = true)
        assertEquals(0f, t.reveal)
        assertEquals(1, hidden)
    }

    @Test fun zoneShortSlowSwipeSnapsBack() {
        val t = tabs()
        t.zoneDragStart()
        t.zoneDragBy(-20f)
        t.zoneDragEnd(scope, velocity = 0f, flingThreshold = 1000f, reduceMotion = true)
        assertEquals(0f, t.reveal)
    }

    /**
     * 0.6.14 OPPO A3x:手快的短甩拉不出 Tab。按 2.0 的屏幕密度、Tab 高 212px 算:
     * 一下甩 50px(不到四成)、120 毫秒,约 400px/s = 200dp/s,要算「甩」出来;以前的 600dp/s 门槛会弹回去。
     */
    @Test fun quickShortFlickOpens() {
        val density = 2f
        val t = ChatTabs().apply { barHeight = 212f }
        val threshold = ChatTabs.ZONE_FLING_DP_PER_S * density
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(-50f)
        assertTrue(t.reveal < 0.4f)
        t.zoneDragEnd(scope, velocity = -50f / 0.12f, flingThreshold = threshold, reduceMotion = true)
        assertEquals(1f, t.reveal)
        // 同样的短甩往下:收回
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(50f)
        t.zoneDragEnd(scope, velocity = 50f / 0.12f, flingThreshold = threshold, reduceMotion = true)
        assertEquals(0f, t.reveal)
        // 真机复现用的 adb 快滑(340px、250 毫秒)出来
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(-324f)
        t.zoneDragEnd(scope, velocity = -340f / 0.25f, flingThreshold = threshold, reduceMotion = true)
        assertEquals(1f, t.reveal)
    }

    /** 门槛不能低到慢慢拉、手指抬起时的抖动也算甩:至少是安卓最小甩动速度(50dp/s)的两倍。 */
    @Test fun flingThresholdStaysAboveJitter() {
        assertTrue(ChatTabs.ZONE_FLING_DP_PER_S >= 100f)
        assertTrue(ChatTabs.ZONE_FLING_DP_PER_S < 300f)
    }

    @Test fun zoneWorksAgainAfterCollapseSettles() {
        val t = tabs()
        t.prepareCollapse()
        t.collapse(scope, reduceMotion = true)
        assertTrue(t.zoneDragStart())
    }

    @Test fun pullingPastTheEndRevealsTabs() = runBlocking {
        val t = tabs()
        val c = t.connection(scope, reduceMotion = { true }) { true }
        // 列表已经到底:剩下的上拉(负)全给 Tab
        c.onPreScroll(Offset(0f, -120f), user)
        c.onPostScroll(Offset.Zero, Offset(0f, -120f), user)
        assertTrue(t.reveal > 0.4f)
        c.onPreFling(Velocity.Zero)
        assertEquals(1f, t.reveal)
    }

    @Test fun pullingPastTheTopHidesTabs() {
        val t = tabs()
        t.show(scope, reduceMotion = true)
        val c = t.connection(scope, reduceMotion = { true }) { false }
        // 到顶后还往下拉:列表没吃掉的下拉(正)收回 Tab;enabled(是否在底部)为 false 也收
        c.onPostScroll(Offset.Zero, Offset(0f, 40f), user)
        assertEquals(0f, t.reveal)
    }

    @Test fun scrollingInTheMiddleLeavesTabsAlone() {
        val t = tabs()
        t.show(scope, reduceMotion = true)
        val c = t.connection(scope, reduceMotion = { true }) { false }
        // 中间段:列表把位移全吃掉,没有剩余
        c.onPreScroll(Offset(0f, 30f), user)
        c.onPostScroll(Offset(0f, 30f), Offset.Zero, user)
        c.onPreScroll(Offset(0f, -30f), user)
        c.onPostScroll(Offset(0f, -30f), Offset.Zero, user)
        assertEquals(1f, t.reveal)
        // 不在底部时的上拉剩余也不拉 Tab
        val hidden = tabs()
        val c2 = hidden.connection(scope, reduceMotion = { true }) { false }
        c2.onPostScroll(Offset.Zero, Offset(0f, -80f), user)
        assertEquals(0f, hidden.reveal)
    }

    // ---- 0.6.14.1:拉起之后下一个操作不是点底栏就收回 ----

    private val page = 2000f
    private val slop = 8f

    private fun shown() = tabs().apply { show(scope, reduceMotion = true) }

    @Test fun tapOutsideTheBarHides() {
        val t = shown()
        val k = TabsDismissTracker()
        var hidden = 0
        t.onHidden = { hidden++ }
        // 点消息里的卡片/按钮/链接、点输入框或发送:按下不动,抬起时收回(按下那一刻不动,免得按钮从手指底下挪走)
        k.down(t, 1, 600f, page)
        assertTrue(t.visible)
        assertTrue(k.up(t, 1))
        t.dismiss(scope, reduceMotion = true)
        assertEquals(0f, t.reveal)
        assertEquals(1, hidden)
    }

    @Test fun scrollingOrSwipingAnyDirectionHides() {
        // 看消息往上滑、往下滑,横滑开左右侧栏:移过触摸阈值就收回,只收一次
        for (d in listOf(-40f, 40f)) {
            val t = shown()
            val k = TabsDismissTracker()
            k.down(t, 7, 900f, page)
            assertFalse(k.move(t, 7, slop / 2, slop))
            assertTrue(k.move(t, 7, kotlin.math.abs(d), slop))
            t.dismiss(scope, reduceMotion = true)
            assertEquals(0f, t.reveal)
            assertFalse(k.move(t, 7, 200f, slop))
            assertFalse(k.up(t, 7))
        }
    }

    @Test fun longPressOnAMessageHides() {
        val t = shown()
        val k = TabsDismissTracker()
        k.down(t, 2, 500f, page)
        // 长按:不动、过了很久才抬起,同样算下一个操作
        assertFalse(k.move(t, 2, 1f, slop))
        assertTrue(k.up(t, 2))
    }

    @Test fun pressingTheBarItselfKeepsIt() {
        val t = shown()
        val k = TabsDismissTracker()
        // 底栏高 100,贴着页面底边:按在 1950 是底栏上(点 Tab 走 BizTab 自己的收回/进页面)
        assertTrue(t.hitsBar(1950f, page))
        k.down(t, 3, 1950f, page)
        assertFalse(k.move(t, 3, 50f, slop))
        assertFalse(k.up(t, 3))
        assertEquals(1f, t.reveal)
        // 底栏上沿往上一点就不是底栏了
        assertFalse(t.hitsBar(1899f, page))
    }

    @Test fun thePullThatRevealsDoesNotHide() {
        val t = tabs()
        val k = TabsDismissTracker()
        // 按下时 Tab 还藏着:这一下就是拉起的那一下,整段不管
        k.down(t, 4, 1950f, page)
        assertTrue(t.zoneDragStart())
        t.zoneDragBy(-60f)
        assertFalse(k.move(t, 4, 60f, slop))
        t.zoneDragEnd(scope, velocity = -2000f, flingThreshold = 250f, reduceMotion = true)
        assertFalse(k.up(t, 4))
        assertEquals(1f, t.reveal)
        // 拉起之后再碰一下别处:收回
        k.down(t, 5, 400f, page)
        assertTrue(k.up(t, 5))
    }

    @Test fun zoneDragDownOnShownTabsIsLeftToTheZone() {
        val t = shown()
        val k = TabsDismissTracker()
        // 在输入框上方(不在底栏上)按下,往上拖被输入框区域接手:由 zoneDragEnd 决定,不另收
        k.down(t, 6, 1800f, page)
        assertTrue(t.zoneDragStart())
        assertFalse(t.dismissable)
        assertFalse(k.move(t, 6, 40f, slop))
        t.zoneDragBy(-10f)
        t.zoneDragEnd(scope, velocity = -2000f, flingThreshold = 250f, reduceMotion = true)
        assertFalse(k.up(t, 6))
        assertEquals(1f, t.reveal)
    }

    @Test fun neverInterruptsRevealOrCollapse() {
        // 拉起动画还在放(调度器不跑,动画一直挂着):不打断
        val idle = CoroutineScope(java.util.concurrent.Executor { }.asCoroutineDispatcher())
        val t = tabs()
        t.show(idle)
        t.zoneDragStart(); t.zoneDragBy(-50f); t.zoneDragEnd(idle, velocity = -2000f, flingThreshold = 250f)
        assertTrue(t.visible)
        assertFalse(t.dismissable)
        t.dismiss(scope, reduceMotion = true)
        assertTrue(t.reveal > 0f)
        // 收起动效(点「晃儿」吸收)放着时也不打断
        val c = tabs()
        c.prepareCollapse()
        c.collapse(idle, reduceMotion = false)
        assertTrue(c.visible)
        assertFalse(c.dismissable)
    }

    @Test fun dragFromFullyShownDoesNotSnapBackOpen() = runBlocking {
        // 对话页 Tab 完全出来时滑对话流:按下就算下一个操作、已经在收;松手不能按位置又补全回来
        val t = shown()
        val c = t.connection(scope, reduceMotion = { true }) { true }
        c.onPreScroll(Offset(0f, -30f), user)
        t.dismiss(scope, reduceMotion = true)
        c.onPostScroll(Offset.Zero, Offset(0f, -30f), user)
        c.onPreFling(Velocity.Zero)
        assertEquals(0f, t.reveal)
    }

    @Test fun dismissBeforeFirstScrollIsNotUndoneByPullAtTheEnd() = runBlocking {
        // 收回动画挂着(调度器不跑)时第一次嵌套滚动才到、又在底部上拉:不把收回打断、不拉回来
        val idle = CoroutineScope(java.util.concurrent.Executor { }.asCoroutineDispatcher())
        val t = shown()
        t.dismiss(idle)
        val before = t.reveal
        val c = t.connection(idle, reduceMotion = { false }) { true }
        c.onPreScroll(Offset(0f, -30f), user)
        c.onPostScroll(Offset.Zero, Offset(0f, -30f), user)
        assertEquals(before, t.reveal)
    }

    /** 首页推荐卡片列表:滚到底之前只滚列表;到底再上拉拉出;往回滚到顶(拖或甩)收回。 */
    @Test fun recommendListRevealsAtBottomAndHidesAtTop() = runBlocking {
        val t = tabs()
        val c = t.connection(scope, reduceMotion = { true }, hideOnFlingToTop = true) { true }
        // 还没到底:列表吃掉全部位移
        c.onPreScroll(Offset(0f, -60f), user)
        c.onPostScroll(Offset(0f, -60f), Offset.Zero, user)
        assertEquals(0f, t.reveal)
        // 到底后继续上拉
        c.onPreScroll(Offset(0f, -200f), user)
        c.onPostScroll(Offset.Zero, Offset(0f, -200f), user)
        c.onPreFling(Velocity.Zero)
        assertEquals(1f, t.reveal)
        // 往回甩,列表滚到顶还剩速度:收回
        c.onPostFling(Velocity(0f, 900f), Velocity(0f, 300f))
        assertEquals(0f, t.reveal)
        // 对话流那份不因甩到顶收回(那边只认到顶后的拖动)
        val chat = tabs().apply { show(scope, reduceMotion = true) }
        chat.connection(scope, reduceMotion = { true }) { true }.onPostFling(Velocity.Zero, Velocity(0f, 300f))
        assertEquals(1f, chat.reveal)
    }
}
