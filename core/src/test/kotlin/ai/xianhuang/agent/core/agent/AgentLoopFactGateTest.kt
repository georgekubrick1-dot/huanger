package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.general.FactCheckGate
import ai.xianhuang.agent.core.general.SearchHit
import ai.xianhuang.agent.core.general.SearchOutcome
import ai.xianhuang.agent.core.general.SearchRequest
import ai.xianhuang.agent.core.general.SearchSource
import ai.xianhuang.agent.core.general.WEB_SEARCH
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.0 线上「iPhone 没有折叠屏」又出现(用户 11-21 17:48,开发者上报 467408fc,运行 20261121-174807-xay27a):
 * 多 App 比价任务,第一步模型就调 ask_user,卡题写「iPhone 没有折叠屏机型」,正文也在否认;web_search 在工具集里、
 * 系统提示词里也有「never deny from memory」,但没有任何程序关卡。用户回答后第二步才去搜,搜到 iPhone Duo 已发布。
 *
 * 这里按那条路径断言:本任务还没成功搜过时,否认产品存在的正文、决策卡、只回答的讨论轮、子任务都被退回一次(记 fact_check_bounce),
 * 下一步先 web_search;搜过之后放行;搜不了时要改成「没能联网核实」。
 */
class AgentLoopFactGateTest {
    private val goal = "帮我去淘宝、京东、拼多多比比看，iPhone多512G的折叠屏嗯全新的哪个最便宜？然后去转转和闲鱼对比一下二手的512G的，挑一个性价比最高的。"
    private val hit = SearchHit("苹果首款折叠屏 iPhone Duo 国行定价", "https://example.com/duo", "512G 国行 17999 元", "示例站", "2026-11-19")
    private fun search(seen: MutableList<SearchRequest>, out: SearchOutcome = SearchOutcome.Ok(listOf(hit))) = SearchSource { r -> seen += r; out }
    private fun call(name: String, args: String, id: String = "c-$name") = ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)
    private fun saying(text: String, name: String, args: String) =
        ModelReply(listOf(Part.Text(text), Part.ToolCall("c-$name-said", name, args)), StopReason.ToolUse, null)
    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun bounces(events: List<RunEvent>) = events.filterIsInstance<RunEvent.State>().filter { it.name == FactCheckGate.EVENT }

    // 现场路径:step1 直接出决策卡,卡题否认 iPhone 折叠屏 → 退回一次,不出卡;下一步先 web_search
    @Test fun firstStepDecisionCardDenyingTheProductIsBouncedAndSearchesFirst() = runBlocking {
        val seen = mutableListOf<SearchRequest>()
        val card = saying("我先确一件事：iPhone 目前没有 512G 的折叠屏机型，苹果到现在也没出过折叠屏手机。先跟你核对一下你要找的机型：", "ask_user",
            """{"prompt":"iPhone 没有折叠屏机型，512G 折叠屏要按哪个机型比？","options":["小米 MIX Fold 系列 512G","华为 Mate X 系列 512G","三星 Galaxy Z Fold 系列 512G","我其实想比的是 iPhone 512G 直板机（非折叠）"]}""")
        val main = FakeModel(card, call(WEB_SEARCH, """{"query":"iPhone 折叠屏 512G"}"""),
            answerReply("查到了：苹果首款折叠屏叫 iPhone Duo，512G 国行 17999 元。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(seen)), "BASE", sink = sink(events))
        val run = async { loop.run(goal) }
        withTimeout(10_000) { while (!run.isCompleted && loop.state.value !is TaskState.WaitingInput) delay(10) }
        val cardShown = loop.state.value as? TaskState.WaitingInput
        if (cardShown != null) { loop.answerInput("就是iPhone的折叠屏。"); run.await() }
        assertNull("第一步就出了决策卡:${cardShown?.prompt}", cardShown)
        val end = run.await()
        assertTrue("$end", end is TaskState.Succeeded)
        // 没有出卡、没有等用户
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "waiting_input" || it.name == "decision_card" })
        assertEquals(1, bounces(events).size)
        assertTrue(bounces(events).single().detail, bounces(events).single().detail.startsWith("deny:ask_user"))
        // 退回后的第一个真执行的工具就是 web_search
        assertEquals(WEB_SEARCH, events.filterIsInstance<RunEvent.ToolResult>().first().tool)
        assertEquals(1, seen.size)
        // 退回的那段否认没有发给用户
        assertTrue(events.filterIsInstance<RunEvent.BodyMessage>().none { "没出过折叠屏" in it.text })
        Unit
    }

    // 正文(最终回答)否认 → 退回一次去搜
    @Test fun finalAnswerDenialIsBounced() = runTest {
        val seen = mutableListOf<SearchRequest>()
        val main = FakeModel(answerReply("苹果到现在也没出过折叠屏手机，iPhone 没有折叠屏。"), call(WEB_SEARCH, """{"query":"苹果折叠屏"}"""),
            answerReply("苹果折叠屏已经发布了，叫 iPhone Duo。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(seen)), "BASE", sink = sink(events)).run("苹果折叠屏出了吗")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals("deny:answer", bounces(events).single().detail.substringBefore('|'))
        assertEquals(1, seen.size)
        assertTrue("$end", "iPhone Duo" in (end as TaskState.Succeeded).answer)
    }

    // 只回答的讨论轮(三分类判讨论、换成不给工具的重问)里否认同样退回;退回后搜索照常放行
    @Test fun toollessDiscussionRoundDenialIsBounced() = runTest {
        val seen = mutableListOf<SearchRequest>()
        val main = FakeModel(call("phone_list_apps", "{}"), answerReply("iPhone Duo 并不存在，苹果没有发布过这个型号。"),
            call(WEB_SEARCH, """{"query":"iPhone Duo"}"""), answerReply("查到了，iPhone Duo 是苹果的折叠屏，512G 17999 元。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(seen)), "BASE",
            intentJudge = FakeModel(answerReply("DISCUSS"), repeatLast = true), sink = sink(events)).run("iPhone Duo 多少钱")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, bounces(events).size)
        assertEquals(1, seen.size)
    }

    // 子任务(比价副屏、spawn_agent)的回答同样过关卡
    @Test fun childRunDenialIsBounced() = runTest {
        val seen = mutableListOf<SearchRequest>()
        val spec = RunSpec(RunId("child"), "查 iPhone 折叠屏 512G 价格", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = RunId("parent"))
        val main = FakeModel(answerReply("iPhone doesn't exist in a foldable version; Apple hasn't released a foldable iPhone."),
            call(WEB_SEARCH, """{"query":"foldable iPhone"}"""), answerReply("Found it: iPhone Duo, 512G at 17999 yuan."), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), web = ai.xianhuang.agent.core.cap.web.FakeWebPort(), search = search(seen), runSpec = spec), "BASE", sink = sink(events), confirmations = null)
            .run(spec, RunInbox())
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, bounces(events).size)
        assertEquals(1, seen.size)
    }

    // 搜过之后:即使结论仍是「没查到 / 没有」,放行
    @Test fun denialAfterASearchPasses() = runTest {
        val seen = mutableListOf<SearchRequest>()
        val main = FakeModel(call(WEB_SEARCH, """{"query":"iPhone Duo"}"""),
            answerReply("搜了一下没查到可靠信息，目前没有 iPhone Duo 这款的官方发布消息。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(seen, SearchOutcome.Ok(emptyList()))), "BASE", sink = sink(events))
            .run("iPhone Duo 多少钱")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue(bounces(events).isEmpty())
    }

    // 搜不了(没给搜索):否认要改成「没能联网核实」,退回一次给改写提示;改写后放行
    @Test fun withoutSearchTheDenialMustBeHedged() = runTest {
        val main = FakeModel(answerReply("iPhone 没有折叠屏机型。"), answerReply("我现在没能联网核实；据我已有的信息，苹果可能还没有发布折叠屏 iPhone，建议以官网为准。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink(events)).run("苹果折叠屏出了吗")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals("unverified:answer", bounces(events).single().detail.substringBefore('|'))
        val notice = main.requests[1].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(notice, "could not verify" in notice)
        assertTrue("没能联网核实" in (end as TaskState.Succeeded).answer)
    }

    // 搜索额度用完(搜过但失败):同样按搜不了处理
    @Test fun failedSearchCountsAsUnavailable() = runTest {
        val main = FakeModel(call(WEB_SEARCH, """{"query":"iPhone 折叠屏"}"""), answerReply("苹果没出过折叠屏手机。"),
            answerReply("搜索额度用完了，我没能联网核实苹果有没有出折叠屏。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(mutableListOf(), SearchOutcome.Failed("out_of_credits", "no points"))),
            "BASE", sink = sink(events)).run("苹果折叠屏出了吗")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals("unverified:answer", bounces(events).single().detail.substringBefore('|'))
    }

    // 真机 0721(运行 20261121-190259):第一步就去搜了,但随搜索写的旁白先下结论「目前没有 iPhone 折叠屏手机」→ 搜索照常,旁白不进正文、不显示
    @Test fun denialNarrationBesideTheSearchIsNotShown() = runBlocking {
        val seen = mutableListOf<SearchRequest>()
        val spec = RunSpec(RunId("ui"), "帮我比价 iPhone 512G 折叠屏", "thread", provenance = RunProvenance(RunOrigin.Ui, Attendance.Present))
        val main = FakeModel(saying("我先确认一下：目前没有 iPhone 折叠屏手机，我会去核实一下。", WEB_SEARCH, """{"query":"iPhone 折叠屏"}"""),
            answerReply("查到了：苹果首款折叠屏叫 iPhone Duo，512G 国行 17999 元。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(seen)), "BASE", sink = sink(events), streamReplies = true)
        val shown = mutableListOf<String>()
        val r = async { loop.run(spec, RunInbox()) }
        withTimeout(10_000) {
            while (!r.isCompleted) { (loop.state.value as? TaskState.Running)?.let { shown += listOfNotNull(it.narration, it.note, it.preview) }; delay(1) }
        }
        val end = r.await()
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, seen.size)
        assertEquals(WEB_SEARCH, events.filterIsInstance<RunEvent.ToolResult>().first().tool)
        assertTrue(bounces(events).isEmpty())
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == FactCheckGate.MUTED })
        val body = events.filterIsInstance<RunEvent.BodyMessage>().map { it.text }
        assertTrue("$body", body.none { "目前没有" in it })
        assertTrue("$shown", shown.none { "目前没有" in it })
    }

    // 只退回一次,不卡死
    @Test fun bouncesOnlyOnce() = runTest {
        val main = FakeModel(answerReply("iPhone 没有折叠屏机型。"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(mutableListOf())), "BASE", sink = sink(events)).run("苹果折叠屏出了吗")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, bounces(events).size)
    }

    // 纯函数:中英文否认 + 实体
    @Test fun detectsProductDenials() {
        for (t in listOf("iPhone 没有折叠屏机型", "苹果到现在也没出过折叠屏手机", "iPhone Duo 并不存在", "华为还没发布 Mate 80",
            "目前没有 iPhone Fold 这款产品", "苹果尚未推出折叠屏 iPhone", "Apple hasn't released a foldable iPhone",
            "There is no iPhone Duo.", "The iPhone Fold does not exist", "三星没有出过 512G 的 Z Fold7"))
            assertNotNull(t, FactCheckGate.denial(t))
    }

    // 误判样例:用户自己的状态、没找到订单、店里没货、搜不到、无实体的泛泛说法,都不算
    @Test fun ignoresNonProductNegatives() {
        for (t in listOf("你没有设置闹钟", "没找到订单", "淘宝搜不到这款 iPhone 的 512G", "这家店没有 512G 的现货", "你还没有登录京东",
            "目前没有新的消息", "今天没有提醒", "You don't have an alarm set.", "There is no order yet.", "我没能联网核实，据我所知苹果可能还没发布折叠屏",
            "京东上 iPhone 16 512G 已售罄", "拼多多页面上没有这个型号的结果"))
            assertNull(t, FactCheckGate.denial(t))
    }

    // L-3 原句:「小米 14 没有 eSIM 版本」是在说某款产品的配置,被当成否认产品存在退回;「这个型号还没发货」是物流状态
    @Test fun configurationAndShippingAreNotDenials() {
        for (t in listOf("小米 14 没有 eSIM 版本", "这个型号还没发货", "iPhone 16 没有 1TB 的蓝色款"))
            assertNull(t, FactCheckGate.denial(t))
        // 反例:否认整个产品存在仍拦;说成「谣言」也算否认
        for (t in listOf("iPhone 没有折叠屏机型", "iPhone 17 Air 是谣言", "华为 Mate 80 是假消息"))
            assertNotNull(t, FactCheckGate.denial(t))
    }
}
