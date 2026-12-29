package ai.xianhuang.agent.core.usage

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.model.Usage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MeteredModelTest {
    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
    private val source = UsageSource("p1", "服务商甲", "m1", UsagePurpose.of(ModelRole.Light))
    private val recorded = mutableListOf<Pair<UsageSource, Usage?>>()
    private val sink = UsageSink { s, u -> recorded += s to u }

    private class Plain(val reply: () -> ModelReply) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 64000, reasoning = false)
        override val name = "plain-model"
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = reply()
    }

    private class Streaming(val reply: ModelReply) : StreamingChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = true, contextTokens = 8000, reasoning = true)
        var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply { calls++; return reply }
        override suspend fun completeStreaming(
            system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
        ): ModelReply {
            calls++
            onText("一"); onText("一二")
            return reply
        }
    }

    private fun reply(usage: Usage?) = ModelReply(listOf(Part.Text("ok")), StopReason.EndTurn, usage)

    @Test fun recordsReportedUsageAndPassesReplyThrough() = runTest {
        val r = reply(Usage(100, 20, 60))
        val m = Plain { r }.metered(source, sink)
        assertSame(r, m.complete("s", user, emptyList()))
        assertEquals(listOf(source to Usage(100, 20, 60)), recorded)
    }

    @Test fun keepsNameAndCapabilities() {
        val inner = Plain { reply(null) }
        val m = inner.metered(source, sink)
        assertEquals("plain-model", m.name)
        assertEquals(inner.capabilities, m.capabilities)
        assertFalse("不支持逐段文字的套上后也不支持", m is StreamingChatModel)
        assertTrue("没调用就不记", recorded.isEmpty())
    }

    @Test fun replyWithoutUsageCountsAsMissing() = runTest {
        Plain { reply(null) }.metered(source, sink).complete("s", user, emptyList())
        assertEquals(listOf<Pair<UsageSource, Usage?>>(source to null), recorded)
    }

    @Test fun failureIsCountedAndRethrownUnchanged() = runTest {
        val err = ModelError.RateLimited(1000)
        val m = Plain { throw err }.metered(source, sink)
        try {
            m.complete("s", user, emptyList()); fail()
        } catch (e: ModelError.RateLimited) {
            assertSame(err, e)
        }
        assertEquals(listOf<Pair<UsageSource, Usage?>>(source to null), recorded)
    }

    @Test fun cancellationIsCountedAndRethrown() = runTest {
        val m = Plain { throw CancellationException("stop") }.metered(source, sink)
        try {
            m.complete("s", user, emptyList()); fail()
        } catch (e: CancellationException) {
            assertEquals("stop", e.message)
        }
        assertEquals(listOf<Pair<UsageSource, Usage?>>(source to null), recorded)
    }

    @Test fun streamingStaysStreamingAndForwardsText() = runTest {
        val m = Streaming(reply(Usage(5, 6))).metered(source, sink)
        assertTrue(m is StreamingChatModel)
        assertTrue(m.capabilities.vision)
        val texts = mutableListOf<String>()
        val r = (m as StreamingChatModel).completeStreaming("s", user, emptyList(), texts::add)
        assertEquals(listOf("一", "一二"), texts)
        assertEquals(Usage(5, 6), r.usage)
        assertEquals(listOf(source to Usage(5, 6)), recorded)
    }

    // 本任务的 Token 上限到了:普通和逐段文字两路都在发请求之前拦下,不调用模型、不记账、运行合计也不加一笔
    @Test fun exhaustedTaskBudgetRejectsBeforeCallingOrRecording() = runTest {
        val tally = RunUsageTally(tokenBudget = 5)
        tally.add(Usage(3, 2))
        var plainCalls = 0
        val plain = Plain { plainCalls++; reply(Usage(1, 1)) }.metered(source, sink)
        val inner = Streaming(reply(Usage(1, 1)))
        val streaming = inner.metered(source, sink) as StreamingChatModel
        kotlinx.coroutines.withContext(tally) {
            try { plain.complete("s", user, emptyList()); fail() } catch (_: ModelError.TaskBudgetExceeded) {}
            try { streaming.completeStreaming("s", user, emptyList()) {}; fail() } catch (e: ModelError.TaskBudgetExceeded) {
                assertEquals(5L, e.limit); assertEquals(5L, e.used)
            }
        }
        assertEquals(0, plainCalls)
        assertEquals(0, inner.calls)
        assertTrue(recorded.isEmpty())
        assertEquals(1, tally.callCount)
        assertEquals(5L, tally.totalTokens())
    }

    // 到上限后的收尾放行:只放 CLOSEOUT_CALLS 次,之后照样拦
    @Test fun closeoutAllowanceIsBounded() = runTest {
        val tally = RunUsageTally(tokenBudget = 10)
        tally.add(Usage(8, 2))
        val m = Plain { reply(Usage(1, 1)) }.metered(source, sink)
        tally.beginCloseout()
        tally.beginCloseout()
        kotlinx.coroutines.withContext(tally) {
            repeat(RunUsageTally.CLOSEOUT_CALLS) { m.complete("s", user, emptyList()) }
            try { m.complete("s", user, emptyList()); fail() } catch (_: ModelError.TaskBudgetExceeded) {}
        }
        assertEquals(RunUsageTally.CLOSEOUT_CALLS, recorded.size)
    }

    @Test fun noBudgetNeverRejects() = runTest {
        val tally = RunUsageTally()
        tally.add(Usage(Int.MAX_VALUE, Int.MAX_VALUE))
        assertFalse(tally.overBudget())
        kotlinx.coroutines.withContext(tally) { Plain { reply(Usage(1, 1)) }.metered(source, sink).complete("s", user, emptyList()) }
        assertEquals(1, recorded.size)
    }

    // 每日上限由宿主在发请求前查:拒了就不调用模型、不记账
    @Test fun dailyBudgetGuardRunsBeforeTheModelAndLedger() = runTest {
        var calls = 0
        val seen = mutableListOf<UsageSource>()
        val m = Plain { calls++; reply(Usage(1, 1)) }.metered(source, sink) {
            seen += it
            throw ModelError.DailyBudgetExceeded(it.providerName, 10_000, 10_000)
        }
        try { m.complete("s", user, emptyList()); fail() } catch (e: ModelError.DailyBudgetExceeded) {
            assertEquals("服务商甲", e.providerName)
        }
        assertEquals(0, calls)
        assertEquals(listOf(source), seen)
        assertTrue(recorded.isEmpty())
    }

    @Test fun brokenSinkDoesNotBreakTheCall() = runTest {
        val r = reply(Usage(1, 1))
        val m = Plain { r }.metered(source, sink = { _, _ -> error("disk full") })
        assertSame(r, m.complete("s", user, emptyList()))
    }

    // 在运行的上下文里调用的,另记到这次运行名下(成功、没报用量、失败都算一次);不在上下文里的不算
    @Test fun callsInsideARunAreTalliedForThatRun() = runTest {
        val tally = RunUsageTally()
        val ok = Plain { reply(Usage(100, 20, 60)) }.metered(source, sink)
        val silent = Plain { reply(null) }.metered(source, sink)
        val failing = Plain { throw ModelError.RateLimited(1000) }.metered(source, sink)
        kotlinx.coroutines.withContext(tally) {
            ok.complete("s", user, emptyList())
            silent.complete("s", user, emptyList())
            runCatching { failing.complete("s", user, emptyList()) }
        }
        ok.complete("s", user, emptyList())
        val e = tally.event(7)
        assertEquals(3, e.calls)
        assertEquals(2, e.unreported)
        assertEquals(100L, e.inputTokens)
        assertEquals(20L, e.outputTokens)
        assertEquals(60L, e.cachedTokens)
        // 总账照记每一次
        assertEquals(4, recorded.size)
    }
}
