package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.button
import ai.xianhuang.agent.core.testing.field
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ArgReconcile
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一屏:我的、两个关注、删除、一个搜索框和「提交订单」;元素边框是千分位,每个占 y±40。 */
private class Page : ScreenPort by FakeScreen() {
    val calls = mutableListOf<String>()
    private var reads = 0
    private val shown = listOf(
        button("@e1", "我的页面", y = 100), button("@e2", "关注", y = 300), button("@e3", "关注", y = 400),
        button("@e4", "删除", y = 500), field("@e5", "搜索商品", y = 700).copy(placeholder = "搜索商品"),
        button("@e6", "提交订单", y = 900),
    )
    override suspend fun snapshot() = ScreenSnapshot("s${++reads}", "com.shop", shown, 1080, 2400)
    override suspend fun peek() = ScreenSnapshot("peek", "com.shop", shown, 1080, 2400)
    override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { calls += "tap $ref" }
    override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok(changed = true).also { calls += "tapXY" }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok(changed = true).also { calls += "type $ref $text" }
}

/**
 * 同一个目标给了两种指法(C8,上轮 TL-2;0.7.3.7 J §6-7):认得出是同一个控件就去掉多余那份照做,结果里列出没用的参数,
 * 运行记录记一条;指向不同控件、认不出来时照旧按参数错退回,不执行。消解后照常过守卫和审批。
 */
class ArgReconcileTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }

    private suspend fun setup(): Triple<Page, ActionExecutor, String> {
        val page = Page()
        val tools: ToolDispatcher = toolDispatcher(page)
        val seen = tools.execute(Part.ToolCall("o", "phone_observe", "{}")).content
        val sid = (seen["snapshotId"] as JsonPrimitive).content
        return Triple(page, ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink)), sid)
    }

    private suspend fun run(e: ActionExecutor, tool: String, args: String): ActionOutcome = e.run(Part.ToolCall("c", tool, args), Origin.Model(1))
    private fun content(o: ActionOutcome): JsonObject = when (o) {
        is ActionOutcome.Ran -> o.content
        is ActionOutcome.Refused -> o.content
        else -> error("$o")
    }
    private fun ignored(c: JsonObject) = (c[ArgReconcile.IGNORED] as? JsonArray)?.map { (it as JsonPrimitive).content }
    private fun reconciled() = events.filterIsInstance<RunEvent.State>().filter { it.name == ArgReconcile.EVENT }.map { it.detail }

    @Test fun descriptionAndRefOfTheSameElementTapsTheRef() = runTest {
        val (page, e, sid) = setup()
        val c = content(run(e, "phone_tap", """{"element":"我的页面","ref":"@e1","snapshotId":"$sid"}"""))
        assertEquals("$c", JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap @e1"), page.calls)
        assertEquals(listOf("element"), ignored(c))
        assertEquals(listOf("phone_tap element+ref"), reconciled())
    }

    @Test fun descriptionAndRefOfDifferentElementsIsStillRejected() = runTest {
        val (page, e, sid) = setup()
        val c = content(run(e, "phone_tap", """{"element":"我的页面","ref":"@e4","snapshotId":"$sid"}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), c["error"])
        assertTrue(page.calls.isEmpty())
        assertTrue(reconciled().isEmpty())
    }

    @Test fun refFromAScreenNoLongerKeptIsStillRejected() = runTest {
        val (page, e, _) = setup()
        val c = content(run(e, "phone_tap", """{"element":"我的页面","ref":"@e1","snapshotId":"s99"}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), c["error"])
        assertTrue(page.calls.isEmpty())
    }

    @Test fun descriptionWithAStraySnapshotIdGoesByTheDescription() = runTest {
        val (page, e, sid) = setup()
        val c = content(run(e, "phone_tap", """{"element":"我的页面","snapshotId":"$sid"}"""))
        assertEquals("$c", JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap @e1"), page.calls)
        assertEquals(listOf("snapshotId"), ignored(c))
    }

    @Test fun descriptionAndAPointInsideItTapsTheElement() = runTest {
        val (page, e, _) = setup()
        val c = content(run(e, "phone_tap", """{"element":"我的页面","x":500,"y":110}"""))
        assertEquals("$c", JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap @e1"), page.calls)
        assertEquals(listOf("x", "y"), ignored(c))
    }

    @Test fun thePointPicksOneOfTwoSameNamedElements() = runTest {
        val (page, e, _) = setup()
        val c = content(run(e, "phone_tap", """{"element":"关注","x":500,"y":410}"""))
        assertEquals("$c", JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap @e3"), page.calls)
    }

    @Test fun descriptionAndAPointElsewhereIsStillRejected() = runTest {
        val (page, e, _) = setup()
        val c = content(run(e, "phone_tap", """{"element":"我的页面","x":500,"y":500}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), c["error"])
        assertTrue(page.calls.isEmpty())
        // 两个同名、点又不在任何一个上:不猜
        val two = content(run(e, "phone_tap", """{"element":"关注","x":500,"y":800}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), two["error"])
        assertTrue(page.calls.isEmpty())
    }

    @Test fun refAndAPointInsideItTapsTheRef() = runTest {
        val (page, e, sid) = setup()
        val c = content(run(e, "phone_tap", """{"ref":"@e4","snapshotId":"$sid","x":300,"y":520}"""))
        assertEquals("$c", JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tap @e4"), page.calls)
        assertEquals(listOf("x", "y"), ignored(c))
        val off = content(run(e, "phone_tap", """{"ref":"@e4","snapshotId":"$sid","x":300,"y":100}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), off["error"])
        assertEquals(listOf("tap @e4"), page.calls)
    }

    @Test fun snapshotIdWithoutARefTapsThePoint() = runTest {
        val (page, e, sid) = setup()
        val c = content(run(e, "phone_tap", """{"snapshotId":"$sid","x":300,"y":100}"""))
        assertEquals("$c", JsonPrimitive(true), c["ok"])
        assertEquals(listOf("tapXY"), page.calls)
        assertEquals(listOf("snapshotId"), ignored(c))
        // 只给 snapshotId、别的什么都没给:不知道点哪儿,照旧退回
        val bare = content(run(e, "phone_tap", """{"snapshotId":"$sid"}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), bare["error"])
        // 打字只给 snapshotId:没给编号是打进焦点框,不替它猜
        val typed = content(run(e, "phone_type_text", """{"snapshotId":"$sid","text":"耳机"}"""))
        assertEquals(JsonPrimitive("invalid_arguments"), typed["error"])
        assertEquals(listOf("tapXY"), page.calls)
    }

    @Test fun typingIntoTheSameFieldTwoWays() = runTest {
        val (page, e, sid) = setup()
        val c = content(run(e, "phone_type_text", """{"element":"搜索商品","ref":"@e5","snapshotId":"$sid","text":"耳机"}"""))
        assertEquals("$c", JsonPrimitive(true), c["ok"])
        assertEquals(listOf("type @e5 耳机"), page.calls)
    }

    /** 反例:消解只去掉多余的参数,不跳过审批;下单键照样先问。 */
    @Test fun reconciledTapStillGoesThroughApproval() = runTest {
        val (page, e, sid) = setup()
        val o = run(e, "phone_tap", """{"element":"提交订单","ref":"@e6","snapshotId":"$sid"}""")
        o as ActionOutcome.Refused
        assertEquals("confirmation_required", o.code)
        assertTrue(page.calls.isEmpty())
        val byPoint = run(e, "phone_tap", """{"element":"提交订单","x":500,"y":900}""")
        assertEquals("confirmation_required", (byPoint as ActionOutcome.Refused).code)
        assertTrue(page.calls.isEmpty())
    }
}
