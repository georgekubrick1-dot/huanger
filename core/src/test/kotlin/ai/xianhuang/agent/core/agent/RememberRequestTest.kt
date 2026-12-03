package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.MemoryExtractor
import ai.xianhuang.agent.core.memory.MemoryStatus
import ai.xianhuang.agent.core.memory.NoteKind
import ai.xianhuang.agent.core.memory.RememberRequest
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.memory.memStore
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.16.1 线上:用户说「记住我打车会用高德为主……」,晃儿 1 步回了「好的，我记住了这三点」,记忆里却什么也没有、结果卡上也没有「记住了」。
 * 根因:memory_save 收在按需加载里;目标说明判成 discuss,模型提议的工具调用被换成只回答的一轮;
 * 收下回答前没有任何检查,嘴上说「记住了」照样交出。
 */
class RememberRequestTest {
    private val said = "记住我打车会用高德为主，点餐主要用淘宝闪购 APP。然后我出门估算一个时间，会看高德上面的未来用时。"
    private val claim = "好的，我记住了这三点：1. 打车以高德为主 2. 点餐主要用淘宝闪购 3. 出门估算时间看高德未来用时。以后做这类事情，我会直接按这些习惯来。"
    private val discussSpec = answerReply("""{"intent":"discuss","goal":"记住用户的出行和点餐习惯","tier":"quick"}""")

    private fun save(content: String, quote: String) = ModelReply(listOf(Part.ToolCall("s${content.hashCode()}", "memory_save",
        """{"kind":"preference","content":"$content","quote":"$quote"}""")), StopReason.ToolUse, null)

    private fun events(into: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { into += e } }

    @Test fun recognisesRememberRequestsAndClaims() {
        for (w in listOf(said, "帮我记一下我家猫叫团子", "以后都不要香菜", "我习惯坐靠窗", "Remember that I prefer aisle seats"))
            assertTrue(w, RememberRequest.asked(w))
        for (w in listOf("帮我用高德打车去中山公园", "这个不用记住", "别记住这个", "记忆页在哪"))
            assertFalse(w, RememberRequest.asked(w))
        assertTrue(RememberRequest.claimed(claim))
        assertTrue(RememberRequest.claimed("好的，记下了"))
        assertFalse(RememberRequest.claimed("好的，已经帮你叫车"))
    }

    // 用户明说记住:开局就给 memory_save 全文,不用先 load_tools
    @Test fun memorySaveOfferedFromTheFirstStep() = runBlocking {
        val s = memStore()
        val main = FakeModel(save("用户打车以高德为主", "我打车会用高德为主"), answerReply("记住了。"))
        AgentLoop(main, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s).run(said)
        assertTrue(main.offeredTools.first().toString(), "memory_save" in main.offeredTools.first())
        assertEquals(listOf("用户打车以高德为主"), s.items.value.map { it.content })
    }

    // 判成 discuss 也放行 memory_save:记下来不是去读或操作 App,不换成只回答的一轮
    @Test fun discussIntentStillRunsMemorySave() = runBlocking {
        val s = memStore()
        val u = UserUtterances()
        val tools = toolDispatcher(FakeScreen(), memory = s, utterances = u)
        val main = FakeModel(
            save("用户打车以高德为主", "我打车会用高德为主"),
            save("用户点餐主要用淘宝闪购 APP", "点餐主要用淘宝闪购 APP"),
            save("用户出门估算时间会看高德上面的未来用时", "我出门估算一个时间，会看高德上面的未来用时"),
            answerReply(claim),
        )
        val judge = FakeModel(answerReply("DISCUSS"), repeatLast = true)
        val evs = mutableListOf<RunEvent>()
        val end = AgentLoop(main, tools, "B", memory = s, specJudge = FakeModel(discussSpec), intentJudge = judge, sink = events(evs)).run(said)
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(3, s.items.value.size)
        assertTrue(s.items.value.all { it.status == MemoryStatus.active })
        // 结果卡上「记住了」的提示行来自 savedChanges(RunLearning 照常列出,可撤销)
        val notes = MemoryExtractor.notes(tools.savedChanges)
        assertEquals(listOf(NoteKind.added, NoteKind.added, NoteKind.added), notes.map { it.kind })
        assertTrue(notes.all { it.undoToken != null })
        assertTrue(evs.none { it is RunEvent.State && it.name == "remember_check" })
    }

    // 线上原样:模型直接回答「我记住了」不调工具。先提醒一次去存;模型照做后有「记住了」卡片
    @Test fun directClaimIsSentBackToCallMemorySave() = runBlocking {
        val s = memStore()
        val tools = toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances())
        val main = FakeModel(answerReply(claim), save("用户打车以高德为主", "我打车会用高德为主"), answerReply(claim))
        val evs = mutableListOf<RunEvent>()
        val end = AgentLoop(main, tools, "B", memory = s, specJudge = FakeModel(discussSpec), sink = events(evs)).run(said)
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(3, main.requests.size)
        assertTrue(main.requests[1].flatMap { it.parts }.filterIsInstance<Part.Text>().any { "memory_save" in it.text && "nothing has been saved" in it.text })
        assertEquals(listOf("用户打车以高德为主"), s.items.value.map { it.content })
        assertEquals(NoteKind.added, MemoryExtractor.notes(tools.savedChanges).single().kind)
        assertEquals(listOf("nudge"), evs.filterIsInstance<RunEvent.State>().filter { it.name == "remember_check" }.map { it.detail })
    }

    // 提醒了还是不调工具、照样说记住了:按用户原话补存一条,卡片上照样有「记住了」(可撤销),回答原样交出
    @Test fun stubbornClaimIsBackedByFallbackSave() = runBlocking {
        val s = memStore()
        val tools = toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances())
        val main = FakeModel(answerReply(claim), answerReply(claim))
        val evs = mutableListOf<RunEvent>()
        val end = AgentLoop(main, tools, "B", memory = s, sink = events(evs)).run(said)
        assertEquals(claim, (end as TaskState.Succeeded).answer)
        val item = s.items.value.single()
        assertEquals(RememberRequest.FALLBACK_PREFIX + said, item.content)
        assertEquals(said, item.source.quote)
        assertEquals(MemoryStatus.active, item.status)
        assertEquals(NoteKind.added, MemoryExtractor.notes(tools.savedChanges).single().kind)
        assertEquals(listOf("nudge", "saved"), evs.filterIsInstance<RunEvent.State>().filter { it.name == "remember_check" }.map { it.detail })
    }

    // 记忆总开关关着(不提供记忆工具):说「记住了」退回一次改口
    @Test fun claimWithMemoryOffIsSentBackOnce() = runBlocking {
        val main = FakeModel(answerReply(claim), answerReply("记忆功能关着，这次没有保存。"))
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "B").run(said)
        assertEquals("记忆功能关着，这次没有保存。", (end as TaskState.Succeeded).answer)
        assertTrue(main.requests[1].flatMap { it.parts }.filterIsInstance<Part.Text>().any { "memory is switched off" in it.text })
        assertFalse("memory_save" in main.offeredTools.first())
    }

    // 0.7.1 线上(S23 正式包):「帮我记一下明天下午3点和王总开会」plan_add 记进了日程页,回答「记好了」又被当成没存记忆退回一次,
    // 回复重复两条、还补存一条「用户说过:帮我记一下…」记忆。记进日程页就是办完了:一轮交出,不提醒、不补存
    @Test fun agendaEntryIsNotChasedAsMemory() = runBlocking {
        val s = memStore()
        val tools = toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances(), conversationId = "c1",
            agendaStore = ai.xianhuang.agent.core.agenda.MemoryAgendaStore())
        val add = ModelReply(listOf(Part.ToolCall("p1", "plan_add",
            """{"op":"add","kind":"TASK","title":"和王总开会","at":"2026-11-21T15:00:00+08:00"}""")), StopReason.ToolUse, null)
        val reply = "记好了：「和王总开会」，明天 15:00，已经放进日程页。"
        val main = FakeModel(add, answerReply(reply), answerReply("重复的第二条"))
        val evs = mutableListOf<RunEvent>()
        val end = AgentLoop(main, tools, "B", memory = s, sink = events(evs), zone = java.time.ZoneId.of("Asia/Shanghai")).run("帮我记一下明天下午3点和王总开会")
        assertEquals(reply, (end as TaskState.Succeeded).answer)
        assertEquals(2, main.requests.size)
        assertTrue(s.items.value.isEmpty())
        assertTrue(evs.filterIsInstance<RunEvent.State>().none { it.name == "remember_check" })
    }

    // 没要求记的照旧:不提醒、不补存
    @Test fun ordinaryRequestUntouched() = runBlocking {
        val s = memStore()
        val main = FakeModel(answerReply("好的"))
        AgentLoop(main, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s).run("今天天气怎么样")
        assertEquals(1, main.requests.size)
        assertTrue(s.items.value.isEmpty())
    }
}
