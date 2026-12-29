package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.PipPhysics.Dock
import ai.xianhuang.agent.ui.PipPhysics.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 RC0 荣耀 X60 GT:小窗停在右下,盖住了决策卡右侧的题干和「稍后」按钮。 */
class PipClearOfCardsTest {
    @Test fun needsYouLiftsTheLowerPipToTheTopOfTheSameSide() {
        assertEquals(Dock(Side.End, 0f), PipPhysics.clearOfCards(needsYou = true, expanded = false, corner = Dock.Default))
        assertEquals(Dock(Side.Start, 0f), PipPhysics.clearOfCards(true, false, Dock(Side.Start, 0.7f)))
        // 已在上半屏、放大着、或没在等你:不动
        assertNull(PipPhysics.clearOfCards(true, false, Dock(Side.End, 0.2f)))
        assertNull(PipPhysics.clearOfCards(true, true, Dock.Default))
        assertNull(PipPhysics.clearOfCards(false, false, Dock.Default))
    }

    @Test fun answeredCardPutsItBackUnlessTheUserMovedIt() {
        val up = Dock(Side.End, 0f)
        assertEquals(Dock.Default, PipPhysics.backFromCards(needsYou = false, corner = up, lifted = up, from = Dock.Default))
        // 还在等你:不动
        assertNull(PipPhysics.backFromCards(true, up, up, Dock.Default))
        // 用户自己拖到了别处:不拉回去
        assertNull(PipPhysics.backFromCards(false, Dock(Side.Start, 0.4f), up, Dock.Default))
        // 没挪过:不动
        assertNull(PipPhysics.backFromCards(false, Dock.Default, null, null))
    }

    @Test fun liftedPipSitsAboveTheCardArea() {
        // 1200×2664 的屏、标题栏 420、输入栏 260:挪上去后小窗底边在屏幕中线以上,卡片区(下半屏)让出来
        val b = PipPhysics.Bounds(1200f, 2664f, 300f, 660f, margin = 36f, top = 420f, bottom = 260f)
        val (_, y) = b.position(PipPhysics.clearOfCards(true, false, Dock.Default)!!)
        assertTrue("pip bottom ${y + 660f}", y + 660f < 2664f / 2)
    }
}
