package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.ride.RideResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对话里的打车结果卡:只认 ride_result_card 发的批次;字段从卡片 extra 原样读回。 */
class RideCardRulesTest {
    private val ride = RideResult(platform = "高德打车", plate = "鄂A·D12345", price = "一口价 23元")
    private fun item(mapPath: String? = null) = ride.toCard("ride-1", mapPath).let { CardItem(it.entityType, it.entityId, it.title, it.subtitle, extra = it.extra) }

    @Test fun shownOnlyFromRideResultCardTool() {
        val shown = CardRules.forTurn(listOf(
            CardBatchItem(0, 1, "biz_show_cards", listOf(item())),
            CardBatchItem(1, 2, RideResult.TOOL, listOf(item())),
        ))
        assertEquals(listOf(1), shown.map { it.index })
        assertEquals(RideResult.TYPE, shown.single().cards.single().entityType)
    }

    @Test fun cardReadsBackFromExtra() {
        val back = item("/m.png").let { RideResult.of(it.entityType, it.extra) }
        assertEquals(ride, back)
        assertEquals(RideResult.PHONE_FALLBACK, back!!.phoneLine)
        assertTrue(item("/m.png").extra[RideResult.K_MAP] == "/m.png")
    }
}
