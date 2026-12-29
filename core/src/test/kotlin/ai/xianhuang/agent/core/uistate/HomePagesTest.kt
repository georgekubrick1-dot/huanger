package ai.xianhuang.agent.core.uistate

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 假桌面上翻页的手:横滑翻一页,到头不动;[minusOne]:第一页再往前是负一屏(不是桌面程序),按 HOME 回到默认页 [homePage];
 * [stuck]:头一次滑不动(起手压在小组件上),换个高度才动。
 */
internal class SimPager(val sim: SimLauncher, private val homePage: Int = 1, private val minusOne: Boolean = false, private val stuck: Boolean = false) : HomePager {
    var away = false
    var turns = 0
    var homes = 0
    override suspend fun look(): ScreenSnapshot? = if (away) sim.shown().copy(launcher = false, packageName = "feed", windows = emptyList()) else sim.shown()
    override suspend fun turn(forward: Boolean, attempt: Int) {
        turns++
        if (stuck && attempt == 0) return
        if (away) { if (forward) away = false; return }
        if (forward) { if (sim.page < sim.pages.size) sim.page++ } else if (sim.page > 1) sim.page-- else if (minusOne) away = true
    }
    override suspend fun home() { homes++; away = false; sim.folder = null; sim.page = homePage }
}

class HomePagesTest {
    private fun pages() = mutableListOf(
        mutableMapOf((1 to 1) to "甲", (1 to 2) to "乙", (3 to 3) to "丙", (4 to 1) to "子"),
        mutableMapOf((1 to 1) to "时钟", (1 to 2) to "丁", (2 to 1) to "戊", (4 to 4) to "己"),
        mutableMapOf((1 to 1) to "庚", (1 to 2) to "辛", (2 to 2) to "壬", (3 to 1) to "卯"),
    )

    @Test fun surveyReadsEveryPageAndComesBack() = runTest {
        val sim = SimLauncher(pages(), page = 2); val l = HomeLedger(history = null)
        val r = HomePages.survey(SimPager(sim), l, fromHome = false)
        assertTrue(r.complete); assertEquals(3, r.pages)
        assertEquals(2, sim.page)
        assertEquals(listOf("p1", "p2", "p3"), l.order)
        assertEquals("p3", l.find("壬").single().page)
        assertTrue(l.lines().isEmpty())
        assertTrue(l.overview().toString(), "r2c2 壬" in l.overview()!!["p3"].toString())
    }

    /** 读不到页码(荣耀):往前翻到翻不动是第一页;翻全之后知道第几页。 */
    @Test fun unnumberedPagesGetAnOrder() = runTest {
        val sim = SimLauncher(pages(), page = 3, numbered = false); val l = HomeLedger(history = null)
        val r = HomePages.survey(SimPager(sim), l, fromHome = false)
        assertTrue(r.complete)
        assertEquals(3, l.order.size)
        assertEquals(3, sim.page)
        assertEquals(2, l.numberOf(l.find("时钟").single().page))
    }

    /** 第一页再往前是负一屏:读到的不是桌面就按 HOME 回来,按原路翻回第一页,不把负一屏记进来。 */
    @Test fun leavingTheLauncherBackwardsGoesHomeAndCarriesOn() = runTest {
        val sim = SimLauncher(pages(), page = 2, numbered = false); val l = HomeLedger(history = null)
        val pager = SimPager(sim, homePage = 2, minusOne = true)
        val r = HomePages.survey(pager, l, fromHome = false)
        assertEquals(1, pager.homes)
        assertTrue(r.complete)
        assertEquals(3, l.order.size)
        assertEquals(2, sim.page)
        assertFalse(pager.away)
    }

    @Test fun aSwipeThatDidNotTurnIsRetriedAtAnotherHeight() = runTest {
        val sim = SimLauncher(pages(), page = 1); val l = HomeLedger(history = null)
        assertTrue(HomePages.survey(SimPager(sim, stuck = true), l, fromHome = false).complete)
        assertEquals(listOf("p1", "p2", "p3"), l.order)
    }

    /** 收尾核对:先按 HOME(收起文件夹、编辑态)再读;临时多出来、现在没有了的页从现状里去掉。 */
    @Test fun auditSweepStartsFromHomeAndDropsPagesThatAreGone() = runTest {
        val sim = SimLauncher(pages(), page = 1); val l = HomeLedger(history = null)
        val pager = SimPager(sim)
        HomePages.survey(pager, l, fromHome = false)
        // 拖动中多了一页,读到过;后来没了
        sim.pages[2].remove(3 to 1); sim.page = 3; l.note(sim.shown())
        sim.pages += mutableMapOf((1 to 1) to "卯"); sim.page = 4; l.note(sim.shown())
        assertTrue(l.lines().toString(), l.lines().any { "卯" in it && "p4" in it })
        sim.pages.removeAt(3); sim.pages[2][3 to 1] = "卯"; sim.page = 3
        sim.folder = mutableMapOf("子" to (400 to 450))
        val r = HomePages.survey(pager, l, fromHome = true)
        assertTrue(r.complete)
        assertNull(sim.folder)
        assertTrue(l.lines().toString(), l.lines().isEmpty())
    }

    /** 不在正常桌面页上(开着文件夹)又不让按 HOME:不翻,照实说没读。 */
    @Test fun notOnAHomePageMeansNoSurvey() = runTest {
        val sim = SimLauncher(pages(), page = 1, folder = mutableMapOf("子" to (400 to 450))); val l = HomeLedger(history = null)
        val pager = SimPager(sim)
        val r = HomePages.survey(pager, l, fromHome = false)
        assertFalse(r.complete); assertEquals(0, r.pages); assertEquals(0, pager.turns)
    }

    @Test fun goToTurnsToThePageAnItemIsOn() = runTest {
        val sim = SimLauncher(pages(), page = 1, numbered = false); val l = HomeLedger(history = null)
        val pager = SimPager(sim)
        HomePages.survey(pager, l, fromHome = false)
        val target = l.find("壬").single().page
        assertNotNull(HomePages.goTo(pager, l, target))
        assertEquals(3, sim.page)
        assertNotNull(HomePages.goTo(pager, l, l.find("甲").single().page))
        assertEquals(1, sim.page)
        assertNull(HomePages.goTo(pager, l, "p9"))
    }

    /** 一个图标都没有的页(三星第 4 页)也是一页:照记,不在这儿停;往这一页挪东西之后有基线可比。 */
    @Test fun anEmptyPageIsAPageToo() = runTest {
        val p = pages(); p += mutableMapOf<Pair<Int, Int>, String>()
        val sim = SimLauncher(p, page = 1); val l = HomeLedger(history = null)
        val r = HomePages.survey(SimPager(sim), l, fromHome = false)
        assertTrue(r.complete); assertEquals(4, r.pages)
        assertEquals("(no icons)", l.overview()!!["p4"].toString().trim('"'))
        sim.pages[0].remove(4 to 1); sim.pages[3][1 to 1] = "子"
        sim.page = 1; l.note(sim.shown()); sim.page = 4; l.note(sim.shown())
        assertEquals(listOf("moved: 子: p1 r4c1 -> p4 r1c1"), l.lines())
    }
}
