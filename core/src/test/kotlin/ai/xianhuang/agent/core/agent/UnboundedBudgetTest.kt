package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.10(12-14 真机淘宝买 7 本书):用户原话结尾「不设步数上限办完为止」,7 段运行开局目标说明都超时、按兜底 mid 给预算,
 * 迟到的目标说明换不掉兜底预算,每段 ~32 步提醒、用完续一次、再用完就问「要继续吗」;后续「继续」也看不到最初那句。
 */
class UnboundedBudgetTest {
    private val noLimit = "不设步数上限办完为止"
    private val task = "去淘宝把这几本书下单，最好在一家买。$noLimit"

    @Test fun noLimitQuoteMustComeFromTheUsersOwnWords() {
        val spec = TaskSpec(IntentGate.Intent.Act, "买书", noLimitSource = noLimit)
        assertTrue(TaskSpecWriter.checkedNoLimitSource(spec, listOf(task)).unbounded)
        // 模型编的、或只在晃儿的话里出现的不算
        assertFalse(TaskSpecWriter.checkedNoLimitSource(spec, listOf("去淘宝买书")).unbounded)
        assertFalse(TaskSpecWriter.checkedNoLimitSource(spec.copy(noLimitSource = "  "), listOf(task)).unbounded)
        assertEquals(noLimit, TaskSpec.parse(spec.toJson().toString())!!.noLimitSource)
        assertTrue(spec.render(), "no step limit" in spec.render() && "step limit: about" !in spec.render())
        assertTrue("step limit: about 40" in spec.copy(noLimitSource = "").render())
    }

    @Test fun unboundedBudgetOnlyReportsProgress() {
        val b = TierBudget(Tier.Mid, 0, writes = true, unbounded = true)
        val signals = (1..400).mapNotNull { b.check(it, it * 30_000L) }
        assertTrue(signals.isNotEmpty())
        assertTrue("$signals", signals.all { it == TierBudget.Signal.Progress })
        assertTrue("budget" !in b.line(400, 400 * 30_000L).lowercase())
        assertTrue("No step limit" in b.line(400, 400 * 30_000L))
    }

    @Test fun retierKeepsWhatWasUsed() {
        val b = TierBudget(Tier.Mid, 0, writes = true)
        assertEquals(null, b.check(20, 60_000))
        val long = b.retier(Tier.Long, writes = true, unbounded = false)
        assertEquals(120, long.steps)
        // 已用的 20 步照旧算:到 96 步(80%)才提醒,不从零重新计
        assertEquals(TierBudget.Signal.Warn, (21..120).firstNotNullOf { long.check(it, 60_000) })
        val unbounded = b.retier(Tier.Mid, writes = true, unbounded = true)
        assertTrue((21..200).mapNotNull { unbounded.check(it, 60_000) }.all { it == TierBudget.Signal.Progress })
    }

    /** 「继续」类追话:最初那句已经不在 <earlier> 里,写手从 <earlier_requests> 看到并引用,核对后算数。 */
    @Test fun continuationInheritsNoLimitFromEarlierRequests() = runTest {
        val long = "已经完成的：" + "加购了几本书，".repeat(120)
        val prior = listOf(
            Turn(task, long, "cancelled"),
            Turn("继续", long, "cancelled"),
            Turn("改好", long, "cancelled"),
            Turn("7本书全部都加购下单让我付款就行", long, "cancelled"),
        )
        val judge = FakeModel(answerReply("""{"intent":"act","goal":"接着下单","tier":"quick","no_limit_source":"$noLimit"}"""))
        val spec = TaskSpecWriter(judge).write("继续", prior, null, "now")!!
        assertTrue(spec.unbounded)
        val sent = judge.requests.single().joinToString("\n") { m -> m.parts.filterIsInstance<Part.Text>().joinToString { it.text } }
        val earlier = sent.substringAfter("<earlier>").substringBefore("</earlier>")
        assertFalse("最初那句不在 <earlier> 里", noLimit in earlier)
        assertTrue(sent, "<earlier_requests>" in sent && noLimit in sent.substringAfter("<earlier_requests>"))
        // 只在晃儿的话(结局)里的不算
        val judge2 = FakeModel(answerReply("""{"intent":"act","goal":"接着下单","no_limit_source":"加购了几本书"}"""))
        assertFalse(TaskSpecWriter(judge2).write("继续", prior, null, "now")!!.unbounded)
        assertTrue(ai.xianhuang.agent.core.prompt.Prompts.role("task_spec").contains("no_limit_source"))
    }

    @Test fun steerUpdateKeepsNoLimitUnlessItIsSaidAgain() = runTest {
        val current = TaskSpec(IntentGate.Intent.Act, "买书", noLimitSource = noLimit)
        val judge = FakeModel(answerReply("""{"intent":"act","goal":"买书，换一家店"}"""))
        assertTrue(TaskSpecWriter(judge).update(current, "换一家店", "now")!!.unbounded)
        val plain = TaskSpec(IntentGate.Intent.Act, "买书")
        val judge2 = FakeModel(answerReply("""{"intent":"act","goal":"买书","no_limit_source":"办完为止"}"""))
        assertTrue(TaskSpecWriter(judge2).update(plain, "不用问我，办完为止", "now")!!.unbounded)
        val judge3 = FakeModel(answerReply("""{"intent":"act","goal":"买书","no_limit_source":"办完为止"}"""))
        assertFalse(TaskSpecWriter(judge3).update(plain, "换一家店", "now")!!.unbounded)
    }

    /** 目标说明开局超时、5 秒后到:兜底预算换成它定的;每步过 4 分钟,跑 8 步(32 分钟)不提醒、不问、不收尾。 */
    @Test fun lateUnboundedSpecReplacesTheFallbackBudget() = runTest {
        val events = run("""{"intent":"act","goal":"买书","tier":"mid","no_limit_source":"$noLimit"}""")
        val names = events.map { it.name }
        assertEquals("mid", events.single { it.name == "budget_fallback" }.detail)
        assertEquals("mid->mid unbounded", events.single { it.name == "budget_late_spec" }.detail)
        assertTrue(names.toString(), names.contains("budget_unbounded"))
        assertTrue(names.toString(), names.none { it in BUDGET_STOPS })
    }

    /** 没说不限:迟到的目标说明照旧接手兜底预算,用完照样续一次、再问;quick 不把兜底的 mid 降下去。 */
    @Test fun lateSpecWithoutNoLimitKeepsTheOldBehaviour() = runTest {
        val events = run("""{"intent":"act","goal":"买书","tier":"quick"}""")
        val names = events.map { it.name }
        assertEquals("mid->mid", events.single { it.name == "budget_late_spec" }.detail)
        assertTrue(names.toString(), "budget_extended_write" in names && "budget_exceeded" in names)
        assertFalse(names.contains("budget_unbounded"))
    }

    @Test fun lateLongerTierRaisesTheFallback() = runTest {
        val events = run("""{"intent":"act","goal":"买书","tier":"long"}""")
        assertEquals("mid->long", events.single { it.name == "budget_late_spec" }.detail)
    }

    private suspend fun run(lateSpec: String): List<RunEvent.State> {
        val slowSpec = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                kotlinx.coroutines.delay(TaskSpecWriter.OPENING_TIMEOUT_MS + 1_000L)
                return answerReply(lateSpec)
            }
        }
        var clock = 0L
        var calls = 0
        val fake = FakeModel(*Array(8) { call(if (it % 2 == 0) "phone_list_apps" else "phone_observe") }, answerReply("下好单了，等你付款"))
        val main = object : ChatModel by fake {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                // 第一步拖到目标说明写好以后,第二步开头补上
                if (calls++ == 0) kotlinx.coroutines.delay(3_000L)
                return fake.complete(system, messages, tools).also { clock += 4 * 60_000L }
            }
        }
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "B", maxSteps = AgentLoop.UNLIMITED_STEPS, specJudge = slowSpec, clock = { clock },
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run(task)
        val states = events.filterIsInstance<RunEvent.State>()
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue(states.any { it.name == "task_spec" && it.detail == "timeout" })
        assertTrue(states.map { it.name + "=" + it.detail.take(60) }.toString(), states.any { it.name == "task_spec_late" })
        return states
    }

    private var seq = 0
    private fun call(name: String) = ModelReply(listOf(Part.ToolCall("u${++seq}", name, "{}")), ai.xianhuang.agent.core.model.StopReason.ToolUse, null)

    private companion object {
        val BUDGET_STOPS = setOf("budget_warn", "budget_extended_write", "budget_extended", "budget_exceeded", "budget_wrap_up", TierBudget.CLOSEOUT_KEY)
    }
}
