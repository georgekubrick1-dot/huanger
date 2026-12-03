package ai.xianhuang.agent.routebook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 前台模式在主屏上录:无障碍点击事件按控件中心记成 0–999 的位置。 */
class MainScreenTapTest {
    @Test fun centerOfTheClickedControl() {
        assertEquals(499 to 249, MainScreenTap.at("com.android.settings", 0, 0, 1200, 1332, 1200, 2664))
    }

    @Test fun systemUiAndEmptyBoundsAreSkipped() {
        assertNull(MainScreenTap.at("com.android.systemui", 0, 0, 100, 100, 1200, 2664))
        assertNull(MainScreenTap.at(null, 0, 0, 100, 100, 1200, 2664))
        assertNull(MainScreenTap.at("com.android.settings", 10, 10, 10, 10, 1200, 2664))
        assertNull(MainScreenTap.at("com.android.settings", 0, 0, 100, 100, 0, 0))
    }
}
