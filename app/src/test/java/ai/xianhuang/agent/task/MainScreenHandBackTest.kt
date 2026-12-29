package ai.xianhuang.agent.task

import ai.xianhuang.agent.task.MainScreenHandBack.Outcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenHandBackTest {
    private val launchers = setOf("com.miui.home")
    private val own = "xianhuang.mobile.dev"

    private class Phone(var stack: MutableList<String>, val base: String = "com.miui.home") {
        var backs = 0
        var homes = 0
        fun top(): String? = stack.lastOrNull() ?: base
        fun back(): Boolean { backs++; if (stack.isNotEmpty()) stack.removeAt(stack.size - 1); return true }
        fun home(): Boolean { homes++; stack.clear(); return true }
    }

    private suspend fun run(p: Phone, keep: Set<String> = emptySet(), stopped: Boolean = false, max: Int = MainScreenHandBack.MAX_BACKS) =
        MainScreenHandBack.run({ p.top() }, { p.back() }, { p.home() }, launchers, own, keep, stopped, max)

    @Test fun `needed only for a foreign app nobody asked to keep`() {
        assertTrue(MainScreenHandBack.needed("com.miui.securitycenter", launchers, own, emptySet(), false))
        assertFalse(MainScreenHandBack.needed("com.miui.home", launchers, own, emptySet(), false))
        assertFalse(MainScreenHandBack.needed(own, launchers, own, emptySet(), false))
        assertFalse(MainScreenHandBack.needed(null, launchers, own, emptySet(), false))
        assertFalse(MainScreenHandBack.needed("com.android.thememanager", launchers, own, setOf("com.android.thememanager"), false))
        assertFalse(MainScreenHandBack.needed("com.miui.securitycenter", launchers, own, emptySet(), true))
    }

    /** vivo 实测:按 HOME 能解析到桌面和系统设置两个包;停在设置的应用信息页不能算「在桌面」。 */
    @Test fun `settings is not a launcher even though it registers a home activity`() {
        val all = listOf("com.bbk.launcher2", "com.android.settings")
        assertEquals(setOf("com.bbk.launcher2"), MainScreenHandBack.launchers("com.bbk.launcher2", all))
        assertEquals(setOf("com.bbk.launcher2"), MainScreenHandBack.launchers("android", all))
        assertEquals(setOf("com.bbk.launcher2"), MainScreenHandBack.launchers(null, all))
        assertEquals(setOf("com.bbk.launcher2"), MainScreenHandBack.launchers("com.android.settings", all))
    }

    /** 13r:应用信息页 → 搜索页 → 设置,三层都是任务自己进的,退三次回到桌面。 */
    @Test fun `backs out page by page until the launcher shows`() = runTest {
        val p = Phone(mutableListOf("com.android.settings", "com.miui.securitycenter", "com.miui.securitycenter"))
        assertEquals(Outcome.BackedOut, run(p))
        assertEquals(3, p.backs)
        assertEquals(0, p.homes)
    }

    @Test fun `already on the launcher presses nothing`() = runTest {
        val p = Phone(mutableListOf())
        assertEquals(Outcome.NotNeeded, run(p))
        assertEquals(0, p.backs)
    }

    @Test fun `a kept app is left in front`() = runTest {
        val p = Phone(mutableListOf("com.android.thememanager"))
        assertEquals(Outcome.NotNeeded, run(p, keep = setOf("com.android.thememanager")))
        assertEquals(0, p.backs)
    }

    @Test fun `after the user pressed stop nothing is pressed`() = runTest {
        val p = Phone(mutableListOf("com.miui.securitycenter"))
        assertEquals(Outcome.NotNeeded, run(p, stopped = true))
        assertEquals(0, p.backs)
    }

    @Test fun `stops when backing out lands on a kept app`() = runTest {
        val p = Phone(mutableListOf("com.android.thememanager", "com.miui.securitycenter"))
        assertEquals(Outcome.Gave, run(p, keep = setOf("com.android.thememanager")))
        assertEquals(1, p.backs)
        assertEquals(0, p.homes)
    }

    @Test fun `goes home once when back does not get there`() = runTest {
        val p = Phone(MutableList(10) { "com.example.deep" })
        assertEquals(Outcome.WentHome, run(p, max = 3))
        assertEquals(3, p.backs)
        assertEquals(1, p.homes)
    }
}
