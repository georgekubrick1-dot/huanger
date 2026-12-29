package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** B4:多屏小窗黑屏时的说明和「拉到主屏」按钮(和单屏同一套 PipCopy 文案、同一个 PipWindow)。 */
class ComparisonGrabUiTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun blackScreenShowsWhichAppBlocksScreenshots() {
        val note = ComparisonLayout.frameNote(hasFrame = true, secureApp = "京东", onMain = false)!!
        assertTrue(note, note.contains("京东：拉回主屏帮闲晃操作一下"))
        // 和单屏同一句
        assertEquals(PipCopy.secureHint("京东"), note)
        // 黑帧还没送来(画面为空)也照样写是谁禁的,不写「暂无画面」
        assertEquals(note, ComparisonLayout.frameNote(hasFrame = false, secureApp = "京东", onMain = false))
    }

    @Test fun grabbedAppSaysItIsOnMainScreen() {
        val note = ComparisonLayout.frameNote(hasFrame = true, secureApp = null, onMain = true)!!
        assertTrue(note, note.contains("主屏"))
    }

    @Test fun normalScreenHasNoNoteButCanStillGrab() {
        assertNull(ComparisonLayout.frameNote(hasFrame = true, secureApp = null, onMain = false))
        assertEquals("暂无画面", ComparisonLayout.frameNote(hasFrame = false, secureApp = null, onMain = false))
        // XIAN-451:普通画面(不黑屏)也给「拉到主屏」
        assertTrue(ComparisonLayout.grabbable(secureApp = null, anyOnMain = false))
        assertTrue(ComparisonLayout.grabbable(secureApp = "", anyOnMain = false))
    }

    @Test fun everyScreenGrabbableButOnlyOneAtATime() {
        assertTrue(ComparisonLayout.grabbable(secureApp = "京东", anyOnMain = false))
        // 已经有一块屏的 App 在主屏上:黑屏的、普通的都不给按钮
        assertFalse(ComparisonLayout.grabbable(secureApp = "淘宝", anyOnMain = true))
        assertFalse(ComparisonLayout.grabbable(secureApp = null, anyOnMain = true))
    }
}
