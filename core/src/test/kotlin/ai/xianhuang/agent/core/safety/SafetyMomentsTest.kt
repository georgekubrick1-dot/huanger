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

    @Test fun tallyCountsEachActSeparately() {
        val t = SafetyMoments.Tally()
        assertTrue(t.see(conf("delete", "取消订单", null))!!.second)
        assertFalse(t.see(conf("delete", "取消订单", null))!!.second)
        assertTrue(t.see(conf("delete", "删除", null))!!.second)  // 先取消、后删除:各提示一次
        assertEquals(3, t.count(Kind.Irreversible))
        assertEquals(mapOf("irreversible_cancel" to 2, "irreversible_delete" to 1), t.wireCounts())
    }
}
