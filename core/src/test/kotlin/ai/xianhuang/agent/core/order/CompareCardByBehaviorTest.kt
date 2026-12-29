package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.child.PhoneComparisonHost
import ai.xianhuang.agent.core.general.PRICE_TABLE
import ai.xianhuang.agent.core.general.PriceTableCheck
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.ride.RideCardPort
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第二轮修复(步骤 7C):按晃儿的实际行为给比价卡,不按词表。
 * 真机:「帮我在淘宝和闲鱼比比维达抽纸的价格」里没有 PriceTableCheck 认的比价词,开局没给比价卡。
 */
class CompareCardByBehaviorTest {
    private class Port : RideCardPort {
        override fun runId() = "turn-compare-7c"
        override fun saveMap(png: ByteArray) = "/imgs/1.png"
        override fun publish(batch: BizCardBatch) {}
    }

    private val host = PhoneComparisonHost { _, _ -> emptyList() }

    private fun tools(task: String, compareHost: PhoneComparisonHost? = host): ToolDispatcher =
        toolDispatcher(FakeScreen(), conversationId = "c1", runSpec = RunSpec(RunId("r"), task, "c1"), rideCards = Port(), phoneComparisonHost = compareHost)

    private fun ToolDispatcher.cardLoaded() = PriceCompareResult.TOOL in ctx.loadedTools

    @Test fun parallelCompareAtStartGivesTheCardWithoutKeywords() {
        val task = "帮我在淘宝和闲鱼比比维达抽纸的价格"
        assertFalse("这句话不在比价词表里", PriceTableCheck.wanted(task))
        val t = tools(task)
        t.preload(task, emptyList())
        assertTrue(t.offeredNow().any { it.name == "phone_parallel_compare" })
        assertTrue("开局有 phone_parallel_compare 就给比价卡", t.cardLoaded())
        val spec = t.offeredNow().singleOrNull { it.name == PriceCompareResult.TOOL }
        assertEquals(Prompts.tool(PriceCompareResult.TOOL), spec!!.description)
        assertTrue(PriceCompareResult.TOOL in t.preloadedTools)
    }

    @Test fun usingPriceTableGivesTheCard() = runBlocking {
        val task = "维达抽纸 3 层 100 抽"
        val t = tools(task, compareHost = null)
        t.preload(task, emptyList())
        assertFalse(t.cardLoaded())
        t.execute(Part.ToolCall("p1", PRICE_TABLE, """{"option":"淘宝 · 旗舰店","price":29.9,"source":"详情页"}"""), ActionPass())
        assertTrue("调过 price_table 就给比价卡", t.cardLoaded())
        assertEquals(1, t.offeredNow().count { it.name == PriceCompareResult.TOOL })
    }

    @Test fun unrelatedTaskDoesNotLoadTheCard() = runBlocking {
        for (task in listOf("帮我点个外卖", "打开微信", "美团和饿了么分别查一下这家店的配送费")) {
            val t = tools(task)
            t.preload(task, emptyList())
            assertFalse(task, t.cardLoaded())
        }
        // 用了别的工具(不是比价)也不加
        val t = tools("打开微信")
        t.preload("打开微信", emptyList())
        t.execute(Part.ToolCall("o1", "phone_observe", "{}"), ActionPass())
        assertFalse(t.cardLoaded())
    }

    @Test fun noCardPortNothingLoaded() = runBlocking {
        val task = "帮我在淘宝和闲鱼比比维达抽纸的价格"
        val t = toolDispatcher(FakeScreen(), conversationId = "c1", runSpec = RunSpec(RunId("r"), task, "c1"), rideCards = null, phoneComparisonHost = host)
        t.preload(task, emptyList())
        t.execute(Part.ToolCall("p1", PRICE_TABLE, """{"option":"淘宝 · 旗舰店","price":29.9,"source":"详情页"}"""), ActionPass())
        assertFalse(PriceCompareResult.TOOL in t.ctx.loadedTools)
    }
}
