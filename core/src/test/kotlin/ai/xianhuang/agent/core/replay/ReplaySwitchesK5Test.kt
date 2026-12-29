package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.rules.ReplayUse
import ai.xianhuang.agent.core.scope.ScopedRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 K5:全部 App 开本机回放(`replay.allApps`,只给新版本)、服务端按 App 关(`replay.paused`)、上报开关(`replay.report`),
 * 以及全开以后回放上报口径(full / partial / miss / none)的复测。
 */
class ReplaySwitchesK5Test {
    private val mt = "com.sankuai.meituan"
    private val taobao = "com.taobao.taobao"
    private val notes = "com.notes"
    private val names = mapOf(mt to "meituan", taobao to "taobao")
    private fun route(vararg pkgs: String) = Route("r", "t", 0, pkgs.toList(), emptyMap(), emptyList(), lastUsedMs = 0)

    private fun parse(replay: String) = PageRuleControls.parse("""{"version":2,"revision":1,"global":[],"apps":[],"replay":$replay}""")!!.replay!!

    @Test fun allAppsOpensEveryAppIncludingTheOnesOldVersionsKeepOff() {
        val s = parse("""{"enabled":true,"apps":{"$taobao":false,"$mt":true},"allApps":true}""")
        assertTrue(s.allApps)
        val p = ReplayPolicy(ReplayLocal.Auto, s)
        // 老版本的放行表里写着 false 的、没列出的,新版本全开时都回放
        for (pkg in listOf(taobao, mt, notes)) assertTrue(pkg, p.allowsRoute(route(pkg)))
        assertTrue(p.any)
        // 老版本读同一份只认 apps / default(这里模拟老判定:不看 allApps)
        val old = ReplaySwitches(s.enabled, s.apps, s.default, s.scoped)
        assertFalse(old.allows(taobao)); assertFalse(old.allows(notes)); assertTrue(old.allows(mt))
    }

    @Test fun pausedListTurnsOffAppsByEntryNameOrPackage() {
        val s = parse("""{"enabled":true,"apps":{},"allApps":true,"paused":["taobao","$notes", 3, " "]}""")
        assertEquals(setOf("taobao", notes), s.paused)
        val p = ReplayPolicy(ReplayLocal.Auto, s).naming { names[it] }
        assertFalse(p.allowsPackage(taobao))
        assertFalse(p.allowsPackage(notes))
        assertTrue(p.allowsPackage(mt))
        // 跨 App 的路线里有一个被关了就整条不回放
        assertFalse(p.allowsRoute(route(mt, taobao)))
        // 不知道条目名时只按包名认
        assertTrue(ReplayPolicy(ReplayLocal.Auto, s).allowsPackage(taobao))
        // 按 App 关排在细分行前面;总闸关一律不回放;本机强制开(开发者选项)照旧全开
        val scoped = s.copy(scoped = listOf(ScopedRule(taobao, null, null, "", enabled = true)))
        assertFalse(scoped.allows(taobao, appOf = { names[it] }))
        assertFalse(s.copy(enabled = false).allows(mt))
        assertTrue(ReplayPolicy(ReplayLocal.On, s).naming { names[it] }.allowsPackage(taobao))
    }

    @Test fun scopedRowThatSaysOffStillWinsOverAllApps() {
        val s = ReplaySwitches(true, emptyMap(), allApps = true, scoped = listOf(ScopedRule(mt, null, "oppo", "", enabled = false)))
        assertFalse(s.allows(mt, brand = "oppo"))
        assertTrue(s.allows(mt, brand = "vivo"))
    }

    @Test fun newKeysSurviveStorageAndOldPayloadsAreUnchanged() {
        val s = ReplaySwitches(true, mapOf(mt to true), allApps = true, paused = setOf("taobao", notes), report = true)
        assertEquals(s, ReplaySwitches.parse(s.toJson()))
        // 没下发新键:存下来的和 0.7.2.1 一字不差
        val legacy = ReplaySwitches(true, mapOf(mt to true))
        assertEquals("""{"enabled":true,"apps":{"$mt":true}}""", legacy.toJson())
        val bad = parse("""{"enabled":true,"apps":{},"allApps":"true","report":1,"paused":"taobao"}""")
        assertFalse(bad.allApps); assertFalse(bad.report); assertTrue(bad.paused.isEmpty())
        assertFalse(ReplaySwitches.BUILTIN.allApps)
    }

    /**
     * 回放上报口径复测(全开之后):找过路线、这个 App 没有能回放的路线 → miss;被按 App 关的 App 不算找过 → none;
     * 回放走完 → full,中途交还 → partial。
     */
    @Test fun replayUseUnderAllAppsKeepsItsMeaning() {
        val store = MemRoutes()
        val k = KnowledgeStore(listOf(
            KnowledgeEntry("meituan", "美团", Surface.Android, listOf(mt), emptyList(), listOf("美团"), null, "", null),
            KnowledgeEntry("taobao", "淘宝", Surface.Android, listOf(taobao), emptyList(), listOf("淘宝"), null, "", null),
        ))
        val p = ReplayPolicy(ReplayLocal.Auto, ReplaySwitches(true, emptyMap(), allApps = true, paused = setOf("taobao"))).naming { k.byPackage(it)?.name }
        val m = RouteMatcher(ai.xianhuang.agent.core.agent.FakeModel(), store, k, p::allowsRoute, p::allowsPackage)
        // 美团:全开之后落在放行范围里,找了没找到 → miss
        assertTrue(m.canLookup("在美团搜一下咖啡"))
        assertEquals(ReplayUse.MISS, ReplayUse.of(listOf(ReplayUse.looked(1))))
        // 淘宝被按 App 关:不算找过 → none
        assertFalse(m.canLookup("在淘宝搜一下咖啡"))
        assertEquals(ReplayUse.NONE, ReplayUse.of(emptyList()))
        // 回放的口径不变
        val full = listOf(ReplayUse.looked(1), RunEvent.Replay(2, "r1", 1, 2, true, ""), RunEvent.Replay(3, "r1", 2, 2, true, ""))
        assertEquals(ReplayUse.FULL, ReplayUse.of(full))
        val partial = listOf(ReplayUse.looked(1), RunEvent.Replay(2, "r1", 1, 2, true, ""), RunEvent.Replay(3, "r1", 2, 2, false, ""))
        assertEquals(ReplayUse.PARTIAL, ReplayUse.of(partial))
    }
}
