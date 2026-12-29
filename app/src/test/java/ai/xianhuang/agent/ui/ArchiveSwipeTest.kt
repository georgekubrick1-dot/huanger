package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 历史记录里左滑归档的判法:右滑交给抽屉收起、滑够约 40% 才归档、快甩至少过 25%、越线振一次。 */
class ArchiveSwipeTest {
    @Test fun rightSwipeIsLeftToTheDrawer() {
        // LTR:往左是归档,往右是收起抽屉,这一行不接
        assertTrue(ArchiveSwipe.claims(-12f, rtl = false))
        assertFalse(ArchiveSwipe.claims(12f, rtl = false))
        // RTL 反过来
        assertTrue(ArchiveSwipe.claims(12f, rtl = true))
        assertFalse(ArchiveSwipe.claims(-12f, rtl = true))
    }

    @Test fun aSmallSwipeSpringsBack() {
        assertFalse(ArchiveSwipe.archives(0.1f, 0f))
        assertFalse(ArchiveSwipe.archives(0.39f, 0f))
        assertTrue(ArchiveSwipe.archives(0.4f, 0f))
        assertTrue(ArchiveSwipe.archives(0.8f, 0f))
    }

    @Test fun aFastFlingNeedsAQuarter() {
        // 轻轻一带(甩得快但只滑了一点):不归档
        assertFalse(ArchiveSwipe.archives(0.1f, 5f))
        assertFalse(ArchiveSwipe.archives(0.24f, 5f))
        assertTrue(ArchiveSwipe.archives(0.25f, ArchiveSwipe.FLING_PER_SEC))
        // 过了 25% 但慢慢松手:弹回
        assertFalse(ArchiveSwipe.archives(0.3f, 0.5f))
        // 往回甩:不归档
        assertFalse(ArchiveSwipe.archives(0.3f, -5f))
    }

    @Test fun hapticOnlyWhenCrossingTheLine() {
        assertTrue(ArchiveSwipe.crossed(0.39f, 0.41f))
        assertFalse(ArchiveSwipe.crossed(0.41f, 0.6f))
        assertFalse(ArchiveSwipe.crossed(0.6f, 0.3f))
        assertFalse(ArchiveSwipe.crossed(0.1f, 0.3f))
    }

    @Test fun fractionIsClampedAndSafeBeforeMeasure() {
        assertEquals(0f, ArchiveSwipe.fraction(50f, 0f))
        assertEquals(0.5f, ArchiveSwipe.fraction(50f, 100f))
        assertEquals(1f, ArchiveSwipe.fraction(150f, 100f))
        assertEquals(0f, ArchiveSwipe.fraction(-5f, 100f))
        assertEquals(10f, ArchiveSwipe.towardStart(-10f, rtl = false))
        assertEquals(10f, ArchiveSwipe.towardStart(10f, rtl = true))
    }
}
