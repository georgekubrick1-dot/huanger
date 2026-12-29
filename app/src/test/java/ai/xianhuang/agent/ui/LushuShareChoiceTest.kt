package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A8:路书分享预览改成决策卡,两个选项的顺序和去向与原来两个按钮一样。 */
class LushuShareChoiceTest {
    @Test fun shareFirstSkipSecond() {
        val options = LushuShareChoice.options("分享路书", "不分享")
        assertEquals(listOf("分享路书", "不分享"), options)
        assertEquals(true, LushuShareChoice.share(options, "分享路书"))
        assertEquals(false, LushuShareChoice.share(options, " 不分享 "))
        assertNull(LushuShareChoice.share(options, "别的"))
    }
}
