package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import org.junit.After
import org.junit.Before
import org.junit.Test

class PaymentAuthTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    @Test fun directPayAllowsOrderOnPhoneOnly() {
        assertEquals(Approval.Allow, ApprovalPolicy.decide(Risk(ActionRisk.Irreversible, payment = true)))
        // 0.7.2.7:电脑经 MCP 交来的和手机上发起的一样(验密页照旧由 PaymentAuth 交本人);渠道照旧不做
        assertEquals(Approval.Allow, ApprovalPolicy.decide(Risk(ActionRisk.Irreversible, payment = true), RunProvenance(RunOrigin.Mcp)))
        assertEquals(Approval.Deny, ApprovalPolicy.decide(Risk(ActionRisk.Irreversible, payment = true), RunProvenance(RunOrigin.Channel)))
        assertEquals(Approval.Deny, ApprovalPolicy.decide(Risk(ActionRisk.Irreversible, payment = true), RunProvenance(RunOrigin.Ui, Attendance.Unattended)))
    }

    private var n = 0
    private fun el(name: String, secret: Boolean = false, editable: Boolean = false) =
        UiElement("e${++n}", "text", name, 0, 0, listOf(0, 0, 10, 10), null, clickable = true, editable = editable, scrollable = false, secret = secret)
    private fun snap(pkg: String?, vararg els: UiElement, protected: Boolean = false) =
        ScreenSnapshot("s", pkg, els.toList(), 1080, 2400, protected = protected)

    @Test fun checkoutButtonsAreNotBlocked() {
        val checkout = snap("com.sankuai.meituan", el("实付 ¥32.5"), el("提交订单"), el("去支付"))
        assertNull(PaymentAuth.blocks(Verb.Tap, true, checkout))
        val cashier = snap("com.sankuai.meituan", el("美团收银台"), el("微信支付"), el("支付宝"), el("确认支付 ¥32.5"))
        assertNull(PaymentAuth.blocks(Verb.Tap, true, cashier))
    }

    @Test fun passwordKeypadIsBlocked() {
        val pwd = snap("com.tencent.mm", el("请输入支付密码"), el("¥32.50"), el("1"), el("2"))
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, pwd))
        assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, pwd))
        // 返回、滑动照常,好让 Agent 退出
        assertNull(PaymentAuth.blocks(Verb.Back, true, pwd))
    }

    @Test fun fingerprintAndSecretFieldAndProtected() {
        assertNotNull(PaymentAuth.detect(snap("com.eg.android.AlipayGphone", el("付款 ¥10"), el("请验证指纹"))))
        assertNotNull(PaymentAuth.detect(snap("x", el("支付 ¥10"), el("", secret = true, editable = true))))
        assertNotNull(PaymentAuth.detect(snap("com.eg.android.AlipayGphone", protected = true)))
    }

    @Test fun loginPasswordIsNotPayment() {
        assertNull(PaymentAuth.detect(snap("com.tencent.mm", el("登录"), el("密码", secret = true, editable = true))))
        assertNull(PaymentAuth.detect(snap("com.android.settings", el("指纹解锁"))))
    }
}
