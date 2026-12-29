package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.phone.OpenLink
import ai.xianhuang.agent.core.cap.phone.waitCondition
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.MisplacedRef
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.20:参数写得不标准、意思只有一种的照做,不退回让模型原样补一遍。写法都取自 12-24、12-25 两天的原始记录;
 * 认不出的照旧退回,每一项都带一条。
 */
class ClearIntentArgsTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun call(id: String, tool: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall(id, tool, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun results(m: FakeModel): List<JsonObject> = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { json(it.content) }

    private class Page : ScreenPort by Notes.screen() {
        val done = mutableListOf<String>()
        var reads = 0
        private fun shot() = ScreenSnapshot("k$reads", "com.taobao.idlefish", listOf("推荐", "我的", "消息").mapIndexed { i, n ->
            UiElement("@e${i + 1}", "TextView", n, 108, 240 * (i + 1), listOf(0, 100 * i, 200, 100 * i + 80), null, true, false, false)
        }, 1080, 2400)
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun snapshot(): ScreenSnapshot { reads++; return shot() }
        override suspend fun peek() = shot()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { done += "tap ${shot().elements.first { it.ref == ref }.name}"; return ActionResult.Ok(changed = true) }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult { done += "swipe"; return ActionResult.Ok(changed = true) }
    }

    @Test fun aRefWithoutItsScreenIsStillTapped() = runTest {
        for (args in listOf("""{"ref":"@e2","reason":"进我的"}""", """{"target":"@e2","reason":"进我的"}""")) {
            val port = Page()
            val m = FakeModel(call("o", "phone_observe"), call("t", "phone_tap", args), text("好了"))
            AgentLoop(m, toolDispatcher(port, inlineScreen = true), "BASE").run("看看我的")
            assertEquals(args, listOf("tap 我的"), port.done)
            assertEquals("true", results(m)[1].s("ok"))
        }
    }

    /** 动作结果不带屏幕差异时(评测默认、开发者选项关掉),每次读屏都从 @e1 编起,同一个编号在每一屏里指的不是同一个控件。 */
    private class Renumbered(private val pages: List<Pair<String, List<String>>>) : ScreenPort by Notes.screen() {
        val done = mutableListOf<String>()
        var page = 0
        private fun shot(i: Int) = ScreenSnapshot(pages[i].first, "com.wuba.zhuanzhuan", pages[i].second.mapIndexed { n, name ->
            UiElement("@e${n + 1}", "ViewGroup", name, 540, 45 * n + 20, listOf(0, 18 * n, 999, 18 * n + 16), null, true, false, false)
        }, 1080, 2400)
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun snapshot() = shot(page)
        override suspend fun peek() = shot(page)
        override suspend fun back(): ActionResult { page++; return ActionResult.Ok(changed = true) }
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            done += "$snapshotId " + pages.first { it.first == snapshotId }.second[ref.drop(2).toInt() - 1]; return ActionResult.Ok(changed = false)
        }
    }

    /** 真机两次原样的参数:dev-zz6-d/zz-6 第 14 步(上一步返回的结果里带着新一屏)、rr2-13r/r2-fliggy-tick 第 31 步(上一步是读屏)。 */
    @Test fun aRefWithoutItsScreenIsTheOneJustShownWhenEveryReadIsRenumbered() = runTest {
        val detail = List(50) { "详情$it" }; val list = List(50) { "列表$it" }
        val zz = Renumbered(listOf("p27b32c4e" to detail, "pd638d75b" to list))
        val tap = """{"ref": "@e43", "reason": "核对续航版国行详情"}"""
        val m = FakeModel(call("o", "phone_observe"), call("b", "phone_back"), call("t", "phone_tap", tap), text("好了"))
        AgentLoop(m, toolDispatcher(zz, visionEnabled = true), "BASE").run("看看 Switch")
        assertEquals(listOf("pd638d75b 列表42"), zz.done)
        assertEquals("pd638d75b", results(m)[2]["filledArgs"]!!.jsonObject.s("snapshotId"))

        val trip = Renumbered(listOf("pfc58525c" to detail))
        val m2 = FakeModel(call("o", "phone_observe"), call("t", "phone_tap", """{"ref": "@e49", "reason": "查看这件商品的商家名称"}"""), text("好了"))
        AgentLoop(m2, toolDispatcher(trip), "BASE").run("看看门票")
        assertEquals(listOf("pfc58525c 详情48"), trip.done)
    }

    /** 一次回复里写了两步:后一步的编号是按写的时候看到的那一屏说的,不能补成前一步之后的新一屏(同一个编号已经是别的东西)。没读过屏、那一屏里没有这个编号:照旧退回。 */
    @Test fun aRefIsNeverFilledWithAScreenTheModelHadNotSeen() = runTest {
        val port = Renumbered(listOf("a" to listOf("推荐", "我的"), "b" to listOf("删除", "清空")))
        val both = ModelReply(listOf(Part.ToolCall("b", "phone_back", "{}"), Part.ToolCall("t", "phone_tap", """{"ref":"@e2","reason":"进我的"}""")), StopReason.ToolUse, null)
        val m = FakeModel(call("o", "phone_observe"), both, text("好了"))
        AgentLoop(m, toolDispatcher(port, visionEnabled = true), "BASE").run("看看我的")
        assertTrue(port.done.toString(), port.done.none { it.startsWith("b ") })

        for (first in listOf(null, "phone_observe")) {
            val p = Renumbered(listOf("a" to listOf("推荐", "我的")))
            val calls = listOfNotNull(first?.let { call("o", it) }, call("t", "phone_tap", """{"ref":"@e9","reason":"x"}"""), text("好了"))
            val fm = FakeModel(*calls.toTypedArray())
            AgentLoop(fm, toolDispatcher(p), "BASE").run("看看我的")
            assertEquals("invalid_arguments", results(fm).last().s("error")); assertTrue(p.done.isEmpty())
        }
    }

    @Test fun refsAreFilledOnlyWhenKnown() {
        val e = UiElement("@e7", "TextView", "我的", 0, 0, listOf(0, 100, 200, 180), null, true, false, false)
        val at = ScreenSnapshot("p3", "a.b", listOf(e), 1080, 2400)
        val tap = setOf("ref", "snapshotId", "x", "y", "target", "element", "reason")
        val scroll = setOf("direction", "x", "y", "reason")
        fun fix(allowed: Set<String>, args: String) = MisplacedRef.fix(allowed, json(args), { it == "p3" }) { r -> if (r == "@e7") at to e else null }?.args?.toString()
        assertEquals("""{"ref":"@e7","snapshotId":"p3"}""", fix(tap, """{"ref":"@e7"}"""))
        assertEquals("""{"ref":"@e7","snapshotId":"p3"}""", fix(tap, """{"target":"@e7"}"""))
        assertEquals("""{"direction":"down"}""", fix(scroll, """{"direction":"down","snapshotId":"p3"}"""))
        assertEquals("""{"direction":"down","x":100,"y":140}""", fix(scroll, """{"direction":"down","ref":"@e7","snapshotId":"p3"}"""))
        // 没见过的编号、写全了的、target 本来就是说明的:不动
        assertNull(fix(tap, """{"ref":"@e9"}"""))
        assertNull(fix(tap, """{"ref":"@e7","snapshotId":"p3"}"""))
        assertNull(fix(tap, """{"x":10,"y":20,"target":"@e7"}"""))
        assertNull(fix(tap, """{"x":10,"y":20,"target":"我的"}"""))
        assertNull(fix(scroll, """{"direction":"down","ref":"@e9"}"""))
    }

    @Test fun waitConditionsInOtherWords() {
        for ((given, want) in listOf(
            ("text:历史数据" to null) to ("appear" to "历史数据"), ("text=选座" to null) to ("appear" to "选座"),
            ("text_contains:天平山" to null) to ("appear" to "天平山"), ("text" to "周视图") to ("appear" to "周视图"),
            ("text_contains" to "12月") to ("appear" to "12月"), ("预估" to null) to ("appear" to "预估"),
            ("idle" to null) to ("stable" to null), ("disappear" to "加载中") to ("disappear" to "加载中"), ("stable" to null) to ("stable" to null),
            ("appear" to null) to ("appear" to null),
        )) assertEquals("$given", want, waitCondition(given.first, given.second))
        // 不认识的说清楚能写哪几种;以前照原样交给端口,当场报 timeout
        for (c in listOf("network", "loaded")) assertEquals("condition", assertThrows(ArgError::class.java) { waitCondition(c, "x") }.field)
    }

    @Test fun aTextWaitReachesThePort() = runTest {
        val waits = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean { waits += "$condition:$value"; return true }
        }
        val r = toolDispatcher(port).execute(Part.ToolCall("w", "phone_wait", """{"condition":"text:历史数据","timeoutMs":5000}""")).content
        assertEquals("true", r.s("met")); assertEquals(listOf("appear:历史数据"), waits)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun knowledgeReadThroughSkillRead() = runTest {
        val d = toolDispatcher(FakeScreen(), skills = GuideCatalog.loadBundled())
        val r = d.execute(Part.ToolCall("s", "skill_read", """{"name":"app:phigros"}""")).content
        assertEquals("true", r.s("ok")); assertEquals("app", r.s("kind")); assertEquals("phigros", r.s("name"))
        assertEquals("skill", d.execute(Part.ToolCall("k", "knowledge_read", """{"name":"skill:blogger-food"}""")).content.s("kind"))
        assertEquals("skill_not_found", d.execute(Part.ToolCall("n", "skill_read", """{"name":"app:no-such-app"}""")).content.s("error"))
    }

    @Test fun stepsAreKeptWhenOnlyTheTailIsBroken() {
        val batchable = listOf("phone_tap", "wait")
        fun parse(s: String) = BatchRunner.parse(s, batchable.toSet(), batchable)
        // pld-damai-6-s3r30a1-155801 第 12 步原样
        val (steps, problem) = parse("""{"steps": [{"tool": "phone_tap", "args": {"ref": "@e1276", "snapshotId": "p25"}}, {"tool": "wait", "args": {"seconds": 3}}], "reason":: """)
        assertNull(problem); assertEquals(listOf("phone_tap", "wait"), steps!!.map { it.tool })
        // 字里有括号、引号照样数得对
        assertEquals("a]\"}", json(parse("""{"steps": [{"tool": "phone_tap", "args": {"x": 1, "y": 2, "target": "a]\"}"}}], "reason":: """).first!!.single().argsJson).s("target"))
        // 13r-fliggy-8-s3r30a2-010027 第 12 步:中间少了括号,哪几步说不清,照旧退回
        assertNull(parse("""{"steps": [{"tool": "phone_tap", "args": {"x": 377, "y": 177}}, {"tool": "phone_tap", "args": {"x": 329, "y": 283}, {"tool": "phone_tap", "args": {"x": 738, "y": 811}}], "reason": "筛选"""").first)
        assertNull(parse("""{"steps": [{"tool": "phone_tap", "args": {"x": 377""").first)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun listedSearchLinksWithTheWordFilledIn() = runTest {
        val opened = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult { opened += "$packageName $uri"; return ActionResult.Ok(changed = true) }
        }
        val d = toolDispatcher(port)
        // 拼多多那条是随 App 知识给出的(登记进本任务的放行名单);饿了么那条内置规则里就有
        d.allowLinks(listOf(Link("搜索", "pinduoduo://com.xunmeng.pinduoduo/search_result.html?search_key={keyword}", "com.xunmeng.pinduoduo")))
        suspend fun open(args: String) = d.execute(Part.ToolCall("l", "phone_open_link", args)).content
        val ele = "me.ele"
        val template = OpenLink.asked("eleme://search?keyword=奶茶", ele, null, emptySet())
        assertEquals("eleme://search?keyword={keyword}", template.uri); assertEquals("奶茶", template.keyword)
        assertEquals("true", open("""{"uri":"eleme://search?keyword=奶茶","package":"$ele"}""").s("ok"))
        assertEquals("true", open("""{"uri":"pinduoduo://com.xunmeng.pinduoduo/search_result.html?search_key=iphone 16","package":"com.xunmeng.pinduoduo"}""").s("ok"))
        assertEquals("true", open("""{"uri":"https://www.baidu.com/s?wd={keyword}","package":"com.tencent.mtt","keyword":"武汉 天气"}""").s("ok"))
        assertEquals(listOf(
            "$ele eleme://search?keyword=%E5%A5%B6%E8%8C%B6",
            "com.xunmeng.pinduoduo pinduoduo://com.xunmeng.pinduoduo/search_result.html?search_key=iphone%2016",
            "com.tencent.mtt https://www.baidu.com/s?wd=%E6%AD%A6%E6%B1%89%20%E5%A4%A9%E6%B0%94",
        ), opened)
        // 名单里没有的路径、夹带别的参数、换个 App 打开:照旧不开
        for (a in listOf(
            """{"uri":"eleme://order?id=1","package":"$ele"}""", """{"uri":"eleme://search?keyword=a&pay=1","package":"$ele"}""",
            """{"uri":"eleme://search?keyword=a","package":"com.taobao.taobao"}""", """{"uri":"https://m.example.com/pay/{keyword}","package":"com.tencent.mtt","keyword":"confirm"}""",
        )) assertEquals(a, "invalid_link", open(a).s("error"))
        assertTrue(opened.size == 3)
    }

    /** 没写包名(dev-gap-vivo/dy-17、f5-vivo/dy-12 第 1 步原样):名单里这条链接是抖音的,就用抖音开;不止一个 App 的看装了哪个,认不出时写清缺 package。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun aListedLinkWithoutItsPackage() = runTest {
        val opened = mutableListOf<String>()
        var installed = listOf("com.a.video" to "视频")
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult { opened += "$packageName $uri"; return ActionResult.Ok(changed = true) }
            override suspend fun listApps() = installed
        }
        val d = toolDispatcher(port)
        d.allowLinks(listOf("com.a.video", "com.a.video.lite").map { Link("搜索", "avideo://search?q={keyword}", it) })
        suspend fun open(args: String) = d.execute(Part.ToolCall("l", "phone_open_link", args)).content
        assertEquals("true", open("""{"uri": "snssdk1128://search?keyword={keyword}", "keyword": "烤肉团购", "reason": "打开抖音搜索烤肉团购"}""").s("ok"))
        assertEquals("true", open("""{"uri": "snssdk1128://search?keyword={keyword}", "keyword": "火锅团购", "reason": "打开抖音搜索火锅团购"}""").s("ok"))
        assertEquals("true", open("""{"uri":"snssdk1128://search?keyword=火锅"}""").s("ok"))
        assertEquals("true", open("""{"uri":"avideo://search?q={keyword}","keyword":"猫"}""").s("ok"))
        assertEquals("true", open("""{"uri":"avideo://search?q=猫"}""").s("ok"))
        val dy = "com.ss.android.ugc.aweme snssdk1128://search?keyword="
        assertEquals(listOf(dy + "%E7%83%A4%E8%82%89%E5%9B%A2%E8%B4%AD", dy + "%E7%81%AB%E9%94%85%E5%9B%A2%E8%B4%AD", dy + "%E7%81%AB%E9%94%85",
            "com.a.video avideo://search?q=%E7%8C%AB", "com.a.video avideo://search?q=%E7%8C%AB"), opened)
        // 两个都装了、都没装:不猜,说清缺 package、是哪几个
        for (apps in listOf(listOf("com.a.video" to "视频", "com.a.video.lite" to "视频极速版"), emptyList())) {
            installed = apps
            for (a in listOf("""{"uri":"avideo://search?q={keyword}","keyword":"猫"}""", """{"uri":"avideo://search?q=猫"}""")) {
                val r = open(a)
                assertEquals("invalid_link", r.s("error")); assertEquals("Add package: com.a.video, com.a.video.lite.", r.s("message"))
            }
        }
        // 协议认得、但路径不在名单里的(pld-damai-8 第 41 步那种),网页没写用哪个 App 的:照旧不开
        for (a in listOf("""{"uri":"snssdk1128://aweme/detail/1"}""", """{"uri":"damai://dmarket/detail?itemId=1"}""", """{"uri":"https://www.baidu.com/s?wd=a"}"""))
            assertEquals(a, "invalid_link", open(a).s("error"))
        assertEquals(5, opened.size)
    }

    /** 开过错页、已停用的搜索链接,把词填进去再开也不行。 */
    @Test fun aDeadSearchLinkStaysDead() = runTest {
        val d = toolDispatcher(FakeScreen())
        d.ctx.deadLinks += "eleme://search?keyword={keyword}" to "me.ele"
        assertEquals("invalid_link", d.execute(Part.ToolCall("l", "phone_open_link", """{"uri":"eleme://search?keyword=奶茶","package":"me.ele"}""")).content.s("error"))
    }
}
