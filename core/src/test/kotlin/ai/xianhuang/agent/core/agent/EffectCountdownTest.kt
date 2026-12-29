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
 * 计时器按剩余时长读回([EffectExpect.Countdown],0.7.3.8 线 α 第 3 条)。0.7.3.7 R1 问题 3(荣耀 AGI-AN00 时钟):
 * phone_set_timer 期望写的是标签「10分钟计时」「泡面」,荣耀计时页只显示「0 小时9分58秒」「00:09:58」,
 * 模型已经读回倒计时,结局仍是 unverified,回答末尾挂着「(这一步没能确认:新建 10分钟计时。)」。
 * 屏上文字取自那几次运行(honor_s5-new_r1、honor_n5-label_r1、honor_s5-old_r2/r9)。
 */
class EffectCountdownTest {
    private val clock = "com.hihonor.deskclock"
    private var now = 0L
    private val ledger = EffectLedger({ now })
    private var obsId = 0

    private fun read(text: String, place: String = clock) = Observation(ObsKind.Read, text, place = Place.app(place), id = ++obsId, atMs = now)

    private fun timer(seconds: Int) = ledger.record(2, "c2", "phone_set_timer", EffectKind.Create, "计时器 ${EffectExpect.span(seconds)}",
        EffectExpect.Countdown(seconds, clock), EffectStatus.Dispatched, null, obsId, atMs = now)

    private val idle = "当前 App:com.hihonor.deskclock\n59\n00\n01\n1 分钟\n1\n分钟\n3 分钟\n3\n5 分钟\n5\n10 分钟\n10\n15 分钟\n15\n30 分钟\n30\n重置\n铃声\n开始\n闹钟\n世界时钟\n秒表\n计时器"
    private fun running(h: Int, m: Int, s: Int) = "当前 App:com.hihonor.deskclock\n$h 小时${m}分${s}秒\n重置\n铃声\n暂停\n%02d:%02d:%02d\n闹钟\n世界时钟\n秒表\n计时器".format(h, m, s)

    @Test fun honorRemainingTimeConfirmsTheTimer() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = timer(600)
        now += 52; ledger.noteRead(read(idle))                    // 打开计时页那一屏:还没开始
        now += 1_900; ledger.noteRead(read(idle))
        now += 4_400; ledger.noteRead(read(running(0, 9, 58)))   // 点了「10 分钟」之后 +6.4s
        assertEquals(EffectStatus.DoneVerified, e.status)
        assertEquals(obsId, e.finalObsId)
        val a = gate.afterAnswer("10 分钟计时器已经在倒计时了。", child = false)
        assertTrue(a.unconfirmed.toString(), a.unconfirmed.isEmpty())
        assertEquals("10 分钟计时器已经在倒计时了。", a.answer)
    }

    @Test fun ocrColonFormAndFiveMinuteLabelledTimer() {
        val e = timer(300)
        now += 6_500
        ledger.noteRead(read("当前 App:com.hihonor.deskclock\n重置\n暂停\n屏幕可见文字(OCR):\n00:04:58"))
        assertEquals(EffectStatus.DoneVerified, e.status)
        assertEquals(listOf(598), ClockTime.remainingSeconds("0 小时9分58秒"))
        assertEquals(listOf(5400), ClockTime.remainingSeconds("1:30:00"))
    }

    @Test fun otherTimersPresetButtonsAndClockTimesDoNotCount() {
        // 用户自己开的 30 分钟计时(剩 29:18):比设的还多,不是这一个
        val a = timer(600); now += 5_000; ledger.noteRead(read(running(0, 29, 18)))
        assertEquals(EffectStatus.Dispatched, a.status)
        // 上一题留下的 10 分钟计时(+4s 时剩 9:15):少得不像刚设的
        val b = timer(600); now += 4_000; ledger.noteRead(read(running(0, 9, 15)))
        assertEquals(EffectStatus.Dispatched, b.status)
        // 空闲页上的预设按钮「10 分钟」:没有剩余时长(以前标签「10分钟」会把它当成设上)
        val c = timer(600); now += 7_400; ledger.noteRead(read(idle))
        assertEquals(EffectStatus.Dispatched, c.status)
        // 两段的「09:58」不认(和状态栏、闹钟上的时刻分不开);带毫秒的秒表不认;别的 App 里读到的不认
        val d = timer(600); now += 3_000
        ledger.noteRead(read("09:58\n计时器"))
        ledger.noteRead(read("秒表\n00:09:58.12"))
        ledger.noteRead(read(running(0, 9, 57), place = "com.other"))
        assertEquals(EffectStatus.Dispatched, d.status)
        assertEquals(emptyList<Int>(), ClockTime.remainingSeconds("09:58\n00:09:58.12\n10 分钟"))
    }

    @Test fun anOlderTimerThatWasAlreadyRunningIsNotTakenForTheNewOne() {
        // 派发后第一屏就有一个剩 10:20 的计时在跑(比 10 分钟还多,不可能是这次设的);30 秒后它走到 9:50,落进了区间,也不算
        val e = timer(600)
        now += 1_000; ledger.noteRead(read(running(0, 10, 20)))
        now += 30_000; ledger.noteRead(read(running(0, 9, 50)))
        assertEquals(EffectStatus.Dispatched, e.status)
        // 模型重置后在 +15s 设上了新的,+31s 读到剩 9:44:和旧的走完时刻差了 6 秒,是新设的
        ledger.noteRead(read(running(0, 9, 44)))
        assertEquals(EffectStatus.DoneVerified, e.status)
    }

    @Test fun nothingReadStaysOpen() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = timer(600)
        now += 3_000
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        val a = gate.afterAnswer("设好了。", child = false)
        assertEquals(listOf("第2步 新建 计时器 10分钟"), a.unconfirmed)
        assertNull(e.finalObsId)
    }
}
