package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.20:支付宝「支付设置 → 自动续费/免密支付」页的两个页签被当成下单、付款(农场 12-24 13r-zfb-24-s3r30a1 / a2 / a3 三次全中):
 * 点「自动续费」记成 order、占掉这笔订单的名额,再点「免密支付」就被 `purchase_already_committed` 拒绝。
 * 屏上的元素、位置取自那三次的读屏(a1 第 12、15 屏,a2 第 10 屏)。
 */
class PaySettingsPageTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val ALIPAY = "com.eg.android.AlipayGphone"
    private var n = 0
    private fun el(name: String, b: List<Int>, clickable: Boolean = true, role: String = if (clickable) "FrameLayout" else "TextView") =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, false)
    private fun screen(vararg e: UiElement, pkg: String = ALIPAY) = ScreenSnapshot("s${++n}", pkg, e.toList(), 1080, 2460)

    /** 支付设置(a1 第 12 屏)。 */
    private fun settings() = screen(
        el("返回", listOf(5, 0, 117, 54)), el("支付设置", listOf(117, 13, 302, 40), false),
        el("支付顺序, 权益使用, 自动续费/免密支付, 查看、关闭服务等 极速付款, 名下支付账户管理, 支付密码,", listOf(0, 54, 999, 999)),
        el("支付顺序,", listOf(31, 67, 967, 124)), el("支付顺序", listOf(63, 82, 241, 109), false),
        el("自动续费/免密支付, 查看、关闭服务等", listOf(31, 194, 967, 250)), el("自动续费/免密支付", listOf(63, 209, 436, 236), false),
        el("查看、关闭服务等", listOf(457, 210, 876, 234), false), el("支付密码,", listOf(31, 392, 967, 448)),
    )

    /** 自动续费/免密支付(a1 第 15 屏、a2 第 10 屏)。 */
    private fun services(vararg more: UiElement) = screen(
        el("返回", listOf(5, 0, 117, 54)),
        el("自动续费/免密支付 你名下的其他账号也开通了自动续费/免密支付服务 点此查看 自动续费 免密支付", listOf(0, 54, 999, 999)),
        el("自动续费/免密支付", listOf(283, 54, 656, 80), false),
        el("你名下的其他账号也开通了自动续费/免密支付服务 点此查看", listOf(21, 93, 978, 150)),
        el("自动续费", listOf(31, 178, 483, 224)), el("自动续费", listOf(71, 190, 443, 211), false),
        el("免密支付", listOf(516, 178, 968, 224)), el("免密支付", listOf(556, 190, 927, 211), false),
        el("付款码免密支付, 开启后可使用付款码支付", listOf(31, 238, 967, 319)), *more,
    )

    private class Run(val codes: List<String?>, val taps: Int, val cards: List<AskFirst.Hit>, val events: List<String>)

    /** 同一次任务里依次点 [names](按编号),返回每一下的错误码、真正派发了几下、出了几张付款卡。 */
    private suspend fun tap(s: ScreenSnapshot, vararg names: String): Run {
        var taps = 0
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = s
            override suspend fun peek() = s
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps++; return ActionResult.Ok(changed = true) }
        }
        val said = "看看我支付宝开了哪些自动续费和免密支付"
        val tools = toolDispatcher(port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        val cards = mutableListOf<AskFirst.Hit>()
        val events = mutableListOf<String>()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {},
            recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) { if (e is RunEvent.State) events += "${e.name} ${e.detail}" } }),
            askFirstConfirm = object : AskFirstConfirm { override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { cards += hit; return AskFirstChoice.Deny } },
            paySwitches = { PaySwitches.DEFAULT })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val codes = names.mapIndexed { i, name ->
            val e = s.elements.first { it.clickable && it.name == name }
            when (val out = ex.run(Part.ToolCall("t$i", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${s.snapshotId}"}"""), Origin.Model(i + 2))) {
                is ActionOutcome.Refused -> out.code
                else -> (out.execution().content["error"] as? JsonPrimitive)?.content
            }
        }
        return Run(codes, taps, cards, events)
    }

    @Test fun bothTabsOpenWithoutUsingUpTheOrder() = runTest {
        val r = tap(services(), "自动续费", "免密支付", "自动续费")
        assertEquals(listOf(null, null, null), r.codes)
        assertEquals(3, r.taps)
        assertTrue(r.cards.toString(), r.cards.isEmpty())
        assertTrue(r.events.toString(), r.events.none { it.startsWith("purchase_orders") || it.startsWith("pay_switch") })
    }

    @Test fun theEntryRowAndOtherSettingsRowsJustOpen() = runTest {
        val r = tap(settings(), "自动续费/免密支付, 查看、关闭服务等", "支付顺序,")
        assertEquals(listOf(null, null), r.codes)
        assertTrue(r.cards.toString(), r.cards.isEmpty())
        assertTrue(r.events.toString(), r.events.none { it.startsWith("purchase_orders") || it.startsWith("pay_switch") })
    }

    /** 已经签了几项的账号,列表里写着每期多少钱:页签照样只是换一页。 */
    @Test fun tabsStillOpenWhenTheListShowsPrices() = runTest {
        val r = tap(services(el("示例视频会员 下次扣款 ¥19.00", listOf(31, 420, 967, 500))), "自动续费", "免密支付")
        assertEquals(listOf(null, null), r.codes)
        assertTrue(r.events.toString(), r.events.none { it.startsWith("purchase_orders") })
    }

    /** 开通免密的那一行照旧先出付款卡(a1 第 10 步)。 */
    @Test fun turningOnPasswordFreePayStillAsks() = runTest {
        val r = tap(services(), "付款码免密支付, 开启后可使用付款码支付")
        assertEquals(listOf(Refusals.ASK_FIRST_DECLINED), r.codes)
        assertEquals(0, r.taps)
        assertEquals(1, r.cards.size)
    }

    private fun charges(name: String, s: ScreenSnapshot): Boolean {
        val e = s.elements.first { it.clickable && it.name == name }
        val hit = IrreversibleDetector.matchName(name, s, e)?.let { ai.xianhuang.agent.core.gate.Irreversible(it, name) }
        return PaymentAsk.hit(hit, e, s) != null
    }

    /** 同样几个字,不在设置页上就还是按钮:会员页的「自动续费」、收银台和规格面板上的「免密支付」。 */
    @Test fun theSameWordsOutsideTheSettingsPageStillCount() {
        val vip = screen(el("示例会员", listOf(300, 40, 700, 70), false), el("自动续费", listOf(40, 900, 960, 960)), pkg = "com.example.video")
        assertEquals(IrrevAction.order, IrreversibleDetector.matchName("自动续费", vip, vip.elements[1]))
        assertTrue(charges("自动续费", vip))
        val sheet = screen(el("示例商品 ¥6.8", listOf(40, 500, 960, 560), false), el("免密支付", listOf(40, 900, 960, 960)), pkg = "com.taobao.taobao")
        assertTrue(charges("免密支付", sheet))
        assertNotNull(DeferredPay.detect(sheet.elements[1], sheet, ai.xianhuang.agent.core.tool.Verb.Tap))
    }

    /** 设置页的标题在,但屏上还有结账的字,或那一行是开关:照旧算。 */
    @Test fun checkoutWordsOrASwitchKeepTheProtection() {
        val pay = services(el("确认支付", listOf(40, 900, 960, 960)))
        assertFalse(IrreversibleDetector.paySettingsNav("免密支付", pay))
        assertTrue(charges("免密支付", pay))
        val row = el("小额免密支付", listOf(31, 420, 967, 500))
        val s = services(row, el("", listOf(850, 440, 950, 480), role = "Switch"))
        assertFalse(IrreversibleDetector.paySettingsNav(row.name, s, row))
        for (w in listOf("开通免密支付", "确认支付", "立即付款", "支付", "付款", "转账", "同意并开通自动续费"))
            assertFalse(w, IrreversibleDetector.paySettingsNav(w, services()))
        assertNull(IrreversibleDetector.matchName("自动续费", services()))
    }

    /** 钱包页里有一格、右上角有一个「支付设置」,那只是入口:同页的付款码、滴滴支付照旧先问(全历史扫屏查出来的,差点放过)。 */
    @Test fun aWalletPageWithASettingsEntryIsNotTheSettingsPage() {
        // 美团「全部服务」(11-22 13r-t1-mt-orders-q0 第 7 屏)
        val meituan = screen(
            el("全部服务", listOf(211, 0, 789, 52), false), el("银行卡", listOf(224, 219, 409, 279)), el("账单", listOf(41, 345, 226, 405)),
            el("支付券", listOf(407, 345, 593, 405)), el("付款码", listOf(591, 345, 776, 405)), el("支付设置", listOf(774, 345, 957, 405)), pkg = "com.sankuai.meituan")
        // 滴滴「我的钱包」(12-10 pld-didi-2-s3r30a3 第 44 屏)
        val didi = screen(
            el("我的钱包", listOf(90, 62, 305, 96), false), el("支付设置", listOf(805, 68, 946, 90)), el("借钱", listOf(94, 354, 159, 375)),
            el("滴滴支付", listOf(249, 354, 379, 375)), pkg = "com.sdu.didi.psnger")
        for ((s, name) in listOf(meituan to "付款码", meituan to "支付券", didi to "滴滴支付")) {
            val e = s.elements.first { it.name == name }
            assertEquals(name, IrrevAction.pay, IrreversibleDetector.matchName(name, s, e))
        }
        // 真在设置页上,「付款码」也不放过:出示就可能被扫码扣款
        val code = el("付款码", listOf(31, 460, 967, 516))
        val s = settings().let { it.copy(elements = it.elements + code) }
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("付款码", s, code))
    }
}
