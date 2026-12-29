package ai.xianhuang.agent.cap.phone.a11y

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapLandingTest {
    private var t = 0L

    /** [opensAt] 新窗口什么时候出来(null 不出来);[focusAt] 框什么时候拿到焦点;[astrayBefore] 换窗口之前焦点是不是在别处;[idle] 点的那一处没拿着焦点、也没弹键盘。 */
    private fun land(opensAt: Long?, focusAt: Long?, astrayBefore: Boolean, idle: Boolean = false): TapLanding.Landed<String?> = runBlocking {
        t = 0
        var followed = false
        TapLanding.settle(
            limitMs = 1500, pollMs = 150, now = { t }, sleep = { t += it },
            follow = { (opensAt != null && t >= opensAt && !followed).also { if (it) followed = true } },
            focused = { if (focusAt != null && t >= focusAt) "框" else null },
            none = { it == null },
            astray = { own, field ->
                val moved = opensAt != null && t >= opensAt
                TapLanding.astray(anchorWindow = 1, focusedWindow = if (moved) 2 else 1, own, none = field == null) { astrayBefore }
            },
            idle = { idle && (focusAt == null || t < focusAt) },
        )
    }

    /** 荣耀转转结果页:点下去新页已经开了(窗口 248084 → 248085),旧控件比对必然不同,照样认新页里的框。 */
    @Test fun theAppsOwnSearchPageIsAccepted() {
        val r = land(opensAt = 0, focusAt = 0, astrayBefore = false)
        assertEquals("框", r.field); assertFalse(r.astray); assertEquals("不多等", 0, t)
    }

    @Test fun aSearchPageThatOpensOrTakesFocusLateIsWaitedFor() {
        assertFalse(land(opensAt = 0, focusAt = 600, astrayBefore = false).astray)
        assertEquals(600, t)
        assertFalse("点完那一刻焦点还在旧页的列表上", land(opensAt = 450, focusAt = 900, astrayBefore = true).astray)
        assertEquals(900, t)
    }

    /** 荣耀转转首页(int2-honor-a 的 zz-1 第 4 步):点完那一刻新页还没开、点的那一处没拿着焦点,马上发字就停在 dispatch_target_changed;豆瓣同样。 */
    @Test fun nothingHoldingFocusYetIsWaitedFor() {
        val r = land(opensAt = 450, focusAt = 600, astrayBefore = false, idle = true)
        assertEquals("框", r.field); assertFalse(r.astray); assertEquals(600, t)
        assertFalse("一直没有:照旧交给后面的办法", land(opensAt = null, focusAt = null, astrayBefore = false, idle = true).astray)
        assertTrue(t in 1500..1650)
    }

    /** 荣耀豆瓣:第一眼还是旧页,看到一半新页开了、内容还读不到,像是「没什么可等的」:下结论前再认一次窗口,认了就重看。 */
    @Test fun aPageThatOpensWhileLookingIsLookedAtAgain() = runBlocking {
        t = 0
        var looks = 0
        val r = TapLanding.settle(
            limitMs = 1500, pollMs = 150, now = { t }, sleep = { t += it }, follow = { ++looks == 2 },
            focused = { if (t >= 300) "框" else null }, none = { it == null }, astray = { _, _ -> false }, idle = { false },
        )
        assertEquals("框", r.field); assertFalse(r.astray); assertEquals(300, t)
    }

    /** 焦点真在别的框上(同一个窗口里的隐藏编辑框),或新页没有框接住焦点:照旧不打。 */
    @Test fun focusElsewhereStillStops() {
        assertTrue(land(opensAt = null, focusAt = 0, astrayBefore = true).astray)
        assertTrue(land(opensAt = 0, focusAt = null, astrayBefore = false).astray)
        assertTrue(t in 1500..1650)
    }

    /**
     * 点完 App 冒出自己的小浮窗(也是新窗口、也认了),焦点却一直在原来窗口的另一个框上:不能因为认了新窗口就当落好了。
     * 荣耀真机上 PointEditorFocusTest 抓到过,字写进了旁边那个框。
     */
    @Test fun aPopupThatTakesNoFocusDoesNotExcuseTheOldFocus() {
        assertTrue(TapLanding.astray(anchorWindow = 1, focusedWindow = 1, own = true, none = false) { true })
        assertFalse("焦点就在点的那一处", TapLanding.astray(anchorWindow = 1, focusedWindow = 1, own = true, none = false) { false })
        assertTrue("焦点到了别的窗口,又不是认下的自己的新页", TapLanding.astray(anchorWindow = 1, focusedWindow = 2, own = false, none = false) { false })
    }

    /** 没换窗口、焦点没偏(自绘输入框认不出框、但它自己拿着焦点的也在内):看一眼就回,不拖慢。 */
    @Test fun anOrdinaryTapDoesNotWait() {
        assertFalse(land(opensAt = null, focusAt = null, astrayBefore = false).astray)
        assertEquals(0, t)
    }
}
