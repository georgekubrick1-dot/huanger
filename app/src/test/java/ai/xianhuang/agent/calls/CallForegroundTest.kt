package ai.xianhuang.agent.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallForegroundTest {
    @Test fun returnsOnlyWhenScreenIsOnUnlockedAndAppIsBehind() {
        assertTrue(CallForeground.shouldReturn(appInFront = false, screenOn = true, locked = false))
        assertFalse(CallForeground.shouldReturn(appInFront = true, screenOn = true, locked = false))
        // 息屏、锁屏不强行亮屏
        assertFalse(CallForeground.shouldReturn(appInFront = false, screenOn = false, locked = false))
        assertFalse(CallForeground.shouldReturn(appInFront = false, screenOn = true, locked = true))
    }

    @Test fun commandOpensTheConversation() {
        assertEquals(
            "am start -n pkg.dev/a.b.Main -f 0x34000000 --es open_conversation c-12_ab",
            CallForeground.command("pkg.dev", "a.b.Main", "open_conversation", "c-12_ab"),
        )
    }

    @Test fun oddConversationIdIsNotPutOnTheCommandLine() {
        assertEquals("am start -n pkg/a.Main -f 0x34000000", CallForeground.command("pkg", "a.Main", "k", "x; rm -rf /"))
        assertEquals("am start -n pkg/a.Main -f 0x34000000", CallForeground.command("pkg", "a.Main", "k", null))
    }
}
