package ai.xianhuang.agent.biz

import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.biz.BizCardItem
import ai.xianhuang.agent.core.biz.BizDestination
import ai.xianhuang.agent.core.biz.SpotType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 对话卡片按运行存下,重开(新进程)还读得到;各类卡片点开去对的页面。 */
class BizCardsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun cardsSurviveARestart() {
        val dir = tmp.newFolder("cards")
        val item = BizCardItem("scenic", "P1", "黄鹤楼", "5A · 武昌")
        BizCards(dir).publish(BizCardBatch("run-1", "biz_scenic_search", listOf(item), 1))
        val again = BizCards(dir).forRun("run-1").value
        assertEquals(listOf(item), again.single().items)
        assertEquals(BizDestination.Spot(SpotType.scenic, "P1"), again.single().items.single().destination)
    }

    @Test fun destinations() {
        assertEquals(BizDestination.Spot(SpotType.hotel, "H"), BizCardItem("hotel", "H", "t").destination)
        assertEquals(BizDestination.Curation("L1", "精选"), BizCardItem("curation", "C", "精选", extra = mapOf("pageParams.id" to "L1")).destination)
        assertEquals(BizDestination.External("https://m", null), BizCardItem("deal", "D", "套餐", extra = mapOf("pageParams.webUrl" to "https://m")).destination)
        assertEquals(null, BizCardItem("weather", "w", "武汉").destination)
        assertEquals(BizDestination.Route("R"), BizDestination.ofInbox("ROUTE_APPLICATION", "R"))
    }
}
