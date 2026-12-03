package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 四步法 0724 补覆盖(13R,2406ERN9CC):支付宝、小米运动健康评测读屏树(去隐私,资源目录 page-rules/s4)上回放随包规则。
 * 只有小米一个品牌的快照,卡片都是 verified:false,新开的流都关着;这里证明每页认得出、流在这页的一步对、要点的控件唯一,
 * 以及会写记录 / 会开通 / 会领取的按钮不是控件。
 */
class S4AlipayMiHealthCardsTest {
    private val set = PageRuleSet.bundled()
    private val ali = "com.eg.android.AlipayGphone"
    private val mi = "com.mi.health"

    private fun page(name: String): PageMatch {
        val s = S1PeriodTreeReplayTest.loadS1(name, "s4")
        return requireNotNull(PageCardMatcher.match(set.cardsFor(s.packageName!!), s)) { "$name 认不出" }
    }

    private fun flow(pkg: String, id: String) = set.flowsFor(pkg).single { it.id == id }

    @Test fun rulesParseClean() {
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        for (f in set.flowsFor(ali) + set.flowsFor(mi)) assertFalse("${f.id} 必须关着", f.enabled)
        // 11-23 20:28 起不分品牌、只核最新版:有带版本号的核对记录就算核对过(ali.search 没有快照,照旧未核对)
        for (c in set.cardsFor(ali) + set.cardsFor(mi)) assertEquals(c.id, c.id != "ali.search", c.verified)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun alipayPages() {
        val home = page("ali-home")
        assertEquals("ali.home", home.card.id)
        for (c in listOf("tab_me", "yuebao", "zhima", "search_box")) assertNotNull("home $c 唯一", home.controls[c])
        val mine = page("ali-mine")
        assertEquals("ali.mine", mine.card.id)
        assertNotNull(mine.controls["bill"])
        // 「支付宝会员」含「支付」,客户端永不点:不能做成控件
        assertNull(mine.card.controls.firstOrNull { it.label.contains("会员") })
        assertEquals("ali.bill", page("ali-bill").card.id)
        assertNotNull(page("ali-bill").controls["analysis"])
        assertEquals("ali.bill.analysis", page("ali-bill-analysis").card.id)
        assertEquals("ali.member.level", page("ali-member-level").card.id)
        val mh = page("ali-member-home")
        assertEquals("ali.member.home", mh.card.id)
        assertNotNull(mh.controls["points"])
        assertEquals("ali.points", page("ali-points").card.id)
        assertEquals("ali.zhima", page("ali-zhima").card.id)
        assertEquals("ali.yuebao.open", page("ali-yuebao-open").card.id)
        assertTrue(page("ali-yuebao-open").card.controls.isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun alipayFlowsWalk() {
        val spend = flow(ali, "ali.read.spending")
        assertEquals("tab_me", spend.stepFor(page("ali-home").card)!!.control)
        assertEquals("bill", spend.stepFor(page("ali-mine").card)!!.control)
        assertEquals("analysis", spend.stepFor(page("ali-bill").card)!!.control)
        assertEquals("stop", spend.stepFor(page("ali-bill-analysis").card)!!.action)
        assertEquals("stop", flow(ali, "ali.read.member").stepFor(page("ali-mine").card)!!.action)
        assertEquals("stop", flow(ali, "ali.read.credit").stepFor(page("ali-zhima").card)!!.action)
        assertEquals("yuebao", flow(ali, "ali.read.yuebao").stepFor(page("ali-home").card)!!.control)
        assertEquals("stop", flow(ali, "ali.read.yuebao").stepFor(page("ali-yuebao-open").card)!!.action)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun miHealthPages() {
        val top = page("mhealth-home-top")
        assertEquals("mihealth.home", top.card.id)
        assertNotNull(top.controls["tab_sport"])
        val home = page("mhealth-home")
        assertEquals("mihealth.home.female", home.card.id)
        assertNotNull("女性健康卡唯一", home.controls["female"])
        val female = page("mhealth-female")
        assertEquals("mihealth.female", female.card.id)
        assertNotNull("右上角 ⋮ 唯一", female.controls["more"])
        // 「标记结束」、日格会写记录,不是控件
        assertEquals(setOf("more"), female.card.controls.map { it.name }.toSet())
        val menu = page("mhealth-menu")
        assertEquals("mihealth.menu", menu.card.id)
        assertNotNull(menu.controls["history"])
        val hist = page("mhealth-history")
        assertEquals("mihealth.history", hist.card.id)
        assertTrue("添加经期不是控件", hist.card.controls.isEmpty())
        assertEquals("mihealth.sport", page("mhealth-sport").card.id)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun miHealthFlowsWalk() {
        for (id in listOf("mihealth.read.period", "mihealth.read.period.last")) {
            val f = flow(mi, id)
            assertEquals("scroll", f.stepFor(page("mhealth-home-top").card)!!.action)
            assertEquals("female", f.stepFor(page("mhealth-home").card)!!.control)
            assertEquals("more", f.stepFor(page("mhealth-female").card)!!.control)
            assertEquals("history", f.stepFor(page("mhealth-menu").card)!!.control)
            val stop = f.stepFor(page("mhealth-history").card)!!
            assertEquals("stop", stop.action)
            val read = requireNotNull(stop.read)
            assertTrue(PageCardMatcher.readTexts(read, S1PeriodTreeReplayTest.loadS1("mhealth-history", "s4")).isNotEmpty())
        }
        val sport = flow(mi, "mihealth.read.sport")
        assertEquals("tab_sport", sport.stepFor(page("mhealth-home-top").card)!!.control)
        assertEquals("stop", sport.stepFor(page("mhealth-sport").card)!!.action)
    }
}
