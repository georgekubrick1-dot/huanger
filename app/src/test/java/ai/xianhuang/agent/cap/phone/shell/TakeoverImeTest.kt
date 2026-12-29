package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeoverImeTest {
    private fun dump(shown: Boolean, display: Int) = """
        |  mCurClient=ClientState{54e850 mUid=10221 mPid=32569 mSelfReportedDisplayId=$display}
        |    mInputShown=$shown
    """.trimMargin()

    @Test fun keyboardShownForAWindowOnTheTakeoverDisplay() {
        assertTrue(TakeoverIme.shownOn(dump(true, 37), 37))
        assertTrue(TakeoverIme.clientOn(dump(false, 37), 37))
    }

    @Test fun stateTellsBoundFromShown() {
        assertTrue(TakeoverIme.state(dump(true, 37), 37) == 2)
        assertTrue(TakeoverIme.state(dump(false, 37), 37) == 1)
        assertTrue(TakeoverIme.state(dump(true, 0), 37) == 0)
    }

    @Test fun notShownOrAnotherDisplayIsLeftAlone() {
        assertFalse(TakeoverIme.shownOn(dump(false, 37), 37))
        assertFalse(TakeoverIme.shownOn(dump(true, 0), 37))
        assertFalse(TakeoverIme.shownOn("", 37))
    }
}

class TakeoverImeClientUidTest {
    @Test fun readsTheClientUid() {
        org.junit.Assert.assertEquals(10221, TakeoverIme.clientUid("  mCurClient=ClientState{54e850 mUid=10221 mPid=1 mSelfReportedDisplayId=3}"))
        org.junit.Assert.assertEquals(-1, TakeoverIme.clientUid(""))
    }
}
