package ai.xianhuang.agent.core.general

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** 候选价格表(用户9527 盛辛巴:改口后压缩,又回到读错的 ¥100)。 */
class PriceTableTest {
    @Test fun perItemLimitUsesQuoteQuantityAndCurrency() {
        val budget = ai.xianhuang.agent.core.action.PurchaseBudget().apply { update("买3杯咖啡，每杯15元以内") }
        val t = PriceTable.Table().apply {
            put("单杯14元", 14.0, "结算页", "", 1)
            put("单杯16元", 16.0, "结算页", "", 1)
            put("三杯45元", 45.0, "结算页", "", 1, quantity = 3)
        }
        assertEquals("三杯45元", t.lowest(budget)!!.option)
        val dollars = ai.xianhuang.agent.core.action.PurchaseBudget().apply { update("budget USD 15") }
        assertNull(t.lowest(dollars))
    }
    @Test fun budgetExcludesOverLimitAndUnverifiedExtraFeesFromLowest() {
        val budget = ai.xianhuang.agent.core.action.PurchaseBudget().apply { update("点一杯15元以内的美式") }
        val t = PriceTable.Table().apply {
            put("A", 16.0, "结算页", "", 1)
            put("B", 12.0, "商品页", "", 2, extraFees = "配送费未结算")
            put("C", 15.0, "结算页", "含配送", 3)
        }
        assertEquals("C", t.lowest(budget)!!.option)
        val rendered = PriceTable.render(t, budget = budget)!!
        assertTrue(rendered, "budget_exceeded" in rendered && "budget_amount_unknown" in rendered)
        assertEquals(null, PriceTable.Table().apply { put("A", 16.0, "结算页", "", 1) }.lowest(budget))
        assertTrue(PriceTableCheck.wanted("点一杯15元以内的美式"))
    }
    private fun table() = PriceTable.Table().apply {
        put("抖音 · 盛辛巴 · 双人餐", 100.0, "列表截图", "", 23)
        put("美团 · 盛辛巴 · 双人餐", 139.0, "详情页", "", 30)
        put("点评 · 盛辛巴 · 双人餐", 149.0, "详情页", "", 35)
        // 进详情重读,抖音实际 ¥142
        put("抖音 · 盛辛巴 · 双人餐", 142.0, "详情页", "", 43)
    }

    @Test fun rereadReplacesTheRowAndKeepsTheCorrection() {
        val t = table()
        assertEquals(3, t.rows.size)
        assertEquals(139.0, t.lowest()!!.price, 0.0)
        assertEquals(listOf("抖音 · 盛辛巴 · 双人餐" to 100.0), t.corrected)
        val r = PriceTable.render(t)!!
        assertTrue(r, "美团 · 盛辛巴 · 双人餐: ¥139" in r && "← lowest" in r && "Corrected, do not use" in r && "was ¥100" in r)
        assertNull(PriceTable.render(PriceTable.Table()))
    }

    @Test fun answerMustUseTheTable() {
        val t = table()
        // 9527 实际交出去的那句
        val wrong = PriceTableCheck.mismatch("抖音 ¥100 最便宜,建议在抖音买。", t)
        assertNotNull(wrong)
        assertTrue(wrong!!, "¥139" in wrong && "¥100" in wrong && "was corrected" in wrong)
        assertNull(PriceTableCheck.mismatch("美团 139 元最低,抖音实际 142 元,点评 149 元。", t))
        assertNull(PriceTableCheck.mismatch("美团 ¥139.00 最便宜", t))
        // 只缺最低价
        assertTrue(PriceTableCheck.mismatch("点评 149 元", t)!!.contains("not in the answer"))
        // 一行以下不核对
        assertNull(PriceTableCheck.mismatch("随便", PriceTable.Table().apply { put("a", 1.0, "", "", 1) }))
    }

    @Test fun compareTasksPreloadTheTable() {
        assertTrue(PriceTableCheck.wanted("帮我比比价,盛辛巴双人餐哪家便宜"))
        assertTrue(PriceTableCheck.wanted("看看美团抖音的团购"))
        assertTrue(!PriceTableCheck.wanted("设个 7 点的闹钟"))
    }

    // 唐煜 XH1-003:16:32 读到美团特价车一口价 26.1,同屏「约 17 元高速费需另行支付」
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 11, 10, h, m).atZone(zone).toInstant().toEpochMilli()
    private val meituan = "美团 · 特价车"
    private fun rideTable() = PriceTable.Table().apply {
        put(meituan, 26.1, "打车页", "一口价", 29, at(16, 32), "约 17 元高速费需另行支付")
        put("高德 · 特惠快车", 27.5, "打车页", "", 31, at(16, 33))
    }

    @Test fun rowsCarryReadTimeAndExtraFees() {
        val t = rideTable()
        val r = PriceTable.render(t, zone)!!
        assertTrue(r, "$meituan: ¥26.1 (打车页, step 29, read 16:32) — 一口价; extra fees: 约 17 元高速费需另行支付  ← lowest" in r)
        assertTrue(r, "read 16:33" in r)
        val q = PriceTable.quotes(t)
        assertEquals(listOf(PriceQuote(meituan, 26.1, at(16, 32), "约 17 元高速费需另行支付"), PriceQuote("高德 · 特惠快车", 27.5, at(16, 33), "")), q)
        assertEquals("16:32", PriceTable.time(at(16, 32), zone))
    }

    @Test fun answerMustKeepExtraFeesWithThePrice() {
        val t = rideTable()
        // 16:38 实际交出去的那句:没提高速费
        val off = PriceTableCheck.mismatch("美团打车 ¥26.1 的一口价是三个平台里最低。", t)
        assertNotNull(off)
        assertTrue(off!!, "extra fees" in off && "约 17 元高速费需另行支付" in off)
        assertNull(PriceTableCheck.mismatch("16:32 读到美团特价车一口价 26.1 元(另付约 17 元高速费),以下单时为准;高德 27.5 元。", t))
    }

    @Test fun latestTableComesFromTheMostRecentTurnThatHasOne() {
        val old = listOf(PriceQuote("旧", 1.0, 1L))
        val recent = listOf(PriceQuote(meituan, 26.1, at(16, 32)))
        val turns = listOf(
            ai.xianhuang.agent.core.agent.Turn("比价", "...", "succeeded", prices = old),
            ai.xianhuang.agent.core.agent.Turn("打车比价", "美团最低", "succeeded", prices = recent),
            ai.xianhuang.agent.core.agent.Turn("谢谢", "不客气", "succeeded"),
        )
        assertEquals(recent, PriceTable.latest(turns))
        assertEquals(emptyList<PriceQuote>(), PriceTable.latest(emptyList()))
        // 太早的轮次不再看
        val many = listOf(ai.xianhuang.agent.core.agent.Turn("比价", "", "succeeded", prices = old)) +
            List(PriceTable.LOOKBACK) { ai.xianhuang.agent.core.agent.Turn("聊天$it", "", "succeeded") }
        assertEquals(emptyList<PriceQuote>(), PriceTable.latest(many))
    }

    @Test fun priceChangeAgainstTheEarlierTable() {
        val prior = PriceTable.quotes(rideTable())
        // 这一轮重读后同一候选记了新价:按名字直接认出
        val now = PriceTable.Table().apply { put(meituan, 28.8, "打车页", "", 3, at(16, 45)) }
        val c = PriceTable.change(prior, now.rows, "美团打车", "特价车 31.8 公里", "¥28.8")
        assertEquals(PriceChange(meituan, 26.1, at(16, 32), 28.8), c)
        assertEquals(2.7, c!!.delta, 1e-9)
        assertEquals("+2.7", PriceFormat.delta(c.delta))
        assertEquals("-1", PriceFormat.delta(-1.0))
        assertEquals("26.1", PriceFormat.number(26.1))
        // 这一轮没记表:按申报的对象、内容认
        assertEquals(c, PriceTable.change(prior, emptyList(), "美团打车", "特价车 一口价", "28.8 元"))
        // 价没变、没比过价、认不出是哪一家、没写金额:不写
        assertNull(PriceTable.change(prior, emptyList(), "美团打车", "特价车", "¥26.10"))
        assertNull(PriceTable.change(emptyList(), now.rows, "美团打车", "特价车", "¥28.8"))
        assertNull(PriceTable.change(prior, emptyList(), "滴滴出行", "快车", "¥28.8"))
        assertNull(PriceTable.change(prior, emptyList(), "美团打车", "特价车", null))
        // 两行都对得上(同一平台两个车型,申报没写车型):不猜
        val two = listOf(PriceQuote("美团 · 特价车", 26.1, 1L), PriceQuote("美团 · 经济型", 30.0, 1L))
        assertNull(PriceTable.change(two, emptyList(), "美团打车", "叫车", "¥28.8"))
    }
}
