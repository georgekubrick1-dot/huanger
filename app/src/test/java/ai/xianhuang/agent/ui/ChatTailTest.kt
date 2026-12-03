package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对话流离最新消息多远、来了新内容要不要跟到底:视口底边 1000,底部留白 100,1 屏按 800 算。 */
class ChatTailTest {
    @Test fun emptyListIsAtTheTail() {
        assertEquals(0, tailDistancePx(totalItems = 0, lastIndex = null, lastBottom = 0, viewportEnd = 1000, afterPadding = 100))
    }

    @Test fun lastItemVisibleGivesTheRemainingDistance() {
        // 最后一项底边在 1500,加上留白比视口底边多出 600
        assertEquals(600, tailDistancePx(10, lastIndex = 9, lastBottom = 1500, viewportEnd = 1000, afterPadding = 100))
        // 已经到底:不会是负数
        assertEquals(0, tailDistancePx(10, lastIndex = 9, lastBottom = 850, viewportEnd = 1000, afterPadding = 100))
    }

    @Test fun lastItemOffScreenIsUnknown() {
        assertNull(tailDistancePx(10, lastIndex = 7, lastBottom = 1200, viewportEnd = 1000, afterPadding = 100))
        assertNull(tailDistancePx(10, lastIndex = null, lastBottom = 0, viewportEnd = 1000, afterPadding = 100))
    }

    @Test fun reachingBottomAlwaysResumesFollowing() {
        // 手动拉到底、甩到底、点回到底部滚到底:都重新跟随
        assertTrue(nextFollowing(following = false, userScrolling = true, atBottom = true))
        assertTrue(nextFollowing(following = false, userScrolling = false, atBottom = true))
    }

    @Test fun userDraggingAwayFromBottomStopsFollowing() {
        assertFalse(nextFollowing(following = true, userScrolling = true, atBottom = false))
    }

    @Test fun contentGrowingWithoutUserScrollKeepsState() {
        // 新内容把底部推下去了(还没来得及贴底):跟随的继续跟随,看历史的继续看
        assertTrue(nextFollowing(following = true, userScrolling = false, atBottom = false))
        assertFalse(nextFollowing(following = false, userScrolling = false, atBottom = false))
    }

    @Test fun followsWithinOneScreenOnly() {
        assertTrue(shouldAutoFollow(0, 800))
        assertTrue(shouldAutoFollow(800, 800))
        assertFalse(shouldAutoFollow(801, 800))
        // 算不出距离:当作超过 1 屏
        assertFalse(shouldAutoFollow(null, 800))
        // 视口还没量出来时只有正好在底部才跟
        assertTrue(shouldAutoFollow(0, -5))
        assertFalse(shouldAutoFollow(1, 0))
    }

    @Test fun hiddenTailUsesMeasuredSizes() {
        val sizes = mapOf(8 to 60, 9 to 9000)
        // 末尾两项出了屏,高度都量过:1900 + 60 + 9000 + 100 - 2000 = 9060
        org.junit.Assert.assertEquals(9060, tailDistanceKnownPx(10, 7, 1900, 2000, 100) { sizes[it] })
        // 有一项没量过就算不出
        org.junit.Assert.assertNull(tailDistanceKnownPx(10, 6, 1900, 2000, 100) { sizes[it] })
        // 最后一项可见时就是精确值
        org.junit.Assert.assertEquals(0, tailDistanceKnownPx(10, 9, 1900, 2000, 100) { null })
    }

    @Test fun conversationPageIsBottomAlignedButHomeEmptyStateIsNot() {
        // 0.6.16.2:对话页不满一屏时贴底,新对话第一条从输入栏上面升起;首页空态(问候、示例)照旧从上往下
        assertTrue(chatBottomAligned(homeComposer = false))
        assertFalse(chatBottomAligned(homeComposer = true))
    }
}
