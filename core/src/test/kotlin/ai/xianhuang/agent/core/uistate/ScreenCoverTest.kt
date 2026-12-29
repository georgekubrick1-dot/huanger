package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCoverTest {
    private val own = "xianhuang.mobile.dev"

    /** vivo(720×1612)实测的窗口列表:两颗悬浮球都是无障碍浮层、没有标题,一颗是正式包的,一颗是本包的。 */
    private val vivo = listOf(
        ScreenCover.Win(true, 600, 489, 712, 601, "xianhuang.mobile", null),
        ScreenCover.Win(true, 8, 687, 120, 799, own, null),
        ScreenCover.Win(false, 0, 0, 720, 56, "com.android.systemui", null),
        ScreenCover.Win(false, 0, 0, 720, 1612, "com.bbk.launcher2", "系统桌面"),
    )

    @Test fun `only other apps' overlays count`() {
        val covers = ScreenCover.covers(vivo, own, 720, 1612)
        assertEquals(1, covers.size)
        assertEquals("xianhuang.mobile", covers[0].owner)
        assertEquals(listOf(833, 303, 988, 372), covers[0].let { listOf(it.left, it.top, it.right, it.bottom) })
    }

    @Test fun `a press on the ball is reported, a press beside it is not`() {
        val covers = ScreenCover.covers(vivo, own, 720, 1612)
        assertEquals("xianhuang.mobile", ScreenCover.at(covers, 910, 340)?.owner)
        assertNull(ScreenCover.at(covers, 500, 340))
        // 本包那颗球的位置:不算(注入期间它不接触摸)
        assertNull(ScreenCover.at(covers, 80, 460))
    }

    @Test fun `an overlay whose owner cannot be read still counts`() {
        val covers = ScreenCover.covers(listOf(ScreenCover.Win(true, 100, 100, 200, 200, null, null)), own, 1000, 1000)
        assertEquals(1, covers.size)
        assertNull(covers[0].owner)
        assertTrue(ScreenCover.describe(covers[0], null).startsWith("another app's floating window:"))
    }

    @Test fun `collapsed and screen-sized overlays are left out`() {
        val wins = listOf(
            ScreenCover.Win(true, 540, 0, 540, 0, "xianhuang.mobile", null),      // 13r:收起着的窗口,没有大小
            ScreenCover.Win(true, 0, 0, 1080, 2460, "com.example.dim", null),     // 整屏遮罩
        )
        assertTrue(ScreenCover.covers(wins, own, 1080, 2460).isEmpty())
    }

    @Test fun `the smallest overlay wins when several overlap`() {
        val covers = listOf(ScreenCover.Cover(0, 0, 400, 400, "a"), ScreenCover.Cover(100, 100, 200, 200, "b"))
        assertEquals("b", ScreenCover.at(covers, 150, 150)?.owner)
    }

    @Test fun `the wording names the owner and what is underneath`() {
        val c = ScreenCover.Cover(833, 303, 988, 372, "xianhuang.mobile")
        assertEquals(
            "another app's floating window (xianhuang.mobile), covering 「计算器」: the press lands on the floating window, not on what is under it",
            ScreenCover.describe(c, "「计算器」"),
        )
    }

    @Test fun `no screen size gives nothing`() {
        assertTrue(ScreenCover.covers(vivo, own, 0, 0).isEmpty())
    }
}
