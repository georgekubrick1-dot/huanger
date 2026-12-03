package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 版本范围的写法(docs/dev/rule-standard.md「版本范围」)。服务端按版本下发的开关用同一种写法,这里的用例也是它的对照表。 */
class VersionRangeTest {
    private fun r(s: String) = requireNotNull(VersionRange.parse(s)) { s }

    @Test fun singleVersion() {
        val x = r("1200690402")
        assertTrue(x.contains(1200690402))
        assertFalse(x.contains(1200690401))
        assertFalse(x.contains(1200690403))
    }

    @Test fun closedRangeIncludesBothEnds() {
        val x = r("1200690400-1200699999")
        assertTrue(x.contains(1200690400))
        assertTrue(x.contains(1200699999))
        assertFalse(x.contains(1200690399))
        assertFalse(x.contains(1200700000))
    }

    @Test fun openEnds() {
        assertTrue(r("100-").contains(100))
        assertTrue(r("100-").contains(Long.MAX_VALUE))
        assertFalse(r("100-").contains(99))
        assertTrue(r("-100").contains(0))
        assertTrue(r("-100").contains(100))
        assertFalse(r("-100").contains(101))
    }

    @Test fun commaIsOr() {
        val x = r("100-149,151-")
        assertTrue(x.contains(149))
        assertFalse(x.contains(150))
        assertTrue(x.contains(151))
        assertEquals(listOf(100L to 149L, 151L to Long.MAX_VALUE), x.bounds)
    }

    @Test fun whitespaceAroundSegmentsIsDropped() {
        assertEquals(r("100-149,151-"), r(" 100 - 149 , 151- "))
        assertEquals("100-149,151-", r(" 100 - 149 , 151- ").toString())
    }

    @Test fun badSpellingsAreRejectedNotTreatedAsAllVersions() {
        for (bad in listOf("", " ", "-", "abc", "1.2.3", "12.69.402", "100-50", "100--200", "1-2-3", "100,", ",100", "100,,200",
            "+100", "-100-", "1e3", "１００", "100 200", "1234567890123456789", "v100")) {
            assertNull("should reject '$bad'", VersionRange.parse(bad))
        }
    }

    @Test fun eighteenDigitsIsTheLimit() {
        assertNotNull(VersionRange.parse("999999999999999999"))
        assertNull(VersionRange.parse("9999999999999999999"))
        assertNull(VersionRange.parse((1..17).joinToString(",") { "$it" }))
    }

    @Test fun unknownInstalledVersionNeverMatches() {
        assertFalse(r("0-").matches(null))
        assertTrue(r("0-").matches(0))
        assertFalse(r("5").matches(4))
    }
}
