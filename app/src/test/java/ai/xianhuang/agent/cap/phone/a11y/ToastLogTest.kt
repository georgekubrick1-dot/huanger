package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToastLogTest {
    private var now = 0L
    private val log = ToastLog { now }
    private fun texts(mark: Long, pkg: String = "com.x") = log.after(mark, pkg).map { it.text }

    @Test fun onlyToastsAfterTheMarkFromThatApp() {
        log.add("com.x", "旧的")
        val mark = log.mark()
        log.add("com.y", "别的 App")
        log.add("com.x", " 没有为您找到符合条件的航班 ")
        log.add("com.x", "  ")
        log.add(null, "没有包名")
        assertEquals(listOf("没有为您找到符合条件的航班"), texts(mark))
        assertEquals(emptyList<String>(), texts(log.mark()))
    }

    @Test fun oldOnesAndOverflowAreDropped() {
        log.add("com.x", "一分钟前")
        now = 60_001
        assertEquals(emptyList<String>(), texts(0))
        repeat(20) { log.add("com.x", "第$it 条") }
        assertEquals(16, texts(0).size)
        assertEquals("第19 条", texts(0).last())
    }

    @Test fun notificationsAreNotToasts() {
        assertTrue(ToastLog.isToast("android.widget.Toast"))
        assertTrue(ToastLog.isToast("android.widget.Toast\$TN"))
        assertFalse(ToastLog.isToast("android.app.Notification"))
        assertFalse(ToastLog.isToast(null))
    }

    @Test fun drawnToastsAreBareWidgetsNotPagesDialogsOrPopups() {
        assertTrue(ToastLog.isDrawnToast("android.widget.LinearLayout"))
        assertTrue(ToastLog.isDrawnToast("android.widget.TextView"))
        assertFalse(ToastLog.isDrawnToast("com.umetrip.android.msky.homepage.activity.UmeHomeActivity"))
        assertFalse(ToastLog.isDrawnToast("androidx.appcompat.app.AlertDialog"))
        assertFalse(ToastLog.isDrawnToast("android.widget.PopupWindow\$PopupDecorView"))
        assertFalse(ToastLog.isDrawnToast(null))
        log.add("com.x", "没有为您找到符合条件的航班", windowId = 7)
        assertEquals(7, log.after(0, "com.x").single().windowId)
    }
}
