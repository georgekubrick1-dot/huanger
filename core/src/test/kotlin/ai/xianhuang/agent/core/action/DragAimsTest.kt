package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.DragStroke
import ai.xianhuang.agent.core.uistate.HomeFixture
import ai.xianhuang.agent.core.uistate.HomeGrid
import ai.xianhuang.agent.core.uistate.ScreenBoxes
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.toPx
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三星第 2 页的真实节点(夹具同 HomeGridTest):第 6 排整排空着。拖动之后端口把按下的那个图标挪到松手的那一格
 * (按在空白上就什么都不动),好核对结果里写的前后变化。
 */
private class Launcher(private val launcher: Boolean = true) : ScreenPort by FakeScreen() {
    private var shown = HomeFixture.load("s23-p2")
    private var reads = 0
    var dragged: List<DragStroke.Point>? = null

    private fun withElements(s: ScreenSnapshot): ScreenSnapshot = s.copy(
        snapshotId = "s${++reads}", launcher = launcher,
        elements = ScreenBoxes.of(s).mapIndexed { i, b ->
            UiElement("@e${i + 1}", "TextView", b.name, toPx(b.centerX, s.width), toPx(b.centerY, s.height), listOf(b.left, b.top, b.right, b.bottom), null, clickable = true, editable = false, scrollable = false)
        })

    override suspend fun snapshot() = withElements(shown)
    override suspend fun peek() = withElements(shown)

    override suspend fun drag(points: List<DragStroke.Point>): ActionResult {
        dragged = points
        fun milli(px: Int, size: Int) = px * 1000 / size
        val fx = milli(points.first().x, shown.width); val fy = milli(points.first().y, shown.height)
        val tx = milli(points.last().x, shown.width); val ty = milli(points.last().y, shown.height)
        val picked = ScreenBoxes.at(ScreenBoxes.of(shown), fx, fy) ?: return ActionResult.Ok(changed = false)
        fun edit(n: UiTreeNode): UiTreeNode =
            if (ScreenBoxes.at(listOf(picked), (n.bounds.getOrElse(0) { -1 } + n.bounds.getOrElse(2) { -1 }) / 2, (n.bounds.getOrElse(1) { -1 } + n.bounds.getOrElse(3) { -1 }) / 2) != null && n.text == picked.name) {
                val w = picked.width; val h = picked.height
                n.copy(bounds = listOf(tx - w / 2, ty - h / 2, tx - w / 2 + w, ty - h / 2 + h))
            } else n.copy(children = n.children.map(::edit))
        shown = shown.copy(windows = shown.windows.map { w -> w.copy(nodes = w.nodes.map(::edit)) })
        return ActionResult.Ok(changed = true)
    }
}

/** phone_drag 的各点在执行入口换成坐标、结果里写按下处和前后变化(验证报告 桌面编辑-验证-1219 阻塞 1、4)。 */
@org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)")
class DragAimsTest {
    private val sink = object : RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) {} }
    private fun executor(screen: ScreenPort) =
        ActionExecutor(toolDispatcher(screen), OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink))
    private suspend fun run(e: ActionExecutor, tool: String, args: String) = (e.run(Part.ToolCall("c", tool, args), Origin.Model(1)) as ActionOutcome.Ran).content
    private fun JsonObject.s(k: String) = (this[k] as JsonPrimitive).content

    private val grid = HomeGrid.of(HomeFixture.load("s23-p2"))!!
    private val first = grid.cells.first().occupant!!
    private val free = grid.empty.first()

    @Test fun observeOnTheLauncherCarriesTheGrid() = runTest {
        val g = run(executor(Launcher()), "phone_observe", "{}")[HomeGrid.FIELD]!!.jsonObject
        assertEquals("2/4", g.s("page"))
        assertEquals(JsonArray(grid.empty.map { JsonPrimitive("r${it.row}c${it.column} [${it.x},${it.y}]") }), g["empty"])
        // 不是桌面程序的屏不带
        assertNull(run(executor(Launcher(launcher = false)), "phone_observe", "{}")[HomeGrid.FIELD])
    }

    @Test fun refAndLooseCoordinatesBecomePointsAndTheResultSaysWhatMoved() = runTest {
        val screen = Launcher()
        val e = executor(screen)
        val observed = run(e, "phone_observe", "{}")
        val ref = (observed["elements"] as JsonArray).map { it.jsonObject }.first { (it["name"] as? JsonPrimitive)?.content == first.name }.s("ref")
        val r = run(e, "phone_drag", """{"from":"$ref","to":"${free.x},${free.y}"}""")
        assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        // 按下点是那个图标此刻边界的中心(千分位换成像素)
        val pts = screen.dragged!!
        assertEquals(toPx(first.centerX, 1080) to toPx(first.centerY, 2340), pts.first().x to pts.first().y)
        assertEquals(toPx(free.x, 1080) to toPx(free.y, 2340), pts.last().x to pts.last().y)
        assertEquals("「${first.name}」", r.s("pressedOn"))
        assertTrue(r.s("releasedOn"), r.s("releasedOn").startsWith("blank"))
        assertEquals("[${first.centerX},${first.centerY}]", r["resolvedPoints"]!!.jsonObject["from"].toString())
        val change = r["layoutChange"]!!.jsonObject
        assertTrue(change.toString(), change.s("pressedItem").startsWith("${first.name}: now at r6c1"))
        assertEquals(1, (change["moved"] as JsonArray).size)
    }

    @Test fun elementNameWorksWhenExactlyOneMatches() = runTest {
        val screen = Launcher()
        val r = run(executor(screen), "phone_drag", """{"from":"${first.name}","to":{"x":${free.x},"y":${free.y}}}""")
        assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        assertEquals("「${first.name}」", r.s("pressedOn"))
        val none = run(executor(Launcher()), "phone_drag", """{"from":"不存在的应用","to":[${free.x},${free.y}]}""")
        assertEquals("element_not_found", none.s("error"))
    }

    /** 桌面上按坐标拿:要说拿的是什么;那一点上不是它(空白、别的东西)就不按,告诉它那里是什么、它要的在哪(复验3 vivo:盲拖抓起了小组件)。 */
    @Test fun coordinatesOnTheHomeScreenNeedTheItemAndAreCheckedBeforePressing() = runTest {
        val screen = Launcher()
        val e = executor(screen)
        val to = "[${grid.empty.last().x},${grid.empty.last().y}]"
        val bare = run(e, "phone_drag", """{"from":[${free.x},${free.y}],"to":$to}""")
        assertEquals("invalid_arguments", bare.s("error"))
        assertTrue(bare.s("message"), "blank" in bare.s("message") && "item" in bare.s("message"))
        val other = grid.cells.first { it.occupant != null && it.occupant!!.name != first.name }.occupant!!
        val wrong = run(e, "phone_drag", """{"from":[${other.centerX},${other.centerY}],"item":"${first.name}","to":$to}""")
        assertEquals("item_not_there", wrong.s("error"))
        assertTrue(wrong.s("message"), "「${other.name}」" in wrong.s("message") && "r1c1" in wrong.s("message"))
        assertNull(screen.dragged)
        // 对得上:照常拖;名字写在 from 对象里也认
        val right = run(e, "phone_drag", """{"from":{"x":${first.centerX},"y":${first.centerY},"name":"${first.name}"},"to":$to,"durationMs":900,"target":"${first.name}"}""")
        assertEquals(right.toString(), JsonPrimitive(true), right["ok"])
        assertTrue(screen.dragged != null)
    }

    /** 没点名的落点上有东西:不按,说那里是什么(点了名才并进去)。 */
    @Test fun anUnnamedDropPointOnAnotherItemIsRefusedBeforePressing() = runTest {
        val screen = Launcher()
        val other = grid.cells.first { it.occupant != null && it.occupant!!.name != first.name }.occupant!!
        val r = run(executor(screen), "phone_drag", """{"from":"${first.name}","to":[${other.centerX},${other.centerY}]}""")
        assertEquals("invalid_arguments", r.s("error"))
        assertTrue(r.s("message"), "「${other.name}」" in r.s("message"))
        assertNull(screen.dragged)
    }

    @Test fun refThatIsNotOnTheScreenNowIsNotDragged() = runTest {
        val screen = Launcher()
        val r = run(executor(screen), "phone_drag", """{"from":"@e999","to":[${free.x},${free.y}]}""")
        assertEquals("ref_expired", r.s("error"))
        assertNull(screen.dragged)
        val bad = run(executor(screen), "phone_drag", """{"from":[1,2,3],"to":[4,5]}""")
        assertEquals("invalid_arguments", bad.s("error"))
        assertNull(screen.dragged)
    }
}
