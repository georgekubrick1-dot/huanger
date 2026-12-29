package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.takeover.Takeover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeoverNotesTest {
    private val card = Interaction("takeover", "请确认 WLAN", listOf("我来操作", "已完成，交回", "跳过"), at = 1)

    /** 模拟 TaskRun 记「我来操作」:没记过才记(回答那张卡,或另加一条)。 */
    private fun tap(list: MutableList<Interaction>) {
        if (TakeoverNotes.alreadyTaken(list)) return
        val i = list.indexOfLast { it.kind == "takeover" && it.answer == null }
        if (i >= 0) list[i] = list[i].copy(answer = TakeoverNotes.TAKE_OVER, answeredAt = 2)
        else list += Interaction("takeover", answer = TakeoverNotes.TAKE_OVER, at = 2, answeredAt = 2)
    }

    @Test
    fun repeatedTapsRecordOneBubble() {
        val list = mutableListOf(card)
        repeat(3) { tap(list) }
        assertEquals(1, list.size)
        assertEquals(TakeoverNotes.TAKE_OVER, list.single().answer)
    }

    @Test
    fun handControlAfterTakeOverDoesNotAddAnother() {
        val list = mutableListOf(card.copy(answer = TakeoverNotes.TAKE_OVER))
        assertTrue(TakeoverNotes.alreadyTaken(list))
    }

    @Test
    fun aNewTakeoverAfterHandBackIsRecordedAgain() {
        val list = mutableListOf(card.copy(answer = "已完成，交回"))
        assertFalse(TakeoverNotes.alreadyTaken(list))
        tap(list)
        assertEquals(2, list.size)
        // 中间插过话也是新的一次
        val steered = mutableListOf(card.copy(answer = TakeoverNotes.TAKE_OVER), Interaction("steer", answer = "换一个", at = 3))
        assertFalse(TakeoverNotes.alreadyTaken(steered))
    }

    @Test
    fun openCardIsAlwaysAnswered() {
        val list = mutableListOf(card.copy(answer = TakeoverNotes.TAKE_OVER), card.copy(at = 5))
        assertFalse(TakeoverNotes.alreadyTaken(list))
    }

    @Test
    fun problemsAreSpelledOut() {
        val s: (Int) -> String = { "s$it" }
        assertEquals("s${R.string.takeover_move_to_main_failed}", TakeoverNotes.problemText(Takeover.Problem.MoveToMainFailed, s))
        assertEquals("s${R.string.takeover_move_back_failed}", TakeoverNotes.problemText(Takeover.Problem.MoveBackFailed, s))
        assertEquals("s${R.string.takeover_web_busy}", TakeoverNotes.problemText(Takeover.Problem.WebBusy, s))
        assertNull(TakeoverNotes.problemText(null, s))
    }

    @Test
    fun pageRefreshNoticeShowsBeforeAndAfterTheMoveWithoutRepeating() {
        val s: (Int) -> String = { "s$it" }
        val will = "s${R.string.takeover_page_will_refresh}"
        val did = "s${R.string.takeover_page_refreshes}"
        // 点「我来操作」之前:等待卡、通知就说会刷新(0.7.1.2 荣耀 B站回归:原来挪完才设、卡片和通知都没写出来)
        assertEquals(will, TakeoverNotes.note(null, pageRefreshes = true, string = s))
        // 挪过去以后由 PageRefreshes 说,不重复
        assertEquals(did, TakeoverNotes.note(Takeover.Problem.PageRefreshes, pageRefreshes = true, string = s))
        // 挪动失败时两句都写:失败原因不能被盖掉
        assertEquals("s${R.string.takeover_move_to_main_failed}\n$will", TakeoverNotes.note(Takeover.Problem.MoveToMainFailed, pageRefreshes = true, string = s))
        // 在主屏重新打开的已经是另一页,不说会刷新
        assertEquals("s${R.string.takeover_reopened}", TakeoverNotes.note(Takeover.Problem.Reopened, pageRefreshes = true, string = s))
        assertNull(TakeoverNotes.note(null, pageRefreshes = false, string = s))
    }

    /** 小窗/胶囊交回会先收起亲手操作、再交回接管,两处都走到「记交回」:只记一条「已完成，交回」。 */
    @Test
    fun handBackIsRecordedOnce() {
        val list = mutableListOf(card.copy(answer = TakeoverNotes.TAKE_OVER))
        assertFalse(TakeoverNotes.alreadyHandedBack(list))
        list += Interaction("takeover", answer = TakeoverNotes.HAND_BACK, at = 3, answeredAt = 3)
        assertTrue(TakeoverNotes.alreadyHandedBack(list))
        // 又来了一张没回答的接管:这一下是回答它
        list += card.copy(at = 6)
        assertFalse(TakeoverNotes.alreadyHandedBack(list))
    }

    /** 没发接管卡、你自己抢了屏:记一条系统行(带当时前台 App 名),不补接管卡;交回改这一条,不另加接管卡。 */
    @Test
    fun selfTakeoverWithoutCardIsASystemLine() {
        val list = mutableListOf<Interaction>()
        assertTrue(TakeoverNotes.takeOver(list, 10) { "淘宝" })
        val q = list.single()
        assertEquals(TakeoverNotes.SELF_KIND, q.kind)
        assertTrue(TakeoverNotes.isSelf(q))
        assertEquals("淘宝", q.question)
        assertEquals(TakeoverNotes.TAKE_OVER, q.answer)
        assertTrue(list.none { it.kind == TakeoverNotes.KIND })
        // 接着在小窗里碰画面:同一次,不再记
        assertFalse(TakeoverNotes.takeOver(list, 11) { "淘宝" })
        // 交回:改那一行,不多出接管卡
        assertTrue(TakeoverNotes.handBack(list, 12))
        assertEquals(1, list.size)
        assertEquals(TakeoverNotes.HAND_BACK, list.single().answer)
        assertFalse(TakeoverNotes.handBack(list, 13))
        // 再抢一次:新的一行
        assertTrue(TakeoverNotes.takeOver(list, 14) { null })
        assertEquals(2, list.size)
        assertEquals("", list.last().question)
    }

    /** 晃儿发的接管卡不变:点「我来操作」/交回仍是回答那张卡,不记系统行。 */
    @Test
    fun agentCardIsStillAnswered() {
        val list = mutableListOf(card)
        assertTrue(TakeoverNotes.takeOver(list, 2) { "淘宝" })
        assertEquals(1, list.size)
        assertEquals(TakeoverNotes.KIND, list.single().kind)
        assertEquals(TakeoverNotes.TAKE_OVER, list.single().answer)
        // 卡已记「我来操作」后交回:同以前另记一条交回
        assertTrue(TakeoverNotes.handBack(list, 3))
        assertEquals(TakeoverNotes.HAND_BACK, list.last().answer)
        assertEquals(TakeoverNotes.KIND, list.last().kind)
    }

    /** 自己抢屏之后晃儿又发了接管卡:交回回答那张卡。 */
    @Test
    fun handBackAnswersAnOpenCardAfterSelfTakeover() {
        val list = mutableListOf<Interaction>()
        TakeoverNotes.takeOver(list, 1) { "微信" }
        list += card.copy(at = 2)
        assertTrue(TakeoverNotes.handBack(list, 3))
        assertEquals(TakeoverNotes.HAND_BACK, list.last().answer)
        assertEquals(TakeoverNotes.TAKE_OVER, list.first().answer)
    }

    @Test
    fun selfLineNamesTheAppOrFallsBack() {
        val s: (Int) -> String = { if (it == R.string.takeover_self_app_fallback) "这个应用" else "?" }
        val f: (Int, String) -> String = { _, a -> "你已接管$a，等待交回" }
        assertEquals("你已接管淘宝，等待交回", TakeoverNotes.selfLine(Interaction(TakeoverNotes.SELF_KIND, "淘宝"), s, f))
        assertEquals("你已接管这个应用，等待交回", TakeoverNotes.selfLine(Interaction(TakeoverNotes.SELF_KIND, " "), s, f))
    }

    // 0.7.1:对话页的暂停卡按「这次接管是不是接管卡带出来的」决定画不画(见 TakeoverPause.selfGrab)
    @Test
    fun byCardOnlyWhenTheLatestTakeoverIsTheAgentsCard() {
        assertFalse("这一轮没有接管卡 = 自己抢屏", TakeoverNotes.byCard(emptyList()))
        assertTrue("晃儿发的卡还没答(点了「我来操作」、记录还没跟上)", TakeoverNotes.byCard(listOf(card)))
        assertTrue("晃儿发的卡已答「我来操作」", TakeoverNotes.byCard(listOf(card.copy(answer = TakeoverNotes.TAKE_OVER))))
        assertFalse("卡早已交回,这次是自己抢的", TakeoverNotes.byCard(listOf(card.copy(answer = TakeoverNotes.HAND_BACK))))
        assertFalse("卡选了跳过", TakeoverNotes.byCard(listOf(card.copy(answer = "跳过这一步"))))
        val self = Interaction(TakeoverNotes.SELF_KIND, "高德地图", answer = TakeoverNotes.TAKE_OVER, at = 3)
        assertFalse("自己抢屏记的那一行", TakeoverNotes.byCard(listOf(self)))
        assertFalse("卡交回后又自己抢了一次", TakeoverNotes.byCard(listOf(card.copy(answer = TakeoverNotes.HAND_BACK), self)))
        assertTrue("自己抢过一次后晃儿又发了卡", TakeoverNotes.byCard(listOf(self.copy(answer = TakeoverNotes.HAND_BACK), card.copy(at = 9))))
        assertFalse("插话、提问不算接管", TakeoverNotes.byCard(listOf(Interaction("ask", "去哪", answer = "汉口", at = 1), Interaction("steer", answer = "快点", at = 2))))
    }

    @Test
    fun selfGrabFlowMatchesByCard() {
        val list = mutableListOf<Interaction>()
        assertTrue(TakeoverNotes.takeOver(list, 10) { "高德地图" })
        assertFalse(TakeoverNotes.byCard(list))
        assertTrue(TakeoverNotes.handBack(list, 20))
        assertFalse(TakeoverNotes.byCard(list))
        // 晃儿发卡、你点「我来操作」
        list += card.copy(at = 30)
        assertTrue(TakeoverNotes.takeOver(list, 31) { "高德地图" })
        assertTrue(TakeoverNotes.byCard(list))
    }
}
