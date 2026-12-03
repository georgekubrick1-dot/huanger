package ai.xianhuang.agent.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.16 基线:运行过程页右下角的回顶/回底按钮压住了第 1–2 步右边的「生效」。列表底部要让出按钮的高度。 */
class TimelineJumpLayoutTest {
    @Test fun listBottomPaddingClearsBothJumpButtons() {
        for (nav in listOf(0.dp, 24.dp, 48.dp)) {
            val buttonsTop = nav + TimelineJumpLayout.Bottom + TimelineJumpLayout.StackHeight
            val padding = TimelineJumpLayout.listBottomPadding(nav)
            // 滚到底时最后一项的底边在按钮顶边之上
            assertTrue("nav=$nav padding=$padding buttonsTop=$buttonsTop", padding > buttonsTop)
            assertEquals(TimelineJumpLayout.Clearance, padding - buttonsTop)
        }
    }

    @Test fun stackHeightIsTwoButtonsAndTheGap() {
        assertEquals(88.dp, TimelineJumpLayout.StackHeight)
    }
}
