package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.rules.Tier
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 写操作账本里工具声明了「期望是一个时刻」的那几笔([EffectExpect.Present.clock],现在只有 phone_set_alarm)按时刻比([ClockTime]),不逐字找。
 * 0.7.3.4 荣耀真机回归问题 1:建好的闹钟读回「凌晨3:42」,期望「03:42」对不上,回答末尾追加「这一步没能确认:新建 03:42」。
 * 没声明的照旧逐字比:用户打的字、计时器标签、日历标题正好是「15:30」时不走时刻比对(发送失败的检查不能被跳过)。
 */
class EffectClockExpectTest {
    private val app = "com.hihonor.deskclock"
    private val chat = "com.tencent.mm"
    private var now = 0L
    private val ledger = EffectLedger({ now })
    private var obsId = 0

    private fun read(text: String, place: String = app, kind: ObsKind = ObsKind.Read) =
        Observation(kind, text, place = Place.app(place), id = ++obsId, atMs = now)

    private fun m(x: EffectExpect, text: String, place: String = app, kind: ObsKind = ObsKind.Read) =
        EffectLedger.matches(x, read(text, place, kind))

    /** phone_set_alarm 记下的那一笔:期望时钟 App 里读到这个时刻(声明了按时刻比)。 */
    private fun alarm(step: Int, time: String, verified: Boolean = false) = ledger.record(step, "c$step", "phone_set_alarm", EffectKind.Create, time,
        EffectExpect.Present(time, app, clock = true), if (verified) EffectStatus.DoneVerified else EffectStatus.Dispatched,
        if (verified) EffectEvidence(EffectEvidence.PROVIDER, "系统的下一个闹钟 $time") else null, obsId, atMs = now)

    @Test fun presentTimeMatchesTwelveHourWritings() {
        val x = EffectExpect.Present("03:42", app, clock = true)
        for (s in listOf("闹钟\n凌晨3:42\nhn测试，不重复", "凌晨 3:42 hn测试，不重复", "3:42 AM\nAlarm", "03:42\n闹钟", "3:42", "上午 3:42"))
            assertTrue(s, m(x, s))
        // 不错认:下午的、别的钟点、带秒的钟、读不准的
        for (s in listOf("下午3:42", "3:42 PM", "13:42", "15:42", "凌晨3:41", "凌晨3:42:10", "03:42:10", "下午\n3:42", "凌晨\n3:42",
            "下午 5:00 闹钟\n3:42", "下午03:42"))
            assertFalse(s, m(x, s))
        // 只认这个 App 里读到的
        assertFalse(m(x, "凌晨3:42", place = "com.other"))
        // 下午的期望
        val pm = EffectExpect.Present("15:42", app, clock = true)
        for (s in listOf("下午3:42", "3:42 PM", "15:42", "下午 3:42 开会")) assertTrue(s, m(pm, s))
        for (s in listOf("3:42", "03:42", "凌晨3:42", "3:42 AM")) assertFalse(s, m(pm, s))
    }

    @Test fun nonTimeExpectsStillCompareLiterally() {
        // 期望不是整段一个时刻的照旧逐字找:不因为屏上有同一时刻的另一种写法而算出现
        assertTrue(m(EffectExpect.Present("03:42 起床", app), "闹钟\n03:42 起床"))
        assertFalse(m(EffectExpect.Present("03:42 起床", app), "闹钟\n凌晨3:42 起床"))
        assertTrue(m(EffectExpect.Present("起床", app), "凌晨3:42\n起床"))
        // 声明了按时刻比、文字却不是时刻(不该出现):退回逐字比,不因此什么都对不上
        assertTrue(m(EffectExpect.Present("起床", app, clock = true), "凌晨3:42\n起床"))
        // 设置项(Value)不按时刻比
        assertTrue(m(EffectExpect.Value("勿扰开始", "22:00"), "勿扰开始 22:00"))
        assertFalse(m(EffectExpect.Value("勿扰开始", "22:00"), "勿扰开始 晚上10:00"))
    }

    // 反例 1:整条消息正好是一个时刻(回一句「15:30」)。期望是用户打的字,没声明按时刻比:
    // 气泡后面带发送失败标记的不能确认(不能因为文字长得像时刻就跳过这道检查,把没发出去的标成已确认)
    @Test fun messageThatIsATimeStillChecksSendFailure() {
        val x = EffectExpect.Present("15:30", chat)
        assertTrue(m(x, "张三\n15:30\n下午 3:30", chat))
        for (s in listOf("张三\n15:30 !", "张三\n15:30\n发送失败", "张三\n15:30 重发", "张三\n15:30\n未发送"))
            assertFalse(s, m(x, s, chat))
        // 也不因为屏上有同一时刻的另一种写法(时间戳「下午3:30」)算发出去了
        assertFalse(m(x, "张三\n下午3:30", chat))
        assertFalse(m(x, "张三\n3:30 PM", chat))
        // 走一遍账本:失败的气泡读多少次都不确认,正常气泡才确认
        val e = ledger.record(4, "c4", "phone_tap", EffectKind.Send, "「15:30」", x, EffectStatus.Dispatched, null, obsId, atMs = now)
        now += 5_000
        ledger.noteRead(read("张三\n15:30 !", chat))
        ledger.noteRead(read("张三\n15:30\n发送失败", chat))
        assertEquals(EffectStatus.Dispatched, e.status)
        ledger.noteRead(read("张三\n15:30", chat))
        assertEquals(EffectStatus.DoneVerified, e.status)
    }

    // 反例 2:聊天页上有带上下午的时间戳,消息「3:30」发出去了照旧能确认(逐字比;按时刻比会把它算成读不准)
    @Test fun messageOnAChatPageWithPeriodTimestampsStillConfirms() {
        val x = EffectExpect.Present("3:30", chat)
        assertTrue(m(x, "张三\n下午 3:28\n几点到\n3:30", chat))
        assertTrue(m(x, "张三\n下午 3:28\n3:30\n下午 3:31\n好", chat))
        assertTrue(m(EffectExpect.Present("15:30", chat), "张三\n下午 3:28\n15:30", chat))
        // 分享、短信、网页输入的期望不带 App 时同理
        assertTrue(m(EffectExpect.Present("3:30"), "上午 9:00\n3:30", "com.android.mms"))
    }

    // 反例 3:计时器标签(日历标题同理)正好是「03:42」:按原来的逐字规则走,一个字不差
    @Test fun timerLabelThatLooksLikeATimeComparesLiterally() {
        val x = EffectExpect.Present("03:42", app)
        assertTrue(m(x, "计时器\n03:42\n00:04:59"))
        assertTrue(m(x, "计时器\n下午 5:00\n03:42"))      // 别处有上下午标记也不影响
        assertTrue(m(x, "下午03:42"))                       // 原来的逐字规则就认,保持不变
        assertFalse(m(x, "计时器\n凌晨3:42"))               // 逐字找不到
        assertFalse(m(x, "计时器\n3:42 AM"))
        assertFalse(m(x, "计时器\n03:42", place = "com.other"))
    }

    @Test fun clockFlagTravelsInJsonAndDefaultsOff() {
        val x = EffectExpect.Present("03:42", app, clock = true)
        val j = x.toJson(EffectKind.Create)
        assertEquals(JsonPrimitive(true), j["clock"])
        assertEquals(x, EffectExpect.of(j))
        assertEquals("出现「03:42」", x.describe())
        // 关着时不写出;没有这个字段的(以前的记录、别的工具)解析出来是关
        val off = EffectExpect.Present("03:42", app)
        assertNull(off.toJson(EffectKind.Create)["clock"])
        assertEquals(off, EffectExpect.of(off.toJson(EffectKind.Create)))
        assertEquals(off, EffectExpect.of(buildJsonObject { put("type", "present"); put("text", "03:42"); put("place", app) }))
        // 只认明写的 true
        assertEquals(off, EffectExpect.of(buildJsonObject { put("type", "present"); put("text", "03:42"); put("place", app); put("clock", false) }))
        assertEquals(off, EffectExpect.of(buildJsonObject { put("type", "present"); put("text", "03:42"); put("place", app); put("clock", "true") }))
        // 「消失」没有这个标记
        assertNull(EffectExpect.Absent("03:42", app).toJson()["clock"])
    }

    @Test fun absentTimeNeedsEveryPossibleWritingGone() {
        val x = EffectExpect.Absent("03:42", app)
        assertTrue(m(x, "闹钟\n早上7:00\n上午9:00"))
        assertTrue(m(x, "闹钟\n下午3:42"))                 // 读得准是 15:42,不是它
        // 还在(换了写法)、或读不准可能还在:不算消失
        for (s in listOf("闹钟\n凌晨3:42", "闹钟\n3:42 AM", "闹钟\n03:42", "闹钟\n下午\n3:42", "闹钟\n下午 5:00\n3:42", "闹钟\n上午 3:42 PM"))
            assertFalse(s, m(x, s))
        // 逐字找得到的照旧不算消失(比原来只严不松)
        assertFalse(m(EffectExpect.Absent("3:42", app), "闹钟\n13:42"))
        // 别的 App、不是读屏的照旧不算
        assertFalse(m(x, "闹钟\n早上7:00", place = "com.other"))
        assertFalse(m(x, "闹钟\n早上7:00", kind = ObsKind.Output))
    }

    // 荣耀 hn-C1:建 03:41、03:42 两个闹钟,03:41 是系统的下一个闹钟(工具自核),03:42 要靠读时钟列表
    @Test fun honorTwoAlarmsAreBothConfirmedFromTheList() {
        val gate = EffectGate(ledger) { Tier.On }
        val first = alarm(1, "03:41", verified = true)
        val second = alarm(2, "03:42")
        now += 5_000
        ledger.noteRead(read("当前 App:$app\n闹钟\n凌晨 3:41 hn测试，不重复\n凌晨\n3:41\nhn测试，不重复\n凌晨 3:42 hn测试，不重复\n3:42\n早上 7:00 闹钟，不重复"))
        assertEquals(EffectStatus.DoneVerified, second.status)
        assertEquals("readback", second.evidence?.by)
        assertNotNull(second.finalObsId)
        assertNotNull(first.finalObsId)
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        val a = gate.afterAnswer("两个闹钟都建好了。", child = false)
        assertEquals("两个闹钟都建好了。", a.answer)
        assertTrue(a.unconfirmed.isEmpty())
        assertEquals(0, ledger.openCount())
    }

    // 反例:03:42 其实没建上,列表里只有一个原来就有的下午 3:42 —— 照旧退回一次,仍对不上就标未确认
    @Test fun afternoonAlarmDoesNotConfirmTheMorningOne() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = alarm(2, "03:42")
        now += 5_000
        ledger.noteRead(read("闹钟\n下午 3:42 午休，不重复\n早上 7:00 闹钟，不重复"))
        assertEquals(EffectStatus.Dispatched, e.status)
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        now += 3_000
        ledger.noteRead(read("闹钟\n下午 3:42 午休，不重复\n早上 7:00 闹钟，不重复"))
        assertNull(e.finalObsId)
        val a = gate.afterAnswer("闹钟建好了。", child = false)
        assertEquals(listOf("第2步 新建 03:42"), a.unconfirmed)
        assertTrue(a.answer, a.answer.endsWith("(这一步没能确认:新建 03:42。)"))
        assertEquals(EffectStatus.Unconfirmed, e.status)
    }

    // 反例:附带屏没过稳定期、动作之前读到的,写法对得上也不算(时序规则没变)
    @Test fun timingRulesStillApply() {
        ledger.noteRead(read("闹钟\n凌晨3:42"))
        val e = alarm(2, "03:42")
        now += EffectLedger.SETTLE_MIN_MS - 1
        ledger.noteRead(read("闹钟\n凌晨3:42"))
        assertEquals(EffectStatus.Dispatched, e.status)
        now += 1
        ledger.noteRead(read("闹钟\n凌晨3:42", kind = ObsKind.Fact))
        assertEquals(EffectStatus.Dispatched, e.status)
        ledger.noteRead(read("闹钟\n凌晨3:42"))
        assertEquals(EffectStatus.DoneVerified, e.status)
    }
}
