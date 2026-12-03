package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.general.SearchHit
import ai.xianhuang.agent.core.general.SearchOutcome
import ai.xianhuang.agent.core.general.SearchRequest
import ai.xianhuang.agent.core.general.WEB_SEARCH
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.17 事实先搜:「iPhone 有折叠屏吗」「搜一下 iPhone Duo」这类问题要先 web_search 再答,
 * 不许凭模型旧知识说「没有 / 没发布」。之前快模型把它判成讨论(discuss),主模型提议的 web_search 被换成
 * 不给工具的一轮,只能凭记忆回答。
 */
class AgentLoopFactSearchTest {
    private val hit = SearchHit("苹果发布首款折叠屏 iPhone", "https://example.com/fold", "摘要", "示例站", "2026-09-10")
    private fun search(seen: MutableList<SearchRequest>, out: SearchOutcome = SearchOutcome.Ok(listOf(hit))) =
        ai.xianhuang.agent.core.general.SearchSource { r -> seen += r; out }
    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c-$name", name, args)), StopReason.ToolUse, null)
    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }

    // 三分类判成讨论时:web_search 照样执行,不被换成只回答的一轮
    @Test fun factQuestionJudgedAsDiscussionStillSearchesFirst() = runTest {
        val seen = mutableListOf<SearchRequest>()
        val main = FakeModel(call(WEB_SEARCH, """{"query":"iPhone 折叠屏"}"""), answerReply("查到了:据示例站 2026-09-10 的报道……"), repeatLast = true)
        val judge = FakeModel(answerReply("DISCUSS"), repeatLast = true)
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(seen)), "BASE", intentJudge = judge, sink = sink(events))
            .run("iPhone 有折叠屏吗")
        assertTrue("$end", end is TaskState.Succeeded)
        // 第一步就提供并调了 web_search,搜索真的发出去了
        assertTrue(WEB_SEARCH in main.offeredTools.first())
        assertEquals("iPhone 折叠屏", seen.single().query)
        val firstTool = events.filterIsInstance<RunEvent.ToolResult>().first()
        assertEquals(WEB_SEARCH, firstTool.tool)
        // 搜索之后那一轮仍带着工具(没有被改成不给工具的重问)
        assertTrue(main.offeredTools[1].isNotEmpty())
        // 查资料不算判意图的动作:没有为它去问三分类
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "intent_gate" })
    }

    // 开局目标说明写成 discuss 时同样放行搜索
    @Test fun discussSpecStillLetsTheModelSearch() = runTest {
        val seen = mutableListOf<SearchRequest>()
        val main = FakeModel(call(WEB_SEARCH, """{"query":"iPhone Duo"}"""), answerReply("没查到可靠信息"))
        val spec = FakeModel(answerReply("""{"intent":"discuss","goal":"回答 iPhone Duo 是什么","tier":"quick"}"""))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen(), search = search(seen, SearchOutcome.Ok(emptyList()))), "BASE",
            specJudge = spec, sink = sink(events)).run("搜一下 iPhone Duo")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, seen.size)
        assertTrue(events.any { it is RunEvent.ToolResult && it.tool == WEB_SEARCH })
    }

    // 读网页原文核实同样放行;真要打开 App 的仍按讨论只回答(原有行为不变)
    @Test fun readingPagesPassesButPhoneToolsStillStopForDiscussion() = runTest {
        assertTrue(Verb.WebSearch in DISCUSSION_LOOKUP_VERBS && Verb.ReadPage in DISCUSSION_LOOKUP_VERBS)
        assertTrue(Verb.LaunchApp !in DISCUSSION_LOOKUP_VERBS && Verb.Navigate !in DISCUSSION_LOOKUP_VERBS)
        val main = FakeModel(call("phone_list_apps", "{}"), answerReply("可以的。"))
        val events = mutableListOf<RunEvent>()
        AgentLoop(main, toolDispatcher(FakeScreen(), search = search(mutableListOf())), "BASE",
            intentJudge = FakeModel(answerReply("DISCUSS")), sink = sink(events)).run("以后可以帮我看看装了哪些 App，对吧？")
        assertTrue(events.none { it is RunEvent.ToolResult })
        assertTrue(main.offeredTools.last().isEmpty())
        // 只回答那一轮的提醒:不许凭记忆否认产品、发布、近期事件
        val notice = main.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(notice, "Do not deny from memory" in notice)
    }

    // 纯聊天(只有核心工具,没有手机屏、网页)也提供 web_search,系统提示词带着「事实先搜」的规则
    @Test fun chatOnlyRunOffersSearchAndTheFactRule() = runTest {
        val main = FakeModel(answerReply("好"))
        AgentLoop(main, toolDispatcher(FakeScreen(), search = search(mutableListOf())), "BASE").run("你好")
        assertTrue(WEB_SEARCH in main.offeredTools.first())
        val system = main.system.orEmpty()
        assertTrue(system, "search before answering" in system && "搜一下" in system)
        // 准则(不论有没有搜索工具,系统提示词开头那段):不凭记忆否认存在
        val principles = Prompts.read("system/principles.md")
        assertTrue(principles, "never deny from memory that a product, release or event exists" in principles)
    }

    // 意图判断与目标说明都把「核实可能已变的事实 / 搜一下」判成 read
    @Test fun judgesTreatFactChecksAsRead() {
        val gate = Prompts.role("intent_gate")
        assertTrue(gate, "「iPhone 有折叠屏吗」「搜一下 iPhone Duo」 → READ" in gate)
        assertTrue(gate, "搜一下 / 查一下 is READ" in gate)
        val spec = Prompts.role("task_spec")
        assertTrue(spec, "is read (\"iPhone 有折叠屏吗\")" in spec)
    }
}
