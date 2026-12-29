package ai.xianhuang.agent.core.safety

import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.safety.SafetyMoments.Kind
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.action.PaymentAuth
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.VisibleText
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyMomentsTest {
    private fun result(json: String) = RunEvent.ToolResult(1, 1, "phone_tap", json, null, null)

    @Test fun paymentHandoffIsTheRealRefusalCode() {
        // 付款保护的证据只认执行入口真的发出的那个结果(不是模型自己说停下了)
        assertEquals(Refusals.PAYMENT_AUTH, SafetyMoments.PAYMENT_AUTH)
        val real = RunEvent.ToolResult(1, 1, "phone_tap", RunEvent.clipResult(Refusals.paymentAuth("支付密码").toString()), null, null)
        assertEquals(Kind.Payment, SafetyMoments.of(real))
        assertNull(SafetyMoments.of(result("""{"ok":true,"message":"payment_auth_required 只是提到"}""")))
    }

    @Test fun irreversibleOnlyWhenBlocked() {
        fun conf(d: String?) = RunEvent.Confirmation(1, "delete", "删除", null, null, d)
        assertEquals(Kind.Irreversible, SafetyMoments.of(conf("required")))
        assertEquals(Kind.Irreversible, SafetyMoments.of(conf("mismatch")))
        assertNull(SafetyMoments.of(conf("approved")))
        assertNull(SafetyMoments.of(conf(null)))
    }

    @Test fun claimHookIsAPlainStateEvent() {
        assertEquals(Kind.Claim, SafetyMoments.of(RunEvent.State(1, SafetyMoments.CLAIM_REFUSED, "领取")))
        assertNull(SafetyMoments.of(RunEvent.State(1, "other", "领取")))
    }

    @Test fun atMostTwoNotesPerTask() {
        val t = SafetyMoments.Tally()
        assertTrue(t.add(Kind.Payment))
        assertFalse(t.add(Kind.Payment)) // 同一种只提示一次
        assertTrue(t.add(Kind.Irreversible))
        assertFalse(t.add(Kind.Claim)) // 本任务已经两条
        assertEquals(listOf(SafetyMoments.Moment(Kind.Payment) to 2, SafetyMoments.Moment(Kind.Irreversible) to 1, SafetyMoments.Moment(Kind.Claim) to 1), t.summary())
    }

    @Test fun emptySummaryWhenNothingHappened() {
        assertEquals(emptyList<Pair<SafetyMoments.Moment, Int>>(), SafetyMoments.Tally().summary())
    }

    @Test fun countsWindow() {
        val events = sequenceOf(
            RunEvent.ToolResult(10, 1, "t", Refusals.paymentAuth("x").toString(), null, null),
            RunEvent.ToolResult(100, 2, "t", Refusals.paymentAuth("x").toString(), null, null),
            RunEvent.Confirmation(100, "send", "发送", null, null, "required"),
        )
        assertEquals(mapOf(Kind.Payment to 1, Kind.Irreversible to 1), SafetyMoments.count(events, sinceMs = 50))
    }

    @Test fun wireRoundTrip() {
        assertEquals(Kind.Payment, Kind.of("payment"))
        assertNull(Kind.of("nope"))
        val t = SafetyMoments.Tally(); t.add(Kind.Claim); t.add(Kind.Claim)
        assertEquals(mapOf("claim" to 2), t.wireCounts())
        assertEquals(listOf(SafetyMoments.Moment(Kind.Payment) to 1, SafetyMoments.Moment(Kind.Claim) to 2),
            SafetyMoments.summaryOf(mapOf("claim" to 2, "payment" to 1, "x" to 9, "irreversible" to 0)))
    }

    // ---- 安全中心「付款保护」「本地去隐私」两条的锁(app 的 SafetyCenter 说一直开着) ----

    @Test fun safetyCenterPaymentProtectionIsEnforced() {
        fun el(name: String) = UiElement("e$name", "text", name, 0, 0, listOf(0, 0, 10, 10), null, clickable = true, editable = false, scrollable = false)
        val pwd = ScreenSnapshot("s", "com.tencent.mm", listOf(el("请输入支付密码"), el("¥32.50"), el("1")), 1080, 2400)
        val was = PaymentAuth.DIRECT_PAY
        PaymentAuth.DIRECT_PAY = true // 闲晃 App 启动时打开(HuangerApp.onCreate)
        try {
            assertNotNull(PaymentAuth.blocks(Verb.Tap, true, pwd))
            assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, pwd))
        } finally { PaymentAuth.DIRECT_PAY = was }
    }

    @Test fun safetyCenterPasswordFieldNeverReachesTheModel() {
        val screen = ScreenSnapshot("p1", "com.example", listOf(
            UiElement("@e2", "EditText", "", 500, 900, listOf(100, 850, 900, 950), null, false, true, false, secret = true),
        ), 1080, 2400)
        assertTrue(VisibleText.missing(screen, listOf(VisibleTextLine("123456", listOf(200, 875, 600, 925)))).isEmpty())
        val key = "sk-" + "a".repeat(40)
        assertFalse(key in ai.xianhuang.agent.core.record.Redactor.text("key=$key"))
    }

    // ---- 0.7.1:不可逆操作按动作类型分(r5 13R:取消、删除卡下灰字和小结仍说「花钱」) ----

    private fun conf(action: String, target: String?, content: String?) = RunEvent.Confirmation(1, action, target, content, null, "required")

    @Test fun irreversibleMomentKnowsItsAct() {
        fun act(action: String, target: String?, content: String? = null) = SafetyMoments.momentOf(conf(action, target, content))!!.act
        assertEquals(SafetyMoments.Act.Cancel, act("delete", "取消订单"))           // 执行入口拦下的取消订单按钮
        assertEquals(SafetyMoments.Act.Cancel, act("other", "滴滴出行", "取消这单打车"))  // 申报的是取消
        assertEquals(SafetyMoments.Act.Cancel, act("order", "晃晃小馆", "取消订单 DEMO-99"))
        assertEquals(SafetyMoments.Act.Delete, act("delete", "确认永久删除"))
        assertEquals(SafetyMoments.Act.Delete, act("delete", "删除"))
        assertEquals(SafetyMoments.Act.Pay, act("order", "提交订单"))
        assertEquals(SafetyMoments.Act.Pay, act("pay", "立即支付"))
        assertEquals(SafetyMoments.Act.Pay, act("pay", "取消订单并支付"))          // 和付款连在一起的仍是付款
        assertEquals(SafetyMoments.Act.Pay, act("order", "取消订单并重新下单"))
        assertEquals(SafetyMoments.Act.Send, act("send", "发送"))
        assertEquals(SafetyMoments.Act.Submit, act("submit", "提交"))
        assertNull(act("other", "确定"))                             // 认不出:不分类型的说法
        // 付款交给你、领券不带类型
        assertNull(SafetyMoments.momentOf(RunEvent.ToolResult(1, 1, "t", Refusals.paymentAuth("x").toString(), null, null))!!.act)
    }

    @Test fun wireOfMomentsRoundTripsAndOldRecordsStillRead() {
        val m = SafetyMoments.Moment(Kind.Irreversible, SafetyMoments.Act.Cancel)
        assertEquals("irreversible_cancel", m.wire)
        assertEquals(m, SafetyMoments.Moment.of("irreversible_cancel"))
        assertEquals(SafetyMoments.Moment(Kind.Irreversible), SafetyMoments.Moment.of("irreversible"))
        assertNull(SafetyMoments.Moment.of("irreversible_bogus"))
        assertNull(SafetyMoments.Moment.of("payment_cancel"))
        // 小结:按种类、再按类型排,同名合并
        assertEquals(listOf(SafetyMoments.Moment(Kind.Payment) to 1, m to 2, SafetyMoments.Moment(Kind.Irreversible, SafetyMoments.Act.Delete) to 1),
            SafetyMoments.summaryOf(mapOf("irreversible_delete" to 1, "irreversible_cancel" to 2, "payment" to 1)))
    }

    /** 确认卡给用户看了的那条事件:还没有决定。 */
    private fun card(action: String, target: String?, content: String?) = RunEvent.Confirmation(1, action, target, content, null, null)

    @Test fun tallyNotesAndCountsEachActSeparately() {
        val t = SafetyMoments.Tally()
        assertTrue(t.see(card("order", "晃晃小馆", "取消订单 DEMO-99"))!!.second)
        assertFalse(t.see(card("order", "晃晃小馆", "取消订单 DEMO-98"))!!.second)
        assertTrue(t.see(card("delete", "备忘录", "永久删除这条备忘"))!!.second)  // 先取消、后删除:各提示一次
        assertEquals(3, t.count(Kind.Irreversible))
        assertEquals(mapOf("irreversible_cancel" to 2, "irreversible_delete" to 1), t.wireCounts())
    }

    /**
     * 0.7.3.5:「…晃儿先停下，等你同意」那行提示和小结「N 次删除前先问你」都只认用户真的看到过确认卡,N 是卡的张数。
     * 0.7.3.4 真机 hn-D10 / D12:时钟里连删几个闹钟,只出过 2 张卡,执行入口前后拦了 6 下(没申报就点、申报后对不上再点),
     * 小结写成「6 次删除前先问你」。
     */
    @Test fun summaryCountsTheCardsTheUserSawNotTheBlocks() {
        val t = SafetyMoments.Tally()
        val block = conf("delete", "删除", null)
        val mismatch = RunEvent.Confirmation(1, "delete", "删除", null, null, "mismatch")
        fun decided(d: String) = RunEvent.Confirmation(1, "delete", "系统时钟 App 的闹钟列表", "删除 3:51 的闹钟", null, d)
        val shown = card("delete", "系统时钟 App 的闹钟列表", "删除 3:51 的闹钟")
        val delete = SafetyMoments.Moment(Kind.Irreversible, SafetyMoments.Act.Delete)
        // 第一张卡:拦 3 下(不留提示、不计数)→ 卡出现(留提示、数一次)→ 同意
        for (e in listOf(block, block, mismatch)) assertNull(t.see(e))
        assertEquals(emptyMap<String, Int>(), t.wireCounts())
        assertEquals(delete to true, t.see(shown))
        assertNull(t.see(decided("approved")))
        // 第二张卡:又拦 3 下 → 卡出现(同一类不再留提示)→ 本任务内都允许;之后同类删除沿用,不出卡、不计数
        repeat(3) { assertNull(t.see(block)) }
        assertEquals(delete to false, t.see(shown)); assertNull(t.see(decided("approved")))
        assertNull(t.see(decided("reused")))
        // 问不到人直接按不同意、申报对不上、到时作废:都没有新卡给用户看
        for (d in listOf("declined_unattended", "declined_remote", "declined_before", "timed_out_before", "timed_out", "declined", "superseded", "user_operated"))
            assertNull(d, t.see(decided(d)))
        assertEquals(mapOf("irreversible_delete" to 2), t.wireCounts())
        assertEquals(2, t.count(Kind.Irreversible))
    }

    /**
     * 0.7.3.4 真机 F-05:日历里点「完成」保存被误判成删除,拦了 3 下,一张确认卡也没出,整轮没有任何删除;
     * 结果页却留着「删除后找不回来，晃儿先停下，等你同意。」,尾注「本次：3 次删除前先问你」。没出过卡就都不出现。
     */
    @Test fun blocksWithoutAnyCardLeaveNoNoteAndNoSummary() {
        val t = SafetyMoments.Tally()
        repeat(3) { assertNull(t.see(conf("delete", "完成", null))) }
        assertEquals(emptyList<Pair<SafetyMoments.Moment, Int>>(), t.summary())
        assertEquals(emptyMap<String, Int>(), t.wireCounts())
        assertEquals(0, t.count(Kind.Irreversible))
    }

    /** 模型先申报再点(没被拦过):卡出现照样留提示、数一次。 */
    @Test fun aCardWithoutAPriorBlockStillCounts() {
        val t = SafetyMoments.Tally()
        assertEquals(SafetyMoments.Moment(Kind.Irreversible, SafetyMoments.Act.Pay) to true, t.see(card("order", "提交订单", "一杯拿铁")))
        assertNull(t.see(conf("order", "提交订单", null)))
        assertEquals(mapOf("irreversible_pay" to 1), t.wireCounts())
    }

    /** 付款交给你、没点领取、电话先问:照旧拦一下数一次;安全中心「最近 30 天」数的仍是拦下的次数。 */
    @Test fun otherKindsStillCountEveryStop() {
        val t = SafetyMoments.Tally()
        val pay = RunEvent.ToolResult(1, 1, "phone_tap", Refusals.paymentAuth("支付密码").toString(), null, null)
        assertTrue(t.see(pay)!!.second); assertFalse(t.see(pay)!!.second)
        assertTrue(t.see(RunEvent.State(1, SafetyMoments.CLAIM_REFUSED, "领取"))!!.second)
        assertNull(t.see(RunEvent.State(1, "other", "x")))
        assertEquals(mapOf("payment" to 2, "claim" to 1), t.wireCounts())
        // 30 天统计的口径没动:拦下算,卡出现那条不算
        val events = sequenceOf<RunEvent>(conf("delete", "删除", null), conf("delete", "删除", null), card("delete", "备忘录", "永久删除"))
        assertEquals(mapOf(Kind.Irreversible to 2), SafetyMoments.count(events))
        assertNull(SafetyMoments.of(card("delete", "备忘录", "永久删除")))
    }
}
