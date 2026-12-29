package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.prompt.Prompts
import org.junit.Assert.*
import org.junit.Test

/** Offline resource/parse contract only: no online model, executor or alarm side effects. */
class TaskSpecTimeContractTest {
    private val prompt get() = Prompts.role("task_spec")

    @Test fun removesGenericPermissionToGuessActionParameters() {
        assertFalse(prompt.contains("a sensible default"))
        assertTrue(prompt.contains("never insert a guessed 07:00 or 07:30"))
        assertTrue(prompt.contains("before creating"))
    }

    @Test fun completeAnswerDelegationAndExistingTargetAreDistinct() {
        assertTrue(prompt.contains("accepted answer is complete"))
        assertTrue(prompt.contains("without asking again"))
        assertTrue(prompt.contains("explicitly delegates"))
        assertTrue(prompt.contains("after reading that target"))
        assertTrue(prompt.contains("another alarm or a previous test is not a default"))
    }

    @Test fun standardActionRequiresParametersBeforeSaving() {
        assertTrue(prompt.contains("Only after required parameters are available"))
        assertTrue(prompt.contains("plan to ask first, never create first"))
    }

    private fun spec(missing: String, constraints: String) = TaskSpec.parse(
        """{"intent":"act","goal":"创建新标签闹钟","deliverable":"新闹钟","missing":$missing,"constraints":$constraints,"tier":"quick"}"""
    )!!

    @Test fun missingTimeFixtureSurvivesParseAndRender() {
        val s = spec("""["具体几点几分"]""", "[]")
        assertEquals(listOf("具体几点几分"), s.missing)
        assertTrue(s.render().contains("具体几点几分"))
        assertFalse(s.render().contains("07:30"))
    }

    @Test fun explicitTimeFixtureDoesNotAcquireMissingQuestion() {
        val s = spec("[]", """["用户明确指定07:20"]""")
        assertTrue(s.missing.isEmpty())
        assertTrue(s.render().contains("07:20"))
    }

    @Test fun specClockTwelveHoursOffUserWordsIsRestored() {
        // 0.7.2.10 回归 r3 7605 A6:「明天7点23分」被快模型写成 19:23
        val s = TaskSpec.parse(
            """{"intent":"act","goal":"删除明天19:23的闹钟A6回归","done_criteria":["找到时间为19:23的闹钟"],"plan":["找到19:23那条"],"tier":"quick"}"""
        )!!
        val fixed = TaskSpecWriter.userClock(s, "把时钟里明天7点23分那个叫A6回归的闹钟删掉")
        assertEquals("删除明天07:23的闹钟A6回归", fixed.goal)
        assertEquals(listOf("找到时间为07:23的闹钟"), fixed.doneCriteria)
        assertEquals(listOf("找到07:23那条"), fixed.plan)
        // 用户说了晚上、或说的就是 19 点:不动
        assertEquals(s, TaskSpecWriter.userClock(s, "把明天晚上7点23分的闹钟删掉"))
        assertEquals(s, TaskSpecWriter.userClock(s, "把明天19:23的闹钟删掉"))
        assertEquals(s, TaskSpecWriter.userClock(s, "把A6回归删掉"))
    }

    @Test fun parserStillAcceptsWrongModelOutputThisIsNotBehaviorFix() {
        val s = spec("[]", """["模型猜07:30"]""")
        assertTrue(s.missing.isEmpty())
        assertTrue(s.render().contains("07:30"))
    }
}
