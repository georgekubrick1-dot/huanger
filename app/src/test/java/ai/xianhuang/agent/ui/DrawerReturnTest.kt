package ai.xianhuang.agent.ui

import androidx.compose.material3.DrawerValue
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 从侧栏进页面再退回对话页,侧栏都不闪(0.6.14):
 * 进去时侧栏不先关上(存下的记成关着),退回来时恢复出来的直接是开着,第一帧就在原位。
 */
class DrawerReturnTest {
    @Test fun leavingThroughTheDrawerSavesItClosedWithoutClosingIt() {
        assertEquals(DrawerValue.Closed, drawerValueToSave(DrawerValue.Open, leaving = true))
        assertEquals(DrawerValue.Open, drawerValueToSave(DrawerValue.Open, leaving = false))
        assertEquals(DrawerValue.Closed, drawerValueToSave(DrawerValue.Closed, leaving = false))
    }

    @Test fun returningFromADrawerPageRestoresTheDrawerOpenOnTheFirstFrame() {
        assertEquals(DrawerValue.Open, drawerValueOnEntry(DrawerValue.Closed, open = true))
        assertEquals(DrawerValue.Open, drawerValueOnEntry(null, open = true))
    }

    @Test fun otherReturnsKeepTheSavedDrawer() {
        assertEquals(DrawerValue.Closed, drawerValueOnEntry(DrawerValue.Closed, open = false))
        assertEquals(DrawerValue.Closed, drawerValueOnEntry(null, open = false))
        assertEquals(DrawerValue.Open, drawerValueOnEntry(DrawerValue.Open, open = false))
    }
}
