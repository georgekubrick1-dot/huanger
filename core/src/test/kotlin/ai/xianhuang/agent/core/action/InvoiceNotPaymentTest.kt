package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** 0.6.14:转转开电子发票弹窗的「确定」被当成付款拦下(用户已说「确定，你来提交」)。界面文字取自用户截图。 */
class InvoiceNotPaymentTest {
    private fun el(ref: String, name: String, top: Int, clickable: Boolean = false, editable: Boolean = false) =
        UiElement(ref, if (editable) "edit" else if (clickable) "button" else "text", name, 0, 0, listOf(40, top, 960, top + 60), null, clickable, editable, false)

    /** 转转「电子发票申请」弹窗:抬头、邮箱、短信通知、开票金额 ¥418.00、底部「确定」。 */
    private fun zhuanzhuanInvoice(vararg extra: UiElement) = ScreenSnapshot("s1", "com.wuba.zhuanzhuan", listOf(
        el("@e1", "电子发票申请", 80),
        el("@e2", "荣耀 Play 7T 8G+128G 魅海蓝", 160),
        el("@e3", "开票金额", 240), el("@e4", "¥418.00", 240),
        el("@e5", "发票抬头", 320), el("@e6", "武汉爱鹿游智能科技有限公司", 320, editable = true),
        el("@e7", "税号", 400), el("@e8", "收票邮箱", 480), el("@e9", "user01@example.com", 480, editable = true),
        el("@e10", "短信通知：", 560), el("@e11", "短信发送", 560, clickable = true),
        el("@e12", "确定", 900, clickable = true),
    ) + extra, 1080, 2400)

    private val tapOk = Json.parseToJsonElement("""{"ref":"@e12","snapshotId":"s1"}""").jsonObject

    @Test fun invoiceConfirmIsPlainSubmitNotPayment() {
        val s = zhuanzhuanInvoice()
        assertTrue(IrreversibleDetector.invoiceForm(s))
        assertFalse(IrreversibleDetector.hasPayableAmount(s))
        val hit = IrreversibleDetector.classify(ai.xianhuang.agent.core.risk.GateTarget.Tap, tapOk, s, s)
        assertEquals(IrrevAction.submit, hit?.action)
        // 不进付款接管:派发边界不拦,审批不问
        assertNull(PurchaseCommitGuard.kind(hit, s))
        assertNull(PurchaseDispatchBoundary.blocks(hit, s.elements.last(), s))
        val risk = ClassifiedRisk.assess(ai.xianhuang.agent.core.tool.Verb.Tap, hit) { s }
        assertFalse(risk.payment)
        assertEquals(Approval.Allow, ApprovalPolicy.decide(risk, RunProvenance()))
    }

    @Test fun invoiceTextWithAmountAndNonPaymentNoteStillNotPayment() {
        val s = zhuanzhuanInvoice(el("@e13", "¥418.00（开票金额，非付款）", 640))
        val hit = IrreversibleDetector.classify(ai.xianhuang.agent.core.risk.GateTarget.Tap, tapOk, s, s)
        assertEquals(IrrevAction.submit, hit?.action)
        assertNull(PurchaseDispatchBoundary.blocks(hit, s.elements.first { it.ref == "@e12" }, s))
    }

    @Test fun realCheckoutWithInvoiceLineStaysPayment() {
        // 收银台上也会写「发票」一行:有支付方式/确认支付时不按开票表单放过
        val s = zhuanzhuanInvoice(el("@e13", "支付方式", 700), el("@e14", "微信支付", 760))
        assertFalse(IrreversibleDetector.invoiceForm(s))
        assertTrue(IrreversibleDetector.hasPayableAmount(s))
        val hit = IrreversibleDetector.classify(ai.xianhuang.agent.core.risk.GateTarget.Tap, tapOk, s, s)
        assertEquals(IrrevAction.pay, hit?.action)
        assertNotNull(PurchaseDispatchBoundary.blocks(hit, s.elements.first { it.ref == "@e12" }, s))
    }

    @Test fun paymentPasswordPageStillHandsToUser() {
        PaymentAuth.DIRECT_PAY = true
        try {
            val s = ScreenSnapshot("p", "com.tencent.mm", listOf(el("@e1", "请输入支付密码", 300), el("@e2", "¥418.00", 400)), 1080, 2400)
            assertNotNull(PaymentAuth.blocks(ai.xianhuang.agent.core.tool.Verb.Tap, true, s))
        } finally { PaymentAuth.DIRECT_PAY = false }
    }
}
