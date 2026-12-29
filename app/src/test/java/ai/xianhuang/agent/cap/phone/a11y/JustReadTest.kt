package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 动作前几道核对连着要「此刻的屏」:读得慢时用刚读完的那一眼(0.7.3.20,农场 vivo 一次点按前光读屏 12 秒)。 */
class JustReadTest {
    private var clock = 0L
    private val just = JustRead<String> { clock }
    private fun read(screen: String, ms: Long) { val t = clock; clock += ms; just.keep(screen, t, listOf(7)) }

    @Test fun theNextGateUsesTheScreenThatWasJustRead() {
        read("home", 3_000)
        clock += 5
        assertEquals("home", just.reuse(listOf(7)))
    }

    @Test fun aFastReadIsAlwaysReadAgain() {
        read("home", 120)
        assertNull(just.reuse(listOf(7)))
    }

    @Test fun aPauseANewWindowOrAnActionMakesItReadAgain() {
        read("home", 3_000)
        assertNull(just.reuse(listOf(7, 8)))
        clock += JustRead.FRESH_MS + 1
        assertNull(just.reuse(listOf(7)))
        read("home", 3_000)
        just.clear()
        assertNull(just.reuse(listOf(7)))
    }
}
