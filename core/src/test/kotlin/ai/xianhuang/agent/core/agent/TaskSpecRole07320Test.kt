package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.prompt.Prompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.3.20:写目标说明的提示词按农场 12-24、12-25 写偏的原话补的几条;写得准不准靠回放原话量,这里只守住说法还在。 */
class TaskSpecRole07320Test {
    private val role = Prompts.role("task_spec")
    private fun line(start: String) = role.lines().single { it.startsWith(start) }

    /** bili-7、xianyu-12、ele-14、xhs-19:只要一个数的写成 all,主模型就去逐项列(一次翻 46 步)。 */
    @Test fun aNumberAloneIsNotAList() {
        val count = line("- count:")
        val all = line("- all:")
        val no = line("- no:")
        assertTrue(all, "the items themselves, one by one" in all && "分别是什么" in all && "how many there are" !in all)
        assertTrue(count, "the answer is the number" in count && listOf("有几个设备", "有几张券能用", "多少粉丝", "一共发过几篇笔记").all { it in count })
        assertTrue("选项里要有它:写在「其他」里时轻量模型三次都选 all", "\"count\"" in line(" \"list\":"))
        assertEquals(null, TaskSpec.parse("""{"intent":"read","list":"count","goal":"查出能用的券一共几张","tier":"quick"}""")!!.list)
        // 回放里原话要的是最近在途的那一单(tb-2)
        assertTrue(no, "买的东西到哪了" in no)
        // 回放里「AirPods Pro 2 现在多少钱」写成 all,再自己补「最便宜的三个」(jd-1、ele-12)
        assertTrue(no, "某样东西现在多少钱" in no)
    }

    /** bili-7:「关注了多少个UP主，有多少粉丝」三次都写成那些 UP 主各自的粉丝数。 */
    @Test fun aLaterHalfWithoutASubjectKeepsTheFirstOne() {
        val rule = line("- A question with several halves")
        assertTrue(rule, "keeps one subject" in rule && "我关注了几个人，有多少粉丝" in rule)
    }

    /** dy-12、dy-16:第三个填了烧烤、价格写「—」就交;list_checked 只数条数,照样通过。 */
    @Test fun aPickCountsOnlyItemsOfTheKindWithTheValuesShown() {
        val rule = line("- Picking N items")
        assertTrue(rule, "counts toward N when it is of the kind asked for and the values asked for show on screen" in rule)
        assertTrue(rule, "with fewer than N the list is scrolled to its end" in rule)
        assertTrue(line("- first N:"), "卖得最多的三个" in line("- first N:"))
        assertTrue(line("- pick N:"), "给我三场" in line("- pick N:"))
    }

    /** B 模式 10:带搜索、排序的读取和跨好几屏的列表定成 quick,8 步不够用。 */
    @Test fun sortedSearchesAndLongListsAreNotQuick() {
        assertTrue(line("- mid:"), "sorted or filtered" in line("- mid:") && "several screens" in line("- mid:"))
    }

    /** zfb-13:「与上个月的对比数值」写成必须,读到当前分以后翻到 46 步。 */
    @Test fun aValueTheAppMayNotShowIsAlsoMetBySayingSo() {
        val rule = line("- A comparison with an earlier time")
        assertTrue(rule, "one criterion that covers both outcomes" in rule && "页面没有上个月的 X，就说明没有" in rule)
    }

    /**
     * ele-14(12-25 真机 f6-s23-c):问「有几张券能用」,完成标准里多了一条「页面上有上月分数就算出变化…」,是整句抄的例句。
     * 完成标准一律要 2 到 4 条,只问一个数时就会找话凑第二条;现在问几样写几条,规则里也不放能整句抄走的成品。
     */
    @Test fun oneThingAskedIsOneCriterionAndRulesCarryNoReadyMadeCriteria() {
        val criteria = line(" \"done_criteria\":")
        assertTrue(criteria, "1-4 checkable results, one for each thing the message asks for" in criteria)
        assertTrue(line("- A question with several halves"), "one statement for each number asked" in line("- A question with several halves"))
        listOf("上月分数", "每家都读到", "能用的总张数").forEach { assertTrue(it, it !in role) }
    }

    /** xhs-15、xhs-2、xhs-13、bili-6:问「是什么」,交付里多要作者、链接、封面。 */
    @Test fun whatIsAskedSetsWhatIsHandedOver() {
        val rule = line("- Keep to the message.")
        assertTrue(rule, "…是什么 the title or name, 有几个 the number; deliverable and each criterion name that and stop there" in rule)
    }

    /** 荣耀 12-25 n5:「把桌面第 3 页的 X 挪到第 4 排第 2 个位置」写成了第 4 页第 4 排。 */
    @Test fun aRowOrPositionAloneStaysOnTheItemsPage() {
        val rule = line("- In a home-screen request a target given only by row or position")
        assertTrue(rule, "is on the page the item is on" in rule && "挪到第 2 页第 5 排第 1 个位置" in rule)
    }

    /** 只在计划卡片里用得着的两项,不发卡片的 quick 不写:输出越长写得越慢,开局越容易等满时限。 */
    @Test fun quickSpecsLeaveOutThePlan() {
        assertTrue(role, "\"plan\": [\"<mid, long and ultra only" in role)
        assertTrue(role, "\"eta_minutes\": <with a plan only" in role)
        // 没写计划、没写用时照样读得出来
        val s = TaskSpec.parse("""{"intent":"read","list":"no","goal":"查看 B 站自己的关注数和粉丝数","tier":"quick"}""")!!
        assertEquals(emptyList<String>(), s.plan)
        assertEquals(null, s.etaMinutes)
    }
}
