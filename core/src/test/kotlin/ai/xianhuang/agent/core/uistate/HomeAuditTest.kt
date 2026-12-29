package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 收尾时拿桌面变动和结束语对(复验三轮:工具列对了,模型没写进回答)。 */
class HomeAuditTest {
    private fun pages() = mutableListOf(
        mutableMapOf((1 to 1) to "应用商店", (1 to 2) to "相册", (6 to 4) to "三星生活助手", (2 to 1) to "图库"),
        mutableMapOf((1 to 1) to "提示", (1 to 2) to "S 换机助手", (2 to 1) to "时钟"),
    )
    private fun SimLauncher.at(p: Int): ScreenSnapshot { page = p; return shown() }

    /** S23 同页移动:把「提示」挪走的同时把「三星生活助手」挪了位置,回答只说了提示。 */
    private fun diffAfterSideEffect(): HomeLedger.Diff {
        val sim = SimLauncher(pages()); val l = HomeLedger(history = null)
        l.note(sim.at(1)); l.note(sim.at(2))
        sim.pages[1].remove(1 to 1); sim.pages[0][6 to 1] = "提示"
        sim.pages[0].remove(6 to 4); sim.pages[0][1 to 4] = "三星生活助手"
        l.note(sim.at(1)); l.note(sim.at(2))
        return l.diff()
    }

    @Test fun changesTheAnswerDoesNotNameAreFound() {
        val d = diffAfterSideEffect()
        val f = HomeAudit.unmentioned(d.changes, d.pages, "已把「提示」挪到第 1 页最下面一排。", "把桌面第 2 页的「提示」挪到这一页最下面一排的空位上")
        assertEquals(listOf("三星生活助手"), f.changes.map { it.name })
        val notice = HomeAudit.notice(f)
        assertTrue(notice, "「三星生活助手」 moved: p1 r6c4 -> p1 r1c4" in notice && "put it back" in notice)
        val line = HomeAudit.appendix(f)!!
        assertTrue(line, line.startsWith(HomeAudit.HEAD))
        assertTrue(line, "「三星生活助手」从第 1 页第 6 排第 4 格到了第 1 页第 1 排第 4 格" in line)
        assertFalse(line, "提示" in line)
    }

    @Test fun everythingNamedMeansNothingToAdd() {
        val d = diffAfterSideEffect()
        val f = HomeAudit.unmentioned(d.changes, d.pages, "提示挪到了第 1 页底排;腾位置时三星生活助手从底排挪到了第 1 排。", "")
        assertTrue(f.none)
        assertNull(HomeAudit.appendix(f))
    }

    /** 用户原话里点了名的那一样不算副作用:回答只说「挪好了」也不为它退回。 */
    @Test fun theItemTheUserNamedIsNotASideEffect() {
        val d = diffAfterSideEffect()
        val f = HomeAudit.unmentioned(d.changes, d.pages, "挪好了。", "把「提示」挪到最下面一排")
        assertEquals(listOf("三星生活助手"), f.changes.map { it.name })
    }

    /** 说「没有挪动其他东西」不算提到(荣耀加小组件挤开 6 个图标):没点名的全列。新加的、不见了的、进了文件夹的各有说法。 */
    @Test fun newGoneAndFiledItemsHaveTheirOwnWording() {
        val p = pages(); val sim = SimLauncher(p); val l = HomeLedger(history = null)
        l.note(sim.at(1)); l.note(sim.at(2))
        sim.pages[1][4 to 1] = "时钟 小组件 12:30"
        sim.pages[0].remove(2 to 1)
        sim.pages[1].remove(1 to 2); sim.pages[1][2 to 1] = "文件夹-测试2个应用"
        l.filed("S 换机助手", "测试"); l.filed("时钟", "测试")
        l.note(sim.at(1)); l.note(sim.at(2))
        val d = l.diff()
        val f = HomeAudit.unmentioned(d.changes, d.pages, "时钟小组件加好了,并没有挪动其他东西。", "在桌面加一个时钟小组件")
        val line = HomeAudit.appendix(f)!!
        assertTrue(line, "「图库」不在原来的第 1 页第 2 排第 1 格了" in line)
        assertTrue(line, "「S 换机助手」进了文件夹「测试」(原来在第 2 页第 1 排第 2 格)" in line)
        assertTrue(line, "第 2 页第 2 排第 1 格多了「文件夹-测试2个应用」" in line)
        // 很长的小组件名字按开头那一段认:回答里说了「时钟」
        assertFalse(line, "12:30" in line)
        // 文件夹按它的名字认
        val named = HomeAudit.unmentioned(d.changes, d.pages, "建了「测试」文件夹,放了 S 换机助手和时钟;图库没找到。时钟小组件也加了。", "")
        assertTrue(named.changes.map { it.name }.toString(), named.none)
    }

    @Test fun pageCountChangeIsListedUnlessSaid() {
        val f = HomeAudit.unmentioned(emptyList(), "4 -> 5", "都弄好了。", "")
        assertTrue(HomeAudit.appendix(f)!!, "桌面页数:4 → 5" in HomeAudit.appendix(f)!!)
        assertTrue(HomeAudit.unmentioned(emptyList(), "4 -> 5", "弄好了,另外多了一页空白页。", "").none)
    }

    @Test fun placesReadNaturally() {
        assertEquals("第 3 页第 4 排第 1 格", HomeAudit.place("p3 r4c1"))
        assertEquals("底栏", HomeAudit.place("dock"))
        assertEquals("有「天气、荣耀运动健康」的那一页第 2 排第 3 格", HomeAudit.place("page «天气, 荣耀运动健康» r2c3"))
    }
}
