package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppClaimTest {
    private val pickers = setOf("com.android.permissioncontroller", "com.android.intentresolver", "android")
    private val settings = "com.android.settings"

    private class Registry {
        val owners = HashMap<String, String>()
        fun reserve(owner: String): (String) -> Boolean = { pkg ->
            val holder = owners[pkg]
            if (holder == null || holder == owner) { owners[pkg] = owner; true } else false
        }
    }

    private fun decide(top: String?, owner: String, reg: Registry, onOther: Set<String> = emptySet()) =
        AppClaim.decide(top, { it in pickers }, { it in onOther }, reg.reserve(owner))

    @Test fun `settings reached by tapping inside another app is claimed`() {
        val reg = Registry()
        // 任务 A 在应用商店里点进了「设置 › 应用信息」:动作前补占设置
        assertEquals(AppClaim.Verdict.Mine, decide(settings, "a", reg))
        assertEquals("a", reg.owners[settings])
    }

    @Test fun `second task reaching settings while the first uses it is refused`() {
        // 报告 #10:两块后台屏同时在 com.android.settings。后来的那个在做下一步前就被挡住
        val reg = Registry()
        assertEquals(AppClaim.Verdict.Mine, decide(settings, "a", reg))
        assertEquals(AppClaim.Verdict.Busy(settings), decide(settings, "b", reg))
        assertEquals("a", reg.owners[settings])
    }

    @Test fun `app on another agent display counts as busy before asking the registry`() {
        val reg = Registry()
        var asked = false
        val v = AppClaim.decide(settings, { false }, { true }) { asked = true; true }
        assertEquals(AppClaim.Verdict.Busy(settings), v)
        assertFalse("registry should not be claimed when the app is on another display", asked)
        assertTrue(reg.owners.isEmpty())
    }

    @Test fun `pickers and empty screens are exempt and never claimed`() {
        val reg = Registry()
        reg.owners["com.android.permissioncontroller"] = "b"
        assertEquals(AppClaim.Verdict.Exempt, decide("com.android.permissioncontroller", "a", reg))
        assertEquals(AppClaim.Verdict.Exempt, decide(null, "a", reg))
        assertEquals("b", reg.owners["com.android.permissioncontroller"])
    }

    @Test fun `own claim stays usable`() {
        val reg = Registry()
        reg.owners[settings] = "a"
        assertEquals(AppClaim.Verdict.Mine, decide(settings, "a", reg))
    }

    @Test fun `shell commands that start activities are recognised`() {
        assertTrue(AppClaim.launchesActivity("am start -a android.settings.PRIVACY_SETTINGS --display \$HUANGER_DISPLAY_ID"))
        assertTrue(AppClaim.launchesActivity("cmd activity start-activity -n com.android.settings/.Settings"))
        assertTrue(AppClaim.launchesActivity("monkey -p com.android.settings 1"))
        assertTrue(AppClaim.launchesActivity("settings get global x; am start-activity -n a/b"))
        assertFalse(AppClaim.launchesActivity("settings get secure enabled_accessibility_services"))
        assertFalse(AppClaim.launchesActivity("am force-stop com.example"))
        assertFalse(AppClaim.launchesActivity("dumpsys activity activities"))
    }

    @Test fun `busy hint names the app and the way out`() {
        val h = ai.xianhuang.agent.core.uistate.AppClaimHints.foregroundInUse(settings)
        assertTrue(h.contains(settings))
        assertTrue(h.contains("phone_back") && h.contains("wait"))
        assertTrue(ai.xianhuang.agent.core.uistate.AppClaimHints.launchRefused.contains("phone_open_link"))
    }
}
