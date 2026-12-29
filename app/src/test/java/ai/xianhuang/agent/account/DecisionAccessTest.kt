package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.DecisionStatus
import ai.xianhuang.agent.core.rules.LoopRuleRegistry
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionAccessTest {
    @Test fun onlyOfficialModelsWithBackendEnabled() {
        val on = DecisionStatus(true, "m")
        assertEquals(DecisionMode.Shadow, DecisionAccess.mode(DecisionMode.Shadow, signedIn = true, ownModels = false, status = on))
        assertEquals(DecisionMode.On, DecisionAccess.mode(DecisionMode.On, true, false, on))
        // 没取到过状态:按可能开着,第一次请求遇到 decision_disabled 再停
        assertEquals(DecisionMode.On, DecisionAccess.mode(DecisionMode.On, true, false, null))
        assertEquals(DecisionMode.Off, DecisionAccess.mode(DecisionMode.On, true, ownModels = true, status = on))
        assertEquals(DecisionMode.Off, DecisionAccess.mode(DecisionMode.On, signedIn = false, ownModels = false, status = on))
        assertEquals(DecisionMode.Off, DecisionAccess.mode(DecisionMode.On, true, false, DecisionStatus(false)))
        assertEquals(DecisionMode.Off, DecisionAccess.mode(DecisionMode.Off, true, false, on))
    }

    @Test fun policyCarriesServerRolesUnderTheChosenCap() {
        val status = DecisionStatus(true, "m", mode = DecisionMode.Shadow, roles = mapOf("message_route" to DecisionMode.On))
        val p = DecisionAccess.policy(DecisionMode.Shadow, status)
        assertEquals(DecisionMode.Shadow, p.modeFor("message_route"))
        assertEquals(DecisionMode.Shadow, p.modeFor("topic_shift"))
        assertEquals(DecisionMode.On, DecisionAccess.policy(DecisionMode.On, status).modeFor("message_route"))
        // 老后端:全部用整体档
        assertEquals(DecisionMode.On, DecisionAccess.policy(DecisionMode.On, DecisionStatus(true, "m")).modeFor("anything"))
    }

    /** 跟着后端时只认这个版本、这个账号自己取到的状态:升级前的、别的账号的缓存都当没取到(于是每个场景都是关)。 */
    @Test fun backendLedOnlyTrustsAStatusFetchedByThisVersionAndAccount() {
        val cached = DecisionStatus(true, "m", mode = DecisionMode.Off, roles = DecisionPolicy.KNOWN_ROLES.associateWith { DecisionMode.On })
        val here = DecisionAccess.stamp(149, "acc-1")
        assertEquals(cached, DecisionAccess.fetchedHere(cached, here, 149, "acc-1"))
        val stale = mapOf(
            "0.7.3.5 之前存下的,没有出处" to DecisionAccess.fetchedHere(cached, null, 149, "acc-1"),
            "旧版本取的" to DecisionAccess.fetchedHere(cached, DecisionAccess.stamp(147, "acc-1"), 149, "acc-1"),
            "别的账号取的" to DecisionAccess.fetchedHere(cached, DecisionAccess.stamp(149, "acc-2"), 149, "acc-1"),
            "没登录" to DecisionAccess.fetchedHere(cached, here, 149, null),
            "没存过状态" to DecisionAccess.fetchedHere(null, here, 149, "acc-1"),
        )
        val prod = DecisionCap(DecisionMode.On, followsBackend = true)
        for ((case, status) in stale) {
            assertNull(case, status)
            assertEquals(case, DecisionPolicy.OFF, DecisionAccess.policyFor(prod, signedIn = true, ownModels = false, status = status))
        }
        // 认的那份照后端的档走
        assertEquals(DecisionMode.On, DecisionAccess.policyFor(prod, true, false, DecisionAccess.fetchedHere(cached, here, 149, "acc-1")).modeFor("topic_shift"))
    }

    /** APP-3:没取到过、满 30 分钟、时钟往回拨时该重取;离上次去取不到 1 分钟时先不取。 */
    @Test fun statusIsStaleAfterThirtyMinutesButRetriesAreSpaced() {
        val min = 60_000L
        val t = 1_000_000_000L
        assertTrue("没取到过", DecisionAccess.statusStale(null, null, t))
        assertFalse("刚取到", DecisionAccess.statusStale(t, t, t + 1))
        assertFalse("29 分钟", DecisionAccess.statusStale(t, t, t + 29 * min))
        assertTrue("30 分钟", DecisionAccess.statusStale(t, t, t + 30 * min))
        assertTrue("时钟往回拨", DecisionAccess.statusStale(t, null, t - 5 * min))
        // 上次去取(失败)不到 1 分钟:先不取;满 1 分钟再试
        assertFalse(DecisionAccess.statusStale(t, t + 30 * min, t + 30 * min + 59_000L))
        assertTrue(DecisionAccess.statusStale(t, t + 30 * min, t + 31 * min))
        assertFalse(DecisionAccess.statusStale(null, t, t + 10_000L))
    }

    /** APP-3:到期才去取;取失败留着旧的档(fetch 不动存着的值)、隔 1 分钟再试;取到后 30 分钟内不再取。 */
    @Test fun refreshKeepsTheOldStatusOnFailureAndRetriesLater() = runBlocking {
        var now = 0L
        var fetchedAt: Long? = null
        var stored = "old"
        var calls = 0
        var fail = true
        val r = DecisionStatusRefresh({ now }, { fetchedAt }) {
            calls++
            if (fail) throw java.io.IOException("offline")
            stored = "new"; fetchedAt = now
        }
        now = 10_000L
        assertTrue(runCatching { r.refreshIfStale() }.isFailure)
        assertEquals("失败留旧值", "old", stored)
        assertEquals(1, calls)
        now += 30_000L
        assertFalse("不到 1 分钟不重试", r.refreshIfStale())
        assertEquals(1, calls)
        now += 31_000L
        fail = false
        assertTrue(r.refreshIfStale())
        assertEquals("new", stored)
        now += 29 * 60_000L
        assertFalse("30 分钟内不再取", r.refreshIfStale())
        now += 60_000L
        assertTrue(r.refreshIfStale())
        assertEquals(3, calls)
        // 登录、换账号后不必等那 1 分钟
        fetchedAt = null
        r.reset()
        assertTrue(r.refreshIfStale())
        assertEquals(4, calls)
    }

    /** APP-3:同一时间只发一个请求。 */
    @Test fun refreshDoesNotOverlap() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        val r = DecisionStatusRefresh({ 0L }, { null }) { calls++; gate.await() }
        val first = launch { r.refreshIfStale() }
        kotlinx.coroutines.yield()
        r.reset()
        assertFalse(r.refreshIfStale())
        gate.complete(Unit)
        first.join()
        assertEquals(1, calls)
    }

    // ---- 测试包按账号降档(0.7.3.6):正式包不认、只认试用规则、安全边界键永远 on ----

    private val tiered = ai.xianhuang.agent.core.decision.HttpDecisionModel.parseStatus(
        """{"enabled":false,"model":"m","loopTiers":{"tool.timer_result":"shadow","ride.order_settle":"shadow","compress.outcome":"off","purchase.ban":"off",""" +
            """"irrev.swipe_delete":"shadow","loop.abandon_words":"off","prompt.tool_instructions":"off","ride.settle_words":"full"}}""")!!

    @Test fun loopTiersParseAndDropUnknownTiers() {
        val t = tiered.loopTiers!!
        assertEquals(Tier.Shadow, t["ride.order_settle"])
        assertEquals(Tier.Off, t["purchase.ban"])
        assertFalse("认不出的档丢掉,不当关", "ride.settle_words" in t)
        assertNull(ai.xianhuang.agent.core.decision.HttpDecisionModel.parseStatus("""{"enabled":true,"model":"m"}""")!!.loopTiers)
    }

    @Test fun prodBuildIgnoresAccountLoopTiers() {
        // 单测跑的包不是评估包:正式包(发版脚本不带 -PevalBuild)、Dev 包编出来都是 false
        assertFalse(ai.xianhuang.agent.BuildConfig.EVAL_BUILD)
        assertEquals(emptyMap<String, Tier>(), DecisionAccess.accountLoopTiers(evalBuild = false, status = tiered))
        try {
            Rules.overrides = { DecisionAccess.loopOverrides(emptyMap(), DecisionAccess.accountLoopTiers(false, tiered)) }
            assertEquals(Tier.On, Rules.tier("ride.order_settle"))
            assertEquals(Tier.On, Rules.tier("compress.outcome"))
        } finally { Rules.overrides = { emptyMap() } }
    }

    @Test fun evalBuildTakesOnlyTrialRulesFromTheAccount() {
        // ride.order_settle 已转正(非 trial),不再接受账号降档;仍标 trial 的 tool.timer_result / compress.outcome 照旧认
        assertEquals(mapOf("tool.timer_result" to Tier.Shadow, "compress.outcome" to Tier.Off), DecisionAccess.accountLoopTiers(true, tiered))
        assertEquals(emptyMap<String, Tier>(), DecisionAccess.accountLoopTiers(true, null))
        // 账号的覆盖叠在全局之上,同键以账号的为准
        val merged = DecisionAccess.loopOverrides(mapOf("tool.timer_result" to Tier.On, "loop.abandon_words" to Tier.Shadow),
            DecisionAccess.accountLoopTiers(true, tiered))
        assertEquals(Tier.Shadow, merged["tool.timer_result"])
        assertEquals(Tier.Shadow, merged["loop.abandon_words"])
        assertEquals(Tier.Off, merged["compress.outcome"])
    }

    @Test fun safetyRulesStayOnWhateverTheAccountOrGlobalSays() {
        assertTrue(LoopRuleRegistry.safetyKeys.none { it in LoopRuleRegistry.trialKeys })
        try {
            // 全局覆盖、账号覆盖都写成 off:Rules.tier 对安全边界键仍是 on(两道保险:App 只认试用键、Rules.tier 不看覆盖)
            val down = LoopRuleRegistry.safetyKeys.associateWith { Tier.Off }
            Rules.overrides = { DecisionAccess.loopOverrides(down, down + DecisionAccess.accountLoopTiers(true, tiered)) }
            for (k in LoopRuleRegistry.safetyKeys) assertEquals(k, Tier.On, Rules.tier(k))
            assertEquals(Tier.Off, Rules.tier("compress.outcome"))
        } finally { Rules.overrides = { emptyMap() } }
    }
}
