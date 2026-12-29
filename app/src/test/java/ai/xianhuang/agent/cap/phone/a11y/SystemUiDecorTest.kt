package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.cap.phone.a11y.SystemUiDecor.Win
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemUiDecorTest {
    private val ele = "me.ele"
    private val sys = SystemUiDecor.SYSTEM_UI

    @Test fun lenovoFreeformCaptionAboveTheAppIsSkipped() {
        // XSearchMuitiWindowActivity:systemui 标题条在最上、没焦点,饿了么在下面拿着焦点
        val wins = listOf(Win(sys, true, false, true), Win(ele, true, true, true))
        assertEquals(setOf(0), SystemUiDecor.decorIndices(wins))
    }

    @Test fun focusedSystemUiDialogIsKept() {
        val wins = listOf(Win(sys, true, true, true), Win(ele, true, false, true))
        assertEquals(emptySet<Int>(), SystemUiDecor.decorIndices(wins))
    }

    @Test fun systemUiAloneIsKept() {
        // 只有 systemui(锁屏、通知栏)时它就是当前界面
        assertEquals(emptySet<Int>(), SystemUiDecor.decorIndices(listOf(Win(sys, true, false, true))))
    }

    @Test fun unreadableAppBelowDoesNotHideSystemUi() {
        val wins = listOf(Win(sys, true, false, true), Win(null, true, true, false))
        assertEquals(emptySet<Int>(), SystemUiDecor.decorIndices(wins))
    }

    @Test fun systemTypeStatusBarIsNotTouched() {
        val wins = listOf(Win(null, false, false, false), Win(sys, true, false, true), Win(ele, true, true, true))
        assertEquals(setOf(1), SystemUiDecor.decorIndices(wins))
    }
}
