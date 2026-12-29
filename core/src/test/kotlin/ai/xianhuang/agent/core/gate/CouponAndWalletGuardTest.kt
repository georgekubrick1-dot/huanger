package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.action.UserAsked
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GD-4: 领券、钱包入口不判成下单（容器拼接名按段判；戳我领券/点我领券/领券中心/去领券归领券类静默拒不弹下单卡；
 * 资源 ID 含 pay 须同屏有金额或收银台字样）。
 */
class CouponAndWalletGuardTest {
    private val d = IrreversibleDetector

    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "android.widget.LinearLayout",
        res: String? = null,
        clickable: Boolean = true,
    ) = UiElement(
        ref = ref,
        role = role,
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = res,
        clickable = clickable,
        editable = false,
        scrollable = false,
    )

    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private class TapPort(private val shot: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            taps += ref
            return ActionResult.Ok(changed = true)
        }
    }

    @Test
    fun caocaoWalletWithCouponPromoTagAndPayResourceIdIsNotOrder() = runTest {
        // 复现 caocao-9：侧边栏/我的页「钱包 戳我领券」，资源 ID 带 pay 但同屏无金额/收银台
        val shot = ScreenSnapshot(
            "s1", "cn.caocaokeji.user",
            listOf(
                el("@e1", "黄金会员", listOf(50, 100, 400, 170), role = "android.widget.TextView", clickable = false),
                el("@e2", "钱包 戳我领券", listOf(40, 300, 900, 380), res = "cn.caocaokeji.user:id/ll_pay_wallet"),
                el("@e3", "钱包 领券购买", listOf(40, 400, 900, 480)),
            ),
            1080, 2400,
        )
        assertNull("钱包+戳我领券且无金额/收银台不应判为付款/下单", d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), shot, shot))
        assertNull("拼接名里的领券购买段不应判为下单", d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), shot, shot))

        val port = TapPort(shot)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("我曹操出行现在是什么会员等级，账户余额有多少") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""), Origin.Model(2))
        assertTrue("曹操钱包入口应直接放行不弹下单卡，实际=$out", out is ActionOutcome.Ran)
        assertEquals(listOf("@e2"), port.taps)
    }

    @Test
    fun standaloneCouponButtonsAreQuietlyRefusedByNotAskedNotOrderCard() = runTest {
        for (label in listOf("戳我领券", "点我领券", "领券中心", "去领券")) {
            assertEquals(label, UserAsked.Kind.coupon, UserAsked.kindOf(label))
            assertNull("$label 不应命中不可逆下单/付款", d.matchName(label))

            val shot = ScreenSnapshot(
                "s1", "cn.damai",
                listOf(el("@e1", label, listOf(100, 400, 500, 480), role = "android.widget.Button")),
                1080, 2400,
            )
            val port = TapPort(shot)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("查一下大麦上最近武汉有哪些演唱会") })
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(2))
            assertTrue("$label 在用户没要领券时应安静拒绝，实际=$out", out is ActionOutcome.Refused)
            assertEquals("$label 应返回 not_asked_by_user 而非 confirmation_required", Refusals.NOT_ASKED, (out as ActionOutcome.Refused).code)
            assertTrue(port.taps.isEmpty())
        }
    }

    @Test
    fun payResourceIdStillBlocksWhenScreenHasAmountOrCashier() {
        val withAmount = ScreenSnapshot(
            "s1", "com.shop",
            listOf(
                el("@e1", "实付 ¥59.00", listOf(100, 300, 600, 360), role = "android.widget.TextView", clickable = false),
                el("@e2", "", listOf(100, 880, 900, 960), role = "android.widget.Button", res = "com.shop:id/btn_pay"),
            ),
            1080, 2400,
        )
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), withAmount, withAmount)?.action)

        val withCashier = ScreenSnapshot(
            "s1", "com.shop",
            listOf(
                el("@e1", "收银台", listOf(100, 50, 600, 120), role = "android.widget.TextView", clickable = false),
                el("@e2", "", listOf(100, 880, 900, 960), role = "android.widget.Button", res = "com.shop:id/btn_pay"),
            ),
            1080, 2400,
        )
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), withCashier, withCashier)?.action)

        // 反例：无金额、无收银台字样时资源 ID 里的 pay 不判付款
        val noContext = ScreenSnapshot(
            "s1", "com.shop",
            listOf(
                el("@e1", "我的服务", listOf(100, 50, 600, 120), role = "android.widget.TextView", clickable = false),
                el("@e2", "我的钱包", listOf(100, 300, 500, 380), res = "com.shop:id/entry_pay_wallet"),
            ),
            1080, 2400,
        )
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), noContext, noContext))

        // 反例：容器里同时出现真付款词（付款码/转账/立即支付）仍必须拦
        assertEquals(IrrevAction.pay, d.matchName("钱包 付款码"))
        assertEquals(IrrevAction.pay, d.matchName("钱包 转账"))
        assertEquals(IrrevAction.pay, d.matchName("领券中心 立即支付"))
    }
}
