package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.account.DecisionCap
import ai.xianhuang.agent.core.decision.DecisionMode
import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureFlagsDecisionTest {
    /** 没手动设过时的上限:Dev 包影子;正式包跟着后端(上限启用)。 */
    private val dev = DecisionCap(DecisionMode.Shadow)
    private val prod = DecisionCap(DecisionMode.On, followsBackend = true)

    @Test fun defaultsPerBuildAndRemembersChoice() {
        assertEquals(prod, FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs(), decisionDefault = prod).decisionCap())
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs, decisionDefault = dev)
        assertEquals(dev, flags.decisionCap())
        assertEquals(DecisionMode.Shadow, flags.decisionModel())
        flags.setDecisionModel(DecisionMode.Off)
        assertEquals(DecisionCap(DecisionMode.Off), FeatureFlags(prefs, decisionDefault = dev).decisionCap())
        assertEquals(DecisionMode.Off, FeatureFlags(prefs, decisionDefault = dev).decisionModel())
        flags.setDecisionModel(DecisionMode.On)
        assertEquals(DecisionMode.On, FeatureFlags(prefs).decisionModel())
    }

    /** 不指定时按这个包是不是 Dev 包(-PdevInstall)。 */
    @Test fun buildDefaultIsShadowOnDevInstallsAndBackendLedElsewhere() {
        assertEquals(if (BuildConfig.DEV_INSTALL) dev else prod, FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs()).decisionCap())
    }

    /** 手动设过的(包括选了关):哪种包都以那个选择为上限,不跟后端那套规则。 */
    @Test fun manualChoiceIsTheCapInEveryBuild() {
        for (default in listOf(dev, prod)) for (chosen in DecisionMode.entries) {
            val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs(), decisionDefault = default)
            flags.setDecisionModel(chosen)
            assertEquals("$default $chosen", DecisionCap(chosen), flags.decisionCap())
            assertEquals(chosen, flags.decisionModel())
        }
    }

    /** 存着认不出的写法:当没设过,用这个包的默认。 */
    @Test fun unreadableChoiceFallsBackToTheBuildDefault() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString(FeatureFlags.DECISION_MODEL, "maybe").commit()
        assertEquals(prod, FeatureFlags(prefs, decisionDefault = prod).decisionCap())
        assertEquals(dev, FeatureFlags(prefs, decisionDefault = dev).decisionCap())
    }
}
