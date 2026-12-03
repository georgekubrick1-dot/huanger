package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.access.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppAccessStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private fun file() = java.io.File(temp.root, "access.json")

    @Test fun newAppsAndClassificationNeverChangePermission() {
        val store = AppAccessStore(file())
        assertNull(store.current().denial("new.bank"))
        store.classify(mapOf("new.bank" to AppClassification(AppCategory.Finance)))
        assertNull(store.current().denial("new.bank"))
        store.setBlocked("new.bank", true)
        store.classify(mapOf("new.bank" to AppClassification(AppCategory.Other)))
        assertEquals("app_blocked", store.current().denial("new.bank")?.code)
        assertEquals(store.current().blocked, AppAccessStore(file()).current().blocked)
    }

    @Test fun sharingDoesNotUnblockAndReblockingClearsGrant() {
        val store = AppAccessStore(file())
        store.setBlocked("app", true)
        store.setShareAllowed("app", true)
        assertTrue(store.current().canShare("app"))
        assertNotNull(store.current().denial("app"))
        assertTrue(AppAccessStore(file()).current().canShare("app"))
        store.setShareAllowed("app", false)
        assertFalse(store.current().canShare("app"))
        store.setBlocked("app", false)
        assertNull(store.current().denial("app"))
        store.setBlocked("app", true)
        assertFalse(store.current().canShare("app"))
    }

    @Test fun manualClassificationSurvivesAutomaticUpdates() {
        val store = AppAccessStore(file())
        store.classify(mapOf("app" to AppClassification(AppCategory.Game, manual = true)))
        store.classify(mapOf("app" to AppClassification(AppCategory.Finance)))
        assertEquals(AppCategory.Game, store.current().classifications["app"]?.category)
    }

    @Test fun presetsDoNotApplyToFuturePackages() {
        val store = AppAccessStore(file())
        store.blockPackages(setOf("old.bank"))
        assertNull(store.current().denial("new.bank"))
        store.allowAll()
        assertTrue(store.current().blocked.isEmpty())
    }

    @Test fun corruptFileDoesNotAllowEveryApp() {
        file().writeText("{bad")
        val store = AppAccessStore(file())
        assertEquals("app_access_unavailable", store.current().denial("app")?.code)
        store.reset()
        assertNull(store.current().denial("app"))
    }

    @Test fun livePolicyReferenceSeesChangesAndUnknownTargetIsSeparate() {
        val store = AppAccessStore(file())
        val policy: AppAccessPolicy = store
        assertNull(policy.current().denial("app"))
        store.setBlocked("app", true)
        assertEquals("app_blocked", policy.current().denial("app")?.code)
        assertEquals("app_access_unverified", policy.current().denial(null)?.code)
        assertEquals(setOf("app"), policy.current().blocked)
    }

    /** 禁用 App 卡片上选「开启权限」:在应用访问里放行它,单独的屏幕分享许可一并清掉,存下来。 */
    @Test fun blockedAppCardAllowUnblocksAndPersists() {
        val store = AppAccessStore(file())
        store.setBlocked("bank", true)
        store.setShareAllowed("bank", true)
        store.setBlocked("other", true)
        BlockedAppCard(store) { it }.unblock("bank")
        assertNull(store.current().denial("bank"))
        assertFalse("bank" in store.current().shareAllowed)
        assertEquals("app_blocked", store.current().denial("other")?.code)
        assertNull(AppAccessStore(file()).current().denial("bank"))
    }

    // 0.7.1 三档:默认照常;设档写盘、旧版只认的禁用名单保持一致;按建议只收紧不放宽
    @Test fun tiersPersistAndStayConsistentWithBlockedList() {
        val store = AppAccessStore(file())
        assertEquals(AppTier.Normal, store.current().tier("com.tencent.mm"))
        store.setTier("com.tencent.mm", AppTier.StepConfirm)
        assertEquals(AppTier.StepConfirm, AppAccessStore(file()).current().tier("com.tencent.mm"))
        assertNull(store.current().denial("com.tencent.mm"))
        store.setTier("com.tencent.mm", AppTier.Off)
        assertEquals("app_blocked", store.current().denial("com.tencent.mm")?.code)
        assertFalse("com.tencent.mm" in store.current().stepConfirm)
        store.setTier("com.tencent.mm", AppTier.Normal)
        assertEquals(AppTier.Normal, AppAccessStore(file()).current().tier("com.tencent.mm"))
        store.setTier("a", AppTier.StepConfirm)
        store.setBlocked("a", false)
        assertEquals(AppTier.Normal, store.current().tier("a"))
        store.setTier("a", AppTier.StepConfirm); store.allowAll()
        assertTrue(store.current().stepConfirm.isEmpty())
    }

    @Test fun adviceOnlyTightens() {
        val store = AppAccessStore(file())
        store.classify(mapOf("bank" to AppClassification(AppCategory.Finance), "com.tencent.mm" to AppClassification(AppCategory.Social),
            "game" to AppClassification(AppCategory.Game)))
        store.setTier("game", AppTier.Off)
        store.applyAdvice(listOf("bank", "com.tencent.mm", "game", "other"))
        val s = store.current()
        assertEquals(AppTier.Off, s.tier("bank"))
        assertEquals(AppTier.StepConfirm, s.tier("com.tencent.mm"))
        assertEquals(AppTier.Off, s.tier("game"))
        assertEquals(AppTier.Normal, s.tier("other"))
    }

    @Test fun oldFileWithoutStepConfirmStillLoads() {
        file().writeText("""{"version":1,"blocked":["x"],"shareAllowed":[],"classifications":{}}""")
        val s = AppAccessStore(file()).current()
        assertTrue(s.available)
        assertEquals(AppTier.Off, s.tier("x"))
        assertTrue(s.stepConfirm.isEmpty())
    }

    // 0.7.2.7:旧文件没有 defaultDeny/allowed,读出来是老用户(照常);新用户开通后切默认不授权,授权和全部允许都持久化
    @Test fun defaultDenyPersistsAndOldFilesStayLegacy() {
        val store = AppAccessStore(file())
        store.setBlocked("old.bank", true)
        file().writeText(file().readText().replace(Regex(",?\\s*\"defaultDeny\"\\s*:\\s*false"), "").replace(Regex(",?\\s*\"allowed\"\\s*:\\s*\\[[^]]*]"), ""))
        val legacy = AppAccessStore(file())
        assertFalse(legacy.current().defaultDeny)
        assertNull(legacy.current().openDenial("com.taobao"))
        legacy.startDefaultDeny()
        assertEquals(AppAccessDenied.NOT_ALLOWED, AppAccessStore(file()).current().openDenial("com.taobao")?.code)
        legacy.allow("com.taobao")
        assertNull(AppAccessStore(file()).current().openDenial("com.taobao"))
        assertEquals(AppAccessDenied.NOT_ALLOWED, legacy.current().openDenial("com.jd")?.code)
        legacy.setTier("com.taobao", AppTier.Off)
        assertEquals("app_blocked", legacy.current().openDenial("com.taobao")?.code)
        legacy.allowAll()
        val all = AppAccessStore(file()).current()
        assertFalse(all.defaultDeny)
        assertNull(all.openDenial("com.jd"))
        legacy.setDefaultDeny(true)
        assertTrue(AppAccessStore(file()).current().defaultDeny)
    }

    @Test fun defaultsOnlyApplyToUsersWhoFirstEnableAfterUpgrade() {
        assertEquals(AppAccessDefaults.Step(AppAccessDefaults.LEGACY, false), AppAccessDefaults.decide(null, paired = true, running = false))
        assertEquals(AppAccessDefaults.Step(AppAccessDefaults.LEGACY, false), AppAccessDefaults.decide(null, paired = false, running = true))
        assertEquals(AppAccessDefaults.Step(AppAccessDefaults.FRESH, false), AppAccessDefaults.decide(null, paired = false, running = false))
        assertEquals(AppAccessDefaults.Step(AppAccessDefaults.FRESH, false), AppAccessDefaults.decide(AppAccessDefaults.FRESH, paired = true, running = false))
        assertEquals(AppAccessDefaults.Step(AppAccessDefaults.APPLIED, true), AppAccessDefaults.decide(AppAccessDefaults.FRESH, paired = true, running = true))
        assertEquals(AppAccessDefaults.Step(AppAccessDefaults.APPLIED, false), AppAccessDefaults.decide(AppAccessDefaults.APPLIED, paired = true, running = true))
        assertEquals(AppAccessDefaults.Step(AppAccessDefaults.LEGACY, false), AppAccessDefaults.decide(AppAccessDefaults.LEGACY, paired = true, running = true))
    }

    // 远程总闸 appAccessDefaultDeny=false:默认不授权不生效,存着的状态不动,开回来恢复
    @Test fun remoteSwitchOffDisablesDefaultDenyWithoutLosingState() {
        val store = AppAccessStore(file())
        store.startDefaultDeny()
        var on = true
        store.defaultDenyEnabled = { on }
        assertEquals(AppAccessDenied.NOT_ALLOWED, store.current().openDenial("com.jd")?.code)
        on = false
        assertNull(store.current().openDenial("com.jd"))
        assertTrue(AppAccessStore(file()).current().defaultDeny)
        on = true
        assertEquals(AppAccessDenied.NOT_ALLOWED, store.current().openDenial("com.jd")?.code)
        assertTrue(FeatureFlags.remoteOn(emptyMap(), FeatureFlags.APP_ACCESS_DEFAULT_DENY_REMOTE))
        assertTrue(FeatureFlags.remoteOn(mapOf("appAccessDefaultDeny" to true), FeatureFlags.APP_ACCESS_DEFAULT_DENY_REMOTE))
        assertFalse(FeatureFlags.remoteOn(mapOf("appAccessDefaultDeny" to false), FeatureFlags.APP_ACCESS_DEFAULT_DENY_REMOTE))
        assertEquals(listOf("phoneUseAsk", "appAccessDefaultDeny", "inquiryCard"),
            listOf(FeatureFlags.PHONE_USE_ASK_REMOTE, FeatureFlags.APP_ACCESS_DEFAULT_DENY_REMOTE, FeatureFlags.INQUIRY_CARD_REMOTE))
    }
}
