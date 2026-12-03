package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** 同时比价时用户能看到每块屏:标题、小窗跟哪块、显示哪一帧。 */
class ComparisonStripCopyTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun titleSaysHowManyAppsAreComparedAtOnce() {
        assertEquals("正在 2 个 App 同时比价", ComparisonStripCopy.title(2))
        assertEquals("正在 3 个 App 同时比价", ComparisonStripCopy.title(3))
        assertNull(ComparisonStripCopy.title(1))
        assertNull(ComparisonStripCopy.title(0))
    }

    /** 默认跟本任务自己的屏(第一块);点过哪块跟哪块;那块屏没了回到第一块;不在比价时不管。 */
    @Test fun focusDefaultsToTheOwnScreenAndFollowsThePick() {
        assertEquals(100, ComparisonStripCopy.focused(listOf(100, 101), null))
        assertEquals(101, ComparisonStripCopy.focused(listOf(100, 101), 101))
        assertEquals(100, ComparisonStripCopy.focused(listOf(100, 101), 99))
        assertNull(ComparisonStripCopy.focused(listOf(100), 100))
        assertNull(ComparisonStripCopy.focused(emptyList(), null))
    }

    /** 跟着本任务的屏或没在比价时用本任务的画面;跟着额外屏时用那块屏的画面(没画面就是没画面,不拿本任务的冒充)。 */
    @Test fun pickShowsTheFocusedScreensFrame() {
        val frames = mapOf(101 to "pdd")
        assertEquals("own", ComparisonStripCopy.pick("own", null, null) { frames[it] })
        assertEquals("own", ComparisonStripCopy.pick("own", 100, 100) { frames[it] })
        assertEquals("pdd", ComparisonStripCopy.pick("own", 101, 100) { frames[it] })
        assertNull(ComparisonStripCopy.pick("own", 102, 100) { frames[it] })
    }
}
