package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 没有执行层来回记录的可交互卡(换任务、断点继续、暂停、密码箱)共用的账本:位置按第一次出现定、结局只记一次、杀进程后还在。 */
class CardLedgerTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun firstAppearanceFixesThePlaceAndReopeningDoesNotMoveIt() {
        var now = 100L
        val l = CardLedger(tmp.newFolder()) { now }
        val a = l.open("c", "switch-1", "switch", question = "订闹钟")
        now = 900L
        val again = l.open("c", "switch-1", "switch", question = "订闹钟")
        assertEquals(100L, again.at)
        assertEquals(a, again)
    }

    @Test fun decisionIsRecordedOnceAndClosedCardsCannotBeDecidedAgain() {
        val l = CardLedger(null) { 1L }
        l.open("c", "switch-1", "switch")
        assertTrue(l.decide("c", "switch-1", picked = 1))
        assertFalse("关上了的卡再点不算数", l.decide("c", "switch-1", picked = 0))
        assertEquals(1, l.of("c").single().picked)
        assertTrue(l.of("c").single().closed)
        // 没作答就过去了:关上、什么都没选,之后也不能再选
        l.open("c", "recover-r", "recover")
        l.close("c", "recover-r")
        assertFalse(l.decide("c", "recover-r", picked = 0))
        assertEquals(null, l.of("c").last().picked)
        // 关上了不会被再次 open 重新打开
        assertTrue(l.open("c", "recover-r", "recover").closed)
    }

    @Test fun survivesAProcessRestart() {
        val dir = tmp.newFolder()
        CardLedger(dir) { 5L }.apply { open("c/1", "switch-1", "switch", question = "q"); decide("c/1", "switch-1", picked = 0) }
        val reopened = CardLedger(dir) { 99L }.of("c/1").single()
        assertEquals(5L, reopened.at)
        assertEquals(0, reopened.picked)
        assertTrue(reopened.closed)
    }

    @Test fun liveOnlyWhileTheHostStillWaitsAndTheCardIsOpen() {
        val open = CardRecord("x", "c", "switch", 1L)
        assertTrue(CardRules.live(open, stillWaiting = true))
        assertFalse(CardRules.live(open, stillWaiting = false))
        assertFalse(CardRules.live(open.copy(closed = true), stillWaiting = true))
    }
}
