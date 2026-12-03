package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.2:多应用并行(phone_parallel_compare / phone_parallel_run)的子任务各记一条路书。
 * 两块屏各跑一个子任务,各有自己的运行记录;各按自己那句目标记成只含自己 App 的一条。付款页、敏感页照样整条不记。
 */
class ChildRoutesTest {
    private fun a(pkg: String?, vararg t: String) = Anchors(pkg, t.toList())
    private val box = Selector("android.widget.EditText", "", null, listOf(100, 50, 900, 90), 0)
    private fun btn(name: String) = Selector("android.widget.Button", name, null, listOf(800, 50, 990, 90), 0)

    /** 一个子任务的运行记录:打开 App、点搜索栏、输入、点搜索、点进第一件商品(付款页可选)。 */
    private fun childEvents(pkg: String, goal: String, word: String, payPage: Boolean = false, payTap: Boolean = false) = buildList {
        add(RunEvent.TaskStarted(0, goal, "m"))
        add(RunEvent.State(1, ChildRoutes.PARENT_EVENT, ChildRoutes.parentDetail("parent-run", pkg)))
        add(RunEvent.ActionTarget(10, 1, "phone_launch_app", """{"package":"$pkg"}""", null, a(null), a(pkg, "首页", "搜索"), true, "c1"))
        add(RunEvent.ToolResult(10, 1, "phone_launch_app", """{"ok":true}""", true, null, callId = "c1"))
        add(RunEvent.ActionTarget(20, 2, "phone_tap", """{"ref":"@e1","snapshotId":"s1"}""", btn("搜索栏"), a(pkg, "首页", "搜索"), a(pkg, "历史搜索", "搜索"), true, "c2"))
        add(RunEvent.ToolResult(20, 2, "phone_tap", """{"ok":true}""", true, null, callId = "c2"))
        add(RunEvent.ActionTarget(30, 3, "phone_type_text", """{"ref":"@e2","snapshotId":"s2","text":"$word"}""", box, a(pkg, "历史搜索", "搜索"), a(pkg, "历史搜索", "搜索"), true, "c3"))
        add(RunEvent.ToolResult(30, 3, "phone_type_text", """{"ok":true,"typed":5,"secret":false,"verification":"match"}""", true, null, callId = "c3"))
        add(RunEvent.ActionTarget(40, 4, "phone_tap", """{"ref":"@e3","snapshotId":"s3"}""", btn("搜索"), a(pkg, "历史搜索", "搜索"), a(pkg, "综合", "销量"), true, "c4"))
        add(RunEvent.ToolResult(40, 4, "phone_tap", """{"ok":true}""", true, null, callId = "c4"))
        add(RunEvent.ActionTarget(50, 5, "phone_tap", """{"ref":"@e4","snapshotId":"s4"}""", btn("销量"), a(pkg, "综合", "销量"), a(pkg, "综合", "销量", "筛选"), true, "c5"))
        add(RunEvent.ToolResult(50, 5, "phone_tap", """{"ok":true}""", true, null, callId = "c5"))
        if (payPage) add(RunEvent.ToolResult(55, 6, "phone_tap", """{"ok":false,"error":"payment_auth_required"}""", false, null, callId = "c6"))
        if (payTap) add(RunEvent.ActionTarget(56, 6, "phone_tap", """{"ref":"@e9","snapshotId":"s6"}""", btn("确认支付"), a(pkg, "收银台"), a(pkg, "支付成功"), true, "c7"))
        add(RunEvent.TaskEnded(60, "succeeded", "¥99"))
    }

    private val mt = "com.sankuai.meituan"
    private val ele = "me.ele"
    private val mtGoal = "在美团搜瑞幸生椰拿铁看价格"
    private val eleGoal = "在饿了么搜瑞幸生椰拿铁看价格"

    @Test fun twoParallelChildrenEachRecordTheirOwnRoute() {
        val c1 = ChildRoutes.Child("run-mt", mt, mtGoal, completed = true)
        val c2 = ChildRoutes.Child("run-ele", ele, eleGoal, completed = true)
        val r1 = ChildRoutes.record(c1, childEvents(mt, mtGoal, "瑞幸生椰拿铁"), 1, TOOLS)
        val r2 = ChildRoutes.record(c2, childEvents(ele, eleGoal, "瑞幸生椰拿铁"), 1, TOOLS)
        assertNotNull("美团子任务应记下", r1)
        assertNotNull("饿了么子任务应记下", r2)
        assertEquals(listOf(mt), r1!!.packages)
        assertEquals(listOf(ele), r2!!.packages)
        assertTrue(r1.id != r2.id)
        // 搜索词出自子任务自己的那句目标:记成槽,回放时换成新的词
        assertTrue(r1.template, "{1}" in r1.template)
        assertTrue(r1.steps.any { it.tool == "phone_type_text" && "{1}" in it.argsJson })
    }

    @Test fun unfinishedChildIsNotRecorded() {
        val c = ChildRoutes.Child("run-mt", mt, mtGoal, completed = false)
        assertNull(ChildRoutes.record(c, childEvents(mt, mtGoal, "瑞幸生椰拿铁"), 1, TOOLS))
    }

    @Test fun paymentPagesAreFilteredLikeSingleScreenRuns() {
        val c = ChildRoutes.Child("run-mt", mt, mtGoal, completed = true)
        assertNull("付款验证页被拦过", ChildRoutes.record(c, childEvents(mt, mtGoal, "瑞幸生椰拿铁", payPage = true), 1, TOOLS))
        assertNull("点过确认支付", ChildRoutes.record(c, childEvents(mt, mtGoal, "瑞幸生椰拿铁", payTap = true), 1, TOOLS))
    }

    @Test fun sensitiveInputIsNotRecorded() {
        val c = ChildRoutes.Child("run-mt", mt, mtGoal, completed = true)
        // 原话里没有、带数字(像手机号)的输入:和单屏任务一样整条不记
        assertNull(ChildRoutes.record(c, childEvents(mt, mtGoal, "13800138000"), 1, TOOLS))
    }

    @Test fun parentRoutesCoveredByChildrenAreDropped() {
        val child = ChildRoutes.record(ChildRoutes.Child("run-mt", mt, mtGoal, true), childEvents(mt, mtGoal, "瑞幸生椰拿铁"), 1, TOOLS)!!
        val parentMt = child.copy(id = "p1")
        val parentOther = child.copy(id = "p2", packages = listOf("com.taobao.taobao"))
        val scene = child.copy(id = "p3", packages = listOf("com.taobao.taobao", ele))
        val kept = ChildRoutes.withoutChildApps(listOf(parentMt to "a", parentOther to "b", scene to "c"), listOf(child))
        assertEquals(listOf("p2"), kept.map { it.first.id })
        assertEquals(3, ChildRoutes.withoutChildApps(listOf(parentMt to "a", parentOther to "b", scene to "c"), emptyList()).size)
    }

    /**
     * 0.7.2.2 公共机 23124RN87C(包 28daf6202)s830qf:高德子任务 completed,却 route_learn=none。
     * 根因:子任务目标是父任务模型写给这块屏的说明,搜索词「瑞幸咖啡」写了三遍,按「原话里恰好一次才绑槽」输入被拒,整条记不下。
     * 修后:同一个词每处都换成同一个槽,记成一条只含高德的路书;搜索词不留原值。
     */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun realAmapChildWithRepeatedSearchWordIsRecorded() {
        val events = javaClass.getResourceAsStream("/routebook/parallel-child-amap-s830qf.jsonl")!!.bufferedReader().readLines()
            .filter { it.isNotBlank() }.map(RunEvent::decode)
        val started = (events.first { it is RunEvent.TaskStarted } as RunEvent.TaskStarted).goal
        val goal = started.substringAfter("Task: ").substringBefore(". The user's own words")
        assertTrue(goal.split("瑞幸咖啡").size - 1 >= 3)
        val amap = "com.autonavi.minimap"
        val r = ChildRoutes.record(ChildRoutes.Child("20261122-105416-s830qf", amap, goal, completed = true), events, 1, TOOLS)
        assertNotNull("completed 的高德子任务应记下", r)
        assertEquals(listOf(amap), r!!.packages)
        val typed = r.steps.single { it.tool == "phone_type_text" }
        assertTrue(typed.argsJson, "{1}" in typed.argsJson && "瑞幸咖啡" !in typed.argsJson)
        assertFalse(r.template, "瑞幸咖啡" in r.template)
        assertEquals(3, Regex("\\{1\\}").findAll(r.template).count())
        // 回放时同号同值:新目标里的词每处一样就抠得出来
        assertEquals(listOf("星巴克"), TemplateSlots.extract(r.template, goal.replace("瑞幸咖啡", "星巴克")))
        // 用户自己的原话(单屏任务)照旧只认恰好一次:同样的记录按单屏规矩记不下
        assertNull(RouteRecorder.record(goal, events, 1, TOOLS))
    }

    @Test fun repeatedWordNeverKeptAsLiteral() {
        // 目标里写了两遍的词(哪怕像号码)只会记成槽,模板、参数里都不留原值;目标里没有的号码照旧整条不记
        val c = ChildRoutes.Child("run-mt", mt, "在美团搜13800138000，再看13800138000的结果", completed = true)
        val r = ChildRoutes.record(c, childEvents(mt, c.goal, "13800138000"), 1, TOOLS)!!
        assertFalse(r.template, "13800138000" in r.template)
        assertTrue(r.steps.none { "13800138000" in it.argsJson })
        assertNull(ChildRoutes.record(c, childEvents(mt, c.goal, "13900139000"), 1, TOOLS))
    }

    @Test fun repeatedWordChildStillFilteredForPayment() {
        val g = "在美团搜瑞幸生椰拿铁，读出瑞幸生椰拿铁的价格"
        val c = ChildRoutes.Child("run-mt", mt, g, completed = true)
        assertNotNull(ChildRoutes.record(c, childEvents(mt, g, "瑞幸生椰拿铁"), 1, TOOLS))
        assertNull(ChildRoutes.record(c, childEvents(mt, g, "瑞幸生椰拿铁", payPage = true), 1, TOOLS))
        assertNull(ChildRoutes.record(c, childEvents(mt, g, "瑞幸生椰拿铁", payTap = true), 1, TOOLS))
    }
}
