package ai.xianhuang.agent.cap.phone.shell

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 静音连带拦音频焦点:0.7.1 vivo V2357A 真机上 PLAY_AUDIO=deny 时抖音照样拿到焦点,i 音乐被暂停;
 * 把 TAKE_AUDIO_FOCUS 设成 ignore 后 requestAudioFocus 返回失败,音乐不停。
 */
class AudioFocusMuteTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ledger() = AudioMuteLedger(File(tmp.root, "focus"))

    /** 假 appops:记下每次调用,get 返回 [current]。 */
    private class FakeOps(var current: String? = null, var failSet: Boolean = false, var failGet: Boolean = false) {
        val calls = mutableListOf<String?>()
        fun run(mode: String?): Pair<Int, String> {
            calls += mode
            if (mode == null) return if (failGet) 1 to "" else 0 to (current?.let { "TAKE_AUDIO_FOCUS: $it; time=+1s" } ?: "No operations.")
            if (failSet) return 1 to ""
            current = mode
            return 0 to ""
        }
    }

    @Test fun parsesFocusOpSeparatelyFromPlayAudio() {
        val out = "PLAY_AUDIO: deny\nTAKE_AUDIO_FOCUS: allow; time=+3m ago\n"
        assertEquals("deny", AudioMuteLedger.parseSetMode(out))
        assertEquals("allow", AudioMuteLedger.parseSetMode(out, AudioMuteLedger.FOCUS_OP))
        assertNull(AudioMuteLedger.parseSetMode("PLAY_AUDIO: deny", AudioMuteLedger.FOCUS_OP))
    }

    @Test fun muteBlocksFocusAndRestoreGivesBackUnsetAsAllow() {
        val l = ledger(); val ops = FakeOps(current = null)
        assertTrue(AudioFocusMute.mute(l, "a.app", ops::run))
        assertEquals("ignore", ops.current)
        assertEquals("default", l["a.app"])
        assertTrue(AudioFocusMute.restore(l, "a.app", ops::run))
        assertEquals("allow", ops.current)
        assertFalse(l.contains("a.app"))
    }

    @Test fun userSetModeRestoredAsIs() {
        val l = ledger(); val ops = FakeOps(current = "deny")
        AudioFocusMute.mute(l, "a.app", ops::run)
        AudioFocusMute.restore(l, "a.app", ops::run)
        assertEquals("deny", ops.current)
    }

    @Test fun secondMuteDoesNotOverwriteOriginal() {
        val l = ledger(); val ops = FakeOps(current = "allow")
        AudioFocusMute.mute(l, "a.app", ops::run)
        AudioFocusMute.mute(l, "a.app", ops::run) // 现在读到的是 ignore,不能当成原值
        assertEquals("allow", l["a.app"])
    }

    @Test fun unreadableOriginalLeavesAppUntouched() {
        val l = ledger(); val ops = FakeOps(current = "allow", failGet = true)
        assertFalse(AudioFocusMute.mute(l, "a.app", ops::run))
        assertEquals(listOf<String?>(null), ops.calls)
        assertFalse(l.contains("a.app"))
    }

    @Test fun failedRestoreKeepsRecordForNextStart() {
        val l = ledger(); val ops = FakeOps(current = "allow")
        AudioFocusMute.mute(l, "a.app", ops::run)
        ops.failSet = true
        assertFalse(AudioFocusMute.restore(l, "a.app", ops::run))
        assertEquals(listOf("a.app"), AudioMuteLedger(File(tmp.root, "focus")).packages())
    }

    @Test fun restoreWithoutRecordTouchesNothing() {
        val l = ledger(); val ops = FakeOps(current = "deny")
        assertTrue(AudioFocusMute.restore(l, "a.app", ops::run))
        assertTrue(ops.calls.isEmpty())
    }
}
