package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.agent.RuleTakeover
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.RouteRecorder
import ai.xianhuang.agent.core.replay.RouteStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1.2 S1:读经期由引擎直接算结论并写明出处(OPPO C 组模型照「平均周期 0 天」作答 3/8);读数取自真机读屏。
 */
class PeriodConclusionTest {
    private val set = PageRuleSet.bundled()
    private fun reads(name: String) = RuleTakeover.readsOn(set, S1PeriodTreeReplayTest.loadS1(name))!!.second

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun oppoStartFromRecordsAndEndFromHomeCard() {
        val home = reads("oppo-home_period_eval")
        val rec = reads("oppo-records")
        assertTrue(rec, rec.contains("当前周期：开始于11月03日"))
        val r = PeriodConclusion.from(listOf(home, "OPPO 健康·首页 → 点「生理周期」 → ?", rec))
        assertNotNull(r)
        assertEquals("11月3日", r!!.start)
        assertEquals(28, r.cycleDays)
        assertTrue(r.line(), r.line().contains("Never report 平均周期 0 天"))
        assertTrue(r.line(), r.line().contains("do not load or call cycle_care"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun honorRangeOnStatsPage() {
        val r = PeriodConclusion.from(listOf(reads("honor-stats")))!!
        assertEquals("11月3日" to 28, r.start to r.cycleDays)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun meiyouSettingWinsOverRunningDays() {
        val r = PeriodConclusion.from(listOf(reads("meiyou-mine"), reads("meiyou-all_records")))!!
        assertEquals("11月3日" to 28, r.start to r.cycleDays)
        assertTrue(r.cycleSource, r.cycleSource.contains("周期28天"))
    }

    @Test fun zeroDayDefaultAndPartialDataGiveNoConclusion() {
        assertNull(PeriodConclusion.from(listOf("x 读到：平均周期天数 0 天", "y 读到：当前周期：开始于11月03日（18 天）")))
        assertNull(PeriodConclusion.from(listOf("x 读到：11月30日结束")))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun conclusionOnlyForReadPeriodStops() {
        val lines = listOf(reads("honor-stats"))
        val ok = ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlowRunner.Handback("honor.read.period", 4, lines, "stop:read", true, null)
        assertNotNull(RuleTakeover.periodConclusion("read_period", ok))
        assertNull(RuleTakeover.periodConclusion("read_period", ok.copy(reason = "unexpected_page:x", ok = false)))
        assertNull(RuleTakeover.periodConclusion("search", ok))
    }

    /** OPPO 首页生理周期卡在屏外:流先下滑一次(只读),之后才点卡片。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun oppoFlowScrollsHomeFirst() {
        val f = set.flowsFor("com.heytap.health").single { it.intent == "read_period" }
        val home = PageCardMatcher.match(set.cardsFor("com.heytap.health"), S1PeriodTreeReplayTest.loadS1("oppo-home"))
        assertEquals("oppo.home", home?.card?.id)
        assertEquals("scroll", f.stepFor(home!!.card)?.action)
    }

    @Test fun routeLoopsAreFolded() {
        fun st(name: String, vararg before: String) = RouteStep("phone_tap", "{}", null, Anchors("p", before.toList()), Anchors("p", emptyList()))
        val steps = listOf(st("mine", "我", "周期28天"), st("records", "记录", "分析"), st("detour", "所有记录", "当前周期"),
            RouteStep("phone_back", "{}", null, Anchors("p", listOf("x", "y")), Anchors("p", emptyList())), st("again", "记录", "分析"), st("end", "分析页", "周期变化"))
        val out = RouteRecorder.foldLoops(steps)
        assertEquals(listOf(listOf("我", "周期28天"), listOf("记录", "分析"), listOf("分析页", "周期变化")), out.map { it.before.texts })
    }

    /** 路书读法(0.7.1.2 core §3):三家答案页都要有 verified 卡和 content 区,回放走完才抄得到那一块。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun answerPagesHaveVerifiedCardsAndContentRegion() {
        val lens = RoutePages.lens({ pkg -> set.cardsFor(pkg) }, { pkg -> set.flowsFor(pkg) })
        fun read(name: String): Pair<String?, List<String>> {
            val snap = S1PeriodTreeReplayTest.loadS1(name)
            val m = lens.match(snap)
            return m?.id to m?.read(null, snap).orEmpty()
        }
        assertEquals("honor.period.stats" to listOf("11月3日-11月30日"), read("honor-stats"))
        assertEquals("oppo.period.records" to listOf("当前周期：开始于11月03日（17 天）"), read("oppo-records"))
        assertEquals("meiyou.all_records" to listOf("当前周期：11月3日-今天"), read("meiyou-all_records"))
        val cyc = read("oppo-cycle")
        assertEquals("oppo.period.cycle", cyc.first)
        assertTrue(cyc.second.toString(), cyc.second.single().contains("11月03日 - 11月30日"))
        // 0 天默认值不在读区里
        assertTrue(read("oppo-records").second.none { it.startsWith("0") })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun oppoCyclePageGivesConclusion() {
        val r = PeriodConclusion.from(listOf(reads("oppo-cycle")))!!
        assertEquals("11月3日" to 28, r.start to r.cycleDays)
    }

    /** 路线经过的每一页都要有核对过的卡,控件都标了可逆(不然路书不点)。 */
    @Test fun routePagesVerifiedAndReversible() {
        for (pkg in listOf("com.hihonor.health", "com.heytap.health", "com.lingan.seeyou")) {
            val cards = set.cardsFor(pkg)
            for (f in set.flowsFor(pkg).filter { it.intent == "read_period" }) for (st in f.steps) {
                val c = cards.single { it.id == st.on }
                assertTrue(c.id, c.verified)
                st.control?.let { name -> assertEquals(c.id + "/" + name, Risk.Reversible, c.controls.single { it.name == name }.risk) }
            }
        }
    }
}
