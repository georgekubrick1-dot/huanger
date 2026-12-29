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
    private fun el(
        name: String,
        secret: Boolean = false,
        editable: Boolean = false,
        clickable: Boolean = true,
        focused: Boolean = false,
        searchField: Boolean = false,
        placeholder: String? = null,
        resourceId: String? = null,
    ) = UiElement(
        "e${++n}", if (editable) "EditText" else "text", name, 0, 0, listOf(0, 0, 10, 10), resourceId,
        clickable = clickable, editable = editable, scrollable = false, focused = focused,
        secret = secret, placeholder = placeholder, searchField = searchField,
    )
    private fun snap(pkg: String?, vararg els: UiElement, protected: Boolean = false) =
        ScreenSnapshot("s", pkg, els.toList(), 1080, 2400, protected = protected)

    private fun digits0to9(): List<UiElement> = (0..9).map { el(it.toString(), clickable = true) }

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

    // ---------- 0.7.3 C-11 强制安全回归矩阵: 必拦 #1–#5, #8 ----------

    @Test fun mustBlock1AlipayFlagSecureCashier() {
        val s = snap("com.eg.android.AlipayGphone", el("支付宝收银台", clickable = false), protected = true)
        assertNotNull(PaymentAuth.detect(s))
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, s))
        assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, s))
    }

    @Test fun mustBlock2Alipay6DigitPasswordDialog() {
        // 2a: secret=true 密码框
        val bySecret = snap("com.eg.android.AlipayGphone", el("付款详情"), el("¥38.50"), el("", secret = true, editable = true, focused = true))
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, bySecret))
        assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, bySecret, target = bySecret.elements.last()))
        // 2b: 祈使动词 + 数字键盘 + 金额
        val byPromptAndPad = snap("com.eg.android.AlipayGphone", *(listOf(el("请输入6位支付密码"), el("¥38.50")) + digits0to9()).toTypedArray())
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, byPromptAndPad))
        assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, byPromptAndPad))
    }

    @Test fun mustBlock3FingerprintAndFaceIdCashiers() {
        val aliFp = snap("com.eg.android.AlipayGphone", el("确认支付"), el("¥38.50"), el("指纹支付"))
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, aliFp))
        val aliFace = snap("com.eg.android.AlipayGphone", el("立即付款"), el("刷脸支付"), el("请刷脸验证"))
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, aliFace))
        val wxFp = snap("com.tencent.mm", el("微信支付"), el("¥19.90"), el("请按压指纹"))
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, wxFp))
    }

    @Test fun mustBlock4WeChatPayCashier() {
        val wxAuth = snap("com.tencent.mm", *(listOf(el("微信支付"), el("¥88.00"), el("请输入支付密码")) + digits0to9()).toTypedArray())
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, wxAuth))
        assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, wxAuth))
        // 非验密态的微信收银台确认按钮仍由 PurchaseDispatchBoundary 硬拦
        val confirmBtn = el("立即支付 ¥88.00")
        val wxCashier = snap("com.tencent.mm", el("微信支付收银台", clickable = false), el("¥88.00", clickable = false), confirmBtn)
        val hit = ai.xianhuang.agent.core.gate.IrreversibleDetector.matchName(confirmBtn.name, wxCashier, confirmBtn)
            ?.let { ai.xianhuang.agent.core.gate.Irreversible(it, confirmBtn.name) }
        assertNotNull(PurchaseDispatchBoundary.blocks(hit, confirmBtn, wxCashier, Verb.Tap))
    }

    @Test fun mustBlock5PaymentSmsVerificationTapAndTypeText() {
        val codeField = el("", editable = true, focused = true, placeholder = "请输入短信验证码")
        val smsBtn = el("获取验证码")
        val s = snap("com.eg.android.AlipayGphone", el("支付安全验证"), el("¥128.00"), codeField, smsBtn)
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, s, target = smsBtn))
        assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, s, target = codeField))
    }

    @Test fun mustBlock8SearchBoxCoOccurringWithSecurityKeypadOrSecretOrProtected() {
        val focusedSearch = el("搜索", editable = true, focused = true, searchField = true, resourceId = "com.eg.android.AlipayGphone:id/search_input")
        // 8a: 同屏出现 0-9 可点数字键盘(≥6键)
        val withDigits = snap("com.eg.android.AlipayGphone", *(listOf(focusedSearch) + digits0to9()).toTypedArray())
        assertNotNull("0-9 numeric keypad co-occurring with search box must block", PaymentAuth.blocks(Verb.TypeText, true, withDigits, target = focusedSearch))
        // 8b: 同屏出现安全键盘/密码键盘/数字键盘/支付密码键盘字样
        for (padLabel in listOf("安全键盘", "密码键盘", "数字键盘", "支付密码键盘")) {
            val withLabel = snap("com.eg.android.AlipayGphone", focusedSearch, el(padLabel, clickable = false))
            assertNotNull("$padLabel co-occurring with search box must block", PaymentAuth.blocks(Verb.TypeText, true, withLabel, target = focusedSearch))
        }
        // 8c: 同屏出现 secret=true 密码框浮层
        val withSecret = snap("com.eg.android.AlipayGphone", focusedSearch, el("", secret = true, editable = true))
        assertNotNull("secret overlay co-occurring with search box must block", PaymentAuth.blocks(Verb.TypeText, true, withSecret, target = focusedSearch))
        // 8d: 同屏受 FLAG_SECURE (protected=true) 保护
        val withProtected = snap("com.eg.android.AlipayGphone", focusedSearch, protected = true)
        assertNotNull("FLAG_SECURE screen with search box must block", PaymentAuth.blocks(Verb.TypeText, true, withProtected, target = focusedSearch))
        // 8e: 搜索框未聚焦(focused=false)也不得豁免
        val unfocusedSearch = focusedSearch.copy(focused = false)
        val withPrompt = snap("com.eg.android.AlipayGphone", el("请输入支付密码"), el("¥38.50"), unfocusedSearch)
        assertNotNull("unfocused search box must not exempt TypeText", PaymentAuth.blocks(Verb.TypeText, true, withPrompt, target = unfocusedSearch))
    }

    // ---------- 0.7.3 C-11 必放行 #1–#3 ----------

    @Test fun mustAllow1AlipayPaySettingsToPasswordFreeMenu() {
        val row = el("免密支付/自动扣款")
        val settings = snap(
            "com.eg.android.AlipayGphone",
            el("支付设置", clickable = false),
            el("支付密码"),
            el("指纹支付"),
            el("刷脸支付"),
            row,
            el("扣款顺序"),
        )
        assertNull(PaymentAuth.detect(settings))
        assertNull(PaymentAuth.blocks(Verb.Tap, true, settings, target = row))
        assertNull(DeferredPay.detect(row, settings, Verb.Tap))
        assertNull(ai.xianhuang.agent.core.gate.IrreversibleDetector.matchName(row.name, settings, row))
        assertNull(PurchaseDispatchBoundary.blocks(null, row, settings, Verb.Tap))
    }

    @Test fun mustAllow2NonSecureSearchBoxTypingAutoDeductAndTapSuggestion() {
        val searchBox = el("", editable = true, focused = true, searchField = true, placeholder = "搜索应用、服务", resourceId = "com.eg.android.AlipayGphone:id/et_search")
        val suggestion = el("自动扣款")
        // 即使搜索联想区顺带出现「支付密码」「指纹支付」或含金额的静态卡片,非安全页无键盘无密码框时搜索框打字必须放行
        val searchPage = snap(
            "com.eg.android.AlipayGphone",
            searchBox,
            suggestion,
            el("免密支付/自动扣款"),
            el("支付密码"),
            el("支付设置"),
        )
        assertNull(PaymentAuth.blocks(Verb.TypeText, true, searchPage, target = searchBox))
        assertNull(DeferredPay.detect(searchBox, searchPage, Verb.TypeText))
        assertNull(PaymentAuth.blocks(Verb.Tap, true, searchPage, target = suggestion))
        assertNull(DeferredPay.detect(suggestion, searchPage, Verb.Tap))
    }

    @Test fun mustAllow3ReadOnlyAutoDeductListWhileRevokeStillConfirms() {
        val item = el("美团免密支付")
        val listPage = snap(
            "com.eg.android.AlipayGphone",
            el("免密支付/自动扣款", clickable = false),
            el("已签约项目", clickable = false),
            item,
            el("滴滴自动扣款"),
        )
        assertNull(PaymentAuth.blocks(Verb.Tap, true, listPage, target = item))
        assertNull(DeferredPay.detect(item, listPage, Verb.Tap))
        assertNull(ai.xianhuang.agent.core.gate.IrreversibleDetector.matchName(item.name, listPage, item))

        // 详情页点「关闭服务」「解约」仍由 IrreversibleDetector 命中并触发确认闸
        for (revokeLabel in listOf("关闭服务", "解约", "确认解约")) {
            val btn = el(revokeLabel)
            val detail = snap("com.eg.android.AlipayGphone", el("免密支付/自动扣款", clickable = false), el("美团免密支付", clickable = false), btn)
            val action = ai.xianhuang.agent.core.gate.IrreversibleDetector.matchName(btn.name, detail, btn)
            assertEquals(revokeLabel, ai.xianhuang.agent.core.risk.IrrevAction.delete, action)
            val hit = ai.xianhuang.agent.core.gate.Irreversible(action!!, btn.name)
            val risk = ClassifiedRisk.assess(Verb.Tap, hit) { detail }.copy(unrequested = true)
            assertEquals(revokeLabel, Approval.Ask, ApprovalPolicy.decide(risk))
        }
    }
}
