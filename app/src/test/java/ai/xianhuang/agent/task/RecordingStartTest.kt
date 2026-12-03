package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.routebook.RecordingResult
import ai.xianhuang.agent.core.routebook.RecordingStop
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 荣耀 S5:前台模式下 openApp 把 App 开到主屏,闲晃退到后台,录制不能判成 app_background。 */
class RecordingStartTest {
    @Test fun foregroundModeStartsWhileHuangerIsInTheBackground() {
        assertTrue(RecordingStart.inFront(onMain = true, huangerVisible = false))
        assertFalse("前台模式下闲晃退后台不算离开", RecordingStart.watchesAppLeft(onMain = true))
    }

    @Test fun secondScreenStillNeedsHuangerInFront() {
        assertTrue(RecordingStart.inFront(onMain = false, huangerVisible = true))
        assertFalse(RecordingStart.inFront(onMain = false, huangerVisible = false))
        assertTrue(RecordingStart.watchesAppLeft(onMain = false))
    }

    @Test fun recordingEndCauseIsFactualNotBlame() {
        // 0.6.14 Play7T RC1:做不成路书时告诉模型是怎么结束的,不让它猜成「操作太快、跳了步骤」
        org.junit.Assert.assertEquals(RecordingResult.FINISHED_BY_USER, RecordingEnd.cause(false, null))
        org.junit.Assert.assertEquals(RecordingResult.MOVED_FOR_TYPING, RecordingEnd.cause(true, null))
        org.junit.Assert.assertEquals(RecordingResult.APP_LEFT, RecordingEnd.cause(false, RecordingStop.AppLeft))
        org.junit.Assert.assertEquals(RecordingResult.ACCESSIBILITY_OFF, RecordingEnd.cause(false, RecordingStop.AccessibilityOff))
        org.junit.Assert.assertEquals(null, RecordingEnd.cause(false, RecordingStop.Cancelled))
    }

    @Test fun foregroundConfirmCardDoesNotTalkAboutTheSecondScreen() {
        // 0.6.14 X60 GT S5:前台模式录路书时确认卡写「在副屏上打开」不对;10 种语言都有前台说法
        org.junit.Assert.assertEquals(ai.xianhuang.agent.R.string.rec_confirm_card_foreground, RecordingStart.confirmCard(onMain = true))
        org.junit.Assert.assertEquals(ai.xianhuang.agent.R.string.rec_confirm_card, RecordingStart.confirmCard(onMain = false))
        val res = java.io.File(listOf("src/main/res", "app/src/main/res").first { java.io.File(it).isDirectory })
        val dirs = res.listFiles()!!.filter { java.io.File(it, "strings_record.xml").isFile }
        org.junit.Assert.assertEquals(10, dirs.size)
        val secondScreen = listOf("副屏", "Xianhuang\\'s screen", "secundária", "layar kedua", "サブ画面", "보조 화면", "втором экране", "الشاشة الثانية")
        dirs.forEach { d ->
            val xml = java.io.File(d, "strings_record.xml").readText()
            val line = Regex("<string name=\"rec_confirm_card_foreground\">(.*?)</string>").find(xml)?.groupValues?.get(1)
            org.junit.Assert.assertNotNull(d.name, line)
            secondScreen.forEach { w -> assertFalse("${d.name}: $w", line!!.contains(w)) }
        }
    }
}
