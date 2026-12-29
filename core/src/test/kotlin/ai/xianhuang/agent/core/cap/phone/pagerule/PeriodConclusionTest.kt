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

    /**
     * 0.7.3.20:首页卡「M月D日结束」说的是卡上写着的那个阶段。pld-ohealth-2-s3r30a1 / a3(2026-12-24)卡上是「排卵期第 4 天 … 12月26日结束」,
     * 旧算法当成周期结束日,算出 11月14日 → 12月26日 = 43 天并叫模型立即照答;屏上写的平均周期是 21、22 天。
     */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun oppoOvulationEndIsNotTheCycleEnd() {
        for (home in listOf("oppo-home_ovulation", "oppo-home_ovulation_a3")) {
            val h = reads(home)
            assertTrue(h, h.contains("排卵期第 4 天") && h.contains("12月26日结束"))
            val rec = reads("oppo-records_many")
            assertTrue(rec, rec.contains("当前周期：开始于11月14日"))
            assertNull(PeriodConclusion.from(listOf(h, reads("oppo-detail_ovulation"), rec)))
        }
        // 只抄到结束日、不知道是哪个阶段,也不当周期结束日
        assertNull(PeriodConclusion.from(listOf("首页 读到：12月26日结束", "所有记录 读到：当前周期：开始于11月14日（41 天）")))
        assertNull(PeriodConclusion.from(listOf("首页 读到：经期第 2 天 | 11月18日结束", "所有记录 读到：当前周期：开始于11月14日（2 天）")))
    }

    /** 路上抄得到 App 自己写的平均周期(两页各写一个),0 天的默认值不抄。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun oppoAverageCycleIsCopiedOnTheWay() {
        assertTrue(reads("oppo-detail_ovulation"), reads("oppo-detail_ovulation").endsWith("近 6 个月平均周期 | 22 天"))
        assertTrue(reads("oppo-records_many"), reads("oppo-records_many").contains("平均周期天数 | 21 天"))
        assertTrue(reads("oppo-records"), !reads("oppo-records").contains("0 天"))
    }

    /** 算出来的和屏上的平均周期差得远:不下结论,交模型自己读;对得上时用 App 自己写的那个数。 */
    @Test fun conclusionYieldsToTheAverageOnScreen() {
        val rec = "所有记录 读到：平均周期天数 | 21 天 | 当前周期：开始于11月14日（41 天）"
        assertNull(PeriodConclusion.from(listOf("首页 读到：黄体期第 2 天 | 12月26日结束", rec), 2026))
        val r = PeriodConclusion.from(listOf("首页 读到：黄体期第 2 天 | 12月5日结束", rec), 2026)!!
        assertEquals("11月14日" to 21, r.start to r.cycleDays)
        assertTrue(r.cycleSource, r.cycleSource.contains("平均周期天数"))
    }

    /** 结论只管这两个值:用户还问了下次哪天来、来了几天,不能叫模型就此收尾。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun conclusionDoesNotCloseOtherQuestions() {
        val line = PeriodConclusion.from(listOf(reads("honor-stats")))!!.line()
        assertTrue(line, line.contains("If that is all the user asked") && line.contains("when the next period comes"))
    }

    /** 停步说明说了「下次经期不在这一页」,后面那句「不要返回」就要给它留口子;别的读数页一字不变。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun handbackLetsTheModelFetchWhatTheNoteSaysIsElsewhere() {
        val reason = set.flowsFor("com.heytap.health").single { it.id == "oppo.read.period" }.steps.single { it.on == "oppo.period.records" }.reason
        assertTrue(reason!!, reason.contains("The next period is not on this page"))
        fun text(r: String, screen: Boolean) = RuleFlowRunner.handbackText(RuleFlowRunner.Handback("f", 3, listOf("a 读到：b"), "stop:$r", true, null), screen)
        for (screen in listOf(true, false)) {
            assertTrue(text(reason, screen), text(reason, screen).contains("go back or open details, except this: if the user asked for a value the note above says is not on this page"))
            assertTrue(!text("read", screen).contains("except this"))
        }
    }

    /** 停步说明按当天的月份说,不写死年月。 */
    @Test fun stopNotesCarryNoFixedMonth() {
        for (pkg in listOf("com.heytap.health", "com.lingan.seeyou", "com.hihonor.health")) for (f in set.flowsFor(pkg)) for (st in f.steps) {
            val reason = st.reason.orEmpty()
            assertTrue("${f.id}: $reason", !Regex("20\\d\\d\\s*年").containsMatchIn(reason) && !Regex("of \\d{1,2}月").containsMatchIn(reason))
        }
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

    @Test fun clockDrivenYearHandlesLeapAndNonLeapWithoutHardcoded2026() {
        // D-3: 2月10日-3月9日 在平年(2027)为 28 天,在闰年(2028)为 29 天
        val lines = listOf("健康 读到：2月10日-3月9日")
        val clock2027 = java.time.Clock.fixed(java.time.Instant.parse("2027-03-10T00:00:00Z"), java.time.ZoneOffset.UTC)
        val clock2028 = java.time.Clock.fixed(java.time.Instant.parse("2028-03-10T00:00:00Z"), java.time.ZoneOffset.UTC)
        assertEquals(28, PeriodConclusion.from(lines, clock2027)!!.cycleDays)
        assertEquals(29, PeriodConclusion.from(lines, clock2028)!!.cycleDays)
    }
}
