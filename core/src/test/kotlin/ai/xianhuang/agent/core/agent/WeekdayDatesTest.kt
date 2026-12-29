package ai.xianhuang.agent.core.agent

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.3.7 T3(R1-17):任务规格拿到日期对星期表;写出的日期和原话的星期对不上就改回算出的日期。 */
class WeekdayDatesTest {
    /** 2026-12-12 是周六。 */
    private val sat = LocalDate.of(2026, 12, 12)

    @Test fun resolvesPrefixedWeekdays() {
        val said = WeekdayDates.said("下周一上午开会，这周日去爬山，下下个星期三交报告，上礼拜五那单", sat)
        assertEquals(listOf(
            "下周一" to LocalDate.of(2026, 12, 14),
            "这周日" to LocalDate.of(2026, 12, 13),
            "下下个星期三" to LocalDate.of(2026, 12, 23),
            "上礼拜五" to LocalDate.of(2026, 12, 4),
        ), said.map { it.phrase to it.date })
        // 周日说「下周一」是明天;没前缀的「周三」不换算
        assertEquals(LocalDate.of(2026, 12, 14), WeekdayDates.said("下周一", LocalDate.of(2026, 12, 13)).single().date)
        assertTrue(WeekdayDates.said("周三下午有空吗", sat).isEmpty())
        assertTrue(WeekdayDates.said("周末去哪玩", sat).isEmpty())
        // 周六说「这周五」:这周的已经过去了,不换算(多半是说下一个,留给模型)
        assertTrue(WeekdayDates.said("这周五的电影票", sat).isEmpty())
        assertEquals(LocalDate.of(2026, 12, 12), WeekdayDates.said("这周六", sat).single().date)
    }

    @Test fun tableListsWeeksAndDays() {
        val (thisWeek, next, after) = WeekdayDates.weeks(sat)
        assertEquals("2026-12-07 (周一) … 2026-12-13 (周日)", thisWeek)
        assertEquals("2026-12-14 (周一) … 2026-12-20 (周日)", next)
        assertEquals("2026-12-21 (周一) … 2026-12-27 (周日)", after)
        val days = WeekdayDates.days(sat)
        assertTrue(days.startsWith("2026-12-12 (周六), 2026-12-13 (周日)"))
        assertTrue(days.contains("2027-01-01 (周五)"))
        assertEquals(LocalDate.of(2026, 12, 12), WeekdayDates.today("Local time: 2026-12-12 10:00 Saturday (UTC+08:00)"))
        assertNull(WeekdayDates.today("no time"))
    }

    /** R1-17 那类:「下周一」被写成 12-15(周二),跟在说法后面的、标错星期的都改回 12-14;格式照原样。 */
    @Test fun fixesWrongDatesNextToThePhraseOrMarkedWithTheWeekday() {
        val said = WeekdayDates.said("下周一上午十点提醒我开周会", sat)
        assertEquals("下周一（12月14日）上午10:00", WeekdayDates.fix("下周一（12月15日）上午10:00", said, sat))
        assertEquals("下周一 2026-12-14 10:00 开周会", WeekdayDates.fix("下周一 2026-12-15 10:00 开周会", said, sat))
        assertEquals("下周一,即12月14号", WeekdayDates.fix("下周一,即12月15号", said, sat))
        assertEquals("日程在 12月14日(周一) 10:00", WeekdayDates.fix("日程在 12月15日(周一) 10:00", said, sat))
        assertEquals("2026年12月14日 周一", WeekdayDates.fix("2026年12月15日 周一", said, sat))
    }

    /** 不该动的:日期和星期本来对得上、提前一天提醒的另一个日子、相差一周以上、原话里没有带前缀的星期。 */
    @Test fun leavesConsistentOrUnrelatedDatesAlone() {
        val said = WeekdayDates.said("下周一开会，提前一天提醒我", sat)
        assertEquals("12月14日(周一)开会,12月13日提醒", WeekdayDates.fix("12月14日(周一)开会,12月13日提醒", said, sat))
        // 星期标注和日期本身一致(12-07 确实是周一):说的是另一周的那天,不改
        assertEquals("上次是12月7日(周一)", WeekdayDates.fix("上次是12月7日(周一)", said, sat))
        assertEquals("下周一 1月20日", WeekdayDates.fix("下周一 1月20日", said, sat))
        assertEquals("12月15日(周二)", WeekdayDates.fix("12月15日(周二)", WeekdayDates.said("周三见", sat), sat))
    }

    @Test fun specFieldsAreFixedOnlyWithoutExplicitDatesInTheMessage() {
        val spec = TaskSpec(IntentGate.Intent.Act, goal = "下周一（12月15日）上午10点开周会提醒",
            doneCriteria = listOf("闲晃日程里有 12月15日(周一) 10:00 的提醒"), plan = listOf("记到 2026-12-15"))
        val fixed = WeekdayDates.fixSpec(spec, "下周一上午10点提醒我开周会", sat)
        assertEquals("下周一（12月14日）上午10点开周会提醒", fixed.goal)
        assertEquals(listOf("闲晃日程里有 12月14日(周一) 10:00 的提醒"), fixed.doneCriteria)
        // 计划里没贴着说法、也没标星期的日期不动
        assertEquals(listOf("记到 2026-12-15"), fixed.plan)
        // 原话自己写了日期:以用户的为准
        assertEquals(spec, WeekdayDates.fixSpec(spec, "下周一(12月15日)上午10点提醒我开周会", sat))
        assertFalse(WeekdayDates.explicit("下周一上午10点"))
        assertTrue(WeekdayDates.explicit("12月15日上午"))
    }

    /** 0.7.3.8(R1 D1 r4):追问卡选项「只提醒今天（12月12日周五）10点」,12-12 是周六。卡上的星期按日期改对。 */
    @Test fun cardWeekdayFollowsTheDate() {
        val said = "记：周五交房租"
        assertEquals("只提醒今天（12月12日周六）10点", WeekdayDates.fixCard("只提醒今天（12月12日周五）10点", said, sat))
        assertEquals("周六（12月12日）还是周五（12月18日）？", WeekdayDates.fixCard("周五（12月12日）还是周五（12月18日）？", said, sat))
        assertEquals("2026年12月13日星期日", WeekdayDates.fixCard("2026年12月13日星期一", said, sat))
        // 原话说了「下周一」:规格那套先按说法改日期(12-15 → 12-14),星期标注跟着对
        assertEquals("下周一（12月14日周一）", WeekdayDates.fixCard("下周一（12月15日周一）", "下周一上午10点开会", sat))
    }

    /** 反例:本来就对的、没标星期的、带「下 / 这」前缀贴在日期前的、像时段的「10-12」都不动。 */
    @Test fun cardTextThatIsRightOrNotADateIsKept() {
        for (t in listOf("只提醒下周五12月18日10点", "12月18日（周五）10点", "每周五10点都提醒（重复）", "12月12日10点",
            "周五 10-12点送达", "下周五（12月19日）", "周五交房租")) assertEquals(t, t, WeekdayDates.fixCard(t, "记：周五交房租", sat))
    }
}
