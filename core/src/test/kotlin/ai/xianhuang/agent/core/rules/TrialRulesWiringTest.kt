package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.cap.phone.ComparisonStatus
import ai.xianhuang.agent.core.child.ChildPhase
import ai.xianhuang.agent.core.child.ChildResult
import ai.xianhuang.agent.core.ride.OrderSettle
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.tool.ToolInfo
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.6 TM-5:试用规则接了 `Rules.fires` 之后,默认 on 行为不变;降到 shadow 才不生效,并计 shadow 次数。
 * 这里抽打车收尾和比价「读到价才算比完」两处验证接线真的看档位。
 */
class TrialRulesWiringTest {
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private class Info(override val name: String) : ToolInfo {
        override val readsOnly = false
        override val capability: String? = "mcp:connector-didi"
        override val verb: Verb = Verb.Interact
        override val batchable = false
        override val routable = false
        override val label: String? = null
    }

    private val tool = "mcp_didi__taxi_create_order"
    private val placed = buildJsonObject { put("ok", true); put("text", "<untrusted>\n{\"status_text\":\"已挂单，等待司机接单\",\"car_type\":\"快车\"}\n</untrusted>") }
    private fun settle(): OrderSettle.Settled? = OrderSettle().after(tool, Info(tool), true, buildJsonObject { }, placed)

    @Test fun rideSettleDefaultsOnAndCountsHits() {
        val t = RuleTally()
        val done = RuleTally.using(t) { settle() }
        assertEquals(OrderSettle.Why.OrderPlaced, done!!.why)
        assertNotNull(done.card)
        assertEquals(1, t.hits("ride.order_settle"))
        assertEquals(1, t.hits("ride.settle_words"))
        assertEquals(1, t.hits("ride.card_deep_find"))
    }

    @Test fun rideSettleWordsShadowOnlyMarksUnconfirmed() {
        Rules.overrides = { mapOf("ride.settle_words" to Tier.Shadow) }
        val t = RuleTally()
        val done = RuleTally.using(t) { settle() }
        assertEquals(OrderSettle.Why.Unconfirmed, done!!.why)
        assertEquals(1, t.shadows("ride.settle_words"))
    }

    @Test fun rideOrderSettleShadowDoesNotSettle() {
        Rules.overrides = { mapOf("ride.order_settle" to Tier.Shadow) }
        val t = RuleTally()
        assertNull(RuleTally.using(t) { settle() })
        assertEquals(1, t.shadows("ride.order_settle"))
    }

    @Test fun rideCardShadowSettlesWithoutCard() {
        Rules.overrides = { mapOf("ride.card_deep_find" to Tier.Off) }
        val done = settle()
        assertEquals(OrderSettle.Why.OrderPlaced, done!!.why)
        assertNull(done.card)
    }

    @Test fun priceRegexShadowTrustsTheChildOutcome() {
        val noPrice = ChildResult(RunId("jd"), ChildPhase.Completed, "京东:搜到了这款耳机,页面上写着有货。")
        val t = RuleTally()
        assertEquals(ComparisonStatus.NOT_DONE, RuleTally.using(t) { ComparisonStatus.of(noPrice) }.status)
        assertEquals(1, t.hits("compare.price_regex"))
        Rules.overrides = { mapOf("compare.price_regex" to Tier.Shadow) }
        val s = RuleTally()
        assertEquals(ComparisonStatus.COMPLETED, RuleTally.using(s) { ComparisonStatus.of(noPrice) }.status)
        assertEquals(1, s.shadows("compare.price_regex"))
        // 读到价格的:哪档都算比完,不计数
        val priced = ChildResult(RunId("pdd"), ChildPhase.Completed, "拼多多:¥199")
        assertEquals(ComparisonStatus.COMPLETED, ComparisonStatus.of(priced).status)
    }
}
