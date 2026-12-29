package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.lushu.LushuSharer
import ai.xianhuang.agent.core.lushu.UiSteps
import ai.xianhuang.agent.core.testing.TOOLS
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.12 回归(fix/0732-route-noshare):11-30 小米 14U 正式包 0.7.2.11 补跑场景路书,S1/S4/S6 办成了却 `playway_learn none`。
 * fixture 是真实运行事件脱敏后的片段(只留路线要用的动作、输入回读、段交接、来源、结局;人名换掉,回答、地址、长文字去掉)。
 * - S4 高德:模型搜「盘龙城 湖北菜」,整串在原话里没有、地图 App 不许固定词 → 输入那一步整条作废。
 * - S6 携程:打开后第一下是按坐标关广告(无名 ImageView)→ 盲点截断只剩打开 App → 整条不记。
 * - S1 拼多多首页点推荐卡、高德点无名结果卡:盲点截断按设计保留(做法本身回放不出来),见报告。
 */
class RouteNoShare1130Test {
    private fun load(s: String) = javaClass.getResource("/lushu/noshare-1130-$s.jsonl")!!.readText()
        .lineSequence().filter { it.isNotBlank() }.map(RunEvent::decode).toList()

    private fun goal(e: List<RunEvent>) = (e.first() as RunEvent.TaskStarted).goal

    private fun shareOk(route: Route, goal: String, events: List<RunEvent>) = runBlocking {
        val made = LushuSharer(null).draft(route, goal, events = events, engine = "test")
        assertTrue(made.toString(), made is LushuSharer.DraftResult.Ok)
        val d = (made as LushuSharer.DraftResult.Ok).draft
        assertTrue(ServerScrubRules.leaks(d.task, d.tree, emptyList()).toString(), ServerScrubRules.leaks(d.task, d.tree, emptyList()).isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun s4AmapMultiWordSearchBindsEachWordAsSlot() {
        val ev = load("s4")
        val seg = RouteRecorder.segmentEvents(ev, 1, listOf("com.autonavi.minimap"))
        val clause = "晚上想约朋友在盘龙城吃点好的，帮我在高德找家评分高的湖北菜，看看有没有双人套餐、几点还有位，停在提交订单前，不订座、不提交"
        val r = RouteRecorder.record(clause, seg, 1, TOOLS, allowAsk = true)
        assertNotNull(r); r!!
        assertTrue("steps=${r.steps.size} ui=${UiSteps.count(r)} ${r.steps.map { it.tool + ":" + it.target?.name }}", UiSteps.hasUiStep(r) && UiSteps.count(r) >= 3)
        val typed = r.steps.first { it.tool == "phone_type_text" }.argsJson
        // 输入值整串换成槽;模型写的 reason 本机留着,上传时 LushuDraft.DROPPED 去掉(shareOk 里按服务端规则核残留)
        val text = (kotlinx.serialization.json.Json.parseToJsonElement(typed) as kotlinx.serialization.json.JsonObject)["text"].toString()
        assertEquals(typed, "\"{1} {2}\"", text)
        assertTrue(r.template, "{1}" in r.template && "{2}" in r.template && "盘龙城" !in r.template)
        shareOk(r, clause, seg)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun s6CtripAdCloseDoesNotCutRoute() {
        val ev = load("s6")
        val seg = RouteRecorder.segmentEvents(ev, 1, listOf("ctrip.android.view"))
        val clause = goal(ev).substringBefore("。")
        val r = RouteRecorder.record(clause, seg, 1, TOOLS, allowAsk = true)
        assertNotNull(r); r!!
        assertTrue(UiSteps.hasUiStep(r))
        // 关广告那一下不进路线,火车票入口在
        assertTrue(r.steps.none { "广告" in it.argsJson })
        assertTrue(r.steps.any { it.target?.name == "火车票" })
        shareOk(r, clause, seg)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun s1BlindCardTapsStillCutByDesign() {
        val ev = load("s1")
        val segs = listOf(1 to listOf("com.xunmeng.pinduoduo"), 2 to listOf("com.autonavi.minimap"))
        // 拼多多段:打开后直接点首页推荐卡(无名 ViewGroup),回放不出来,不记
        assertNull(RouteRecorder.record(goal(ev), RouteRecorder.segmentEvents(ev, 1, segs[0].second), 1, TOOLS, allowAsk = true))
        // 高德段:搜索词「江汉路 西餐厅」现在能绑成两个槽,记得下(停在无名结果卡之前)
        val amap = RouteRecorder.record("在高德找一家江汉路附近适合约会的西餐厅，看看评分和人均",
            RouteRecorder.segmentEvents(ev, 2, segs[1].second), 1, TOOLS, allowAsk = true)
        assertNotNull(amap)
        assertEquals(2, amap!!.slots)
        // 拼起来只有高德一个 App、界面 2 步,不够场景路书门槛
        assertNull(RouteRecorder.recordScene(goal(ev), ev, segs, 1, TOOLS))
    }

    private val field = Selector("android.widget.EditText", "", "x:id/search", listOf(0, 0, 999, 80), 0)
    private fun typeRun(goal: String, text: String, pkg: String = "com.autonavi.minimap") = listOf(
        RunEvent.TaskStarted(0, goal, "m"),
        RunEvent.ActionTarget(1, 1, "phone_launch_app", """{"package":"$pkg"}""", null, Anchors(null, emptyList()), Anchors(pkg, listOf("搜索")), true, "l"),
        RunEvent.ActionTarget(2, 2, "phone_type_text", """{"text":"$text","pressEnter":true}""", field, Anchors(pkg, listOf("搜索")), Anchors(pkg, listOf("结果")), true, "t"),
        RunEvent.ToolResult(2, 2, "phone_type_text", """{"ok":true,"secret":false}""", true, null, callId = "t"),
        RunEvent.TaskEnded(3, "succeeded", "ok"),
    )

    @Test fun multiWordNeedsEveryWordInGoal() {
        // 有一个词不是原话里的(从记忆里拿的地址、人名):照旧整条不记,不留原值
        assertNull(RouteRecorder.record("在高德找江汉路的西餐厅", typeRun("在高德找江汉路的西餐厅", "江汉路 幸福小区3栋"), 1, TOOLS, allowAsk = true))
        // 词在原话里出现两次:绑不成,整条不记
        assertNull(RouteRecorder.record("江汉路到江汉路找西餐厅", typeRun("江汉路到江汉路找西餐厅", "江汉路 西餐厅"), 1, TOOLS, allowAsk = true))
        val ok = RouteRecorder.record("在高德找江汉路的西餐厅", typeRun("在高德找江汉路的西餐厅", "江汉路 西餐厅"), 1, TOOLS, allowAsk = true)
        assertNotNull(ok)
        assertEquals("在高德找{1}的{2}", ok!!.template)
    }

    @Test fun onlyAdCloseBlindTapIsDropped() {
        fun tap(before: List<String>, reason: String) = RunEvent.ActionTarget(1, 1, "phone_tap", """{"x":1,"y":2,"reason":"$reason"}""",
            Selector("ImageView", "", null, listOf(800, 190, 880, 220), 0), Anchors("p", before), Anchors("p", listOf("首页")), true, "c")
        assertTrue(RouteRecorder.adDismiss(tap(listOf("广告素材"), "关闭广告"), TOOLS))
        assertFalse(RouteRecorder.adDismiss(tap(listOf("商品列表"), "关闭浮层"), TOOLS))
        assertFalse(RouteRecorder.adDismiss(tap(listOf("广告素材"), "打开商品详情"), TOOLS))
    }
}
