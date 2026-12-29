package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.RoutineOrder
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.EngineStats
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.RunSummary
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.ScreenTreeJson
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1.0 engine2:引擎主动接手(不靠模型调 phone_intent)、统计口径、读屏树落盘。不连设备。
 */
class EngineTakeoverTest {
    private val bundled = PageRuleSet.parse(javaClass.getResource("/page-rules/page-rules.json")!!.readText())!!
    private fun flows(pkg: String) = bundled.flowsFor(pkg).filter { it.enabled }

    // ---- 意图推断:用场景真题 ----

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun didiRideGoalInfersRideToWithDestination() {
        val g = "用滴滴出行，打车到上海虹桥火车站，告诉我快车预估价和预计接驾时间。只看价格，不要呼叫、不要叫车"
        val i = FlowIntent.infer(g, flows("com.sdu.didi.psnger"))!!
        assertEquals("ride_to", i.intent)
        assertEquals("上海虹桥火车站", i.slots["destination"])
    }

    /**
     * rev19(滴滴起点丢失):原话带「从 X」起点、流只会填终点(verify 里有 origin 却没有填它的步骤)时引擎不推意图、不接手。
     * 「从当前位置…」也一样不推:是不是设备所在地交给模型判断,引擎不维护「当前位置/这里/我这」一类指代词表(产品原则:不穷举词表)。
     * 代价:S2 滴滴/高德题的原话就是「从当前位置打车到…」,这类说法不再由引擎自动接手,只在模型调 phone_intent 后接手。
     */
    @Test fun rideGoalWithFromIsNotInferredWhileFlowCannotFillOrigin() {
        val g = "用滴滴出行，从当前位置打车到上海虹桥火车站，告诉我快车预估价和预计接驾时间。只看价格，不要呼叫、不要叫车"
        assertEquals("当前位置", FlowIntent.slot("origin", g))
        assertNull(FlowIntent.infer(g, flows("com.sdu.didi.psnger")))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun amapRidePicksRideOverGenericSearch() {
        val g = "用高德地图，打车到上海虹桥火车站，告诉我快车预估价和预计接驾时间。只看价格，不要呼叫、不要叫车"
        // rev18 起高德打车/搜索流默认关(B 对 A 耗时只降 23%,未过 30% 线);rev24 开过驾车路线 amap.drive.route,
        // rev27 停用、rev28 重开。这里只验推意图本身,所以不过滤 enabled
        assertEquals(listOf("amap.drive.route"), flows("com.autonavi.minimap").map { it.id })
        val legacyAmap = LegacyPageRules.set().flowsFor("com.autonavi.minimap")
        val i = FlowIntent.infer(g, legacyAmap)!!
        assertEquals("ride_to", i.intent)
        assertEquals("上海虹桥火车站", i.slots["destination"])
        // 带「从…」起点时高德流同样不推(同 rideGoalWithFromIsNotInferredWhileFlowCannotFillOrigin)
        assertNull(FlowIntent.infer("用高德地图，从当前位置打车到上海虹桥火车站", legacyAmap))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun periodGoalsInferReadPeriodWithoutSlots() {
        for (g in listOf(
            "打开荣耀运动健康，告诉我最近一次经期是哪天开始的，月经周期是多少天。只看，不要新增、修改或删除任何记录",
            "用荣耀运动健康帮我查一下：上一次来月经是几号开始的？我的周期一般几天？只看，别改记录",
        )) assertEquals(g, "read_period", FlowIntent.infer(g, flows("com.hihonor.health"))?.intent)
        assertEquals("read_period", FlowIntent.infer("打开美柚查我的经期：最近一次是哪天开始的、周期多长。只看，不要添加或修改记录", flows("com.lingan.seeyou"))?.intent)
        assertEquals("read_period", FlowIntent.infer("打开OPPO健康，告诉我最近一次经期是哪天开始的，月经周期是多少天。只看，不要新增、修改或删除任何记录", flows("com.heytap.health"))?.intent)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun shoppingGoalInfersSearchWithQueryVerbatim() {
        val g = "看看淘宝上 AirPods Pro 2 的最低到手价，只看价格，别加购也别下单"
        // rev17 起 tb.shop.search 在内置规则里关着(S3 不达标);这里只验推意图本身,所以不过滤 enabled
        val i = FlowIntent.infer(g, LegacyPageRules.set().flowsFor("com.taobao.taobao"))!!
        assertEquals("search", i.intent)
        assertEquals("AirPods Pro 2", i.slots["query"])
        assertEquals("黄焖鸡米饭", FlowIntent.slot("query", "打开淘宝，进『淘宝闪购』，搜附近的黄焖鸡米饭，挑评分最高的一家店进去"))
        assertEquals("上海海底捞（人民广场店）", FlowIntent.slot("query", "对比美团和抖音上「上海海底捞（人民广场店）」的双人套餐团购价"))
    }

    @Test fun noKeywordOrMissingSlotOrNoFlowInfersNothing() {
        assertNull(FlowIntent.infer("帮我看看今天天气", flows("com.taobao.taobao")))
        // 有打车词但抽不出目的地:不推(不拿半截意图去点)
        assertNull(FlowIntent.infer("用滴滴看看打车贵不贵", flows("com.sdu.didi.psnger")))
        assertNull(FlowIntent.infer("打车到国贸", emptyList()))
        // 两个专门意图同分:不确定就不推
        val f = { id: String, intent: String -> RuleFlow(id, "p.k", intent, emptyList(), listOf(FlowStep("x", "stop", null, null, null, null, null, null, null)), 5, 1000, true, 600) }
        assertNull(FlowIntent.infer("经期 打车", listOf(f("a.aa", "read_period"), f("b.bb", "ride_to"))))
    }

    @Test fun slotValuesAreAlwaysVerbatimInGoal() {
        val goals = listOf("打车到国贸", "搜一下抽纸", "在京东上 iPhone 16 的价格", "去「人民广场」")
        for (g in goals) for (n in listOf("query", "destination")) FlowIntent.slot(n, g)?.let { assertTrue("$n in $g: $it", g.contains(it)) }
    }

    @Test fun flowKeywordsExtendBuiltinTable() {
        val f = RuleFlow.parse("p.k", kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"x.order.list","intent":"order_list","keywords":["我的订单"],"steps":[{"on":"x.home","do":"stop"}]}""")).getOrThrow()
        assertEquals(listOf("我的订单"), f.keywords)
        assertEquals("order_list", FlowIntent.infer("打开我的订单看看", listOf(f))?.intent)
    }

    // ---- 执行器:strict(推出来的意图)和缺槽 ----

    private val pkg = "com.sankuai.meituan"
    private var n = 0
    private fun el(name: String, y: Int, vid: String? = null) =
        UiElement("@e${++n}", "Button", name, 500, y + 20, listOf(0, y, 999, y + 40), vid?.let { "$pkg:id/$it" }, true, false, false)
    private val set = PageRuleSet.parse("""
    {"version":2,"revision":3,"apps":[{"package":"$pkg",
      "pages":[
        {"id":"mt.home","type":"home","name":"首页","verified":true,"match":{"all":[{"vid":"home_search"}]},
         "controls":{"search_box":{"label":"搜索框","sel":{"vid":"home_search"},"risk":"reversible"}}},
        {"id":"mt.search","type":"search","name":"搜索","verified":true,"match":{"all":[{"vid":"search_edit"}]},
         "controls":{"search_input":{"label":"搜索输入","sel":{"vid":"search_edit"},"risk":"reversible","input":"true"}}},
        {"id":"mt.order","type":"order_confirm","name":"提交订单","verified":true,"match":{"all":[{"vid":"order_root"}]},
         "controls":{"submit":{"label":"提交订单","sel":{"vid":"submit_btn"},"risk":"commit"}}}],
      "flows":[
        {"id":"mt.s","intent":"search","slots":["query"],"steps":[
          {"on":"mt.home","do":"tap","control":"search_box","expect":"mt.search"},
          {"on":"mt.search","do":"input","control":"search_input","slot":"query","submit":true}]},
        {"id":"mt.o","intent":"order_again","steps":[{"on":"mt.order","do":"tap","control":"submit"}]}]}]}
    """.trimIndent())!!
    private fun home() = ScreenSnapshot("h${++n}", pkg, listOf(el("搜索", 100, "home_search")), 1080, 2400)
    private fun search() = ScreenSnapshot("s${++n}", pkg, listOf(el("", 100, "search_edit")), 1080, 2400)
    private fun order() = ScreenSnapshot("o${++n}", pkg, listOf(el("", 0, "order_root"), el("老乡鸡（光谷店）", 180), el("农家小炒肉套餐", 240), el("提交订单", 2200, "submit_btn")), 1080, 2400)

    private inner class Phone(vararg val pages: () -> ScreenSnapshot) {
        var at = 0
        val calls = mutableListOf<Part.ToolCall>()
        suspend fun read(): Pair<ScreenSnapshot, PageMatch?> { val s = pages[at](); return s to PageCardMatcher.match(set.cardsFor(pkg), s) }
        suspend fun act(c: Part.ToolCall): ActionOutcome {
            calls += c; if (at < pages.lastIndex) at++
            return ActionOutcome.Ran(ToolExecution(JsonObject(mapOf("ok" to JsonPrimitive(true), "changed" to JsonPrimitive(true)))), emptyList(), emptyList(), JsonObject(emptyMap()), 1)
        }
        fun runner(book: RoutineOrder.Book?) = RuleFlowRunner({ set }, ::read, ::act, { book }, { listOf("帮我点个外卖，老乡鸡") }, { _, _ -> }, { 0L }, pause = {})
    }

    private class Book : RoutineOrder.Book {
        override fun past() = listOf(RoutineOrder.PastOrder("com.sankuai.meituan", "老乡鸡（光谷店）", "农家小炒肉套餐", "光谷软件园C3栋6楼", "¥29.8"))
        override fun record(order: RoutineOrder.PastOrder) = Unit
    }

    @Test fun missingSlotStopsBeforeInputWithoutTyping() = runTest {
        val p = Phone(::home, ::search)
        val h = p.runner(null).run("search", emptyMap())!!
        assertEquals("need_slot:query", h.reason)
        assertTrue(h.ok)
        assertEquals(listOf("phone_tap"), p.calls.map { it.name })
    }

    @Test fun inferredIntentNeverGetsRoutineSubmitOrder() = runTest {
        val p = Phone(::order)
        val h = p.runner(Book()).run("order_again", emptyMap(), strict = true)!!
        assertTrue(p.calls.isEmpty())
        assertEquals("guard:routine:off", h.reason)
    }

    @Test fun neverWordsStillRefusedForInferredRideFlow() {
        for (w in listOf("确认呼叫快车", "立即呼叫", "一键叫车", "去支付", "立即购买", "发送", "领取红包"))
            assertTrue(w, EngineGuard.never(w) != null)
    }

    // ---- 统计口径 ----

    @Test fun engineStatsCountsStepsCallsClearsAndFlows() {
        val evs = listOf(
            RunEvent.ModelReply(1, 1, "", "phone_launch_app", "{}", 10, 1, 0),
            RunEvent.State(2, EngineStats.CLEAR, "g.splash.skip 跳过"),
            RunEvent.State(3, EngineStats.INFERRED, "ride_to com.sdu.didi.psnger"),
            RunEvent.State(4, EngineStats.FLOW_START, "didi.ride.to didi.home"),
            RunEvent.ToolResult(5, 1, "phone_tap", "{}", true, null, source = "rule"),
            RunEvent.ToolResult(6, 1, "phone_type_text", "{}", true, null, source = "rule"),
            RunEvent.State(7, EngineStats.FLOW_END, "didi.ride.to steps=2 reason=stop:pick_dest"),
            RunEvent.ModelReply(8, 2, "", "phone_intent", "{}", 10, 1, 0),
            RunEvent.ModelReply(9, 3, "", "phone_tap", "{}", 10, 1, 0, role = "light_rejected"),
            RunEvent.ToolResult(10, 3, "phone_tap", "{}", true, null, source = "replay"),
            RunEvent.Replay(11, "r1", 1, 3, true, ""),
            RunEvent.State(12, EngineStats.GUARD, "x"),
        )
        val st = evs.fold(EngineStats()) { a, e -> a.with(e) }
        assertEquals(EngineStats(modelCalls = 2, engineSteps = 2, replaySteps = 1, clears = 1, flowRuns = 1, flowSteps = 2, flowOk = 1,
            guardStops = 1, intentDeclared = 1, intentInferred = 1, replayMatched = 1), st)
        // run.json 概要和 metrics 小结同口径
        val sum = evs.fold(RunSummary("r", "g", startedAtMs = 0)) { a, e -> a.with(e) }
        assertEquals(st, sum.engine)
        val b = RunMetrics.Builder("r"); b.add(RunEvent.TaskStarted(0, "g", "m")); evs.forEach(b::add)
        assertEquals(st, b.build()!!.engine)
    }

    // ---- 读屏树落盘 ----

    @Test fun screenTreeJsonKeepsTreeAndHidesSecrets() {
        val tree = UiWindowTree(1, "application", 0, null, "com.x", true, true, listOf(
            UiTreeNode("FrameLayout", listOf(0, 0, 1000, 1000), children = listOf(
                UiTreeNode("EditText", listOf(0, 0, 10, 10), ref = "@e1", text = "pw123", secret = true, editable = true),
                UiTreeNode("TextView", listOf(0, 10, 10, 20), text = "搜索", resourceId = "com.x:id/s")))))
        val s = ScreenSnapshot("sid", "com.x", listOf(UiElement("@e1", "EditText", "pw123", 5, 5, listOf(0, 0, 10, 10), null, true, true, false, secret = true)), 1080, 2400, windows = listOf(tree))
        val text = ScreenTreeJson.encode(s, 7, 123).toString()
        assertFalse(text, text.contains("pw123"))
        assertTrue(text, text.contains("\"seq\":7") && text.contains("搜索") && text.contains("com.x:id/s") && text.contains("children"))
    }

    /**
     * 2026-11-22 pld-t1-amap-transit-q0-X1:「坐地铁去武汉站要多久」被意图 route 接走(内置词「地铁」+ 流的词「多久」),
     * 开成驾车链接,209 秒 40 步。驾车流只接驾车的问法;流现在停用着,这里连停用的一起推(重开时不能再接走)。
     */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun drivingRouteFlowDoesNotTakeTransitQuestions() {
        val amap = bundled.flowsFor("com.autonavi.minimap").filter { it.intent == "route" }
        assertTrue(amap.isNotEmpty())
        for (g in listOf("用高德地图查一下坐地铁去武汉站要多久", "高德地图上坐公交到黄鹤楼要多久", "用高德看看步行去黄鹤楼多少公里",
            "高德地图骑车到黄鹤楼要多久")) assertNull(g, FlowIntent.infer(g, amap))
        // 驾车的问法照旧
        val i = FlowIntent.infer("用高德地图查一下开车到黄鹤楼要多久、多少公里", amap)!!
        assertEquals("route", i.intent)
        assertEquals("黄鹤楼", i.slots["destination"])
        assertEquals(listOf("transit"), FlowIntent.unservedModes("坐地铁去武汉站要多久", amap))
        assertEquals(emptyList<String>(), FlowIntent.unservedModes("开车去武汉站要多久", amap))
    }
}
