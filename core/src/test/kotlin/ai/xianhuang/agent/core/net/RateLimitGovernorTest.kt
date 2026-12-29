package ai.xianhuang.agent.core.net

import ai.xianhuang.agent.core.model.RateLimitKey
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 移植上游 Mika 371c4bcab 的 RateLimitGovernorTest,另加按端点 + 模型分开冷却的用例。 */
class RateLimitGovernorTest {
    private var clock = 0L
    private val g = RateLimitGovernor { clock }
    private val m = RateLimitKey("https://api.example.com/v1", "big")

    @Test fun retryAfterIsUsedAndCapped() {
        assertEquals(5_000L, g.reportRateLimited(m, 5_000L))
        assertEquals(30_000L, g.reportRateLimited(m, 90_000L))
    }

    @Test fun backoffIncrementsWithoutRetryAfter() {
        assertEquals(1_000L, g.reportRateLimited(m, null))
        assertEquals(2_000L, g.reportRateLimited(m, null))
        assertEquals(4_000L, g.reportRateLimited(m, null))
    }

    @Test fun retryAfterResetsBackoffChain() {
        g.reportRateLimited(m, null)
        g.reportRateLimited(m, null)
        g.reportRateLimited(m, 5_000L)
        assertEquals(1_000L, g.reportRateLimited(m, null))
    }

    @Test fun successResetsConsecutive429() {
        g.reportRateLimited(m, null)
        g.reportRateLimited(m, null)
        g.reportSuccess(m)
        assertEquals(0L, g.remainingMs(m))
        assertEquals(1_000L, g.reportRateLimited(m, null))
    }

    @Test fun backoffCappedAtMax() {
        repeat(20) { g.reportRateLimited(m, null) }
        assertEquals(RateLimitGovernor.MAX_BACKOFF_MS, g.reportRateLimited(m, null))
    }

    @Test fun awaitClearWaitsOnlyWhileCooling() = runTest {
        g.reportRateLimited(m, 5_000L)
        val start = currentTime
        assertEquals(5_000L, g.awaitClear(m))
        assertEquals(5_000L, currentTime - start)
        // 窗口到点自然失效:钟走过去以后不再等
        clock += 5_000
        assertEquals(0L, g.awaitClear(m))
        assertEquals(5_000L, currentTime - start)
    }

    @Test fun windowExpiresWithTime() {
        g.reportRateLimited(m, 5_000L)
        clock += 3_000
        assertEquals(2_000L, g.remainingMs(m))
        clock += 2_000
        assertEquals(0L, g.remainingMs(m))
    }

    @Test fun laterShorterLimitDoesNotShortenTheWindow() {
        g.reportRateLimited(m, 20_000L)
        g.reportRateLimited(m, 1_000L)
        assertEquals(20_000L, g.remainingMs(m))
    }

    // 大小模型分工、看图模型:同一服务地址下的别的模型不被连坐
    @Test fun otherModelsOnTheSameEndpointAreIndependent() {
        val small = m.copy(model = "small")
        g.reportRateLimited(m, 30_000L)
        assertEquals(0L, g.remainingMs(small))
        assertEquals(1_000L, g.reportRateLimited(small, null))
        assertEquals(0L, g.remainingMs(RateLimitKey("https://other.example.com", "big")))
    }

    // 闲晃网关按账户限流(每分钟次数、并发):冷却整个网关地址,所有角色一起等;一个模型成功就整体恢复
    @Test fun accountWideLimitCoolsEveryModelOnTheEndpoint() {
        val gateway = RateLimitKey("https://gw.example.com/v1", "main")
        val vision = gateway.copy(model = "vision")
        g.reportRateLimited(gateway, 10_000L, accountWide = true)
        assertEquals(10_000L, g.remainingMs(vision))
        assertEquals(0L, g.remainingMs(m))
        g.reportSuccess(vision)
        assertEquals(0L, g.remainingMs(gateway))
    }

    @Test fun backoffSequence() {
        assertTrue((1..10).map(RateLimitGovernor::backoff) == listOf(1_000L, 2_000, 4_000, 8_000, 16_000, 32_000, 60_000, 60_000, 60_000, 60_000))
    }
}
