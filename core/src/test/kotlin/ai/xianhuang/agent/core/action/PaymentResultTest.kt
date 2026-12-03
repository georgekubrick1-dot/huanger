package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.action.PaymentResult.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentResultTest {
    private val alipay = "com.eg.android.AlipayGphone"
    private val merchant = "com.wuba.zhuanzhuan"
    private fun judge(vararg texts: String, pkg: String? = alipay, amount: String? = "¥418.00") =
        PaymentResult.judge(texts.toList(), pkg, amount, merchant)

    @Test fun alipaySuccessPage() {
        assertEquals(Verdict.Paid("¥418.00", "支付成功"), judge("支付成功", "¥", "418.00", "完成"))
        assertEquals(Verdict.Paid("¥418.00", "支付成功"), judge("支付成功", "￥418.00"))
    }

    @Test fun otherSuccessWordings() {
        for (w in listOf("付款成功", "交易成功", "已支付", "支付完成", "订单已支付", "恭喜您，支付成功！", "支付成功啦", "支付成功 ")) {
            assertTrue(w, judge(w, "实付 ¥418.00") is Verdict.Paid)
        }
        assertTrue(judge("Payment successful", "CNY 418.00") is Verdict.Paid)
        // 繁体
        assertTrue(judge("訂單已支付", "418.00 元") is Verdict.Paid)
    }

    @Test fun declaredAmountForms() {
        assertTrue(judge("支付成功", "¥418.00", amount = "418元") is Verdict.Paid)
        assertTrue(judge("支付成功", "¥418", amount = "418.00") is Verdict.Paid)
        assertTrue(judge("支付成功", "¥1,418.00", amount = "¥1418") is Verdict.Paid)
    }

    @Test fun explanatoryTextIsNotSuccess() {
        assertEquals(Verdict.Unknown("no_success_line"), judge("支付成功后发货", "¥418.00", "去支付"))
        assertEquals(Verdict.Unknown("no_success_line"), judge("付款成功后48小时内发货", "实付 ¥418.00"))
        assertEquals(Verdict.Unknown("no_success_line"), judge("确认付款", "¥418.00"))
    }

    @Test fun amountMustMatch() {
        assertEquals(Verdict.Unknown("amount_mismatch"), judge("支付成功", "¥18.00"))
        assertEquals(Verdict.Unknown("no_amount_on_screen"), judge("支付成功", "完成"))
        assertEquals(Verdict.Unknown("no_declared_amount"), judge("支付成功", "¥418.00", amount = null))
    }

    @Test fun failurePagesAreFailed() {
        assertTrue(judge("支付失败", "¥418.00") is Verdict.Failed)
        assertTrue(judge("余额不足", "请更换付款方式") is Verdict.Failed)
        assertTrue(judge("订单已取消", "¥418.00") is Verdict.Failed)
        assertTrue(judge("交易关闭", "¥418.00") is Verdict.Failed)
        // 失败的说法压过成功
        assertTrue(judge("支付成功", "¥418.00", "扣款失败") is Verdict.Failed)
    }

    @Test fun stillAuthenticatingIsNotPaid() {
        assertEquals(Verdict.Unknown("still_authenticating"), judge("请输入支付密码", "支付成功", "¥418.00"))
    }

    @Test fun onlyPaymentOrMerchantApps() {
        assertTrue(judge("支付成功", "¥418.00", pkg = "com.tencent.mm") is Verdict.Paid)
        assertTrue(judge("支付成功", "¥418.00", pkg = merchant) is Verdict.Paid)
        assertTrue(judge("支付成功", "¥418.00", pkg = "com.example.mybank") is Verdict.Paid)
        assertEquals(Verdict.Unknown("not_payment_app"), judge("支付成功", "¥418.00", pkg = "com.android.notes"))
        assertEquals(Verdict.Unknown("not_payment_app"), judge("支付成功", "¥418.00", pkg = null))
    }

    @Test fun mentionsOutcome() {
        assertTrue(PaymentResult.mentionsOutcome(listOf("支付成功")))
        assertTrue(PaymentResult.mentionsOutcome(listOf("余额不足")))
        assertTrue(!PaymentResult.mentionsOutcome(listOf("支付成功后发货")))
    }

    @Test fun cashierPage() {
        assertTrue(PaymentResult.cashierPage(listOf("确认付款", "¥418.00"), merchant))
        assertTrue(PaymentResult.cashierPage(listOf("请输入支付密码"), alipay))
        assertTrue(!PaymentResult.cashierPage(listOf("确认订单", "提交订单", "¥418.00"), merchant))
        assertTrue(!PaymentResult.cashierPage(listOf("支付成功", "¥418.00"), alipay))
        assertEquals("确认订单", PaymentResult.pageLabel(listOf("¥418.00", "确认订单", "提交订单")))
    }
}
