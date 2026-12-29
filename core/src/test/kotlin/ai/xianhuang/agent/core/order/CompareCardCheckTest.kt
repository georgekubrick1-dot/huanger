package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.ride.RideCardPort
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 比价结果卡兜底(0.7.0.3 比价卡按钮修复):选中比价技能时开局预加载;比完价没出卡时收尾提醒一次。 */
class CompareCardCheckTest {
    private class Port : RideCardPort {
        override fun runId() = "turn-compare-1"
        override fun saveMap(png: ByteArray) = "/imgs/1.png"
        override fun publish(batch: BizCardBatch) {}
    }

    // 话里不带「比价」这类词,免得按这句话的预加载(ToolDispatcher.preload)先把卡加上
    private fun tools() = toolDispatcher(FakeScreen(), conversationId = "c1", runSpec = RunSpec(RunId("r"), "维达抽纸", "c1"), rideCards = Port())

    @Test fun compareSkillPreloadsTheCard() {
        assertTrue(CompareCardCheck.preload(listOf("price-compare")))
        assertTrue(CompareCardCheck.preload(listOf("search-and-filter", "price-compare")))
        assertFalse(CompareCardCheck.preload(listOf("food-delivery")))
        assertFalse(CompareCardCheck.preload(emptyList()))
    }

    @Test fun pickedCompareSkillGivesFullCardAtStart() {
        val t = tools()
        assertTrue(t.preloadCompareCardForSkills(listOf("price-compare")))
        val spec = t.offeredNow().singleOrNull { it.name == PriceCompareResult.TOOL }
        assertTrue("开局工具列表里应有 price_compare_card", spec != null)
        assertEquals(Prompts.tool(PriceCompareResult.TOOL), spec!!.description)
        // 再调一次不重复加
        assertFalse(t.preloadCompareCardForSkills(listOf("price-compare")))
        assertEquals(1, t.offeredNow().count { it.name == PriceCompareResult.TOOL })
    }

    @Test fun otherSkillsKeepTheCardOnDemand() {
        val t = tools()
        assertFalse(t.preloadCompareCardForSkills(listOf("food-delivery")))
        assertFalse(t.preloadCompareCardForSkills(emptyList()))
        assertTrue(PriceCompareResult.TOOL in t.deferrableNames())
        assertFalse(PriceCompareResult.TOOL in t.offeredNow().map { it.name })
        // 订单卡现有行为不变:选中比价技能不会顺带加订单结果卡
        val u = tools()
        u.preloadCompareCardForSkills(listOf("price-compare"))
        assertFalse(DeliveryResult.TOOL in u.offeredNow().map { it.name })
    }

    @Test fun noCardPortNoPreload() {
        val t = toolDispatcher(FakeScreen(), conversationId = "c1", runSpec = RunSpec(RunId("r"), "维达抽纸", "c1"), rideCards = null)
        assertFalse(t.preloadCompareCardForSkills(listOf("price-compare")))
    }

    private val compared = "淘宝旗舰店 ¥29.9（24 包），闲鱼 ¥25 个人卖家，闲鱼更便宜但无发票。"

    @Test fun comparedWithoutCardIsNudged() {
        assertTrue(CompareCardCheck.shouldNudge("帮我在淘宝和闲鱼比比维达抽纸的价格", compared, cardShown = false))
        // 话里没比价的词,但选中了比价技能
        assertTrue(CompareCardCheck.shouldNudge("维达抽纸淘宝闲鱼", compared, cardShown = false, skills = listOf("price-compare")))
        // 表格写法、元
        assertTrue(CompareCardCheck.shouldNudge("哪家便宜", "| 京东 | 4999 元 |\n| 拼多多 | ¥4,799 |", cardShown = false))
        assertTrue(CompareCardCheck.shouldNudge("比一下价格", "對比：淘寶 ¥30，拼多多 ¥25", cardShown = false))
    }

    @Test fun cardShownNoNudge() {
        assertFalse(CompareCardCheck.shouldNudge("帮我在淘宝和闲鱼比比维达抽纸的价格", compared, cardShown = true))
    }

    @Test fun notComparedNoNudge() {
        assertFalse(CompareCardCheck.shouldNudge("帮我在淘宝和闲鱼比比维达抽纸的价格", "淘宝和闲鱼都没找到这款维达抽纸，没能比价。", cardShown = false))
        assertFalse(CompareCardCheck.shouldNudge("帮我在淘宝和闲鱼比比维达抽纸的价格", "淘宝和闲鱼都没读到价格，¥ 价格未显示。", cardShown = false))
        // 只读到一家的价
        assertFalse(CompareCardCheck.shouldNudge("帮我在淘宝和闲鱼比比维达抽纸的价格", "淘宝 ¥29.9；闲鱼没搜到同款。", cardShown = false))
        // 没读到价的那家排在前面,后一家的价不能算到它头上
        assertFalse(CompareCardCheck.shouldNudge("帮我在淘宝和闲鱼比比维达抽纸的价格", "闲鱼没搜到同款，淘宝 ¥29.9。", cardShown = false))
    }

    @Test fun notCompareTaskNoNudge() {
        assertFalse(CompareCardCheck.shouldNudge("今天天气怎么样", compared, cardShown = false))
        assertFalse(CompareCardCheck.shouldNudge("帮我点个外卖", compared, cardShown = false, skills = listOf("food-delivery")))
    }
}
