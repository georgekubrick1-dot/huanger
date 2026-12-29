package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.FollowUp
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.child.ChildPhase
import ai.xianhuang.agent.core.child.ChildResult
import ai.xianhuang.agent.core.child.PhoneComparisonHost
import ai.xianhuang.agent.core.child.PhoneComparisonResult
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多副屏比价子任务里的搜索输入(0.6.14 Reno10,包 c5cf0643):京东首页的搜索入口是显示默认词的按钮,点进去的输入页、
 * 拼多多的搜索页,输入框都没有「搜索」字样;只认搜索字样时两边都打不进商品名,子任务一个价格没读到却报 completed。
 */
class ComparisonSearchInputTest {
    private val question = "搜索 AirPods Pro 2（USB-C 版），找自营或官方旗舰店，读商品页当前到手价、是否有券后价/补贴价"

    private fun spec(query: String? = question) = RunSpec(RunId("cmp"), "compare", "conversation", parent = RunId("p"),
        provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), capabilities = setOf("phone"),
        phoneComparison = true, comparisonQuery = query, comparisonIntent = ai.xianhuang.agent.core.child.ComparisonIntent.Compare, stepBudget = 24)

    private fun el(ref: String, name: String, b: List<Int>, clickable: Boolean = false, editable: Boolean = false,
        hint: Boolean = false, focused: Boolean = false, placeholder: String? = null, resourceId: String? = null, role: String = if (editable) "EditText" else "Button") =
        UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, resourceId, clickable, editable, false,
            hint = hint, focused = focused, placeholder = placeholder)

    /** 记下打了什么、点了哪里,不真的动。 */
    private open class Screen(private val shown: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val typed = mutableListOf<String>()
        var cleared = 0
        var taps = 0
        override suspend fun snapshot() = shown
        override suspend fun peek() = shown
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { taps++ }
        override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok(changed = true).also { taps++ }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok(changed = true).also { typed += text }
        override suspend fun typeAt(x: Int, y: Int, text: String) = ActionResult.Ok(changed = true).also { typed += text }
        override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok(changed = true).also { cleared++ }
    }

    /** 京东首页:顶上的搜索入口是显示默认词的按钮(读屏里常常没有它),同屏有「电话」字样的推荐和登录条。 */
    private val jdHome = ScreenSnapshot("s1", "com.jingdong.app.mall", listOf(
        el("@e1", "对开门冰箱", listOf(80, 50, 700, 95), clickable = true),
        el("@e2", "扫一扫", listOf(710, 50, 790, 95), clickable = true),
        el("@e3", "儿童电话手表 超值", listOf(0, 300, 500, 420), clickable = true),
        el("@e4", "立即登录", listOf(700, 880, 990, 930), clickable = true),
    ), 1080, 2412)

    /** 京东点进去的输入页:框里显示默认词(提示语),资源 ID 混淆,没有「搜索」字样;下面是最近搜索和热搜。同屏另有地址框、聊天框。 */
    private val jdInput = ScreenSnapshot("s2", "com.jingdong.app.mall", listOf(
        el("@e1", "对开门冰箱", listOf(80, 50, 800, 95), editable = true, hint = true, focused = true, resourceId = "com.jingdong.app.mall:id/a3b"),
        el("@e2", "取消", listOf(820, 50, 990, 95), clickable = true),
        el("@e3", "最近搜索", listOf(30, 130, 300, 170)),
        el("@e4", "猜你想搜", listOf(30, 300, 300, 340)),
        el("@e5", "", listOf(30, 700, 990, 760), editable = true, placeholder = "请填写详细收货地址"),
        el("@e6", "", listOf(30, 850, 800, 900), editable = true, placeholder = "说点什么吧"),
        el("@e7", "发送", listOf(820, 850, 990, 900), clickable = true),
    ), 1080, 2412)

    /** 拼多多搜索页:框里留着上次的词「冠之谜糖果」(不是提示语),没有提示语、没有资源 ID,也没有搜索字样。 */
    private val pddSearch = ScreenSnapshot("s3", "com.xunmeng.pinduoduo", listOf(
        el("@e1", "冠之谜糖果", listOf(60, 40, 780, 90), editable = true, focused = true),
        el("@e2", "历史搜索", listOf(30, 120, 300, 160)),
        el("@e3", "百亿补贴", listOf(30, 200, 300, 240), clickable = true),
        el("@e4", "", listOf(30, 860, 990, 905), editable = true, placeholder = "请输入手机号"),
    ), 1080, 2412)

    private fun executor(screen: ScreenPort, spec: RunSpec = spec()): ActionExecutor {
        val tools = toolDispatcher(screen, runSpec = spec)
        kotlinx.coroutines.runBlocking { tools.execute(Part.ToolCall("o", "phone_observe", "{}")) }
        val sink = object : RunSink { override fun event(e: RunEvent) {} }
        return ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink),
            provenance = spec.provenance, autonomous = true)
    }

    private suspend fun ActionExecutor.call(id: String, tool: String, args: String) = run(Part.ToolCall(id, tool, args), Origin.Model(1), FollowUp.NONE)

    private fun refused(r: ActionOutcome) = r is ActionOutcome.Refused && r.code == Refusals.LOOK_ONLY

    /**
     * 0.6.16 起子任务和主任务同一套规则(XH2-013,用户拍板):不再只看、不再只许打商品词。京东首页的搜索入口、
     * 输入页、拼多多搜索页都照常能点、能打;加购物车、收藏在子任务里不做(由父任务比完后对选中的那一个做)。
     */
    @Test fun childSearchesLikeTheParent() = runTest {
        val home = Screen(jdHome)
        val ex = executor(home)
        assertTrue(ex.call("t1", "phone_tap", """{"ref":"@e1","snapshotId":"s1","target":"顶部搜索框"}""") is ActionOutcome.Ran)
        assertTrue(ex.call("t2", "phone_tap", """{"x":174,"y":115,"target":"顶部搜索框"}""") is ActionOutcome.Ran)
        val input = Screen(jdInput)
        assertTrue(executor(input).call("y1", "phone_type_text", """{"ref":"@e1","snapshotId":"s2","text":"AirPods Pro 2","pressEnter":true}""") is ActionOutcome.Ran)
        val pdd = Screen(pddSearch)
        val px = executor(pdd)
        assertTrue(px.call("c1", "phone_clear_text", """{"ref":"@e1","snapshotId":"s3"}""") is ActionOutcome.Ran)
        assertTrue(px.call("y2", "phone_type_text", """{"ref":"@e1","snapshotId":"s3","text":"AirPods Pro 2 USB-C"}""") is ActionOutcome.Ran)
        assertEquals(listOf("AirPods Pro 2"), input.typed)
        assertEquals(listOf("AirPods Pro 2 USB-C"), pdd.typed)
    }

    @Test fun childNeverAddsToCartOrFavorites() = runTest {
        val page = Screen(ScreenSnapshot("s6", "com.jingdong.app.mall", listOf(
            el("@e1", "AirPods Pro 2 ¥1499", listOf(0, 100, 999, 200)),
            el("@e2", "加入购物车", listOf(0, 900, 480, 980), clickable = true),
            el("@e3", "收藏", listOf(500, 900, 990, 980), clickable = true),
        ), 1080, 2412))
        // 用户原话里说了加购物车,子任务照样不加:只由父任务比完后对选中的那一个做
        val tools = toolDispatcher(page, runSpec = spec(), utterances = ai.xianhuang.agent.core.memory.UserUtterances().also { it.add("比一下京东和淘宝,便宜的加购物车") })
        kotlinx.coroutines.runBlocking { tools.execute(Part.ToolCall("o", "phone_observe", "{}")) }
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) {} }),
            provenance = spec().provenance, autonomous = true)
        for ((id, ref) in listOf("a" to "@e2", "b" to "@e3")) {
            val r = ex.call(id, "phone_tap", """{"ref":"$ref","snapshotId":"s6"}""")
            assertTrue(r.toString(), r is ActionOutcome.Refused && r.code == Refusals.NOT_ASKED)
            assertEquals("child", (r as ActionOutcome.Refused).content["reason"]!!.jsonPrimitive.content)
        }
        assertEquals(0, page.taps)
    }

    @Test fun childWithoutPriceIsNotDoneWithReason() = runTest {
        // Reno10 真机两个子任务交回的原文
        val jd = "京东 App 已打开并进入首页，但这次运行被限制为只能查看、不能操作：点击顶部搜索框去输入「AirPods Pro 2」时被拦下（提示“this run may only look…never type”），" +
            "因此没有完成搜索，也没能读到商品页的到手价。首页底部显示「登录开启品质生活／立即登录」，即当前未登录。商品价格页是否强制登录未能验证。"
        val pdd = "Could not complete the price check in 拼多多. (2) the search box would not accept typed text — only a verified search field may be edited; " +
            "(3) submitting the existing suggestion triggered a 拼多多安全验证 slider puzzle. No prices, shop types, delivery fees or totals were read."
        assertEquals(ComparisonStatus("not_done", "look_only"), ComparisonStatus.of(ChildResult(RunId("a"), ChildPhase.Completed, jd)))
        assertEquals(ComparisonStatus("not_done", "verification"), ComparisonStatus.of(ChildResult(RunId("b"), ChildPhase.Completed, pdd)))
        assertEquals(ComparisonStatus("not_done", "login"), ComparisonStatus.of(ChildResult(RunId("c"), ChildPhase.Completed,
            "搜索结果页需要登录才能看价格,没读到", FailKind.GaveUp)))
        assertEquals(ComparisonStatus("not_done", "step_limit"), ComparisonStatus.of(ChildResult(RunId("d"), ChildPhase.Completed,
            "步数用完", FailKind.StepLimit)))
        assertEquals(ComparisonStatus("not_done", "no_price"), ComparisonStatus.of(ChildResult(RunId("e"), ChildPhase.Completed, "页面一直在加载")))
        // 读到价格的才算 completed;自己说做不成的(end_not_done)即使提到金额也不算
        assertEquals(ComparisonStatus("completed"), ComparisonStatus.of(ChildResult(RunId("f"), ChildPhase.Completed, "京东自营 AirPods Pro 2 到手价 ¥1499")))
        assertEquals("not_done", ComparisonStatus.of(ChildResult(RunId("g"), ChildPhase.Completed, "只看到 ¥1499 的广告,没进商品页", FailKind.GaveUp)).status)
        assertEquals("interrupted", ComparisonStatus.of(ChildResult(RunId("h"), ChildPhase.Interrupted, "interrupted")).status)
        // 0732 M2-24:没有 ¥/元 但写了价的算读到价;说没查到价、只有起送价的不算
        for (t in listOf("京东:到手价 2399,比淘宝便宜 100", "拼多多 1799 块", "滴滴快车预估 38.5,约 25 分钟")) {
            assertEquals(t, ComparisonStatus("completed"), ComparisonStatus.of(ChildResult(RunId("p"), ChildPhase.Completed, t)))
        }
        for (t in listOf("没查到价格,页面要求登录,起送价20元", "店铺起送价 20 元,配送费 3 元,商品没上架")) {
            assertEquals(t, "not_done", ComparisonStatus.of(ChildResult(RunId("q"), ChildPhase.Completed, t)).status)
        }

        // 交回父任务:状态、原因如实,ok 为 false,并提示父任务不要当成比过了
        val host = PhoneComparisonHost { _, rs -> listOf(
            PhoneComparisonResult(rs[0].packageName, 4, ChildResult(RunId("a"), ChildPhase.Completed, jd)),
            PhoneComparisonResult(rs[1].packageName, 5, ChildResult(RunId("b"), ChildPhase.Completed, pdd))) }
        val parent = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "比价", "conversation"), phoneComparisonHost = host)
        val out = parent.execute(Part.ToolCall("c", "phone_parallel_compare",
            """{"targets":[{"package":"com.jingdong.app.mall","question":"AirPods Pro 2 价格"},{"package":"com.xunmeng.pinduoduo","question":"AirPods Pro 2 价格"}]}""")).content
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        val rows = out["results"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("not_done", "not_done"), rows.map { it["status"]!!.jsonPrimitive.content })
        assertEquals(listOf("look_only", "verification"), rows.map { it["reason"]!!.jsonPrimitive.content })
        val hint = out["hint"]!!.jsonPrimitive.content
        assertTrue(hint, "com.jingdong.app.mall (look_only)" in hint && "not compared" in hint && "Do not" !in hint)
        // 都读到价格时照旧 completed、没有提示
        val good = PhoneComparisonHost { _, rs -> rs.mapIndexed { i, r -> PhoneComparisonResult(r.packageName, 4 + i,
            ChildResult(RunId("g$i"), ChildPhase.Completed, "到手价 ${1499 + i} 元")) } }
        val fine = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "比价", "conversation"), phoneComparisonHost = good)
            .execute(Part.ToolCall("c", "phone_parallel_compare",
                """{"targets":[{"package":"com.jingdong.app.mall","question":"p"},{"package":"com.xunmeng.pinduoduo","question":"p"}]}""")).content
        assertEquals("true", fine["ok"]!!.jsonPrimitive.content)
        assertNull(fine["hint"])
        assertTrue(fine["results"]!!.jsonArray.all { it.jsonObject["reason"] == null && it.jsonObject["status"]!!.jsonPrimitive.content == "completed" })
    }
}
