package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaStore
import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.2.1 Redmi 回归问题 7:一句话删两条日程只弹一张卡,卡上列出每一条;同意只管卡上那几条,删别的照常先问。 */
class BatchAgendaDeleteTest {
    private class Asker(var answer: AskFirstChoice) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private val now = System.currentTimeMillis()
    private val old = 3 * 3_600_000L

    private fun store(): MemoryAgendaStore = MemoryAgendaStore(listOf(
        AgendaItem("w", "c", title = "喝水", atMs = now + 3_600_000, createdAtMs = now - old),
        AgendaItem("e", "c", title = "交电费", atMs = now + 86_400_000, createdAtMs = now - old),
        AgendaItem("x", "c", title = "取快递", atMs = now + 7_200_000, createdAtMs = now - old),
    ))

    private fun executor(store: AgendaStore, asker: Asker) =
        ActionExecutor(toolDispatcher(FakeScreen(), conversationId = "c", runSpec = RunSpec(RunId("r9"), "都删掉", "c"), agendaStore = store),
            OperationGuards(), null, gate = {}, recorder = ActionRecorder(RunSink.NONE), autonomous = true,
            askFirstConfirm = asker, askFirstGrants = AskFirstGrants.NONE)

    @Test fun oneCallWithIdsAsksOnceListingEveryItem() = runTest {
        val s = store(); val asker = Asker(AskFirstChoice.Once)
        val out = executor(s, asker).run(Part.ToolCall("d", "plan_add", """{"op":"delete","ids":["w","e"]}"""), Origin.Model(1))
        assertTrue(out !is ActionOutcome.Refused)
        assertEquals(listOf("喝水", "交电费"), asker.asked.single().items)
        assertNull(s.get("w")); assertNull(s.get("e"))
    }

    /** 第一次删不掉(模型随后分开重删):用来在卡上同意了 A、B 而 A、B 还在的情形。 */
    private class FlakyStore(val inner: MemoryAgendaStore) : AgendaStore by inner {
        var failRemove = true
        override fun remove(id: String): Boolean = if (failRemove) false else inner.remove(id)
    }

    /** 一张列出喝水(w)、交电费(e)的卡上用户点了允许,但这次没删成。 */
    private suspend fun agreedToWaterAndPower(asker: Asker): Pair<ActionExecutor, FlakyStore> {
        val s = FlakyStore(store()); val ex = executor(s, asker)
        ex.run(Part.ToolCall("d0", "plan_add", """{"op":"delete","ids":["w","e"]}"""), Origin.Model(1))
        assertEquals(listOf("喝水", "交电费"), asker.asked.single().items)
        s.failRemove = false
        return ex to s
    }

    @Test fun afterAgreeingToAAndBSeparateDeletesOfAAndBAreNotAsked() = runTest {
        val asker = Asker(AskFirstChoice.Once); val (ex, s) = agreedToWaterAndPower(asker)
        val a = ex.run(Part.ToolCall("d1", "plan_add", """{"op":"delete","id":"w"}"""), Origin.Model(2))
        val b = ex.run(Part.ToolCall("d2", "plan_add", """{"op":"delete","id":"e"}"""), Origin.Model(3))
        assertTrue(a !is ActionOutcome.Refused); assertTrue(b !is ActionOutcome.Refused)
        assertEquals(1, asker.asked.size)
        assertNull(s.get("w")); assertNull(s.get("e"))
    }

    @Test fun afterAgreeingToAAndBDeletingCStillAsks() = runTest {
        val asker = Asker(AskFirstChoice.Once); val (ex, s) = agreedToWaterAndPower(asker)
        ex.run(Part.ToolCall("d3", "plan_add", """{"op":"delete","id":"x"}"""), Origin.Model(2))
        assertEquals(2, asker.asked.size)
        assertEquals(listOf("取快递"), asker.asked.last().items)
    }

    @Test fun mixingAnAgreedItemWithANewOneStillAsks() = runTest {
        val asker = Asker(AskFirstChoice.Once); val (ex, s) = agreedToWaterAndPower(asker)
        asker.answer = AskFirstChoice.Deny
        val out = ex.run(Part.ToolCall("d4", "plan_add", """{"op":"delete","ids":["w","x"]}"""), Origin.Model(2))
        assertTrue(out is ActionOutcome.Refused)
        assertEquals(2, asker.asked.size)
        assertNotNull(s.get("w")); assertNotNull(s.get("x"))
    }

    @Test fun declinedBatchDeletesNothing() = runTest {
        val s = store(); val asker = Asker(AskFirstChoice.Deny)
        val out = executor(s, asker).run(Part.ToolCall("d", "plan_add", """{"op":"delete","ids":["w","e"]}"""), Origin.Model(1))
        assertTrue(out is ActionOutcome.Refused)
        assertEquals(3, s.all().size)
    }
}
