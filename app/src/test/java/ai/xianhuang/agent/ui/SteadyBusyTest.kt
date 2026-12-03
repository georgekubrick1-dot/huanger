package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 云端同步「立即同步」不再在「同步中 / 立即同步」之间来回闪,副标题和行高不随状态跳。 */
class SteadyBusyTest {
    @Test fun shortBurstsNeverShow() {
        val m = SteadyBusy()
        var t = 0L
        // 后台一个接一个同步没变化的对话:每次忙 50ms、闲 100ms
        repeat(40) {
            assertFalse(m.update(true, t)); t += 50
            assertFalse(m.update(false, t)); t += 100
        }
    }

    @Test fun longBusyShowsAfterDelayAndHoldsMinimum() {
        val m = SteadyBusy()
        assertFalse(m.update(true, 0))
        assertFalse(m.update(true, 599))
        assertTrue(m.update(true, 600))
        // 马上不忙了,也至少显示到 600+1500
        assertTrue(m.update(false, 700))
        assertTrue(m.update(false, 2_000))
        assertFalse(m.update(false, 2_100))
    }

    @Test fun burstsWhileShownMergeIntoOneSpan() {
        val m = SteadyBusy()
        m.update(true, 0); assertTrue(m.update(true, 600))
        var t = 600L
        // 显示中又一阵一阵地忙(间隔 < settle),一直保持显示,不闪回「立即同步」
        repeat(20) {
            assertTrue(m.update(false, t)); t += 300
            assertTrue(m.update(true, t)); t += 100
        }
        assertTrue(m.update(false, t))
        assertTrue(m.update(false, t + 799))
        assertFalse(m.update(false, t + 800))
    }

    @Test fun nextCheckTellsWhenToRecompute() {
        val m = SteadyBusy()
        m.update(true, 0)
        assertEquals(600L, m.nextCheckIn(true, 0))
        m.update(true, 600)
        assertEquals(null, m.nextCheckIn(true, 600))
        m.update(false, 700)
        assertEquals(1_400L, m.nextCheckIn(false, 700))
    }

    @Test fun rowsKeepStableText() {
        val src = File("src/main/java/ai/xianhuang/agent/ui/RecordCloudRows.kt").readText()
        assertFalse("同步中不能再换副标题,行高会跳", src.contains("\"正在同步…\" else"))
        assertTrue(src.contains("RecordCloudCopy.SYNC_NOW_SUB"))
        assertTrue(src.contains("rememberSteadyBusy(syncing)"))
        assertFalse("状态和说明拼成一段会随状态长短改变行数", src.contains("\"\$status\\n\${RecordCloudCopy.SUBTITLE}\""))
        assertTrue(src.contains("subtitleMaxLines = if (member || enabled) 1"))
    }
}
