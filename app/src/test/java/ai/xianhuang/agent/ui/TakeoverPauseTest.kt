package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 「你在操作，晃儿已暂停」那张卡(0.6.16.2 用户反馈:接管时弹出的已暂停卡永远消不掉,「继续」「取消任务」都灰着)。
 * 卡跟着「此刻是不是你在操作」走,交回后收成一行,任务停了不画,杀进程重开后按记下的结局画。
 */
class TakeoverPauseTest {
    @get:Rule val tmp = TemporaryFolder()

    private val why = "你在操作，晃儿已暂停"
    private val run = "r1"
    private val id = TakeoverPause.id(run)

    private fun shapeOf(l: CardLedger): TakeoverPause.Shape? =
        l.of("c").firstOrNull { it.id == id }?.let { if (!it.closed) null else TakeoverPause.shape(it, why) }

    @Test fun handingBackFoldsTheCardIntoOneLine() {
        val l = CardLedger(null)
        // 接管:你在操作 → 卡开着(null = 开着,由界面画成能点的卡)
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        assertEquals(null, shapeOf(l))
        // 交回:不再是你在操作,任务还在跑 → 一行「你已交回，晃儿继续」
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        assertEquals(TakeoverPause.Shape.Line, shapeOf(l))
        assertEquals(TakeoverPause.HANDED_BACK, l.of("c").single().outcome)
    }

    @Test fun aQuestionDuringTakeoverDoesNotKillThePauseCard() {
        // 截图里的情形:接管中晃儿问了一句(状态成了「等你回答」),执行层不再显示暂停;你还在操作,卡照样开着
        assertTrue(TakeoverPause.live(handControl = true, recording = false, pausedForUserOnPage = false))
        val l = CardLedger(null)
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        assertFalse(l.of("c").single().closed)
        // 交回后决策卡照旧等着(它的状态在执行层,这里不碰),暂停卡收成一行
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        assertEquals(TakeoverPause.Shape.Line, shapeOf(l))
    }

    @Test fun continueOnTheCardIsHandingBackWhileTakingOver() {
        assertTrue(TakeoverPause.resumeHandsBack(handControl = true, recording = false))
        assertFalse("录制路书时「继续」不结束录制", TakeoverPause.resumeHandsBack(handControl = true, recording = true))
        assertFalse(TakeoverPause.resumeHandsBack(handControl = false, recording = false))
        assertTrue("多屏某块屏接管时「继续」= 交回那块屏", TakeoverPause.resumeHandsBack(handControl = false, recording = false, screenHandControl = true))
        assertFalse(TakeoverPause.resumeHandsBack(handControl = false, recording = true, screenHandControl = true))
    }

    @Test fun cancellingTheTaskDropsTheCard() {
        val l = CardLedger(null)
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        TakeoverPause.sync(l, "c", run, taskActive = false, liveRun = null, why = why)
        assertEquals(TakeoverPause.Shape.None, shapeOf(l))
    }

    @Test fun recordingAndMultiScreenUseTheSameRule() {
        assertFalse("录制路书是你在示范,有自己的「录完了」", TakeoverPause.live(handControl = true, recording = true, pausedForUserOnPage = true))
        assertTrue("多屏某块屏接管同单屏", TakeoverPause.live(handControl = false, recording = false, pausedForUserOnPage = false, screenHandControl = true))
        assertTrue("借出的网页上动了手", TakeoverPause.live(handControl = false, recording = false, pausedForUserOnPage = true))
        assertFalse(TakeoverPause.live(handControl = false, recording = false, pausedForUserOnPage = false))
    }

    @Test fun reopeningAfterTheProcessWasKilled() {
        val dir = tmp.newFolder()
        // 交回后被杀:重开读到同一行
        CardLedger(dir).let { l ->
            TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
            TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        }
        assertEquals(TakeoverPause.Shape.Line, shapeOf(CardLedger(dir)))
        // 接管中被杀:重开时任务已不在(恢复出来的这一轮不在进行),卡不再挂着
        val dir2 = tmp.newFolder()
        CardLedger(dir2).let { l -> TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why) }
        val reopened = CardLedger(dir2)
        TakeoverPause.sync(reopened, "c", run, taskActive = false, liveRun = null, why = why)
        assertEquals(TakeoverPause.Shape.None, shapeOf(reopened))
        // 重放(转屏、换深色时界面重来一遍)不改结局
        TakeoverPause.sync(reopened, "c", run, taskActive = true, liveRun = null, why = why)
        assertEquals(TakeoverPause.Shape.None, shapeOf(reopened))
    }

    @Test fun deadCardsLeftBy0616BecomeALine() {
        // 0.6.16 关成只读的「你在操作」卡(id 按原因哈希,没记结局):收成一行,不再是一张点不动的卡
        val old = CardRecord("paused-$run-${why.hashCode()}", "c", "paused", 1L, question = why, detail = "Resume", closed = true)
        assertEquals(TakeoverPause.Shape.Line, TakeoverPause.shape(old, why))
        // 别的原因的旧暂停卡照旧只读
        val moved = old.copy(id = "paused-$run-9", question = "App 被拉到主屏")
        assertEquals(TakeoverPause.Shape.ReadOnlyCard, TakeoverPause.shape(moved, why))
    }

    // ---------- 0.6.18.1:「你已交回，晃儿继续」按交回的时刻排进对话流,不一直停在最底下 ----------

    private fun msg(id: String, at: Long, author: String = "assistant") =
        ai.xianhuang.agent.chat.BodyMessage(id, at, 1, "c", author, "progress", id)

    /** 一轮里每一行的名字:正文按 eventId,提示行按记录 id,一轮末尾为 tail。 */
    private fun order(rows: List<BodyRow>) = rows.map { r -> r.message?.eventId ?: r.mark?.key ?: r.interaction?.let { "card$it" } ?: "tail" }

    private fun rowsOf(l: CardLedger, ex: Exchange, messages: List<ai.xianhuang.agent.chat.BodyMessage>, live: Boolean = false) =
        bodyRows(messages, listOf(ex), marks = listOf(TakeoverPause.marks(ex.runId, l.of("c"), live, why)))

    private val working = Exchange("帮我点外卖", emptyList(), ExchangeStatus.Working, true, runId = run, startedAt = 10)

    @Test fun repliesAfterHandingBackSitBelowTheLine() {
        var now = 100L
        val l = CardLedger(null) { now }
        val before = listOf(msg("goal", 10, "user"), msg("opening", 50))
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        now = 200L
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        assertEquals(200L, l.of("c").single().closedAt)
        // 交回之后晃儿又说了话、出了卡、又报了进度:都在这一行下面;一轮的末尾(还在跑)仍在最下
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "要加饮料吗?", at = 260)
        val after = before + listOf(msg("progress-after", 230), msg("reply-after", 300))
        val ex = working.copy(interactions = listOf(ask))
        assertEquals(listOf("goal", "opening", id, "progress-after", "card0", "reply-after", "tail"), order(rowsOf(l, ex, after)))
        // 一轮结束后也不变
        val done = ex.copy(status = ExchangeStatus.Done("点好了", null), live = false, endedAt = 400)
        assertEquals(listOf("goal", "opening", id, "progress-after", "card0", "reply-after", "tail"), order(rowsOf(l, done, after)))
    }

    @Test fun eachTakeoverInOneTurnLeavesItsOwnLineAtItsOwnTime() {
        var now = 100_000L
        val l = CardLedger(null) { now }
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        now = 200_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        // 第二次接管:另记一张,开着时上一次交回那一行还留在原处
        now = 400_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        val second = TakeoverPause.id(run, 2)
        assertEquals(listOf(id, second), l.of("c").map { it.id })
        val messages = listOf(msg("a", 150_000L), msg("b", 300_000L), msg("c2", 500_000L), msg("d", 700_000L))
        assertEquals(listOf("a", id, "b", "c2", "tail"), order(rowsOf(l, working, messages.take(3), live = true)))
        now = 600_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        assertEquals(listOf("a", id, "b", "c2", second, "d", "tail"), order(rowsOf(l, working, messages)))
        // 第三次接管又交回
        now = 800_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        now = 900_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        val third = TakeoverPause.id(run, 3)
        assertEquals(listOf("a", id, "b", "c2", second, "d", third, "e", "tail"),
            order(rowsOf(l, working, messages + msg("e", 950_000L))))
        assertTrue(l.of("c").all { TakeoverPause.shape(it, why) == TakeoverPause.Shape.Line })
    }

    @Test fun aFlickerRightAfterHandingBackIsTheSameTakeover() {
        // 交回那一下关卡还没放开,状态来回抖一次:不多出第二张、第二行
        var now = 100L
        val l = CardLedger(null) { now }
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        now = 200L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        now = 300L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        assertEquals(1, l.of("c").size)
        assertFalse(l.of("c").single().closed)
        now = 350L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        assertEquals(350L, l.of("c").single().closedAt)
        // 抖回来开着的那一下:账本已记开着,只画开着的卡,不同时画一行
        now = 400L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        assertEquals(emptyList<BodyMark>(), TakeoverPause.marks(run, l.of("c"), takeoverLive = true, userOnPageWhy = why))
    }

    @Test fun orderSurvivesAProcessRestart() {
        val dir = tmp.newFolder()
        var now = 100_000L
        CardLedger(dir) { now }.let { l ->
            TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
            now = 200_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
            now = 400_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
            now = 500_000L; TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        }
        val messages = listOf(msg("a", 150_000L), msg("b", 300_000L), msg("c2", 600_000L))
        val expected = listOf("a", id, "b", TakeoverPause.id(run, 2), "c2", "tail")
        // 杀进程重开:从盘上读回同样的时刻,恢复出来的这一轮已结束(不在进行),顺序不变
        val reopened = CardLedger(dir) { 10_000_000L }
        val restored = working.copy(status = ExchangeStatus.Failed("被系统结束"), live = false, endedAt = 700_000)
        TakeoverPause.sync(reopened, "c", run, taskActive = false, liveRun = null, why = why)
        assertEquals(expected, order(rowsOf(reopened, restored, messages)))
        assertEquals(listOf(200_000L, 500_000L), reopened.of("c").map { it.closedAt })
    }

    @Test fun recordsWithoutAHandBackTimeStayAtTheTurnEnd() {
        // 0.6.18 之前记下的(没有 closedAt):不知道交回的时刻,照旧在这一轮末尾画,不丢
        val old = CardRecord(id, "c", TakeoverPause.KIND, 100L, question = why, outcome = TakeoverPause.HANDED_BACK, closed = true)
        assertEquals(null, TakeoverPause.placeAt(old, why))
        assertEquals(listOf(old), TakeoverPause.past(run, listOf(old), takeoverLive = false, userOnPageWhy = why))
        assertEquals(emptyList<BodyMark>(), TakeoverPause.marks(run, listOf(old), takeoverLive = false, userOnPageWhy = why))
        // 其他原因、点过的旧暂停卡按它出现的时刻排
        val moved = CardRecord("paused-$run-9", "c", TakeoverPause.KIND, 120L, question = "App 被拉到主屏", closed = true, closedAt = 180L)
        assertEquals(120L, TakeoverPause.placeAt(moved, why))
    }

    // 0.7.1(r4/r5 V2357A):晃儿没发接管卡、你自己抢屏时只留灰字,不开「接管卡·已暂停」
    private val agentCard = ai.xianhuang.agent.core.agent.Interaction("takeover", "请输入验证码", at = 1)
    private val selfRow = ai.xianhuang.agent.core.agent.Interaction(ai.xianhuang.agent.task.TakeoverNotes.SELF_KIND, "高德地图",
        answer = ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER, at = 2)

    @Test fun selfGrabHidesTheLiveCard() {
        assertTrue("单屏小窗自己抢", TakeoverPause.selfGrab(handControl = true, screenHandControl = false, interactions = listOf(selfRow)))
        assertTrue("记录还没跟上时也不画", TakeoverPause.selfGrab(handControl = true, screenHandControl = false, interactions = emptyList()))
        assertTrue("多屏某块屏自己抢", TakeoverPause.selfGrab(handControl = false, screenHandControl = true, interactions = listOf(selfRow)))
        assertFalse(TakeoverPause.showCard(takeoverLive = true, selfGrab = true))
    }

    @Test fun agentCardTakeoverKeepsTheLiveCard() {
        val answered = agentCard.copy(answer = ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER)
        assertFalse(TakeoverPause.selfGrab(handControl = true, screenHandControl = false, interactions = listOf(answered)))
        assertFalse(TakeoverPause.selfGrab(handControl = false, screenHandControl = true, interactions = listOf(agentCard)))
        assertTrue(TakeoverPause.showCard(takeoverLive = true, selfGrab = false))
        assertFalse("不是你在操作就不画", TakeoverPause.showCard(takeoverLive = false, selfGrab = false))
    }

    @Test fun userOnBorrowedPageIsNotSelfGrab() {
        // 借出的网页上动了手:不是小窗接管,照旧开卡
        assertFalse(TakeoverPause.selfGrab(handControl = false, screenHandControl = false, interactions = emptyList()))
    }

    @Test fun selfGrabStillLeavesHandedBackLineAfterHandBack() {
        // 账本照记(不画开着的那张),交回后照旧收成一行「你已交回，晃儿继续」
        val l = CardLedger(tmp.newFolder())
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = run, why = why)
        TakeoverPause.sync(l, "c", run, taskActive = true, liveRun = null, why = why)
        assertEquals(TakeoverPause.Shape.Line, shapeOf(l))
    }
}
