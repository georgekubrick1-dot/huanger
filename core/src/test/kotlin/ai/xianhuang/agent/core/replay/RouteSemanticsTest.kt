package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.cap.phone.pagerule.PageCard
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.cap.phone.pagerule.RoutePages
import ai.xianhuang.agent.core.cap.phone.pagerule.S1PeriodTreeReplayTest
import ai.xianhuang.agent.core.cap.phone.pagerule.UiDumpReplay
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.TOOLS
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.verify.AnswerSource
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.assembly.toolDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路书挂页面卡片(0.7.1.2),全部用真机读屏树 / dump:
 * S1 荣耀运动健康(AGI-AN00 读屏树)、S2 滴滴(13R uiautomator dump)、S4 淘宝闪购(联想平板评测读屏树)、S3 淘宝(V2357A 运行时读屏)。
 */
class RouteSemanticsTest {
    private val set = PageRuleSet.bundled()
    private val cards: (String) -> List<PageCard> = { set.cardsFor(it) }

    companion object {
        /** 评测落盘的读屏树(run/screens/NNNN.tree.json 格式),放在 page-rules/route/ 下。 */
        fun tree(name: String): ScreenSnapshot {
            val o = Json.parseToJsonElement(RouteSemanticsTest::class.java.getResourceAsStream("/page-rules/route/$name.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }) as JsonObject
            fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
            fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
            fun JsonObject.bounds() = (this["bounds"] as JsonArray).map { (it as JsonPrimitive).int }
            fun node(n: JsonObject): UiTreeNode = UiTreeNode(n.s("role") ?: "", n.bounds(), n.s("ref"), text = n.s("text"), description = n.s("desc"),
                resourceId = n.s("id"), clickable = n.b("clickable"), scrollable = n.b("scrollable"), selected = n.b("selected"),
                children = (n["children"] as? JsonArray).orEmpty().map { node(it as JsonObject) })
            val els = (o["elements"] as JsonArray).map { it as JsonObject }.map { e ->
                val b = e.bounds()
                UiElement(e.s("ref")!!, e.s("role") ?: "", e.s("name") ?: "", (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, e.s("id"), e.b("clickable"), e.b("editable"), e.b("scrollable"))
            }
            val wins = (o["windows"] as JsonArray).map { it as JsonObject }.map { w ->
                UiWindowTree((w["id"] as JsonPrimitive).int, w.s("type") ?: "application", (w["layer"] as? JsonPrimitive)?.int ?: 0, w.s("title"), w.s("package"),
                    w.b("active"), w.b("focused"), (w["nodes"] as JsonArray).map { node(it as JsonObject) })
            }
            return ScreenSnapshot(o.s("snapshotId")!!, o.s("package"), els, (o["width"] as JsonPrimitive).int, (o["height"] as JsonPrimitive).int, windows = wins)
        }

        fun s3(name: String): ScreenSnapshot {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(RouteSemanticsTest::class.java.getResourceAsStream("/page-rules/s3/$name.xml")!!)
            val els = mutableListOf<UiElement>()
            var seq = 0
            fun conv(e: org.w3c.dom.Element): UiTreeNode {
                val b = Regex("\\d+").findAll(e.getAttribute("bounds")).map { it.value.toInt() }.toList()
                val ref = "@e${++seq}"
                val text = e.getAttribute("text").takeIf { it.isNotEmpty() }
                val desc = e.getAttribute("content-desc").takeIf { it.isNotEmpty() }
                val rid = e.getAttribute("resource-id").takeIf { it.isNotEmpty() }
                val role = e.getAttribute("class").substringAfterLast('.')
                val click = e.getAttribute("clickable") == "true"
                if (b.size == 4) els += UiElement(ref, role, desc ?: text.orEmpty(), (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, rid, click, role == "EditText", false)
                val kids = (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? org.w3c.dom.Element }.filter { it.tagName == "node" }.map(::conv)
                return UiTreeNode(role, b, ref, text = text, description = desc, resourceId = rid, clickable = click, children = kids)
            }
            val root = doc.documentElement
            val tops = (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? org.w3c.dom.Element }.filter { it.tagName == "node" }.map(::conv)
            val pkg = "com.taobao.taobao"
            return ScreenSnapshot(name, pkg, els, 720, 1612, windows = listOf(UiWindowTree(1, "application", 0, null, pkg, true, true, tops)))
        }
    }

    /** 按页走的假手机,每页是一份真机读屏;点到 [links] 里登记的控件名就换页。 */
    private class RealScreen(val pages: Map<String, ScreenSnapshot>, var page: String) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        val links = mutableMapOf<Pair<String, String>, String>()
        var launched = 0
        private var n = 0
        private fun cur() = pages.getValue(page).let { it.copy(snapshotId = "s${++n}") }
        override suspend fun snapshot(): ScreenSnapshot = cur()
        override suspend fun peek(): ScreenSnapshot = cur()
        override suspend fun openApp(packageName: String, cold: Boolean): ActionResult { launched++; return ActionResult.Ok() }
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            val e = pages.getValue(page).elements.first { it.ref == ref }
            taps += ref
            val to = links[page to ref] ?: return ActionResult.Ok(changed = false)
            page = to
            return ActionResult.Ok(changed = true)
        }
    }

    private fun replayer(s: ScreenPort, sink: Events = Events()): Replayer {
        val d = toolDispatcher(s).also { it.captureTargets = true }
        return Replayer(d, ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), gate = {}, sink = sink,
            pages = { RoutePages.lens(cards, set::flowsFor) })
    }

    private fun none() = Anchors(null, emptyList())
    private fun tap(page: String, control: String, pkg: String, sel: Selector? = null, toPage: String? = null) =
        RouteStep("phone_tap", "{}", sel ?: Selector("View", "", "x:id/never", listOf(0, 0, 1, 1), 0, true), Anchors(pkg, emptyList()), Anchors(pkg, emptyList()),
            page = page, control = control, toPage = toPage)

    // ---------- 录制时认页、认控件(真机树) ----------

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun recognizesPagesAndControlsOnRealTrees() {
        // S1 荣耀
        val honor = S1PeriodTreeReplayTest.loadS1("honor-home")
        val hm = RoutePages.match(cards, honor)!!
        assertEquals("honor.home", hm.card.id)
        assertEquals("tab_mine", RoutePages.controlOf(hm, hm.controls["tab_mine"])!!.name)
        // S2 滴滴
        val didi = UiDumpReplay.load("didi/20-home")
        val dm = RoutePages.match(cards, didi)!!
        assertEquals("didi.home", dm.card.id)
        assertEquals("dest_box", RoutePages.controlOf(dm, dm.controls["dest_box"])!!.name)
        assertTrue(RoutePages.match(cards, UiDumpReplay.load("didi/24-estimate"))!!.card.isForbidden)
        // S4 淘宝闪购(评测读屏树):首页、闪购页
        assertEquals("tb.home", RoutePages.match(cards, tree("tb-home"))?.card?.id)
        assertEquals("tb.shangou", RoutePages.match(cards, tree("tb-shangou"))?.card?.id)
        // S3 淘宝详情:加购、立即购买是禁点控件
        val det = RoutePages.match(cards, s3("tb-04-detail-runtime"))!!
        assertTrue(RoutePages.unsafe(RoutePages.controlOf(det, det.controls["add_to_cart"])))
        // 没核对过的卡不认
        assertNull(RoutePages.match({ set.cardsFor(it).map { c -> c.copy(verified = false) } }, didi))
    }

    // ---------- RouteRecorder ----------

    private val goal = "看看荣耀运动健康里我的平均周期"
    private val pkg = "com.hihonor.health"
    private fun act(step: Int, tool: String, page: String? = null, control: String? = null, toPage: String? = null, name: String = "x$step",
                    deny: Boolean = false, risk: String? = "reversible", forbidden: Boolean = false, before: List<String> = emptyList()) =
        RunEvent.ActionTarget(step.toLong() * 10, step, tool, if (tool == "phone_launch_app") """{"package":"$pkg"}""" else "{}",
            if (tool == "phone_tap") Selector("View", name, null, listOf(0, step * 10, 100, step * 10 + 9), 0, true) else null,
            if (tool == "phone_launch_app") none() else Anchors(pkg, before), Anchors(pkg, emptyList()), true, "c$step",
            page = page, control = control, toPage = toPage, controlRisk = if (control != null) risk else null, deny = deny, forbidden = forbidden)
    private fun ok(step: Int, tool: String, extra: String = "") = RunEvent.ToolResult(step.toLong() * 10 + 1, step, tool, """{"ok":true,"changed":true$extra}""", true, null, callId = "c$step")
    private fun pair(a: RunEvent.ActionTarget) = listOf(a, ok(a.step, a.tool))
    private fun runOf(acts: List<RunEvent.ActionTarget>, vararg tail: RunEvent) = listOf(RunEvent.TaskStarted(0, goal, "m")) +
        acts.flatMap(::pair) + tail.toList() + RunEvent.TaskEnded(9999, "succeeded", "平均周期 28 天")

    private val honorActs = listOf(
        act(1, "phone_launch_app", toPage = "honor.home"),
        act(2, "phone_tap", "honor.home", "tab_mine", "honor.mine", "我的"),
        act(3, "phone_tap", "honor.mine", "all_data", "honor.all_data", "所有数据"),
        act(4, "phone_tap", "honor.all_data", "period", "honor.period.cycle", "生理周期"),
        act(5, "phone_tap", "honor.period.cycle", "stats", "honor.period.stats", "统计"),
    )

    @Test fun recordingCarriesPageAndControl() {
        val r = RouteRecorder.record(goal, runOf(honorActs), 1, TOOLS)!!
        assertEquals(listOf(null, "honor.home", "honor.mine", "honor.all_data", "honor.period.cycle"), r.steps.map { it.page })
        assertEquals(listOf(null, "tab_mine", "all_data", "period", "stats"), r.steps.map { it.control })
        assertEquals("honor.period.stats", r.steps.last().toPage)
    }

    @Test fun recordingStopsBeforeDenyCommitAndForbidden() {
        for (bad in listOf(act(4, "phone_tap", "tb.detail", "add_to_cart", name = "加入购物车", deny = true),
                act(4, "phone_tap", "didi.dropoff", "call", name = "呼叫", risk = "commit"),
                act(4, "phone_tap", "wm.confirm", null, name = "备注", forbidden = true))) {
            val r = RouteRecorder.record(goal, runOf(honorActs.take(3) + bad + honorActs.drop(4).map { it.copy(step = it.step + 1, callId = "c${it.step + 1}") }), 1, TOOLS)!!
            assertEquals(bad.toString(), 3, r.steps.size)
        }
    }

    @Test fun readTaskCutsAtAnswerSourceAndWritesReadAt() {
        // 第 6 步读到答案(统计页),之后又滚动、返回绕了一圈
        val after = listOf(
            act(7, "phone_scroll", "honor.period.stats"),
            act(8, "phone_back", "honor.period.stats", toPage = "honor.period.cycle"),
        )
        val src = RunEvent.Sources(9000, listOf(AnswerSource(42, "read", pkg, null, 6)))
        val read = RunEvent.ToolResult(61, 6, "phone_observe", """{"ok":true,"pageCard":{"reads":[{"card":"honor.period.stats","type":"period_stats"}]}}""", null, null, callId = "r6")
        val r = RouteRecorder.record(goal, listOf(RunEvent.TaskStarted(0, goal, "m")) + honorActs.flatMap(::pair) + read + after.flatMap(::pair) + src +
            RunEvent.TaskEnded(9999, "succeeded", "28 天"), 1, TOOLS)!!
        assertEquals(5, r.steps.size)
        assertEquals("honor.period.stats", r.readAt!!.page)
        // 老规则照旧:没有来源就不截
        assertEquals(7, RouteRecorder.record(goal, runOf(honorActs + after), 1, TOOLS)!!.steps.size)
    }

    @Test fun foldsDetours() {
        // A→B→A:在「我的」点进别的页又返回,再点「所有数据」
        val acts = listOf(
            honorActs[0], honorActs[1],
            act(3, "phone_tap", "honor.mine", "settings", "honor.settings", "设置"),
            act(4, "phone_back", "honor.settings", toPage = "honor.mine"),
            act(5, "phone_tap", "honor.mine", "all_data", "honor.all_data", "所有数据"),
            act(6, "phone_tap", "honor.all_data", "period", "honor.period.cycle", "生理周期"),
        )
        val r = RouteRecorder.record(goal, runOf(acts), 1, TOOLS)!!
        assertEquals(listOf(null, "honor.home", "honor.mine", "honor.all_data"), r.steps.map { it.page })
        assertEquals("all_data", r.steps[2].control)
    }

    @Test fun oldRoutesStillDecode() {
        val old = """{"id":"r","template":"t","slots":0,"packages":["p"],"appVersions":{},"steps":[{"tool":"phone_back","argsJson":"{}","target":null,
            "before":{"packageName":"p","texts":["甲","乙"]},"after":{"packageName":"p","texts":[]}}],"lastUsedMs":1}"""
        val r = RouteCodec.decode(old)
        assertNull(r.readAt); assertNull(r.steps[0].page); assertNull(r.steps[0].control)
        val withPage = r.copy(readAt = ReadSpec("honor.period.stats", Anchors("p", emptyList()), "[vid='ov_value_cycle']"),
            steps = r.steps.map { it.copy(page = "a.b", control = "c_d", toPage = "e.f") })
        assertEquals(withPage, RouteCodec.decode(RouteCodec.encode(withPage)))
    }

    // ---------- Replayer(真机树) ----------

    private val honorPkg = "com.hihonor.health"
    private fun honorScreen(start: String): RealScreen {
        val p = listOf("honor-home", "honor-mine", "honor-all_data", "honor-record", "honor-stats").associateWith { S1PeriodTreeReplayTest.loadS1(it) }
        val s = RealScreen(p, start)
        fun link(from: String, card: String, ctl: String, to: String) { s.links[from to RoutePages.match(cards, p.getValue(from))!!.controls.getValue(ctl).ref] = to; assertEquals(card, RoutePages.match(cards, p.getValue(from))!!.card.id) }
        link("honor-home", "honor.home", "tab_mine", "honor-mine")
        link("honor-mine", "honor.mine", "all_data", "honor-all_data")
        link("honor-all_data", "honor.all_data", "period", "honor-record")
        link("honor-record", "honor.period.record", "stats", "honor-stats")
        return s
    }
    private val honorRoute = Route("h", "看周期", 0, listOf(honorPkg), emptyMap(), listOf(
        RouteStep("phone_launch_app", """{"package":"$honorPkg"}""", null, none(), Anchors(honorPkg, emptyList()), toPage = "honor.home"),
        tap("honor.home", "tab_mine", honorPkg),
        tap("honor.mine", "all_data", honorPkg),
        tap("honor.all_data", "period", honorPkg),
        tap("honor.period.record", "stats", honorPkg),
    ), lastUsedMs = 0, readAt = ReadSpec("honor.period.stats", Anchors(honorPkg, emptyList()), "[vid='ov_value_cycle']"))

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun cardSelectorsDriveTheRouteAndReadAtCopiesTheRegion() = runTest {
        val s = honorScreen("honor-home")
        val out = replayer(s).run(RouteChoice(honorRoute, emptyList()))
        assertTrue(out.toString(), out is ReplayOutcome.Completed)
        assertEquals(4, s.taps.size)
        val read = (out as ReplayOutcome.Completed).read!!
        assertEquals("honor.period.stats", read.page)
        assertEquals(listOf("28 天"), read.texts)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun entersMidRouteByPage() = runTest {
        // 冷启动后 App 停在「我的」(上次停在这):不从第 0 步起跑,从「我的」那一步接着走
        val s = honorScreen("honor-mine")
        val sink = Events()
        val out = replayer(s, sink).run(RouteChoice(honorRoute, emptyList()))
        assertTrue(out.toString(), out is ReplayOutcome.Completed)
        assertEquals(0, s.launched)
        assertEquals(3, s.taps.size)
        assertTrue(sink.all.filterIsInstance<RunEvent.Replay>().any { "resumed at step 3" in it.detail })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun stopsOnDenyControlAndForbiddenPage() = runTest {
        val tb = "com.taobao.taobao"
        val det = RealScreen(mapOf("d" to s3("tb-04-detail-runtime")), "d")
        val deny = Route("t", "看价", 0, listOf(tb), emptyMap(), listOf(tap("tb.detail", "add_to_cart", tb)), lastUsedMs = 0)
        assertEquals(ReplayOutcome.StoppedForConfirmation(0), replayer(det).run(RouteChoice(deny, emptyList())))
        assertTrue(det.taps.isEmpty())

        val didi = "com.sdu.didi.psnger"
        val est = RealScreen(mapOf("e" to UiDumpReplay.load("didi/24-estimate")), "e")
        val call = Route("d", "打车", 0, listOf(didi), emptyMap(), listOf(tap("didi.estimate", "call", didi)), lastUsedMs = 0)
        assertEquals(ReplayOutcome.StoppedForConfirmation(0), replayer(est).run(RouteChoice(call, emptyList())))
        assertTrue(est.taps.isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun cardControlWinsOverStaleRecordedSelector() = runTest {
        // 滴滴首页:录制时的选择器已失效(资源名对不上),卡片当前的选择器照样找到「终点」框
        val didi = "com.sdu.didi.psnger"
        val home = UiDumpReplay.load("didi/20-home")
        val s = RealScreen(mapOf("h" to home, "d" to UiDumpReplay.load("didi/21-dest")), "h")
        s.links["h" to RoutePages.match(cards, home)!!.controls.getValue("dest_box").ref] = "d"
        val r = Route("d", "打车", 0, listOf(didi), emptyMap(), listOf(tap("didi.home", "dest_box", didi)), lastUsedMs = 0)
        assertEquals(ReplayOutcome.Completed(1), replayer(s).run(RouteChoice(r, emptyList())))
        assertEquals(1, s.taps.size)
    }
}
