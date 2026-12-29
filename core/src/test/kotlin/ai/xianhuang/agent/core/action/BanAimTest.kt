package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.gate.classify
import ai.xianhuang.agent.core.guard.OperationGuards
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun el(ref: String, name: String, b: List<Int>, clickable: Boolean = true) =
    UiElement(ref, if (clickable) "button" else "text", name, b[0] + b[2], b[1] + b[3], b, null, clickable, false, false)

/** 合成的确认订单页(0–999 网格,照 0.7.3.10 回归那一页的版式,字和店名都是编的):商品卡整张可点、里面标题、数量、价格各自可点,服务标签不可点。 */
private val ORDER_PAGE = listOf(
    el("@e1", "返回", listOf(32, 8, 96, 37)),
    el("@e2", "示例文具店", listOf(138, 246, 957, 270)),
    el("@e3", "", listOf(43, 283, 957, 397)),
    el("@e4", "商品图片", listOf(43, 286, 277, 394), clickable = false),
    el("@e5", "示例回形针 100 枚", listOf(309, 287, 851, 309)),
    el("@e6", "数量，x1", listOf(893, 284, 957, 309)),
    el("@e7", "x1", listOf(907, 285, 943, 307), clickable = false),
    el("@e8", "规格:100 枚", listOf(309, 314, 851, 334), clickable = false),
    el("@e9", "假一赔四", listOf(309, 340, 431, 360), clickable = false),
    el("@e10", "极速退款", listOf(453, 340, 575, 360), clickable = false),
    el("@e11", "7天无理由退换", listOf(596, 340, 798, 360), clickable = false),
    el("@e12", "优惠后￥6.8", listOf(309, 366, 577, 388)),
    el("@e13", "免密支付￥6.8", listOf(43, 945, 957, 993)),
)

/** 合成的购物车页:回形针那一行的「x1」在上面一些的位置。 */
private val CART_PAGE = listOf(
    el("@e1", "返回", listOf(32, 8, 96, 37)),
    el("@e20", "购物车(3)", listOf(100, 40, 300, 70), clickable = false),
    el("@e21", "", listOf(20, 200, 980, 260)),
    el("@e22", "示例回形针 100 枚", listOf(373, 222, 836, 237), clickable = false),
    el("@e23", "x1", listOf(896, 224, 919, 233)),
    el("@e24", "结算(1)", listOf(750, 940, 980, 990)),
)

/** 一块会换页的屏:[page] 是此刻的元素;读屏计数登记编号 s1、s2…,看一眼不登记。 */
private class ShopScreen(var page: List<UiElement>) : ScreenPort by FakeScreen() {
    val taps = mutableListOf<String>()
    var reads = 0
    override suspend fun snapshot(): ScreenSnapshot { reads++; return ScreenSnapshot("s$reads", "com.shop.demo", page, 1080, 2340) }
    override suspend fun peek(): ScreenSnapshot = ScreenSnapshot("peek", "com.shop.demo", page, 1080, 2340)
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun screenshotPng(): ByteArray = byteArrayOf(1, 2, 3)
}

private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

/**
 * 0.7.3.10 真机回归(s23 淘宝改数量,原始记录只在本机):
 * F1 用户说了「不要提交订单、也不要付款」,模型在确认订单页按坐标点「x1」数量,落点在数量按钮上沿外一点、落进整张商品卡,
 * 禁购判定把商品卡里的服务标签「极速退款」当成了被点的东西,又把「退款」算成下单,拦成 purchase_not_requested。
 * F2 交回后模型截了图再按坐标点,仍报 screen_changed_by_user:截图不算「交回后看过」,要截到拦满两次才放行。
 */
class BanAimTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private val handback = HandbackScreen()
    private var onGate: () -> Unit = {}
    private val said = "把购物车里那盒回形针的数量改成 3，只到确认订单页，不要提交订单，也不要付款。"

    private fun executor(d: ai.xianhuang.agent.core.tool.ToolDispatcher) =
        ActionExecutor(d, OperationGuards(), ConfirmationGate(), gate = { onGate() }, recorder = ActionRecorder(sink), handback = handback, autonomous = false)
    private fun states() = events.filterIsInstance<RunEvent.State>().filter { it.name == HandbackScreen.STATE }.map { it.detail.substringBefore(' ') }

    // ---- F1:取准被点的东西 ----

    @Test fun coordinateTapOnTheCardEdgeIsNotTheServiceTagsInside() {
        val s = ScreenSnapshot("s1", "com.shop.demo", ORDER_PAGE, 1080, 2340)
        // 回归原样:落点在「数量，x1」上沿外一点,落进整张商品卡;卡里的「极速退款」不在落点上
        assertNull(IrreversibleDetector.classify("phone_tap", args("""{"x":915,"y":283,"target":"回形针行右侧数量"}"""), s, s))
        // 点在服务标签那一行上:落点就在那几个字上,照旧按它们判(词怎么算见下一个用例)
        assertEquals("极速退款", IrreversibleDetector.classify("phone_tap", args("""{"x":500,"y":350}"""), s, s)?.matched)
    }

    @Test fun anUnnamedButtonStillCountsItsOwnLabelWhereverItIsTapped() {
        // 没名字的可点块里只有一段字、没有别的可点控件:它就是一个按钮,点在字旁边也按那段字判(行为不变)
        val bar = ScreenSnapshot("s1", "com.shop.demo", listOf(
            el("@e1", "", listOf(600, 930, 980, 990)),
            el("@e2", "提交订单", listOf(700, 945, 880, 975), clickable = false),
        ), 1080, 2340)
        assertEquals(IrrevAction.order, IrreversibleDetector.classify("phone_tap", args("""{"x":620,"y":935}"""), bar, bar)?.action)
        // 卡片里落点正好在一段动作字上:照旧按它判
        val card = ScreenSnapshot("s1", "com.shop.demo", listOf(
            el("@e1", "", listOf(20, 200, 980, 400)),
            el("@e2", "商品标题", listOf(100, 210, 800, 240)),
            el("@e3", "立即购买", listOf(700, 350, 900, 390), clickable = false),
        ), 1080, 2340)
        assertEquals(IrrevAction.order, IrreversibleDetector.classify("phone_tap", args("""{"x":800,"y":370}"""), card, card)?.action)
    }

    @Test fun quantityTapOnTheOrderPageRunsWhileBuyingIsBanned() = runTest {
        val screen = ShopScreen(ORDER_PAGE)
        val d = toolDispatcher(screen)
        d.ctx.purchaseBan.userSaid(said)
        assertTrue(d.ctx.purchaseBan.active)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val out = executor(d).run(Part.ToolCall("t", "phone_tap", """{"x":915,"y":283,"target":"回形针行右侧数量"}"""), Origin.Model(3))
        assertTrue("$out", out is ActionOutcome.Ran)
        assertEquals(1, screen.taps.size)
    }

    @Test fun refundWordsAreNotBuyingUnderTheBan() = runTest {
        // 点在「极速退款」那几个字上:退款不是下单、付款,禁购不拦(要不要先问照别的闸门)
        val screen = ShopScreen(ORDER_PAGE)
        val d = toolDispatcher(screen)
        d.ctx.purchaseBan.userSaid(said)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val out = executor(d).run(Part.ToolCall("t", "phone_tap", """{"x":500,"y":350}"""), Origin.Model(3))
        assertFalse("$out", out is ActionOutcome.Refused && out.code == Refusals.PURCHASE_BANNED)
        // 真下单、付款的那一下照旧拦
        val pay = executor(d).run(Part.ToolCall("p", "phone_tap", """{"ref":"@e13","snapshotId":"s1"}"""), Origin.Model(4))
        assertTrue("$pay", pay is ActionOutcome.Refused && pay.code == Refusals.PURCHASE_BANNED)
    }

    // ---- F2:交回后截过图就算看过新屏 ----

    @Test fun coordinateTapAfterAScreenshotTakenAfterTheHandbackRuns() = runTest {
        val screen = ShopScreen(CART_PAGE)
        val d = toolDispatcher(screen, visionEnabled = true)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        // 接管里用户点了「结算」,换到确认订单页,再交回
        screen.page = ORDER_PAGE; handback.noteHandback()
        Thread.sleep(5)
        d.execute(Part.ToolCall("shot", "phone_screenshot", "{}"))
        val out = executor(d).run(Part.ToolCall("t", "phone_tap", """{"x":925,"y":296,"target":"回形针行右侧数量"}"""), Origin.Model(5))
        assertTrue("$out", out is ActionOutcome.Ran)
        assertEquals(listOf("fresh"), states())
        assertNull(handback.pendingSince)
    }

    @Test fun refsFromBeforeTheHandbackStayStaleAfterAScreenshot() = runTest {
        // 截图不刷新元素编号:拿交回前那一屏的编号点,照旧先核对
        val screen = ShopScreen(CART_PAGE)
        val d = toolDispatcher(screen, visionEnabled = true)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        screen.page = ORDER_PAGE; handback.noteHandback()
        Thread.sleep(5)
        d.execute(Part.ToolCall("shot", "phone_screenshot", "{}"))
        val out = executor(d).run(Part.ToolCall("t", "phone_tap", """{"ref":"@e23","snapshotId":"s1"}"""), Origin.Model(5))
        assertTrue("$out", out is ActionOutcome.Refused && out.code == HandbackScreen.CODE)
        assertTrue(screen.taps.isEmpty())
    }

    @Test fun aScreenshotFromBeforeTheHandbackDoesNotCount() = runTest {
        val screen = ShopScreen(CART_PAGE)
        val d = toolDispatcher(screen, visionEnabled = true)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        d.execute(Part.ToolCall("shot", "phone_screenshot", "{}"))
        Thread.sleep(5)
        screen.page = ORDER_PAGE; handback.noteHandback()
        val out = executor(d).run(Part.ToolCall("t", "phone_tap", """{"x":925,"y":296,"target":"回形针行右侧数量"}"""), Origin.Model(5))
        assertTrue("$out", out is ActionOutcome.Refused && out.code == HandbackScreen.CODE)
    }

    @Test fun aStaleReadIsNotUsedToNudgeAPointTakenFromANewerScreenshot() = runTest {
        // 截图之后按坐标点、target 引着「x1」:最近一次读屏还是交回前的购物车,那里的「x1」框不是模型看到的那个,不按它挪点
        val screen = ShopScreen(CART_PAGE)
        val d = toolDispatcher(screen, visionEnabled = true)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        screen.page = ORDER_PAGE; handback.noteHandback()
        Thread.sleep(5)
        d.execute(Part.ToolCall("shot", "phone_screenshot", "{}"))
        val out = executor(d).run(Part.ToolCall("t", "phone_tap", """{"x":907,"y":245,"target":"商品行右侧的「x1」"}"""), Origin.Model(5))
        assertTrue("$out", out is ActionOutcome.Ran)
        assertFalse("没按旧屏挪点:${out.execution().content}", "aimedAt" in out.execution().content)
        // 屏没变(截图看的就是读到的那一屏):照旧按那一屏纠偏
        val same = ShopScreen(CART_PAGE)
        val sd = toolDispatcher(same, visionEnabled = true)
        sd.execute(Part.ToolCall("o", "phone_observe", "{}"))
        Thread.sleep(5)
        sd.execute(Part.ToolCall("shot", "phone_screenshot", "{}"))
        val nudged = ActionExecutor(sd, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink), autonomous = false)
            .run(Part.ToolCall("t", "phone_tap", """{"x":907,"y":245,"target":"商品行右侧的「x1」"}"""), Origin.Model(5))
        assertTrue("$nudged", nudged is ActionOutcome.Ran)
        assertTrue("${nudged.execution().content}", "aimedAt" in nudged.execution().content)
    }
}
