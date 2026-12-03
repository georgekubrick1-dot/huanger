package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerPoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeveloperModeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private fun points(tier: String?, until: Long?) = HuangerPoints(1000.0, 0.0, 1000.0, memberUntil = until, memberTier = tier)

    @Test fun eligibility() {
        assertTrue(DeveloperAccess.eligible(points("premium", now + 60_000), now))
        assertFalse("premium expired", DeveloperAccess.eligible(points("premium", now - 1), now))
        assertFalse("plus", DeveloperAccess.eligible(points("plus", now + 60_000), now))
        assertFalse("lite", DeveloperAccess.eligible(points("lite", now + 60_000), now))
        assertFalse("signed out", DeveloperAccess.eligible(null, now))
        assertFalse("old backend: no tier", DeveloperAccess.eligible(points(null, now + 60_000), now))
        assertFalse("premium without expiry", DeveloperAccess.eligible(points("premium", null), now))
    }

    @Test fun toggleIsGreyedOutWithoutPremium() {
        assertEquals(DeveloperAccess.Toggle(enabled = false, checked = false, showMemberNote = true), DeveloperAccess.toggle(false, on = false))
        // 已经开着但没资格了:按关着显示,点不了
        assertEquals(DeveloperAccess.Toggle(enabled = false, checked = false, showMemberNote = true), DeveloperAccess.toggle(false, on = true))
        assertEquals(DeveloperAccess.Toggle(enabled = true, checked = true, showMemberNote = false), DeveloperAccess.toggle(true, on = true))
        assertEquals(DeveloperAccess.Toggle(enabled = true, checked = false, showMemberNote = false), DeveloperAccess.toggle(true, on = false))
    }

    @Test fun cannotTurnOnWithoutPremium() {
        val s = DeveloperModeSettings(tmp.root) { now }
        assertFalse(s.setEnabled(true))
        assertFalse(s.enabled.value)
        s.updateMembership(true, points("plus", now + 60_000))
        assertFalse(s.setEnabled(true))
        assertFalse(s.active())
    }

    @Test fun premiumCanTurnOnAndItSurvivesRestart() {
        val s = DeveloperModeSettings(tmp.root) { now }
        s.updateMembership(true, points("premium", now + 60_000))
        assertTrue(s.setEnabled(true))
        assertTrue(s.active())
        val again = DeveloperModeSettings(tmp.root) { now }
        assertTrue(again.active())
        assertEquals(now + 60_000, again.premiumUntil.value)
    }

    @Test fun losingPremiumTurnsItOff() {
        for (lost in listOf(points("plus", now + 60_000), points("premium", now - 1), points(null, now + 60_000))) {
            val dir = tmp.newFolder()
            val s = DeveloperModeSettings(dir) { now }
            s.updateMembership(true, points("premium", now + 60_000))
            s.setEnabled(true)
            assertTrue(s.updateMembership(true, lost))
            assertFalse(s.enabled.value)
            assertFalse(DeveloperModeSettings(dir) { now }.enabled.value)
        }
    }

    @Test fun signingOutTurnsItOff() {
        val s = DeveloperModeSettings(tmp.root) { now }
        s.updateMembership(true, points("premium", now + 60_000))
        s.setEnabled(true)
        assertTrue(s.updateMembership(false, null))
        assertFalse(s.enabled.value)
        assertNull(s.premiumUntil.value)
    }

    @Test fun pointsNotLoadedYetKeepsLastKnownMembership() {
        val s = DeveloperModeSettings(tmp.root) { now }
        s.updateMembership(true, points("premium", now + 60_000))
        s.setEnabled(true)
        assertFalse(s.updateMembership(true, null))
        assertTrue(s.active())
    }

    @Test fun expiryWhileRunningIsCaughtAtStartup() {
        var clock = now
        val s = DeveloperModeSettings(tmp.root) { clock }
        s.updateMembership(true, points("premium", now + 60_000))
        s.setEnabled(true)
        clock = now + 60_001
        assertFalse(s.active())
        assertTrue(s.revokeIfExpired())
        assertFalse(s.enabled.value)
    }
}
