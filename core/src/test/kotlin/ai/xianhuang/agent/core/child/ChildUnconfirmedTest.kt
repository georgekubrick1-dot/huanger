package ai.xianhuang.agent.core.child

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.EffectGate
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import ai.xianhuang.agent.core.general.SpawnAgent
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L-2(0.7.2.12):通用子任务交回父任务时带上账本里没确认的写操作笔数;父任务账本记一笔「已派发、无法读回」,
 * 父任务交回答时(e.reconcile=on)按「未确认」处理。全部读回(未确认 0)的不进父账本。比价子任务不走 spawn_agent,行为不变。
 */
class ChildUnconfirmedTest {
    private val parentSpec = RunSpec(RunId("parent"), "goal", "thread")

    private fun spawn(unconfirmed: Int, args: String = """{"goal":"在网页上替我报名"}""") = runBlocking {
        val host = ChildRunHost { spec, _ -> ChildResult(spec.id, ChildPhase.Completed, "报好了", unconfirmed = unconfirmed) }
        val tools = toolDispatcher(FakeScreen(), runSpec = parentSpec, childHost = host)
        tools to tools.execute(Part.ToolCall("s", "spawn_agent", args), ActionPass())
    }

    // 原句:子任务「在网页上替我报名」做了一次写操作没读回(未确认 1)→ 父任务交回答时标成未确认
    @Test fun childWriteNotReadBackIsUnconfirmedForParent() {
        val (tools, r) = spawn(1)
        assertEquals(1, r.content[SpawnAgent.UNCONFIRMED]!!.jsonPrimitive.content.toInt())
        val e = tools.ctx.effects.all.single()
        assertEquals("spawn_agent", e.tool)
        val a = EffectGate(tools.ctx.effects) { Tier.On }.afterAnswer("子任务已经报好名了。", child = false)
        assertEquals(1, a.unconfirmed.size)
        assertEquals(EffectStatus.Unconfirmed, e.status)
    }

    // 反例:子任务写操作都读回了(未确认 0)→ 不带字段、父账本不进账、交回答不标未确认
    @Test fun childWriteReadBackIsConfirmed() {
        val (tools, r) = spawn(0)
        assertNull(r.content[SpawnAgent.UNCONFIRMED])
        assertTrue(tools.ctx.effects.isEmpty)
        val a = EffectGate(tools.ctx.effects) { Tier.On }.afterAnswer("报好了。", child = false)
        assertTrue(a.unconfirmed.isEmpty())
    }

    // 并排派几个:各自的未确认笔数加起来,父账本记一笔
    @Test fun parallelChildrenSumUnconfirmed() {
        val (tools, r) = spawn(2, """{"tasks":["报名 A","报名 B"]}""")
        assertTrue(r.content.toString(), r.content["results"].toString().contains("\"unconfirmed\":2"))
        assertEquals(1, tools.ctx.effects.all.size)
    }

    // 影子档(默认):父账本照记,交回答不改(不标未确认),与主任务同一个 e.reconcile 键
    @Test fun shadowDoesNotChangeAnswer() {
        val (tools, _) = spawn(1)
        val a = EffectGate(tools.ctx.effects) { Tier.Shadow }.afterAnswer("报好了。", child = false)
        assertTrue(a.unconfirmed.isEmpty())
        assertEquals("报好了。", a.answer)
    }

    // ChildAgentRunner 从子任务自己的账本取数:只回答、没有写操作的子任务交回 0
    @Test fun runnerCarriesChildLedgerCount() = runBlocking {
        val store = MemoryChildRunStore()
        val runner = ChildAgentRunner({ spec ->
            AgentLoop(FakeModel(answerReply("查到了")), toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec), "BASE", confirmations = null)
        }, store)
        val child = RunSpec(RunId("c"), "查一条事实", "thread",
            provenance = ai.xianhuang.agent.core.run.RunProvenance(ai.xianhuang.agent.core.run.RunOrigin.Child, ai.xianhuang.agent.core.run.Attendance.Unattended),
            parent = RunId("p"))
        val res = runner.spawn(child, null)
        assertEquals(ChildPhase.Completed, res.phase)
        assertEquals(0, res.unconfirmed)
    }
}
