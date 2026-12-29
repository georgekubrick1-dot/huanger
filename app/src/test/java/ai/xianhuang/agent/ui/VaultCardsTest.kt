package ai.xianhuang.agent.ui

import ai.xianhuang.agent.vault.Vault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 密码箱卡停在第一次出现的时刻,失效后原地只读,不跟着新消息往下跑(Fold7 12-27 反馈)。 */
class VaultCardsTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun save(entry: String, c: String = "c") = Vault.Card.Save(c, entry, setup = false, fingerprint = false, biometric = false)

    @Test fun anExpiredCardKeepsItsPlaceWhenLaterMessagesArrive() {
        var now = 100L
        val l = CardLedger(null) { now }
        val card = save("信用卡")
        VaultCards.sync(l, "c", card) { it.toString().take(3) }
        assertFalse(l.of("c").single().closed)
        now = 400L
        VaultCards.sync(l, "c", null) { "" }
        // 之后每来一条消息、每开一轮都会再同步一次:时刻和关上的时刻都不变
        now = 900L
        repeat(3) { VaultCards.sync(l, "c", null) { "" } }
        val r = l.of("c").single()
        assertTrue(r.closed)
        assertEquals(100L, r.at)
        assertEquals(400L, r.closedAt)
    }

    @Test fun aNewCardClosesTheOldOneAndSitsAfterIt() {
        var now = 1L
        val l = CardLedger(null) { now }
        VaultCards.sync(l, "c", save("a")) { "a" }
        now = 2L
        val second = save("a")
        VaultCards.sync(l, "c", second) { "a" }
        assertEquals(listOf(true, false), l.of("c").map { it.closed })
        assertEquals(VaultCards.id(second), l.of("c").last().id)
        assertEquals(2L, l.of("c").last().at)
    }

    @Test fun sameContentStillGetsItsOwnId() = assertNotEquals(VaultCards.id(save("a")), VaultCards.id(save("a")))

    @Test fun aCardLeftOpenByAKilledProcessIsClosedOnReopen() {
        val dir = tmp.newFolder()
        VaultCards.sync(CardLedger(dir) { 5L }, "c", save("a")) { "a" }
        val l = CardLedger(dir) { 9L }
        VaultCards.sync(l, "c", null) { "" }
        assertTrue(l.of("c").single().closed)
        assertEquals(5L, l.of("c").single().at)
    }

    @Test fun otherKindsAreNotTouched() {
        val l = CardLedger(null) { 1L }
        l.open("c", "switch-1", "switch")
        VaultCards.sync(l, "c", null) { "" }
        assertFalse(l.of("c").single().closed)
    }
}
