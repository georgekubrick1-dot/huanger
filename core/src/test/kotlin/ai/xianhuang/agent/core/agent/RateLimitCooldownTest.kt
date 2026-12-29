package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.RateLimitKey
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.net.RateLimitGovernor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.testing.assertAnswered
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** 带限流冷却归属的假模型(真适配器按服务地址 + 模型名给)。 */
private class Keyed(override val rateLimitKey: RateLimitKey, private val inner: FakeModel) : ChatModel by inner {
    override val name: String get() = rateLimitKey.model
    val requests get() = inner.requests
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = inner.complete(system, messages, tools)
}

/** 429 共享冷却窗口接进主循环(移植上游 Mika 371c4bcab):按端点 + 模型分开,一个模型的限流不拖慢另一个。 */
class RateLimitCooldownTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    // 进程共用一份冷却:每个用例自己的地址,互不影响
    private val endpoint = "https://rl-${UUID.randomUUID()}.example.com/v1"
    private fun key(model: String) = RateLimitKey(endpoint, model)
    private val fixed = RetryPolicy(jitter = { 1.0 })
    private var seq = 0
    private fun observe() = ModelReply(listOf(Part.ToolCall("c${++seq}", "phone_observe", "{}")), StopReason.ToolUse, null)
    private fun loop(model: ChatModel) = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = sink, retry = fixed)
    private fun states(name: String) = events.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }

    // 原来逐请求最多重试 3 次;现在连着 429 按冷却窗口等下去(1s、2s、4s、8s),只受任务的重试等待上限管
    @Test fun repeated429WaitsOutTheWindowInsteadOfGivingUpAfterThree() = runTest {
        val m = Keyed(key("big"), FakeModel(*Array(4) { ModelError.RateLimited(null) }, answerReply("完成")))
        assertAnswered("完成", loop(m).run("t"))
        assertEquals(5, m.requests.size)
        // 冷却截止按真实时钟记、等待走虚拟时间:两次读钟之间真实时间可能走了几毫秒,只允许少等这一点
        assertWaited(15_000L)
        assertEquals(4, states("model_retry").size)
    }

    @Test fun retryAfterIsFollowed() = runTest {
        val m = Keyed(key("big"), FakeModel(ModelError.RateLimited(5_000), answerReply("完成")))
        assertAnswered("完成", loop(m).run("t"))
        assertWaited(5_000L)
    }

    private fun kotlinx.coroutines.test.TestScope.assertWaited(expected: Long) =
        assertTrue("waited $currentTime, expected ≈$expected", currentTime in (expected - 50)..expected)

    // 任务的重试等待上限(默认 5 分钟)仍是安全网:限流一直不好就照实交出
    @Test fun taskWaitBudgetStillStopsEndlessRateLimits() = runTest {
        val m = Keyed(key("big"), FakeModel(ModelError.RateLimited(30_000), repeatLast = true))
        val r = loop(m).run("t")
        assertTrue("$r", r is TaskState.Failed && r.kind == FailKind.Model)
        assertEquals(11, m.requests.size)
    }

    // 别的任务(或并行比价的别的屏)刚撞了 429:同一端点 + 模型的新请求先等窗口
    @Test fun anotherRunsCooldownIsShared() = runTest {
        RateLimitGovernor.shared.reportRateLimited(key("big"), 5_000)
        val m = Keyed(key("big"), FakeModel(answerReply("完成")))
        assertAnswered("完成", loop(m).run("t"))
        assertTrue("$currentTime", currentTime in 4_000L..5_000L)
        assertEquals(1, states("rate_limit_cooldown").size)
    }

    // 同一服务商下的另一个模型(轻量模型、看图模型)不被连坐
    @Test fun anotherModelOnTheSameEndpointIsNotSlowed() = runTest {
        RateLimitGovernor.shared.reportRateLimited(key("big"), 30_000)
        val m = Keyed(key("small"), FakeModel(answerReply("完成")))
        assertAnswered("完成", loop(m).run("t"))
        assertEquals(0L, currentTime)
        assertTrue(states("rate_limit_cooldown").isEmpty())
    }

    // 闲晃网关按账户限流(带网关原话的 429):整个网关地址一起冷却,换个角色的模型发也要等
    @Test fun gatewayAccountLimitCoolsEveryRole() = runTest {
        val first = Keyed(key("main"), FakeModel(ModelError.RateLimited(3_000, "操作太快了，请稍等一下"), answerReply("完成")))
        assertAnswered("完成", loop(first).run("t"))
        // 成功一次就整体恢复:先记一次账户级冷却,再看别的角色要等
        RateLimitGovernor.shared.reportRateLimited(key("main"), 3_000, accountWide = true)
        val before = currentTime
        val vision = Keyed(key("vision"), FakeModel(answerReply("看完了")))
        assertAnswered("看完了", loop(vision).run("t"))
        assertTrue("${currentTime - before}", currentTime - before in 2_000L..3_000L)
    }

    // 大小模型分工:轻量模型撞 429 不重试,这一步改问主模型;它冷却期间的步直接问主模型,主模型不陪着等
    @Test fun coolingLightModelHandsStepsToMainWithoutWaiting() = runTest {
        // 第 1、2 步主模型;第 3 步轻量撞 429 改问主模型,之后照分工规矩主模型再做 2 步;第 6、7 步轮到轻量时它还在冷却,直接问主模型
        val main = Keyed(key("big"), FakeModel(*Array(7) { observe() }, answerReply("完成")))
        val light = Keyed(key("small"), FakeModel(ModelError.RateLimited(30_000), observe(), answerReply("x")))
        val r = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink, retry = fixed,
            flags = SpeedFlags(lightSteps = true), router = ModelRouter(main, light)).run("t")
        assertAnswered("完成", r)
        assertEquals(1, light.requests.size)
        assertEquals(8, main.requests.size)
        assertEquals(0L, currentTime)
        assertTrue(states("light_to_main").any { it.startsWith("light_cooling") })
    }
    // 上游 #752:有可改问的模型(轻量撞 429 时的主模型)就立刻改问,不按 Retry-After 等,也不占本任务的重试等待额度
    @Test fun light429HandsTheStepToMainImmediatelyWithoutUsingTheWaitBudget() = runTest {
        val main = Keyed(key("big"), FakeModel(observe(), observe(), answerReply("完成")))
        val light = Keyed(key("small"), FakeModel(ModelError.RateLimited(300_000), repeatLast = true))
        val r = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink, retry = fixed,
            flags = SpeedFlags(lightSteps = true), router = ModelRouter(main, light)).run("t")
        assertAnswered("完成", r)
        assertEquals(1, light.requests.size)
        assertEquals(0L, currentTime)
        assertTrue(states("model_retry").isEmpty())
        // 轻量那家的冷却照记(上限 30 秒),主模型不受连累
        assertTrue(RateLimitGovernor.shared.remainingMs(key("small")) in 1..RateLimitGovernor.RETRY_AFTER_CAP_MS)
        assertEquals(0L, RateLimitGovernor.shared.remainingMs(key("big")))
    }

    // 上游 #752:Retry-After: 0 也至少冷却 1 秒,不无间隔地连打
    @Test fun zeroRetryAfterStillCoolsForOneSecond() = runTest {
        val m = Keyed(key("big"), FakeModel(ModelError.RateLimited(0), ModelError.RateLimited(0), answerReply("完成")))
        assertAnswered("完成", loop(m).run("t"))
        assertWaited(2_000L)
    }
}
