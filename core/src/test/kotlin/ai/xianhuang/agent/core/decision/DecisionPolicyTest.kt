package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.noul
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionPolicyTest {
    private val on = DecisionPolicy.of(DecisionMode.On)

    @Test fun choiceNeedsConfidenceAndMargin() {
        assertTrue(on.confident(choice("a", 0.8, "b" to 0.1, "c" to 0.1)))
        // 够高但和第二名太近
        assertFalse(on.confident(choice("a", 0.75, "b" to 0.5)))
        // 差距够但不够高
        assertFalse(on.confident(choice("a", 0.7, "b" to 0.1)))
        assertTrue(on.confident(choice("a", 0.75, "b" to 0.25)))
        // 后端给的 confidence 优先于概率
        assertFalse(on.confident(choice("a", 0.9, "b" to 0.05).copy(confidence = 0.6)))
    }

    @Test fun noulNeedsToBeFarFromHalf() {
        assertTrue(on.confident(noul(0.9)))
        assertTrue(on.confident(noul(0.1)))
        assertTrue(on.confident(noul(0.85)))
        assertFalse(on.confident(noul(0.8)))
        assertFalse(on.confident(noul(0.5)))
        assertFalse(on.confident(DecisionAnswer(DecisionAnswer.Type.Noul)))
    }

    @Test fun score() {
        assertTrue(on.confident(score(2, 0.8)))
        assertFalse(on.confident(score(2, 0.5)))
    }

    @Test fun onlyOnModeAdopts() {
        val a = choice("a", 0.95, "b" to 0.05)
        assertTrue(on.adopt(a))
        assertFalse(DecisionPolicy.of(DecisionMode.Shadow).adopt(a))
        assertFalse(DecisionPolicy.OFF.adopt(a))
        assertTrue(DecisionPolicy.of(DecisionMode.Shadow).consults)
        assertFalse(DecisionPolicy.OFF.consults)
    }

    @Test fun adoptAllNeedsEveryAnswer() {
        val r = DecisionResult(mapOf("x" to noul(0.95), "y" to noul(0.6)))
        assertFalse(on.adoptAll(r))
        assertTrue(on.adoptAll(r.copy(answers = mapOf("x" to noul(0.95)))))
        assertFalse(on.adoptAll(DecisionResult(emptyMap())))
    }

    @Test fun margin() {
        assertEquals(0.6, choice("a", 0.8, "b" to 0.2).margin, 1e-9)
        assertEquals(1.0, choice("a", 1.0).margin, 1e-9)
        assertEquals(0.8, noul(0.9).margin, 1e-9)
        assertEquals(0.4, DecisionAnswer(DecisionAnswer.Type.Noul, pYes = 0.3).margin, 1e-9)
    }

    @Test fun parseMode() {
        assertEquals(DecisionMode.Shadow, DecisionMode.parse("Shadow"))
        assertEquals(DecisionMode.On, DecisionMode.parse(" on "))
        assertNull(DecisionMode.parse("maybe"))
        assertNull(DecisionMode.parse(null))
    }

    // ---------- 按场景开关(0.6.12) ----------

    @Test fun withoutRolesEveryRoleUsesTheOverallMode() {
        val p = DecisionPolicy.of(DecisionMode.Shadow)
        assertEquals(DecisionMode.Shadow, p.modeFor("message_route"))
        // 老后端:App 不认识的场景也照旧(和 0.6.11 行为一致)
        assertEquals(DecisionMode.Shadow, p.modeFor("whatever"))
        assertTrue(p.consults)
    }

    @Test fun serverRolesAreCappedByTheChosenMode() {
        val roles = mapOf("message_route" to DecisionMode.On, "intent_gate" to DecisionMode.Shadow, "topic_shift" to DecisionMode.Off)
        val on = DecisionPolicy(DecisionMode.On, roles = roles, roleDefault = DecisionMode.Shadow)
        assertEquals(DecisionMode.On, on.modeFor("message_route"))
        assertEquals(DecisionMode.Shadow, on.modeFor("intent_gate"))
        assertEquals(DecisionMode.Off, on.modeFor("topic_shift"))
        // 没列的已知场景用 roleDefault
        assertEquals(DecisionMode.Shadow, on.modeFor("route_match"))
        // 开发者选项是上限:选了影子,后端给启用也只到影子
        val shadow = on.copy(mode = DecisionMode.Shadow)
        assertEquals(DecisionMode.Shadow, shadow.modeFor("message_route"))
        assertEquals(DecisionMode.Off, on.copy(mode = DecisionMode.Off).modeFor("message_route"))
    }

    @Test fun unknownRolesAreOffOnceTheServerSendsRoles() {
        val p = DecisionPolicy(DecisionMode.On, roles = mapOf("steer_relation" to DecisionMode.On, "new_role" to DecisionMode.On), roleDefault = DecisionMode.On)
        assertEquals(DecisionMode.Off, p.modeFor("steer_relation"))
        assertEquals(DecisionMode.Off, p.modeFor("new_role"))
        assertFalse(DecisionPolicy.KNOWN_ROLES.contains("steer_relation"))
    }

    @Test fun consultsOnlyWhenSomeRoleIsNotOff() {
        val off = DecisionPolicy(DecisionMode.On, roles = emptyMap(), roleDefault = DecisionMode.Off)
        assertFalse(off.consults)
        assertTrue(off.copy(roles = mapOf("topic_shift" to DecisionMode.Shadow)).consults)
        assertFalse(off.copy(roles = mapOf("unknown" to DecisionMode.On)).consults)
    }

    @Test fun adoptFollowsTheRoleMode() {
        val p = DecisionPolicy(DecisionMode.On, roles = mapOf("message_route" to DecisionMode.On), roleDefault = DecisionMode.Shadow)
        val a = choice("a", 0.95, "b" to 0.05)
        assertTrue(p.adopt(a, "message_route"))
        assertFalse(p.adopt(a, "intent_gate"))
        assertFalse(p.adoptAll(DecisionResult(mapOf("k" to a)), "intent_gate"))
    }

    @Test fun lowerPicksTheLesserMode() {
        assertEquals(DecisionMode.Shadow, DecisionMode.lower(DecisionMode.On, DecisionMode.Shadow))
        assertEquals(DecisionMode.Off, DecisionMode.lower(DecisionMode.Off, DecisionMode.On))
        assertEquals(DecisionMode.On, DecisionMode.lower(DecisionMode.On, DecisionMode.On))
    }
}
