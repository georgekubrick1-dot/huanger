package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A8:路书分享预览改成决策卡,两个选项的顺序和去向与原来两个按钮一样。 */
class RouteShareChoiceTest {
    @Test fun shareFirstSkipSecond() {
        val options = RouteShareChoice.options("分享路书", "不分享")
        assertEquals(listOf("分享路书", "不分享"), options)
        assertEquals(true, RouteShareChoice.share(options, "分享路书"))
        assertEquals(false, RouteShareChoice.share(options, " 不分享 "))
        assertNull(RouteShareChoice.share(options, "别的"))
    }
}
