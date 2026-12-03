package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportedIdLinesTest {
    @Test fun uuidSplitsIntoTwoEqualLinesWithoutOrphanTail() {
        val id = "de0385e4-15ef-4e23-95e2-f0bc56ea2d2d"
        val lines = evenIdLines(id).split('\n')
        assertEquals(listOf(18, 18), lines.map { it.length })
        assertEquals(id, lines.joinToString(""))
    }

    @Test fun shortIdStaysOnOneLine() = assertEquals("abc-123", evenIdLines("abc-123"))

    @Test fun linesDifferByAtMostOne() {
        for (n in 1..120) {
            val lines = evenIdLines("x".repeat(n), maxPerLine = 24).split('\n').map { it.length }
            assertTrue(lines.all { it <= 24 })
            assertTrue("n=$n $lines", lines.max() - lines.min() <= 1)
            assertEquals(n, lines.sum())
        }
    }
}
