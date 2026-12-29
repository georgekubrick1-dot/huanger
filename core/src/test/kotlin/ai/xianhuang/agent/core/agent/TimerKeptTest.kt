package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.rules.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.8 回归 N3(honor_row9-s5):「设个 10 分钟计时」,荣耀时钟页上已经有别人的 29 分钟计时在跑。模型问了用户,
 * 用户选「留着」(r1、r2、r5、r7):旧计时没动、结果是对的,可这次的计时一直读不回,账本标未确认,回答末尾挂
 * 「(这一步没能确认:新建 计时器 10分钟。)」,顶栏「未确认」。
 * 现在:看到别人的计时之后用户答过话、之后没在那一页上点过、再读到的还是原来那个计时(走完时刻对得上),这一笔记成
 * 「用户留着原来的」(superseded,证据 user_kept),由读回证明;用户答完又去点了(要换掉)的不算,照旧要读到新设的。
 * 屏上文字、时刻取自 r1。
 */
class TimerKeptTest {
    private val clock = "com.hihonor.deskclock"
    private var now = 0L
    private val ledger = EffectLedger({ now })
    private var obsId = 0

    private fun read(text: String, place: String = clock) = Observation(ObsKind.Read, text, place = Place.app(place), id = ++obsId, atMs = now)
    private fun running(m: Int, s: Int) = "当前 App:com.hihonor.deskclock\n0 小时${m}分${s}秒\n重置\n铃声\n暂停\n00:%02d:%02d\n闹钟\n世界时钟\n秒表\n计时器".format(m, s)
    private val idle = "当前 App:com.hihonor.deskclock\n59\n00\n01\n1 分钟\n3 分钟\n5 分钟\n10 分钟\n15 分钟\n30 分钟\n重置\n铃声\n开始\n闹钟\n世界时钟\n秒表\n计时器"

    private fun timer() = ledger.record(2, "c2", "phone_set_timer", EffectKind.Create, "计时器 10分钟",
        EffectExpect.Countdown(600, clock), EffectStatus.Dispatched, null, obsId, atMs = now)
    /** 用户在 ask_user 上答了话(分发器记一条 user_said)。 */
    private fun answered() = ledger.noteUserAnswer(++obsId)

    /** r1:派发 → 第一屏 29:08 → 看屏 29:03 → 问用户、答「留着」→ 再读 28:47。 */
    private fun keptRun(): Effect {
        val e = timer()
        now += 437; ledger.noteRead(read(running(29, 8)))
        now += 5_256; ledger.noteRead(read(running(29, 3)))
        now += 15_000; answered()
        now += 965; ledger.noteRead(read(running(28, 47)))
        return e
    }

    @Test fun keptOldTimerIsSettledByReadbackAndNotFlagged() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = keptRun()
        assertEquals(EffectStatus.Superseded, e.status)
        assertEquals(EffectEvidence.USER_KEPT, e.evidence?.by)
        assertEquals(obsId, e.evidence?.obsId)
        // 交回答前不再退回去读,回答末尾不挂「没能确认」
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Pass)
        val a = gate.afterAnswer("原来那个 29 分钟的计时没有动,继续在跑。", child = false)
        assertTrue(a.unconfirmed.toString(), a.unconfirmed.isEmpty())
        assertEquals("原来那个 29 分钟的计时没有动,继续在跑。", a.answer)
        assertEquals(0, ledger.openCount())
        assertEquals("superseded", ledger.records().single().status)
        assertEquals(EffectEvidence.USER_KEPT, ledger.records().single().by)
    }

    // ---------- 该标未确认的照标 ----------

    /** 用户没答过话:还是原来的计时,照旧未确认。 */
    @Test fun noAnswerStaysOpen() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = timer()
        now += 437; ledger.noteRead(read(running(29, 8)))
        now += 20_000; ledger.noteRead(read(running(28, 48)))
        assertEquals(EffectStatus.Dispatched, e.status)
        gate.beforeAnswer(obsId)
        assertEquals(listOf("第2步 新建 计时器 10分钟"), gate.afterAnswer("原来的留着了。", child = false).unconfirmed)
    }

    /** 用户答「换掉」、模型点了重置却没成(旧计时还在):点过就不算留着,照旧未确认。 */
    @Test fun touchedAfterTheAnswerIsNotKept() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = timer()
        now += 437; ledger.noteRead(read(running(29, 8)))
        now += 15_000; answered()
        ledger.noteTimerTouched(clock)
        now += 3_000; ledger.noteRead(read(running(28, 50)))
        assertEquals(EffectStatus.Dispatched, e.status)
        gate.beforeAnswer(obsId)
        assertEquals(listOf("第2步 新建 计时器 10分钟"), gate.afterAnswer("换好了。", child = false).unconfirmed)
    }

    /** 答完先读到旧的(暂记留着),随后去点了重置、设上新的:重新打开,按新设的读回核实。 */
    @Test fun keptThenTouchedReopensAndTheNewTimerVerifies() {
        val e = keptRun()
        assertEquals(EffectStatus.Superseded, e.status)
        ledger.noteTimerTouched(clock)
        assertEquals(EffectStatus.Dispatched, e.status)
        assertNull(e.evidence)
        now += 6_000; ledger.noteRead(read(idle))
        now += 4_000; ledger.noteRead(read(running(9, 58)))
        assertEquals(EffectStatus.DoneVerified, e.status)
    }

    /** 答话在看到别人的计时之前(问的是别的):不算对这件事的回答。 */
    @Test fun answerBeforeTheOldTimerWasSeenDoesNotCount() {
        val e = timer()
        answered()
        now += 437; ledger.noteRead(read(running(29, 8)))
        now += 20_000; ledger.noteRead(read(running(28, 48)))
        assertEquals(EffectStatus.Dispatched, e.status)
    }

    /** 答完读到的不是原来那个(走完时刻对不上,被别人重设过)或在别的 App 里:不算。 */
    @Test fun aDifferentTimerOrAnotherAppIsNotTheKeptOne() {
        val e = timer()
        now += 437; ledger.noteRead(read(running(29, 8)))
        now += 15_000; answered()
        now += 1_000; ledger.noteRead(read(running(25, 0)))
        ledger.noteRead(read(running(28, 52), place = "com.other.video"))
        assertEquals(EffectStatus.Dispatched, e.status)
    }

    // ---------- 先问关卡用的判断 ----------

    @Test fun foreignTimerIsOnlyAnotherRunningCountdownInTheTimersApp() {
        timer()
        now += 437; ledger.noteRead(read(running(29, 8)))
        now += 5_000
        assertEquals(29 * 60 + 3, ledger.foreignTimer(clock, running(29, 3)))
        // 自己这一个(剩得和刚设的对得上)、空闲页、别的 App、没设过计时的 App:都不是
        assertNull(ledger.foreignTimer(clock, running(9, 58)))
        assertNull(ledger.foreignTimer(clock, idle))
        assertNull(ledger.foreignTimer("com.other.video", running(29, 3)))
        assertNull(EffectLedger().foreignTimer(clock, running(29, 3)))
        // 走到 0 的(空闲的「00:00:00」)不算在跑
        assertNull(ledger.foreignTimer(clock, "当前 App:com.hihonor.deskclock\n00:00:00\n开始"))
        // 用户答过话(看到之后)
        assertTrue(!ledger.timerAnswered(clock))
        answered()
        assertTrue(ledger.timerAnswered(clock))
    }
}
