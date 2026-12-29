package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseSheetLayoutTest {
    @Test fun portraitKeepsTheOldNotesHeight() {
        assertEquals(ReleaseSheetLayout.NOTES_MAX_DP, ReleaseSheetLayout.notesMaxHeightDp(800))
    }

    @Test fun landscapeLeavesRoomForTheButtons() {
        // 0.7.2.1 魅族 21 横屏(约 411dp 高):说明 300dp 把「立即更新」「稍后」挤出了屏幕
        for (h in listOf(320, 360, 411, 480)) {
            val notes = ReleaseSheetLayout.notesMaxHeightDp(h)
            assertTrue("h=$h notes=$notes", notes + ReleaseSheetLayout.CHROME_DP <= maxOf(h, ReleaseSheetLayout.NOTES_MIN_DP + ReleaseSheetLayout.CHROME_DP))
            assertTrue(notes >= ReleaseSheetLayout.NOTES_MIN_DP)
        }
    }
}
