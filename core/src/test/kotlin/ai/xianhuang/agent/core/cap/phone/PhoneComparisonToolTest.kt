package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.child.*
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.*
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PhoneComparisonToolTest {
    @Test fun twoOrThreeDistinctTargetsReachHostWithParentIdentity() = runTest {
        val parent = RunSpec(RunId("parent"), "比价", "conversation")
        var invoked = 0
        val host = PhoneComparisonHost { p, requests ->
            assertEquals(parent, p); invoked++
            requests.mapIndexed { i, r -> PhoneComparisonResult(r.packageName, 10 + i,
                ChildResult(RunId("child-$i"), ChildPhase.Completed, "observed total 12")) }
        }
        val tools = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        val result = tools.execute(Part.ToolCall("c", "phone_parallel_compare", """{"targets":[{"package":"com.one","question":"price"},{"package":"com.two","question":"price"},{"package":"com.three","question":"price"}]}""")).content
        assertEquals("true", result["parallel"]?.jsonPrimitive?.content)
        assertEquals(listOf(10, 11, 12), result["results"]!!.jsonArray.map { it.jsonObject["displayId"]!!.jsonPrimitive.int })
        val bad = tools.execute(Part.ToolCall("bad", "phone_parallel_compare", """{"targets":[{"package":"com.one","question":"price"},{"package":"com.one","question":"price"}]}""")).content
        assertEquals("invalid_arguments", bad["error"]?.jsonPrimitive?.content)
        assertEquals(1, invoked)
    }

    @Test fun ordinaryChildrenStillCannotOperatePhone() = runTest {
        val child = RunSpec(RunId("child"), "compare", "conversation", parent = RunId("p"),
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), capabilities = setOf("phone", "web"), readOnly = true)
        val tools = toolDispatcher(FakeScreen(), web = ai.xianhuang.agent.core.cap.web.FakeWebPort(), runSpec = child)
        assertNull(tools.verb("phone_tap"))
        // 比价子任务:和主任务同一套手机工具(宿主不再给 readOnly/lookOnly),只是不能再派比价
        val compare = toolDispatcher(FakeScreen(), runSpec = child.copy(readOnly = false, phoneComparison = true))
        assertNotNull(compare.verb("phone_tap"))
        assertNotNull(compare.verb("phone_type_text"))
        assertNull(compare.verb("phone_compare_apps"))
    }

    @Test fun parallelRunUsesTaskFieldAndGeneralPrompt() = runTest {
        val parent = RunSpec(RunId("parent"), "查配送费", "conversation")
        var seen: List<PhoneComparisonRequest> = emptyList()
        val host = PhoneComparisonHost { _, requests -> seen = requests
            requests.mapIndexed { i, r -> PhoneComparisonResult(r.packageName, 20 + i, ChildResult(RunId("c$i"), ChildPhase.Completed, "配送费 3 元")) } }
        val tools = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        val ok = tools.execute(Part.ToolCall("c", "phone_parallel_run", """{"targets":[{"package":"com.one","task":"查配送费"},{"package":"com.two","task":"查配送费"}]}""")).content
        assertEquals("true", ok["parallel"]?.jsonPrimitive?.content)
        assertEquals(listOf(ParallelPurpose.General, ParallelPurpose.General), seen.map { it.purpose })
        assertTrue(seen[0].goal().contains("doing one part of the parent task"))
        // 通用版的字段叫 task,写成 question 不认
        val wrong = tools.execute(Part.ToolCall("w", "phone_parallel_run", """{"targets":[{"package":"com.one","question":"x"},{"package":"com.two","question":"x"}]}""")).content
        assertEquals("invalid_arguments", wrong["error"]?.jsonPrimitive?.content)
        tools.execute(Part.ToolCall("p", "phone_parallel_compare", """{"targets":[{"package":"com.one","question":"price"},{"package":"com.two","question":"price"}]}"""))
        assertEquals(ParallelPurpose.Compare, seen[0].purpose)
        assertTrue(seen[0].goal().contains("parent comparison"))
    }

    /** 真机 XH2-013:淘宝 a3、小红书 c1 副屏刚打开停在启动画面约 30 秒就 end_not_done 交回主屏;读不到界面时要多等一会儿。 */
    @Test fun comparisonChildKeepsWaitingOnUnreadableSplashBeforeGivingUp() = runTest {
        val child = RunSpec(RunId("child"), "compare", "conversation", parent = RunId("p"),
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), capabilities = setOf("phone"), phoneComparison = true)
        val tools = toolDispatcher(FakeScreen(), runSpec = child)
        var now = 1_000_000L
        tools.ctx.clock = { now }
        tools.ctx.startedAtMs = now
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        // FakeScreen 读得到东西时照常收下
        val early = tools.execute(Part.ToolCall("e", "end_not_done", """{"message":"做不成"}""")).content
        assertEquals("true", early["reported"]?.jsonPrimitive?.content)
        val blank = toolDispatcher(object : ai.xianhuang.agent.core.uistate.ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ai.xianhuang.agent.core.uistate.ScreenSnapshot("s1", "com.taobao.taobao", emptyList(), 720, 1600)
            override suspend fun peek() = snapshot()
        }, runSpec = child)
        blank.ctx.clock = { now }
        blank.ctx.startedAtMs = now
        blank.execute(Part.ToolCall("o", "phone_observe", "{}"))
        now += 30_000
        val refused = blank.execute(Part.ToolCall("e", "end_not_done", """{"message":"读不到淘宝界面"}""")).content
        assertEquals("keep_waiting", refused["error"]?.jsonPrimitive?.content)
        now += 50_000
        val later = blank.execute(Part.ToolCall("e", "end_not_done", """{"message":"读不到淘宝界面"}""")).content
        assertEquals("true", later["reported"]?.jsonPrimitive?.content)
        // 不是副屏子任务(主任务)照常结束
        val main = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("m"), "x", "conversation"))
        assertEquals("true", main.execute(Part.ToolCall("e", "end_not_done", """{"message":"x"}""")).content["reported"]?.jsonPrimitive?.content)
    }

    @Test fun colloquialComparePreloadsParallelTool() {
        // 0.6.14 真机补测(OPPO A3x):「比一下…的价格」没开局给工具,模型一个 App 一个 App 串着看
        listOf(
            "帮我比一下京东和淘宝上 AirPods Pro 2 的价格，只看不买",
            // 0.6.14 重测 A 组 OPPO 真机原话(run 20261112-234249-25qcl4、20261112-235743-unw6xc)
            "帮我比一下京东和淘宝上 AirPods 的价格，只看不买",
            "帮我比一下京东和淘宝上 AirPods 的价格",
            "看看哪家便宜：AirPods Pro 2，只看不买",
            "帮我比价：同时在京东、淘宝和美团上看 AirPods Pro 2 的价格",
            "比比京东和拼多多上这款洗衣液多少钱",
            "这款耳机京东和淘宝哪个便宜",
            "对比一下美团和饿了么的到手价",
            "看看哪家便宜",
            "这个耳机帮我看看哪家便宜",
            "帮我比价一下这款耳机",
            "京东、淘宝、拼多多上 iPhone 16 哪里最便宜",
            "淘宝和京东买这个哪个划算",
            "帮我查查京东跟拼多多谁家更便宜",
            "美团外卖和饿了么同一家店价格对比一下",
            "这款洗衣液淘宝上多少钱，和别家比一下价格",
            "全网最低价是多少",
            "多平台看看这件衣服",
            "compare the price on JD and Taobao",
        ).forEach { assertTrue(it, wantsParallelCompare(it)) }
        listOf(
            "帮我在美团找 30 元以内的奶茶，不要下单",
            "打开京东看看我的订单",
            "比一下今天和昨天哪个更冷",
            "淘宝上这两款耳机哪个便宜",
            "淘宝上这两款耳机哪个便宜：AirPods Pro 2 和 AirPods 4，只看不买",
            "美团上哪家奶茶便宜",
            "在京东上找最便宜的 AirPods",
            "京东上这款耳机多少钱",
            "帮我看看淘宝这家店的评价",
            "比一下这两款手机的拍照效果",
            "给京东客服发消息问问能不能便宜点",
        ).forEach { assertFalse(it, wantsParallelCompare(it)) }
        val parent = RunSpec(RunId("parent"), "比价", "conversation")
        val host = PhoneComparisonHost { _, _ -> emptyList() }
        val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        d.preload("帮我比一下京东和淘宝上 AirPods Pro 2 的价格，只看不买", emptyList())
        assertTrue(d.offeredNow().map { it.name }.contains("phone_parallel_compare"))
        // 没有多屏宿主(安卓 14 以下、前台模式)时不给
        val none = toolDispatcher(FakeScreen(), runSpec = parent)
        none.preload("帮我比一下京东和淘宝上 AirPods Pro 2 的价格", emptyList())
        assertFalse(none.offeredNow().map { it.name }.contains("phone_parallel_compare"))
    }

    @Test fun namedAppsCompareRedirectsFirstSerialLaunchToParallelTool() = runTest {
        // 0.6.14 真机:工具给了(判断为真),模型第一步却直接 phone_launch_app 打开京东串着看
        val parent = RunSpec(RunId("parent"), "比价", "conversation")
        val host = PhoneComparisonHost { _, rs -> rs.mapIndexed { i, r -> PhoneComparisonResult(r.packageName, 20 + i,
            ChildResult(RunId("c$i"), ChildPhase.Completed, "ok")) } }
        fun launch(d: ai.xianhuang.agent.core.tool.ToolDispatcher, id: String) = kotlinx.coroutines.runBlocking {
            d.execute(Part.ToolCall(id, "phone_launch_app", """{"package":"com.jingdong.app.mall"}""")).content
        }
        val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        d.preload("帮我比一下京东和淘宝上 AirPods 的价格", emptyList())
        assertEquals(listOf("phone_parallel_compare"), d.preloadedTools.filter { it == "phone_parallel_compare" })
        val first = launch(d, "l1")
        assertEquals("use_parallel_compare", first["error"]?.jsonPrimitive?.content)
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("phone_parallel_compare"))
        // 只拦一次:模型坚持(比如多副屏开不了)就照开
        assertNotEquals("use_parallel_compare", launch(d, "l2")["error"]?.jsonPrimitive?.contentOrNull)

        // 先用了并行比价,之后再开 App(补看详情)不拦
        val used = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        used.preload("帮我比一下京东和淘宝上 AirPods 的价格", emptyList())
        used.execute(Part.ToolCall("c", "phone_parallel_compare", """{"targets":[{"package":"com.jingdong.app.mall","question":"AirPods 价格"},{"package":"com.taobao.taobao","question":"AirPods 价格"}]}"""))
        assertNotEquals("use_parallel_compare", launch(used, "l3")["error"]?.jsonPrimitive?.contentOrNull)

        // 只点名一个 App 的店内挑选、没有多屏宿主时都不拦
        val single = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        single.preload("淘宝上这两款耳机哪个便宜：AirPods Pro 2 和 AirPods 4，只看不买", emptyList())
        assertNotEquals("use_parallel_compare", launch(single, "l4")["error"]?.jsonPrimitive?.contentOrNull)
        val none = toolDispatcher(FakeScreen(), runSpec = parent)
        none.preload("帮我比一下京东和淘宝上 AirPods 的价格", emptyList())
        assertNotEquals("use_parallel_compare", launch(none, "l5")["error"]?.jsonPrimitive?.contentOrNull)
    }
}
