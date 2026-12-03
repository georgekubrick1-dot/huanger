package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.capsule.CapsuleVoice.Box
import ai.xianhuang.agent.capsule.CapsuleVoice.Drop
import ai.xianhuang.agent.voice.HoldToTalk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 悬浮胶囊按住说话旁边那排按钮:往哪边排、怎么避开屏幕边,手指落在哪算哪个落点。 */
class CapsuleVoiceTargetsTest {
    // 1080×2400 的屏幕;安全区左右各留 36,上 120(状态栏)下 2300(手势条)
    private val safe = Box(36f, 120f, 1044f, 2300f)
    private val size = 192f
    private val gap = 36f
    private val offset = 42f

    private fun ball(side: DockSide, top: Float = 1000f, w: Float = 120f) =
        if (side == DockSide.Left) Box(36f, top, 36f + w, top + 120f) else Box(1044f - w, top, 1044f, top + 120f)

    private fun targets(side: DockSide, b: Box = ball(side)) = CapsuleVoice.targets(b, side, safe, size, gap, offset)

    @Test fun onTheLeftTheRowOpensRightwardsWithSendNearestTheBall() {
        val b = ball(DockSide.Left)
        val t = targets(DockSide.Left, b)
        assertEquals(b.right + offset, t.send.left, 0.01f)
        assertTrue(t.send.right < t.edit.left && t.edit.right < t.cancel.left)
        // 和胶囊同一高度,整排在屏幕里
        assertEquals(b.centerY, t.send.centerY, 0.01f)
        assertTrue(t.cancel.right <= safe.right)
    }

    @Test fun onTheRightTheRowOpensLeftwardsWithSendNearestTheBall() {
        val b = ball(DockSide.Right)
        val t = targets(DockSide.Right, b)
        assertEquals(b.left - offset, t.send.right, 0.01f)
        assertTrue(t.cancel.right < t.edit.left && t.edit.right < t.send.left)
        assertTrue(t.cancel.left >= safe.left)
    }

    @Test fun nearTheTopOrBottomTheRowStaysInsideTheSafeArea() {
        for (side in DockSide.entries) {
            val top = targets(side, ball(side, top = 60f))
            assertEquals(safe.top, top.send.top, 0.01f)
            val bottom = targets(side, ball(side, top = 2330f))
            assertEquals(safe.bottom, bottom.send.bottom, 0.01f)
        }
    }

    @Test fun aWideBallPushesTheRowAboveOrBelowInsteadOfCoveringIt() {
        // 胶囊上闪着一句,宽到旁边排不下三个按钮:挪到胶囊上面
        val wide = ball(DockSide.Right, top = 1000f, w = 700f)
        val t = targets(DockSide.Right, wide)
        assertEquals(wide.top - offset, t.send.bottom, 0.01f)
        assertTrue(t.all.none { (_, b) -> b.bottom > wide.top })
        // 贴着顶又很宽:挪到下面
        val wideTop = ball(DockSide.Left, top = 120f, w = 700f)
        val below = targets(DockSide.Left, wideTop)
        assertEquals(wideTop.bottom + offset, below.send.top, 0.01f)
    }

    @Test fun releasingOnAButtonPicksThatButtonOnBothSides() {
        for (side in DockSide.entries) {
            val b = ball(side)
            val t = targets(side, b)
            for ((drop, box) in t.all) {
                assertEquals("$side $drop", drop, CapsuleVoice.drop(b.centerY, box.centerY, 200f, box.centerX, t))
                // 按钮边上一点点(手指比按钮粗)也算
                assertEquals("$side $drop edge", drop, CapsuleVoice.drop(b.centerY, box.top - gap / 2 + 1f, 200f, box.centerX, t))
            }
        }
    }

    @Test fun releasingOutsideTheButtonsKeepsTheOldBehaviour() {
        for (side in DockSide.entries) {
            val b = ball(side)
            val t = targets(side, b)
            // 原地松开:发送(和以前一样)
            assertEquals(Drop.Send, CapsuleVoice.drop(b.centerY, b.centerY, 200f, b.centerX, t))
            assertNull(t.hit(b.centerX, b.centerY))
            // 不在按钮上、往上滑过取消距离:照旧取消;往下:照旧发送
            assertEquals(Drop.Cancel, CapsuleVoice.drop(b.centerY, b.centerY - 400f, 200f, b.centerX, t))
            assertEquals(Drop.Send, CapsuleVoice.drop(b.centerY, b.centerY + 400f, 200f, b.centerX, t))
        }
        // 没有按钮(读屏、还没量到):只看上滑
        assertEquals(Drop.Send, CapsuleVoice.drop(1000f, 1000f, 80f, 500f, null))
        assertEquals(Drop.Cancel, CapsuleVoice.drop(1000f, 900f, 80f, 500f, null))
    }

    @Test fun overlappingSlopPicksTheNearestButton() {
        val t = targets(DockSide.Left)
        // 发送和输入框之间正中偏输入框一点
        val x = (t.send.right + t.edit.left) / 2 + 2f
        assertEquals(Drop.Edit, t.hit(x, t.send.centerY))
    }

    @Test fun dropsMapToTheChatBarDestinations() {
        assertEquals(HoldToTalk.Destination.Send, CapsuleVoice.destination(Drop.Send))
        assertEquals(HoldToTalk.Destination.Edit, CapsuleVoice.destination(Drop.Edit))
        assertEquals(HoldToTalk.Destination.Cancel, CapsuleVoice.destination(Drop.Cancel))
    }

    @Test fun editGoesIntoTheRunConversationThenTheCardConversation() {
        assertEquals("run", CapsuleVoice.editTarget("run", "card"))
        assertEquals("card", CapsuleVoice.editTarget(null, "card"))
        assertNull(CapsuleVoice.editTarget(null, null))
    }
}
