package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.decision.DecisionMode
import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureFlagsDecisionTest {
    @Test fun defaultsPerBuildAndRemembersChoice() {
        assertEquals(DecisionMode.Off, FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs(), decisionDefault = DecisionMode.Off).decisionModel())
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val dev = FeatureFlags(prefs, decisionDefault = DecisionMode.Shadow)
        assertEquals(DecisionMode.Shadow, dev.decisionModel())
        dev.setDecisionModel(DecisionMode.Off)
        assertEquals(DecisionMode.Off, FeatureFlags(prefs, decisionDefault = DecisionMode.Shadow).decisionModel())
        dev.setDecisionModel(DecisionMode.On)
        assertEquals(DecisionMode.On, FeatureFlags(prefs).decisionModel())
    }
}
