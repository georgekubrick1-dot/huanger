package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionStatus
import org.junit.Assert.assertEquals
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
        assertEquals(DecisionMode.Shadow, p.modeFor("intent_gate"))
        assertEquals(DecisionMode.On, DecisionAccess.policy(DecisionMode.On, status).modeFor("message_route"))
        // 老后端:全部用整体档
        assertEquals(DecisionMode.On, DecisionAccess.policy(DecisionMode.On, DecisionStatus(true, "m")).modeFor("anything"))
    }
}
