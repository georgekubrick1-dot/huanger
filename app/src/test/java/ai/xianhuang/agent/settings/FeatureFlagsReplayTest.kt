package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.replay.ReplayLocal
import ai.xianhuang.agent.core.replay.ReplaySwitches
import ai.xianhuang.agent.core.replay.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1.2 路书回放按包放行:新包直接生效,不再依赖开发者选项的全局 SpeedFlags.replay。
 * 服务端没下发过用内置表;下发了整张表覆盖内置表;总闸关全关;开发者选项可本机强制开/关。
 */
class FeatureFlagsReplayTest {
    private val douyin = "com.ss.android.ugc.aweme"
    private fun route(pkg: String) = Route("r", "t", 0, listOf(pkg), emptyMap(), emptyList(), lastUsedMs = 0)

    @Test fun freshInstallUsesBuiltinListWithoutDeveloperOption() {
        val f = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        // v6 升级后全局实验开关仍是关的
        assertFalse(f.speedFlags().replay)
        assertEquals(ReplayLocal.Auto, f.replayLocal())
        assertEquals(ReplaySwitches.BUILTIN, f.replayServer())
        val p = f.replayPolicy()
        assertTrue(p.any)
        assertTrue(p.allowsRoute(route(douyin)))
        assertTrue(p.allowsRoute(route("com.autonavi.minimap")))
        assertFalse(p.allowsRoute(route("com.sina.weibo")))
    }

    @Test fun serverListOverridesBuiltinAndIsKeptOffline() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val f = FeatureFlags(prefs)
        val c = PageRuleControls.parse("""{"replay":{"enabled":true,"apps":{"me.ele":true}}}""")!!
        f.setPageRulesServer(null, null, null, c.replay)
        val again = FeatureFlags(prefs)
        assertEquals(ReplaySwitches(true, mapOf("me.ele" to true)), again.replayServer())
        assertTrue(again.replayPolicy().allowsRoute(route("me.ele")))
        assertFalse(again.replayPolicy().allowsRoute(route(douyin)))
        // 后来的响应没带 replay(老服务端/写错):沿用上次收下的
        again.setPageRulesServer(null, "act", null, PageRuleControls.parse("""{"cards":{"mode":"act"}}""")!!.replay)
        assertEquals(ReplaySwitches(true, mapOf("me.ele" to true)), again.replayServer())
    }

    @Test fun serverMasterOffDisablesAll() {
        val f = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        f.setPageRulesServer(null, null, null, ReplaySwitches(false, mapOf(douyin to true)))
        assertFalse(f.replayPolicy().any)
        assertFalse(f.replayPolicy().allowsRoute(route(douyin)))
    }

    @Test fun developerOptionForcesOnOrOffAndStaysInSyncWithOldFlag() {
        val f = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        f.setPageRulesServer(null, null, null, ReplaySwitches(false, emptyMap()))
        f.setReplayLocal(ReplayLocal.On)
        assertTrue(f.speedFlags().replay)
        assertTrue(f.replayPolicy().allowsRoute(route("com.notes")))
        f.setReplayLocal(ReplayLocal.Off)
        assertFalse(f.speedFlags().replay)
        f.setPageRulesServer(null, null, null, ReplaySwitches.BUILTIN)
        assertFalse(f.replayPolicy().any)
        f.setReplayLocal(ReplayLocal.Auto)
        assertTrue(f.replayPolicy().allowsRoute(route(douyin)))
        f.clearReplayLocal()
        assertFalse(f.replayLocalSet())
    }

    /** 老版本里手动打开过实验开关「照上次走通的路线做」的,升级后算本机强制开(不丢用户的选择)。 */
    @Test fun oldManualReplaySwitchMeansForcedOn() {
        val f = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        f.setSpeed(f.speedFlags().copy(replay = true))
        assertEquals(ReplayLocal.On, f.replayLocal())
        assertTrue(f.replayPolicy().allowsRoute(route("com.notes")))
        assertTrue(SpeedFlags(replay = true).replay)
    }
}
