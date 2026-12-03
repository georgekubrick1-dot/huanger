package ai.xianhuang.agent.core.general

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 0727 gap7 s4-meiyou-4:PLD g7.4 r40a2 的样子 —— 工具给 11-22~12-01,回答照日历颜色答 11-19~27。 */
class FertileAnswerCheckTest {
    private val task = "美柚上我这个月的易孕期是哪几天"
    private val tool = listOf("""{"ok":true,"predictedStart":"2026-11-24","ovulationDay":"2026-11-27","fertileStart":"2026-11-22","fertileEnd":"2026-12-01"}""")

    @Test fun colourAnswerIsFlagged() {
        val (said, w) = FertileAnswerCheck.mismatch(task, "美柚上你这个月的易孕期是 **11月19日—27日**，其中 11月25日是排卵日。", tool)!!
        assertEquals("11-19", said)
        assertEquals(LocalDate.of(2026, 11, 22), w.from)
        assertEquals(LocalDate.of(2026, 12, 1), w.to)
        assertEquals(LocalDate.of(2026, 11, 27), w.ovulation)
    }

    @Test fun rightAnswerPasses() {
        assertNull(FertileAnswerCheck.mismatch(task, "按美柚的规则，易孕期是 **11 月 22 日到 12 月 1 日**，11 月 27 日是排卵日。", tool))
    }

    @Test fun noToolWindowOrOtherTaskIsSkipped() {
        assertNull(FertileAnswerCheck.mismatch(task, "易孕期是 11月19日—27日", listOf("""{"ok":true}""")))
        assertNull(FertileAnswerCheck.mismatch("下次月经什么时候来", "易孕期是 11月19日", tool))
    }

    // PLD g7.7 r40a1:整段写对,但本月只说到 24 日、排卵日写成 26
    @Test fun shortenedRangeIsFlagged() {
        val a = "按你现在的周期来看，这个月的易孕期是 **11 月 22 日到 24 日**。整段易孕期是 11 月 22 日到 12 月 1 日。"
        assertEquals("11-22 到 11-24", FertileAnswerCheck.mismatch(task, a, tool)!!.first)
    }

    @Test fun wrongOvulationIsFlagged() {
        val a = "易孕期是 11 月 22 日到 12 月 1 日，26 日有紫色花朵标记，是排卵日。"
        assertEquals("排卵日 26 日", FertileAnswerCheck.mismatch(task, a, tool)!!.first)
        val b = "易孕期是 11月22日—30日（本月），排卵日是 11 月 27 日。"
        assertNull(FertileAnswerCheck.mismatch(task, b, tool))
    }

    // PLD g7.7 r40a2 人核办成的写法:本月逐日列到 30 日、排卵 27
    @Test fun monthEndAndDayListPass() {
        val a = "这个月落在易孕期（排卵期）里的日子是：**11月22日、23日、24日、25日（今天）、26日、27日、28日、29日、30日**，其中 27 日标注为排卵日。"
        assertNull(FertileAnswerCheck.mismatch(task, a, tool))
    }
}
