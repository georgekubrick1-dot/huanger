package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.rules.RuleTally
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3/E B5:对账、交还文案、续跑、旧规则下线。8b93 回放(alarm-session-8b93d39b-followup.md)第 3、9、12 轮按账本重放:
 * - 第 3 轮:「1小时40分后提醒我拿衣服。」设了 15:01,没读回就说设好了 → 带「未确认」;
 * - 第 9 轮:从断点继续,16:01 已设好并读回 → 续跑写「别重做」,15:01 的删除没确认 → 写「先看一眼」;
 * - 第 12 轮:「长按列表中这个闹钟删除」用 phone_tap 点进编辑页就说「已删除」→ 退回一次 → 仍没读到列表里消失 → 末尾加句、doubtful。
 */
class EffectReconcileB5Test {
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private var now = 0L
    private var obsId = 0
    private val ledger = EffectLedger({ now })
    private val clock = "com.android.deskclock"

    private fun read(text: String, place: String = clock) = Observation(ObsKind.Read, text, place = Place.app(place), id = ++obsId, atMs = now)

    private fun deleteAlarm(step: Int, time: String) = ledger.record(step, "c$step", "phone_tap", EffectKind.Delete, "闹钟 $time",
        EffectExpect.Absent(time, clock, "闹钟"), EffectStatus.Dispatched, null, obsId, atMs = now)

    private fun setAlarm(step: Int, time: String) = ledger.record(step, "c$step", "phone_set_alarm", EffectKind.Set, "闹钟 $time",
        EffectExpect.Present(time, clock), EffectStatus.Dispatched, null, obsId, atMs = now)

    // 8b93 第 12 轮原句:「长按列表中这个闹钟删除」→ 点了一下进编辑页,回答「已经删除了」
    @Test fun round12TapIntoEditorThenClaimDeleted() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = deleteAlarm(3, "15:01")
        now += 3_000
        ledger.noteRead(read("编辑闹钟\n15:01\n拿衣服\n更多设置\n取消 确定"))   // 编辑页:不是列表页,不算消失
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)       // 退回一次
        now += 3_000
        ledger.noteRead(read("编辑闹钟\n15:01\n拿衣服"))                       // 退回后仍停在编辑页
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))         // 不再退回
        val a = gate.afterAnswer("已经帮你把 15:01 的闹钟删除了。", child = false)
        assertEquals(listOf("第3步 删除 闹钟 15:01"), a.unconfirmed)
        assertTrue(a.answer, a.answer.endsWith("(这一步没能确认:删除 闹钟 15:01。)"))
        assertEquals(EffectStatus.Unconfirmed, e.status)
    }

    // 反例(第 14 轮):长按进多选、删掉后读到闹钟列表里没有 15:01 → 不退回、不加句
    @Test fun round14ListReadBackPasses() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = deleteAlarm(18, "15:01")
        now += 3_000
        ledger.noteRead(read("闹钟\n07:00\n16:01 拿衣服"))
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        val a = gate.afterAnswer("删好了。", child = false)
        assertEquals("删好了。", a.answer)
        assertTrue(a.unconfirmed.isEmpty())
        assertEquals(EffectStatus.DoneVerified, e.status)
    }

    // 8b93 第 3 轮原句:「1小时40分后提醒我拿衣服。」工具回 earlier_alarm_first,没读时钟就说设好了
    @Test fun round3AlarmEarlierFirstBouncesThenUnconfirmed() {
        val gate = EffectGate(ledger) { Tier.On }
        setAlarm(1, "15:01")
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        val a = gate.afterAnswer("好的,15:01 提醒你拿衣服。", child = false)
        assertTrue(a.answer, "这一步没能确认:设置 闹钟 15:01" in a.answer)
        assertEquals(1, a.unconfirmed.size)
    }

    // 发消息读到气泡(过了稳定期)→ 不退回;反例:气泡带「发送失败」→ 退回
    @Test fun sentMessageReadBackDoesNotBounce() {
        val gate = EffectGate(ledger) { Tier.On }
        ledger.record(2, "c2", "phone_tap", EffectKind.Send, "张三", EffectExpect.Present("晚上七点见", "com.tencent.mm"),
            EffectStatus.Dispatched, null, obsId, atMs = now)
        now += 3_000
        ledger.noteRead(read("张三\n晚上七点见\n19:01", "com.tencent.mm"))
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))

        val failed = EffectLedger({ now })
        failed.record(2, "c2", "phone_tap", EffectKind.Send, "张三", EffectExpect.Present("晚上七点见", "com.tencent.mm"),
            EffectStatus.Dispatched, null, obsId, atMs = now)
        now += 3_000
        failed.noteRead(read("晚上七点见\n发送失败", "com.tencent.mm"))
        assertTrue(EffectGate(failed) { Tier.On }.beforeAnswer(obsId) is EffectGate.Before.Bounce)
    }

    // 8b93 第 9 轮:「从断点继续：调整，为什么算错？」上一轮 16:01 已设好并读回、15:01 删除没确认
    @Test fun round9ResumeDoesNotRedoVerified() {
        val done = EffectRecord(1, 1, "phone_set_alarm", "set", "闹钟 16:01", "出现「16:01」", "done_verified", "readback", "16:01", finalRead = true)
        val open = EffectRecord(2, 6, "phone_tap", "delete", "闹钟 15:01", "「15:01」消失", "dispatched")
        val lines = ResumeCarry.effectWrites(listOf(RunEvent.Effects(0, listOf(done, open))))!!
        assertTrue(lines[0], lines[0].startsWith("设置 闹钟 16:01: done and read back") && "do not redo" in lines[0])
        assertTrue(lines[1], lines[1].startsWith("删除 闹钟 15:01: done but not confirmed") && "look at the screen first" in lines[1])
        // 反例:旧记录没有账本快照,返回 null(回落到 doneWrites)
        assertNull(ResumeCarry.effectWrites(listOf(RunEvent.State(0, "x", ""))))
    }

    // 纯查询:账本空,0 次退回,答案原样
    @Test fun pureQueryNeverBounces() {
        val gate = EffectGate(ledger) { Tier.On }
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(0))
        assertEquals("今天晴。", gate.afterAnswer("今天晴。", false).answer)
    }

    // 守卫叫停:on 时失败结局后面接账本四行,列出已做成的;shadow 时结局不变,只给本会用的文案
    @Test fun guardStopHandbackListsWhatWasDone() {
        val e = setAlarm(1, "16:01")
        now += 3_000
        ledger.closeout(obsId)
        ledger.noteRead(read("闹钟\n16:01 拿衣服"))
        assertEquals(EffectStatus.DoneVerified, e.status)
        deleteAlarm(5, "15:01")
        val stop = TaskState.Failed("已安全停止(same_spot):在同一个页面上反复操作。", FailKind.Guard)
        val on = EffectHandback.apply(stop, ledger, Tier.On, "时钟 第 9 步", clock = false)
        val reason = (on.end as TaskState.Failed).reason
        assertTrue(reason, reason.startsWith("已安全停止(same_spot)"))
        assertTrue(reason, "已做成并确认:设置 闹钟 16:01" in reason && "已经做了但没能确认:删除 闹钟 15:01" in reason && "停在:时钟 第 9 步" in reason)
        val shadow = EffectHandback.apply(stop, ledger, Tier.Shadow, "时钟 第 9 步", clock = false)
        assertEquals(stop, shadow.end)
        assertTrue(shadow.would!!.contains("已做成并确认:设置 闹钟 16:01"))
        // 时钟交还:写死的「没有保存任何闹钟;原来的日程提醒保留着」整段换成账本四行(16:01 已经存进去了,原句是假的)
        val clockEnd = TaskState.Failed("在时钟里操作了 16 步还没设好闹钟，晃儿先停在这里，没有保存任何闹钟；原来的日程提醒保留着。", FailKind.Guard)
        val c = (EffectHandback.apply(clockEnd, ledger, Tier.On, "时钟 第 16 步", clock = true).end as TaskState.Failed).reason
        assertFalse(c, "没有保存任何闹钟" in c)
        assertTrue(c, c.startsWith("已做成并确认:设置 闹钟 16:01"))
        // 反例:模型自己放弃、账本空、off 档都不动结局
        val gaveUp = TaskState.Failed("做不到", FailKind.GaveUp)
        assertEquals(gaveUp, EffectHandback.apply(gaveUp, ledger, Tier.On, "x", false).end)
        assertEquals(stop, EffectHandback.apply(stop, EffectLedger(), Tier.On, "x", false).end)
        assertEquals(stop, EffectHandback.apply(stop, ledger, Tier.Off, "x", false).end)
    }

    // F3/E B7:e.handback=on 时时钟交还用不下结论的文案(账本空时也不说「没有保存任何闹钟」「闹钟还在」);shadow、off 照旧用原文
    @Test fun clockHandbackCopyOnTierMakesNoClaim() {
        fun body(k: String) = ai.xianhuang.agent.core.prompt.Prompts.fill(ai.xianhuang.agent.core.prompt.Prompts.read("body/$k.md"), mapOf("steps" to 16))
        val set = body("clock_screen_handback_unconfirmed")
        val del = body("clock_screen_handback_delete_unconfirmed")
        assertFalse(set, "没有保存任何闹钟" in set)
        assertFalse(del, "闹钟还在。" in del)
        assertTrue(set, "闹钟列表为准" in set && "16 步" in set)
        assertTrue(del, "闹钟列表为准" in del)
        // 反例:旧文案(shadow、off 档仍用)带着写死的结论
        assertTrue("没有保存任何闹钟" in body("clock_screen_handback"))
        assertTrue("闹钟还在" in body("clock_screen_handback_delete"))
        // 账本空时 on 档 EffectHandback 不动结局,用的就是这份文案
        val end = TaskState.Failed(set, FailKind.Guard)
        assertEquals(end, EffectHandback.apply(end, EffectLedger(), Tier.On, "时钟 第 16 步", clock = true).end)
    }

    // 旧规则一致性:shadow 下旧规则照常生效并记一致性;on 下账本能替代的那次不再生效;账本替代不了的旧规则照旧
    @Test fun retiredGuardsShadowOnOff() {
        val seen = mutableListOf<String>()
        fun retire(t: Tier) = EffectRetire(ledger, { t }, { seen += it })
        // 本轮没有闹钟条目:回答说「闹钟设好了」,账本替代不了 → 各档都照旧拦
        assertTrue(retire(Tier.On).keep(EffectRetire.Guard.AlarmClaim, true))
        setAlarm(1, "08:00")
        val tally = RuleTally()
        RuleTally.using(tally) {
            assertTrue(retire(Tier.Shadow).keep(EffectRetire.Guard.AlarmClaim, true))   // shadow:照旧
            assertFalse(retire(Tier.On).keep(EffectRetire.Guard.AlarmClaim, true))      // on:交给对账
            assertTrue(retire(Tier.Off).keep(EffectRetire.Guard.AlarmClaim, true))      // off:照旧
        }
        assertEquals(1, tally.shadows(EffectSwitches.RETIRE_SCENE_GUARDS))
        assertEquals(1, tally.hits(EffectSwitches.RETIRE_SCENE_GUARDS))
        assertTrue(seen.toString(), "alarm_claim:old=true,ledger=true" in seen)
        // 反例:旧规则没判,on 下也不会凭空生效
        assertFalse(retire(Tier.On).keep(EffectRetire.Guard.AlarmClaim, false))
        // AgendaClaim 只在没有删除条目时运行:没有删除条目 → on 也照旧
        assertTrue(retire(Tier.On).keep(EffectRetire.Guard.AgendaClaim, true))
        deleteAlarm(2, "07:00")
        assertFalse(retire(Tier.On).keep(EffectRetire.Guard.AgendaClaim, true))
        // SubmitTruth:没有下单、提交、付款条目 → 照旧;有了 → on 交给账本
        assertTrue(retire(Tier.On).keep(EffectRetire.Guard.SubmitTruth, true))
        ledger.record(3, "c3", "phone_tap", EffectKind.Order, "提交订单", EffectExpect.Present("待付款"), EffectStatus.Dispatched, null, obsId)
        assertFalse(retire(Tier.On).keep(EffectRetire.Guard.SubmitTruth, true))
        // L-9:「把明天那个闹钟改到 8 点」能开时钟——on 不再拦
        assertFalse(retire(Tier.On).keep(EffectRetire.Guard.ClockLaunch, true))
        assertTrue(retire(Tier.Shadow).keep(EffectRetire.Guard.ClockLaunch, true))
        // L-10:账本核实过的 phone_set_alarm 在 on 下算本轮设成;shadow 照旧
        assertFalse(retire(Tier.On).alarmSet(false))
        now += 3_000
        ledger.noteRead(read("闹钟\n08:00"))
        assertTrue(retire(Tier.On).alarmSet(false))
        assertFalse(retire(Tier.Shadow).alarmSet(false))
    }

    // ReminderReply:只有 schedule_task / plan_add 条目核实过才替代;反例:没核实 → 照旧
    @Test fun reminderReplyNeedsVerifiedEntry() {
        val r = EffectRetire(ledger, { Tier.On })
        val e = ledger.record(1, "c1", "plan_add", EffectKind.Create, "拿衣服", EffectExpect.StoreId("agenda", "a1"),
            EffectStatus.Dispatched, null, obsId)
        assertTrue(r.keep(EffectRetire.Guard.ReminderReply, true))
        // e-on:核实过也不替代——账本判不了「本次新建的被说成核对过已有的」,旧规则照旧生效
        e.status = EffectStatus.DoneVerified
        assertTrue(r.keep(EffectRetire.Guard.ReminderReply, true))
        assertFalse(r.keep(EffectRetire.Guard.ReminderReply, false))
    }

    // 压缩摘要:e.ledger=on 时从账本取,四态照账本写、最多 6 条;shadow(默认)和账本空时回落旧逻辑
    @Test fun compressorReadsLedgerWhenOn() {
        repeat(8) { setAlarm(it + 1, "0${it}:00") }
        Rules.overrides = { mapOf(EffectSwitches.LEDGER to Tier.Shadow) }
        assertNull(WriteLedger.fromLedger(ledger))                           // shadow:照旧
        Rules.overrides = { mapOf(EffectSwitches.LEDGER to Tier.On) }
        val lines = WriteLedger.fromLedger(ledger)!!
        assertEquals(WriteLedger.MAX_WRITES, lines.size)
        assertTrue(lines.last(), lines.last().startsWith("Step 8 phone_set_alarm(闹钟 07:00)") && lines.last().endsWith("not read back yet"))
        assertNull(WriteLedger.fromLedger(EffectLedger()))
    }
}
