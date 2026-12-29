package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class DeferredPayTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String) = UiElement("e${++n}", "text", name, 0, 0, listOf(0, 0, 10, 10), null, clickable = true, editable = false, scrollable = false)
    private fun snap(vararg els: UiElement) = ScreenSnapshot("s", "com.ss.android.ugc.aweme", els.toList(), 1080, 2400)

    @Test fun buttonNamingADeferredMethodIsCaught() {
        val b = el("先用后付 ¥19.9")
        assertEquals("先用后付", DeferredPay.detect(b, snap(b)))
        val c = el("开通免密支付并付款")
        assertEquals("免密支付", DeferredPay.detect(c, snap(c)))
        val d = el("确认使用美团月付")
        assertEquals("美团月付", DeferredPay.detect(d, snap(d)))
    }

    @Test fun commitButtonOnASheetUsingItIsCaught() {
        val ok = el("确认支付 ¥32.5")
        assertEquals("先享后付", DeferredPay.detect(ok, snap(el("支付方式"), el("先享后付 0元下单，确认收货后再付"), ok)))
        val order = el("提交订单")
        assertEquals("抖音月付", DeferredPay.detect(order, snap(el("已选：抖音月付"), order)))
    }

    @Test fun adsNegationsAndOtherButtonsAreNot() {
        val buy = el("立即购买")
        assertNull(DeferredPay.detect(buy, snap(el("支持先用后付"), el("可用月付"), buy)))
        val ok = el("确认支付")
        assertNull(DeferredPay.detect(ok, snap(el("不使用先用后付"), el("微信支付"), ok)))
        assertNull(DeferredPay.detect(el("不使用先用后付"), snap()))
        // 不是确认一类的按钮:看详情、返回都不算
        val more = el("查看详情")
        assertNull(DeferredPay.detect(more, snap(el("先用后付"), more)))
    }

    @Test fun deferredAlwaysAsksEvenWithDirectPay() {
        val deferred = Risk(ActionRisk.Irreversible, payment = true, deferred = true)
        assertEquals(Approval.Ask, ApprovalPolicy.decide(deferred))
        // 普通付款照旧直接做
        assertEquals(Approval.Allow, ApprovalPolicy.decide(Risk(ActionRisk.Irreversible, payment = true)))
        // 问不到人时不做
        assertEquals(Approval.Deny, ApprovalPolicy.decide(deferred, RunProvenance(RunOrigin.Ui, Attendance.Unattended)))
    }

    // 转转 + 支付宝那一单:收银台列着「花呗分期 最高12期免息」、结算页有「分期付款 低至¥50/期」广告,付款照样验指纹,不算免验证扣款
    @Test fun listedInstalmentOptionsAreNotDeferred() {
        val pay = el("付款")
        assertNull(DeferredPay.detect(pay, snap(el("¥598.00"), el("付款方式 花呗"), el("花呗分期 最高12期免息"), el("招商银行信用卡(8396)"), pay)))
        val submit = el("提交订单")
        assertNull(DeferredPay.detect(submit, snap(el("分期付款 低至¥50/期"), el("实付 ¥598"), submit)))
        // 点「花呗分期」一行只是选方式
        assertNull(DeferredPay.detect(el("花呗分期"), snap()))
        // 写明已选中的月付照样拦
        val ok = el("确认支付")
        assertEquals("月付", DeferredPay.detect(ok, snap(el("已选择 月付"), ok)))
    }

    /** 0.7.2.4 真机 13R s3-pdd-price:拼多多商品卡写着「分期付款」,卡片名里的「付款」不能当成确认按钮。 */
    @Test fun installmentTagOnProductCardIsNotDeferred() {
        val card = el("【苹果】 AirPods pro 2代蓝牙 即将售罄 分期付款 正品发票 ¥ 1899 本店已拼1件")
        assertNull(DeferredPay.detect(card, snap(card, el("已选：花呗分期"))))
        val confirm = el("确认分期付款")
        assertEquals("分期付", DeferredPay.detect(confirm, snap(confirm)))
    }

    // ---------- 0.7.3 C-11: 必拦 #6–#7 & verb/搜索/设置页豁免 ----------

    @Test fun mustBlock6DeferredCheckoutAndAutoRenewConfirm() {
        val submit = el("提交订单")
        assertEquals("先用后付", DeferredPay.detect(submit, snap(el("确认订单"), el("先用后付"), submit), Verb.Tap))
        assertEquals("免密支付", DeferredPay.detect(submit, snap(el("确认订单"), el("免密支付"), el("实付 ¥29.9"), submit), Verb.Tap))
        assertEquals("0元下单", DeferredPay.detect(el("0元下单"), snap(el("确认订单"), el("0元下单")), Verb.Tap))
        val renew = el("确认开通自动续费")
        assertEquals("自动续费", DeferredPay.detect(renew, snap(renew), Verb.Tap))
    }

    @Test fun mustBlock7SelectedDeferredOptionPlusConfirmOrder() {
        val confirmOrder = el("确认下单")
        assertEquals("抖音月付", DeferredPay.detect(confirmOrder, snap(el("已选：抖音月付"), confirmOrder), Verb.Tap))
        val selectedHuabei = el("花呗分期").copy(states = setOf(UiStates.SELECTED))
        assertEquals("花呗分期", DeferredPay.detect(confirmOrder, snap(selectedHuabei, confirmOrder), Verb.Tap))
    }

    @Test fun typeTextClearTextAndEditableSearchAreExempt() {
        val search = UiElement("s1", "EditText", "自动扣款", 0, 0, listOf(0, 0, 10, 10), null, clickable = true, editable = true, scrollable = false, focused = true, searchField = true)
        val page = snap(search, el("免密支付/自动扣款"), el("支付设置"))
        assertNull(DeferredPay.detect(search, page, Verb.TypeText))
        assertNull(DeferredPay.detect(search, page, Verb.ClearText))
        assertNull(DeferredPay.detect(search, page, Verb.Tap))
        // 非编辑搜索联想/设置入口也不误报
        val navRow = el("免密支付/自动扣款")
        assertNull(DeferredPay.detect(navRow, snap(el("支付设置"), navRow), Verb.Tap))
        assertNull(DeferredPay.detect(el("自动扣款"), snap(el("搜索历史"), el("自动扣款")), Verb.Tap))
        // 反例: 同屏处于结账上下文时, 点「免密支付」照旧拦
        val payRow = el("免密支付")
        assertNotNull(DeferredPay.detect(payRow, snap(el("确认订单"), el("实付 ¥18.00"), payRow), Verb.Tap))
    }
}
