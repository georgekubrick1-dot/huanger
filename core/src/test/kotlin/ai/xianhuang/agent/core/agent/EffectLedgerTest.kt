package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.rules.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 写操作账本(E)的核实时序:动作前的读回不算、附带屏没过稳定期不算、交回答前要再读一次;匹配规则;交还文案金样;
 * 对账退回最多一次;影子档不改变行为。
 */
class EffectLedgerTest {
    private var now = 0L
    private val ledger = EffectLedger({ now })
    private var obsId = 0

    private fun read(text: String, place: String = "com.android.settings", kind: ObsKind = ObsKind.Read, at: Long = now) =
        Observation(kind, text, place = Place.app(place), id = ++obsId, atMs = at)

    private fun rotate(mark: Int = obsId) = ledger.record(5, "c5", "settings_set", EffectKind.Set, "自动旋转",
        EffectExpect.Value("自动旋转", "关"), EffectStatus.Dispatched, null, mark, atMs = now)

    /** T6(R2-12):动作词和对象一样时只写一次(不出「删除 删除」)。 */
    @Test fun whatDoesNotRepeatTheVerb() {
        val e = ledger.record(3, "c3", "plan_add", EffectKind.Delete, "删除", EffectExpect.None, EffectStatus.Dispatched, null, obsId, atMs = now)
        assertEquals("删除", e.what)
        assertEquals("设置 自动旋转", rotate().what)
    }

    /** 先设成 ignore、读回对了,再按用户说的改回 allow:只剩后一笔要核对;换一个应用的同一项各算各的。 */
    @Test fun settingTheSameThingBackReplacesTheVerifiedOne() {
        fun set(pkg: String, value: String, status: EffectStatus = EffectStatus.DoneVerified) = ledger.record(3, "c", "phone_system_command", EffectKind.Set,
            "$pkg RUN_ANY_IN_BACKGROUND", EffectExpect.Value("RUN_ANY_IN_BACKGROUND", value), status, EffectEvidence("readback", value), obsId, atMs = now)
        val first = set("a.b", "ignore")
        val other = set("c.d", "ignore")
        val failed = set("a.b", "allow", EffectStatus.Failed)
        assertEquals("没改成,前一笔照旧要核对", EffectStatus.DoneVerified, first.status)
        val back = set("a.b", "allow")
        assertEquals(EffectStatus.Superseded, first.status)
        assertEquals(EffectStatus.DoneVerified, other.status)
        assertEquals(EffectStatus.Failed, failed.status)
        assertEquals(listOf(other, back), ledger.unsettled())
    }

    /** 前一笔没读回过:不能因为后来又设了一次就当它做成了。 */
    @Test fun anUnverifiedEarlierSettingIsNotReplaced() {
        val e = rotate()
        ledger.record(6, "c6", "settings_set", EffectKind.Set, "自动旋转", EffectExpect.Value("自动旋转", "开"), EffectStatus.Dispatched, null, obsId, atMs = now)
        assertEquals(EffectStatus.Dispatched, e.status)
    }

    @Test fun readBeforeTheActionDoesNotCount() {
        val before = read("自动旋转 关")            // 动作之前就读到过「关」(编号 ≤ mark)
        val e = rotate()
        now += 10_000
        ledger.noteRead(before.copy(atMs = now))     // 同一条旧读取再送一次:编号不大于 mark,不算
        assertEquals(EffectStatus.Dispatched, e.status)
        ledger.noteRead(read("自动旋转 关"))
        assertEquals(EffectStatus.DoneVerified, e.status)
    }

    @Test fun attachedScreenBeforeSettleDoesNotCount() {
        val e = rotate()
        now += EffectLedger.SETTLE_MIN_MS - 1
        ledger.noteRead(read("自动旋转 关"))         // 动作结果附带的那一屏,还没过稳定期
        assertEquals(EffectStatus.Dispatched, e.status)
        now += 1
        ledger.noteRead(read("自动旋转 关"))
        assertEquals(EffectStatus.DoneVerified, e.status)
    }

    // base137 关自动旋转:写完当场读回是对的,约 14 秒后被系统改回。写完那一刻的读回不能当最终结论
    @Test fun answerNeedsAReadAfterCloseout() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = rotate()
        now += 3_000
        ledger.noteRead(read("自动旋转 关"))
        assertEquals(EffectStatus.DoneVerified, e.status)
        assertNull(e.finalObsId)
        now += 14_000
        // 交回答:当场读回不算最终结论,退回一次
        val b = gate.beforeAnswer(obsId)
        assertTrue(b is EffectGate.Before.Bounce)
        // 退回后再读,系统已经改回「开」:没对上,交回答时标未确认并附句
        ledger.noteRead(read("自动旋转 开"))
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        val a = gate.afterAnswer("已经帮你关掉自动旋转了。", child = false)
        assertEquals(listOf("第5步 设置 自动旋转"), a.unconfirmed)
        assertTrue(a.answer, a.answer.endsWith("(这一步没能确认:设置 自动旋转。)"))
        assertEquals(EffectStatus.Unconfirmed, e.status)
    }

    @Test fun readAfterCloseoutSettlesIt() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = rotate()
        now += 3_000
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        now += 1_000
        ledger.noteRead(read("自动旋转 关"))
        assertEquals(obsId, e.finalObsId)
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        val a = gate.afterAnswer("关好了。", child = false)
        assertTrue(a.unconfirmed.isEmpty())
        assertEquals("关好了。", a.answer)
    }

    @Test fun bouncesAtMostOnce() {
        val gate = EffectGate(ledger) { Tier.On }
        rotate()
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        // 退回后什么也没读,再交:不再退回
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        assertTrue(gate.bounced)
    }

    @Test fun shadowChangesNothing() {
        val gate = EffectGate(ledger) { Tier.Shadow }
        val e = rotate()
        val b = gate.beforeAnswer(obsId)
        assertTrue(b is EffectGate.Before.Shadow)       // 只记「本会退回」
        val a = gate.afterAnswer("关好了。", child = false)
        assertEquals("关好了。", a.answer)              // 不加句
        assertTrue(a.unconfirmed.isEmpty())
        assertFalse(a.applied)
        assertTrue(a.wouldAppend!!.contains("自动旋转"))
        assertEquals(EffectStatus.Dispatched, e.status) // 不改账
    }

    @Test fun offDoesNothingAndPureReadsNeverBounce() {
        rotate()
        val off = EffectGate(ledger) { Tier.Off }
        assertEquals(EffectGate.Before.Pass, off.beforeAnswer(obsId))
        // 反例:纯查询(账本空)0 次退回
        val empty = EffectGate(EffectLedger({ now })) { Tier.On }
        assertEquals(EffectGate.Before.Pass, empty.beforeAnswer(0))
        assertEquals("答案", empty.afterAnswer("答案", false).answer)
    }

    @Test fun noExpectIsUnconfirmedWithoutBounce() {
        val gate = EffectGate(ledger) { Tier.On }
        ledger.record(2, "c2", "biz_order", EffectKind.Order, "外卖订单", EffectExpect.None, EffectStatus.Dispatched, null, obsId)
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        val a = gate.afterAnswer("下好了。", child = true)  // 子任务不加句
        assertEquals("下好了。", a.answer)
        assertEquals(1, a.unconfirmed.size)
    }

    @Test fun selfStoreNeedsNoReread() {
        val gate = EffectGate(ledger) { Tier.On }
        ledger.record(1, "c1", "memory_save", EffectKind.Create, "记忆", EffectExpect.StoreId("memory", "m1"),
            EffectStatus.DoneVerified, EffectEvidence("store_id", "m1"), obsId)
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
    }

    @Test fun matching() {
        val chat = "com.tencent.mm"
        fun m(x: EffectExpect, text: String, place: String = chat, kind: ObsKind = ObsKind.Read) =
            EffectLedger.matches(x, read(text, place, kind))
        assertTrue(m(EffectExpect.Present("晚上七点见", chat), "张三\n晚上七点见\n12:01"))
        // 发送失败的气泡带红叹号不算
        assertFalse(m(EffectExpect.Present("晚上七点见", chat), "晚上七点见 !"))
        assertFalse(m(EffectExpect.Present("晚上七点见", chat), "晚上七点见\n发送失败"))
        assertFalse(m(EffectExpect.Present("晚上七点见", chat), "晚上七点见", place = "com.other"))
        // Absent 要在同一张列表页读到且不含
        val list = EffectExpect.Absent("07:30", "com.android.deskclock", "闹钟")
        assertTrue(m(list, "闹钟\n08:00\n09:00", "com.android.deskclock"))
        assertFalse(m(list, "闹钟\n07:30\n08:00", "com.android.deskclock"))
        assertFalse(m(list, "计时器 00:05", "com.android.deskclock"))
        assertFalse(m(list, "闹钟\n08:00", "com.android.deskclock", ObsKind.Output))
        assertTrue(m(EffectExpect.Value("自动旋转", "关"), "显示\n自动旋转 关"))
        assertFalse(m(EffectExpect.Value("自动旋转", "关"), "自动旋转 开\n关于手机"))
        assertFalse(m(EffectExpect.None, "随便"))
    }

    @Test fun factsAreNotReads() {
        val e = rotate()
        now += 10_000
        ledger.noteRead(read("自动旋转 关", kind = ObsKind.Fact))
        assertEquals(EffectStatus.Dispatched, e.status)
    }

    @Test fun handbackGolden() {
        ledger.record(1, "a", "phone_set_alarm", EffectKind.Set, "闹钟 07:30", EffectExpect.Value("07:30", "开"), EffectStatus.Dispatched, null, 0)
        ledger.record(2, "b", "memory_save", EffectKind.Create, "记忆 咖啡", EffectExpect.StoreId("memory", "m1"),
            EffectStatus.DoneVerified, EffectEvidence("store_id", "m1"), 0)
        ledger.record(3, "c", "phone_compose_sms", EffectKind.Send, "短信 张三", EffectExpect.None, EffectStatus.Failed, null, 0)
        assertEquals("已做成并确认:新建 记忆 咖啡\n已经做了但没能确认:设置 闹钟 07:30\n没做成:发送 短信 张三\n停在:时钟 第 3 步",
            ledger.handback("时钟 第 3 步"))
        // 反例:没有写操作的任务不编造已做成的
        assertEquals("已做成并确认:无\n已经做了但没能确认:无\n没做成:无\n停在:首页", EffectLedger().handback("首页"))
    }

    @Test fun expectJsonRoundTrip() {
        for (x in listOf(EffectExpect.Present("a", "p"), EffectExpect.Absent("b", "p", "l"), EffectExpect.Value("k", "v"),
            EffectExpect.StoreId("s", "i"), EffectExpect.None))
            assertEquals(x, EffectExpect.of(x.toJson(EffectKind.Send)))
        assertEquals(EffectKind.Send, EffectExpect.kindOf(EffectExpect.None.toJson(EffectKind.Send)))
        assertEquals(EffectExpect.None, EffectExpect.of(null))
    }
}
