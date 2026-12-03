package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches
import ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1.2 起「副屏加速」客户端没有开关,默认开;按 App 开关来自服务端 `accel`(运营后台「副屏加速」页)。
 * 旧版本存的用户开关值(`page_rules`)和 `defaults.pageRules` 不再起作用;只有评测覆盖能临时关总闸。
 */
class FeatureFlagsPageRulesTest {
    @Test fun onByDefaultOnFreshInstall() {
        assertTrue(FeatureFlags.PAGE_RULES_DEFAULT)
        val bundled = ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet.bundled()
        assertTrue("内置规则要能读出来", bundled.revision > 0)
        val f = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        assertTrue(f.pageRules())
        assertFalse(f.pageRulesUserSet())
        // 从没拉到过服务端:每个 App 都开
        assertEquals(AccelSwitches.ALL_ON, f.pageAccel())
        assertTrue(f.accelOn("com.autonavi.minimap"))
        assertNull(f.pageCardsServerMode())
        assertEquals(bundled.cardsMode, f.pageCardsMode(null, bundled.cardsMode))
    }

    /** 老版本里用户手动关过「副屏加速」(page_rules=false),升级后不再读:默认开。 */
    @Test fun ignoresOldUserSwitchAndOldServerDefault() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putBoolean(FeatureFlags.PAGE_RULES, false).commit()
        val f = FeatureFlags(prefs)
        assertTrue(f.pageRules())
        assertFalse(f.pageRulesUserSet())
        // 正式服给老 App 的 defaults.pageRules 也不看
        f.setPageRulesServer(defaultOn = false, cardsMode = "act")
        assertTrue(f.pageRules())
        assertEquals(CardsMode.Act, f.pageCardsMode(null, CardsMode.Off))
    }

    @Test fun perAppSwitchFromServerIsCachedAndUsedOffline() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val f = FeatureFlags(prefs)
        val c = PageRuleControls.parse(
            """{"version":2,"revision":18,"defaults":{"pageRules":true},"cards":{"mode":"act"},
               "accel":{"default":true,"apps":{"com.autonavi.minimap":false,"com.sdu.didi.psnger":true}},"apps":[]}""",
        )!!
        f.setPageRulesServer(c.defaultOn, c.cardsMode?.wire, c.accel)
        assertFalse(f.accelOn("com.autonavi.minimap"))
        assertTrue(f.accelOn("com.sdu.didi.psnger"))
        assertTrue("没列出的跟 default", f.accelOn("com.example.other"))
        // 进程重启 + 断网:用本机存的上一次
        val again = FeatureFlags(prefs)
        assertFalse(again.accelOn("com.autonavi.minimap"))
        // 断网或老服务端的响应里没有 accel:沿用上次收下的
        again.setPageRulesServer(null, null, PageRuleControls.parse("""{"version":1,"revision":3,"apps":[]}""")!!.accel)
        assertFalse(again.accelOn("com.autonavi.minimap"))
        // 服务端把 default 改成关
        again.setPageRulesServer(null, null, AccelSwitches(false, mapOf("com.sdu.didi.psnger" to true)))
        assertFalse(again.accelOn("com.example.other"))
        assertTrue(again.accelOn("com.sdu.didi.psnger"))
        assertFalse(again.accelOn("com.autonavi.minimap"))
    }

    /** 评测切 A 档(总闸关)时不分 App 一律关、档位 off;撤掉覆盖回到按 App 开关。 */
    @Test fun evalOverride() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val f = FeatureFlags(prefs)
        f.setPageRulesServer(null, "act", AccelSwitches(true, mapOf("com.autonavi.minimap" to false)))
        f.setPageRules(false)
        assertTrue(f.pageRulesUserSet())
        assertFalse(f.pageRules())
        assertFalse(f.accelOn("com.sdu.didi.psnger"))
        assertEquals(CardsMode.Off, f.pageCardsMode(CardsMode.Act, CardsMode.Act))
        // B 档:总闸开,评测时不看按 App 开关(高德也要能测)
        f.setPageRules(true)
        assertTrue(f.accelOn("com.autonavi.minimap"))
        f.clearPageRulesUser()
        assertFalse(f.pageRulesUserSet())
        assertTrue(f.pageRules())
        assertFalse(f.accelOn("com.autonavi.minimap"))
    }

    @Test fun controlsParsedFromResponse() {
        val c = PageRuleControls.parse("""{"version":1,"revision":3,"defaults":{"pageRules":true},"cards":{"mode":"act"},"apps":[]}""")!!
        assertEquals(true, c.defaultOn)
        assertEquals(CardsMode.Act, c.cardsMode)
        assertNull(c.accel)
        val none = PageRuleControls.parse("""{"version":1,"revision":3,"apps":[]}""")!!
        assertNull(none.defaultOn)
        assertNull(none.cardsMode)
        // 写错的不当真
        val bad = PageRuleControls.parse("""{"defaults":{"pageRules":"yes"},"cards":{"mode":"fast"},"accel":{"default":"yes","apps":{}}}""")!!
        assertNull(bad.defaultOn)
        assertNull(bad.cardsMode)
        assertNull(bad.accel)
        // apps 里写错的那一项丢掉,其余照用
        val part = PageRuleControls.parse("""{"accel":{"default":true,"apps":{"a.b":false,"c.d":"off","e.f":true}}}""")!!
        assertEquals(AccelSwitches(true, mapOf("a.b" to false, "e.f" to true)), part.accel)
        assertNull(PageRuleControls.parse("not json"))
    }

    @Test fun accelSwitchesRoundTrip() {
        val a = AccelSwitches(false, mapOf("z.z" to true, "a.a" to false))
        assertEquals(a, AccelSwitches.parse(a.toJson()))
        assertNull(AccelSwitches.parse("""{"apps":{}}"""))
        assertNull(AccelSwitches.parse(null))
    }

    @Test fun cardsModeMasterSwitch() {
        assertEquals(CardsMode.Off, CardsMode.effective(false, CardsMode.Act, CardsMode.Act))
        assertEquals(CardsMode.Act, CardsMode.effective(true, CardsMode.Act, CardsMode.Shadow))
        assertEquals(CardsMode.Shadow, CardsMode.effective(true, null, CardsMode.Shadow))
    }
}
