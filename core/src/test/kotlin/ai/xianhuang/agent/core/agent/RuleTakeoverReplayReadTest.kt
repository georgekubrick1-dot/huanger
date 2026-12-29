package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlowRunner
import ai.xianhuang.agent.core.cap.phone.pagerule.S1PeriodTreeReplayTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路书回放替规则流走过页面时,流在这些页上的 read 照样抄值,停在读数页的 stop 说明照样交给模型
 * (S1 二轮 C 组:回放 6 步都对上,模型却只看到「所有记录」页,把「周期天数 18」当周期报)。
 */
class RuleTakeoverReplayReadTest {
    private val set = PageRuleSet.bundled()

    /** 回放经过美柚「我」页:抄下经期设置;OPPO 首页卡:抄下现在是哪个阶段、这个阶段哪天结束。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun replayedPagesYieldFlowReads() {
        val mine = RuleTakeover.readsOn(set, S1PeriodTreeReplayTest.loadS1("meiyou-mine"))
        assertEquals("meiyou.mine", mine?.first)
        assertTrue(mine!!.second, mine.second.endsWith("读到：周期28天，经期5天"))
        val oppo = RuleTakeover.readsOn(set, S1PeriodTreeReplayTest.loadS1("oppo-home_period_eval"))
        assertTrue(oppo!!.second, oppo.second.contains("11月30日结束") && oppo.second.contains("黄体期第 2 天"))
        // 没有 read 的页(分析页)什么都不抄
        assertNull(RuleTakeover.readsOn(set, S1PeriodTreeReplayTest.loadS1("meiyou-analyze")))
    }

    /** 回放落在读数页:流 0 步就停(stop),带着抄来的值和读数说明交还给模型。 */
    @Test fun stopOnLandingPageIsHandedBackWithCarriedValues() {
        val reason = "stop:read: last period start = first day of 「当前周期」. Cycle length = the 经期设置 value"
        val h = RuleFlowRunner.Handback("meiyou.read.period", 0, emptyList(), reason, true, "s9")
        val hb = RuleTakeover.withCarried(h, listOf("美柚·我（经期设置） 读到：周期28天，经期5天"))
        assertNotNull(hb)
        val text = RuleFlowRunner.handbackText(hb!!)
        assertTrue(text, text.contains("周期28天，经期5天"))
        assertTrue(text, text.contains("Cycle length = the 经期设置 value"))
        // 没抄到值也照样交还 stop 说明
        assertTrue(RuleFlowRunner.handbackText(RuleTakeover.withCarried(h, emptyList())!!).contains("Stopped: $reason"))
    }

    /** 缺槽值一步没做(不是 stop)、也没抄到东西:不打扰模型,和以前一样。 */
    @Test fun nothingToSayStaysSilent() {
        assertNull(RuleTakeover.withCarried(RuleFlowRunner.Handback("f", 0, emptyList(), "missing_slot:query", true, null), emptyList()))
    }

    /** 停在读数页才附画面(美团「人均 ¥18」只画在图上);闸门拦下、认不出页、缺槽不附。 */
    @Test fun frameOnlyForReadStops() {
        fun hb(reason: String, ok: Boolean = true) = RuleFlowRunner.Handback("mt.shop.search", 0, emptyList(), reason, ok, "s1")
        assertTrue(RuleTakeover.framesHandback(hb("stop:read: shop rows in search results")))
        assertTrue(!RuleTakeover.framesHandback(hb("guard:risk:commit", ok = false)))
        assertTrue(!RuleTakeover.framesHandback(hb("page_unknown", ok = false)))
        assertTrue(!RuleTakeover.framesHandback(hb("missing_slot:query")))
        assertTrue(!RuleTakeover.framesHandback(null))
    }

    // G-9 原句:回放经过商品页读到「¥39」,之后规格变了,交还仍写「读到：¥39」像当前屏的值;现在标明是回放经过时读的
    @Test fun carriedValuesAreMarkedAsReadDuringReplay() {
        val h = RuleFlowRunner.Handback("mt.shop.search", 1, listOf("点了搜索"), "stop:read", true, "s1")
        val text = RuleFlowRunner.handbackText(RuleTakeover.withCarried(h, listOf("商品页 读到：¥39"))!!)
        assertTrue(text, text.contains(RuleTakeover.REPLAY_READ_PREFIX + "商品页 读到：¥39"))
        assertTrue(text, text.contains("may have changed since"))
        // 反例:引擎这次自己走的步骤行不加回放标注
        assertFalse(text, text.contains(RuleTakeover.REPLAY_READ_PREFIX + "点了搜索"))
    }
}
