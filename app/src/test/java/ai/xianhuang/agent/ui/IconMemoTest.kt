package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IconMemoTest {
    @Test fun blankPackageNeverAsksLoader() {
        var asked = 0
        val m = IconMemo<String> { asked++; "x" }
        assertNull(m.load(""))
        assertNull(m.cached(" "))
        assertEquals(0, asked)
    }

    @Test fun hitIsCachedAndMissIsRememberedUntilForgotten() {
        val asked = mutableListOf<String>()
        val m = IconMemo { pkg: String -> asked += pkg; if (pkg == "me.ele") "icon" else null }
        assertEquals("icon", m.load("me.ele"))
        assertEquals("icon", m.load("me.ele"))
        assertEquals("icon", m.cached("me.ele"))
        assertNull(m.load("not.installed"))
        assertNull(m.load("not.installed"))
        assertEquals(listOf("me.ele", "not.installed"), asked)
        m.forgetMissing()
        assertNull(m.load("not.installed"))
        assertEquals(3, asked.size)
    }

    @Test fun loaderExceptionFallsBackToNull() {
        val m = IconMemo<String> { throw IllegalStateException("NameNotFound") }
        assertNull(m.load("a.b"))
        assertNull(m.cached("a.b"))
    }

    @Test fun lruEvictsEldest() {
        val m = IconMemo(capacity = 2) { pkg: String -> pkg }
        m.load("a"); m.load("b"); m.load("c")
        assertNull(m.cached("a"))
        assertEquals("c", m.cached("c"))
    }
}
