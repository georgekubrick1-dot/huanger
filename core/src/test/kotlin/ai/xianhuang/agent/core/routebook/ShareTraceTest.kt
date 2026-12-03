package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.action.PayStep
import ai.xianhuang.agent.core.action.PaySwitches
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.action.stop
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.2 分享的段、触发、失败点(契约 §2)和卡片模型(契约 §1)。 */
class ShareTraceTest {
    private fun step(pkg: String) = DraftStep("phone_tap", JsonObject(emptyMap()), DraftTarget("button", "x", null, listOf(1, 2, 3, 4), 0),
        DraftScreen(pkg, emptyList()), DraftScreen(pkg, emptyList()))

    private val ctrip = "ctrip.android.view"
    private val ele = "me.ele"
    private val didi = "com.sdu.didi.psnger"
    private val tree = DraftTree(listOf(ctrip, ele, didi), mapOf(ctrip to "8.81.0", ele to "11.20.68"),
        List(4) { step(ctrip) } + List(3) { step(ele) } + List(2) { step(didi) })

    @Test fun segmentsFollowForegroundApp() {
        val s = ShareTrace.segments(tree, listOf(ShareTrace.TaskSegmentHint(listOf(ele), "订早餐")))
        assertEquals(3, s.size)
        assertEquals(listOf(0 to 4, 4 to 7, 7 to 9), s.map { it.from to it.to })
        assertEquals(listOf(1, 2, 3), s.map { it.n })
        assertEquals("订早餐", s[1].goal)
        assertNull(s[0].goal)
    }

    @Test fun moneyAndResultFromPaySwitchEvents() {
        val segs = ShareTrace.segments(tree)
        val times = (0 until 9).map { it * 10L }
        val ev = listOf(
            RunEvent.State(55, "pay_switch", "allowed payentry"),
            RunEvent.State(85, "pay_switch", "pay_switch_order order"),
        )
        val ok = ShareTrace.settle(segs, ev, times, achieved = true)
        assertEquals(listOf(CardWire.MONEY_NONE, CardWire.MONEY_PAY_ENTRY, CardWire.MONEY_ORDER), ok.map { it.money })
        assertEquals(listOf(StepResult.OK, StepResult.OK, StepResult.PAY_STOP), ok.map { it.result })
        val failed = ShareTrace.settle(segs, ev, times, achieved = false, stuckStep = 2)
        assertEquals(listOf(StepResult.OK, StepResult.FAILED, StepResult.NOT_REACHED), failed.map { it.result })
    }

    @Test fun stuckReasonUserCancel() {
        assertEquals(StuckReason.USER_CANCEL, ShareTrace.stuckReason("cancelled", null, emptyList()))
        assertEquals(StuckReason.USER_CANCEL, ShareTrace.stuckReason("failed", "GaveUp", listOf(RunEvent.State(1, "ask_first", "payment deny"))))
        assertEquals(StuckReason.MODEL_GAVE_UP, ShareTrace.stuckReason("failed", "GaveUp", emptyList()))
        assertEquals(StuckReason.TIMEOUT, ShareTrace.stuckReason("failed", "StepLimit", emptyList()))
    }

    private fun draft(achieved: Boolean, failure: DraftFailure? = null, steps: Int = 9) =
        ShareDraft("查票订早餐约车", tree.copy(steps = tree.steps.take(steps)), emptyList(),
            GoalVerdict(achieved, "", "qwen-plus"), failure = failure)

    @Test fun publishableOpensToFailedExceptUserCancel() {
        assertTrue(draft(true).publishable)
        assertFalse(draft(true, steps = 5).publishable)
        val f = DraftFailure(2, StuckReason.LOGIN_WALL, ele, null)
        assertTrue(draft(false, f).publishable)
        assertFalse(draft(false, f, steps = 2).publishable)
        assertFalse(draft(false, f.copy(stuckReason = StuckReason.USER_CANCEL)).publishable)
        assertFalse(draft(false, null).publishable)
    }

    @Test fun bodyCarriesOutcomeAndFailure() {
        val f = DraftFailure(2, StuckReason.LOGIN_WALL, ele, "11.20.68")
        val o = Json.parseToJsonElement(RouteDraft.encode(draft(false, f).body("s1"))).jsonObject
        assertEquals("\"failed\"", o["outcome"].toString())
        assertEquals("\"login_wall\"", o["failure"]!!.jsonObject["stuckReason"].toString())
        assertEquals("\"now\"", o["trigger"]!!.jsonObject["kind"].toString())
        assertFalse("segments" in o)
        val ok = Json.parseToJsonElement(RouteDraft.encode(draft(true).body())).jsonObject
        assertEquals("\"achieved\"", ok["outcome"].toString())
        assertFalse("failure" in ok)
        // 没办成又没写失败点:按卡在最后一段、page_unknown
        val fb = Json.parseToJsonElement(RouteDraft.encode(draft(false).body())).jsonObject
        assertEquals("\"page_unknown\"", fb["failure"]!!.jsonObject["stuckReason"].toString())
    }

    @Test fun rideCallIsOrder() {
        fun el(n: String) = UiElement("@e1", "button", n, 0, 0, emptyList(), null, true, false, false)
        for (n in listOf("确认呼叫快车", "立即呼叫", "立即叫车", "确认用车")) {
            assertEquals(n, PayStep.Order, PayStep.of(null, el(n), null, n))
            assertNotNull(n, ai.xianhuang.agent.core.action.PaymentAsk.hit(null, el(n), null, listOf(n)))
        }
        // 不是发出叫车的:客服、入口、取消
        for (n in listOf("呼叫客服", "预约用车", "立即打车", "取消呼叫")) {
            assertNull(n, ai.xianhuang.agent.core.action.PaymentAsk.hit(null, el(n), null, listOf(n)))
        }
        // 开关含义和默认值不变:默认两个都开;「帮你下单」关时叫车停下
        assertEquals(PaySwitches(placeOrder = true, advanceToPay = true), PaySwitches.DEFAULT)
        assertEquals(Refusals.PAY_SWITCH_ORDER, PaySwitches(placeOrder = false).stop(PayStep.Order))
        assertNull(PaySwitches.DEFAULT.stop(PayStep.Order))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun cardParsesContractExample() {
        val text = javaClass.getResource("/routebook/card-v1-example.json")!!.readText()
        val c = RouteCard.parse(text)!!
        assertEquals("rs_0a1b2c3d4e5f6071@1", c.ref)
        assertTrue(c.runnable && c.official)
        assertEquals(3, c.steps.size)
        assertEquals(listOf("ticket"), c.steps[0].askKeys)
        assertEquals(listOf("rp_00000000000000a1"), c.steps[0].knowledgeRefs)
        assertTrue(c.ask("addr")!!.fromContext)
        assertTrue(c.ask("ticket")!!.onlyIfAmbiguous)
        assertEquals("s1.departAt", c.trigger.anchor)
        assertEquals(CardWire.MONEY_PAY_ENTRY, c.money)
        // 未知键忽略
        assertNotNull(RouteCard.parse(text.replaceFirst("{", "{\"future\":1,")))
        assertEquals(c, RouteCard.parse(RouteCard.encode(c)))
    }
}
