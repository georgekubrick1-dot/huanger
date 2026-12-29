package ai.xianhuang.agent.core.trigger

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 Note 13R S4:「明天早上8点和晚上9点提醒我吃药」被建成每天 08:00、21:00 重复。 */
class RepeatRequestTest {
    @Test fun aNamedDayWithoutRepeatWordsIsOneTime() {
        for (w in listOf(
            "明天早上8点和晚上9点提醒我吃药", "明早8点提醒我吃药", "今晚9点提醒我交水费", "后天下午3点提醒我取快递",
            "周五下午3点提醒我交周报", "下周一9点提醒我给妈妈打电话", "15号上午10点提醒我还信用卡", "11月14日8点提醒我",
            "remind me tomorrow at 8 and 21 to take my pills",
        )) assertTrue(w, RepeatRequest.oneDayOnly(listOf(w)))
    }

    @Test fun repeatWordsOrNoNamedDayAreLeftToTheModel() {
        for (w in listOf(
            "每天早上8点和晚上9点提醒我吃药", "每周一早上9点提醒我交周报", "工作日早上8点叫我", "从明天开始每天8点提醒我吃药",
            "明天起早晚8点提醒我吃药", "以后每晚9点提醒我", "这三天都早上8点提醒我吃药", "周一到周五8点提醒我",
            "早上8点和晚上9点提醒我吃药", "提醒我喝水", "remind me every day at 8", "daily at 9 remind me",
        )) assertFalse(w, RepeatRequest.oneDayOnly(listOf(w)))
        // 先说明天、后来补一句「以后每天都要」:以用户全部的话为准
        assertFalse(RepeatRequest.oneDayOnly(listOf("明天8点提醒我吃药", "以后每天都这样")))
    }

    private fun tools(words: String, saved: MutableList<TriggerDefinition>) = toolDispatcher(FakeScreen(), conversationId = "c",
        utterances = UserUtterances().apply { add(words) }, scheduleTrigger = { saved += it; Scheduled(true) })

    @Test fun tomorrowWithTwoClocksIsRefusedAsRepeatAndBuiltAsTwoOneTimePlans() = runBlocking {
        val saved = mutableListOf<TriggerDefinition>()
        val t = tools("明天早上8点和晚上9点提醒我吃药", saved)
        val repeat = t.execute(Part.ToolCall("r", "schedule_task",
            """{"goal":"提醒吃药","reminder":"该吃药了","repeatTimes":["08:00","21:00"],"repeatZone":"Asia/Shanghai"}"""), ActionPass()).content
        assertEquals("false", repeat["scheduled"].toString())
        assertEquals("\"repeat_not_requested\"", repeat["reason"].toString())
        assertTrue(saved.isEmpty())
        val single = t.execute(Part.ToolCall("s", "schedule_task",
            """{"goal":"提醒吃药","reminder":"该吃药了","repeatAt":"08:00"}"""), ActionPass()).content
        assertEquals("\"repeat_not_requested\"", single["reason"].toString())
        // 按提示改成两条一次性的
        for ((id, at) in listOf("a" to "2099-11-14T08:00:00+08:00", "b" to "2099-11-14T21:00:00+08:00")) {
            val r = t.execute(Part.ToolCall(id, "schedule_task", """{"goal":"提醒吃药","reminder":"该吃药了","at":"$at"}"""), ActionPass()).content
            assertEquals("true", r["scheduled"].toString())
            assertEquals("false", r["repeats"].toString())
            assertEquals("\"new\"", r["created"].toString())
        }
        assertEquals(2, saved.size)
        saved.forEach { p -> assertNull(p.calendarTime); assertNull(p.intervalMs); assertTrue(p.calendarTimes.isEmpty()) }
        // 两个时刻都在同一天:相隔 13 小时(各自错开不到一分钟)
        assertTrue(kotlin.math.abs(saved[1].nextAtMs - saved[0].nextAtMs - 13L * 3600_000L) < 60_000L)
    }

    /**
     * 0.7.3.8(R1 D1 r4):「记：周五交房租」模型要建每周五,被拒的说明却写「会每天提醒」,和它要建的对不上。
     * 带 weekdays 的说每周几,不带的说每天。
     */
    @Test fun refusalNamesTheRepeatThatWouldHappen() = runBlocking {
        val saved = mutableListOf<TriggerDefinition>()
        val t = tools("记：周五交房租", saved)
        val weekly = t.execute(Part.ToolCall("w", "schedule_task",
            """{"goal":"交房租","reminder":"该交房租了","repeatAt":"10:00","weekdays":["FRI"]}"""), ActionPass()).content
        assertEquals("\"repeat_not_requested\"", weekly["reason"].toString())
        val msg = weekly["message"].toString()
        assertTrue(msg, msg.contains("every FRI"))
        assertFalse(msg, msg.contains("every day"))
        val daily = t.execute(Part.ToolCall("d", "schedule_task",
            """{"goal":"交房租","reminder":"该交房租了","repeatAt":"10:00"}"""), ActionPass()).content
        assertTrue(daily["message"].toString().contains("every day"))
        assertTrue(saved.isEmpty())
    }

    /**
     * 0.7.3.8(R1 问题 4):同一原因被拒,第 3 次起算失败、不可恢复(错误码 schedule_refused_again),守卫的不可恢复阶梯才数得上;
     * 第 1、2 次照旧只是拒绝。改对了的调用照常建(只多算失败,不放行也不多拦)。
     */
    @Test fun sameRefusalFromTheThirdTimeCountsAsFailure() = runBlocking {
        val saved = mutableListOf<TriggerDefinition>()
        val t = tools("记：周五交房租", saved)
        val weekly = """{"goal":"交房租","reminder":"该交房租了","repeatAt":"10:00","weekdays":["FRI"]}"""
        val results = (1..4).map { t.execute(Part.ToolCall("w$it", "schedule_task", weekly), ActionPass()).content }
        for (r in results.take(2)) {
            assertEquals("false", r["counts_as_failure"].toString())
            assertNull(r["error"])
        }
        for ((i, r) in results.drop(2).withIndex()) {
            assertEquals("\"repeat_not_requested\"", r["reason"].toString())
            assertEquals("true", r["counts_as_failure"].toString())
            assertEquals("false", r["recoverable"].toString())
            assertEquals("\"schedule_refused_again\"", r["error"].toString())
            assertEquals((i + 3).toString(), r["refusedTimes"].toString())
            assertTrue(r["message"].toString().contains("every FRI"))
        }
        // 守卫按已有的不可恢复阶梯数:连着 3 次就叫停(原来拒绝不算失败,14 次都没拦住)
        val guards = ai.xianhuang.agent.core.guard.OperationGuards()
        val verdicts = (results + t.execute(Part.ToolCall("w5", "schedule_task", weekly), ActionPass()).content).map { guards.result("schedule_task", it) }
        assertTrue(verdicts.take(2).all { v -> v.none { it.code == "too_many_failures" } })
        assertEquals(ai.xianhuang.agent.core.guard.Severity.Stop, verdicts.last().single { it.code == "too_many_failures" }.severity)
        // 改成一次性的照常建
        val once = t.execute(Part.ToolCall("o", "schedule_task", """{"goal":"交房租","reminder":"该交房租了","at":"2099-12-18T10:00:00+08:00"}"""), ActionPass()).content
        assertEquals("true", once["scheduled"].toString())
        assertEquals(1, saved.size)
    }

    /** 反例:原因各不相同的拒绝不累计;别的任务的次数不带过来(每个任务清零见 AgentLoop)。 */
    @Test fun differentRefusalReasonsAreNotCapped() = runBlocking {
        val t = tools("记：周五交房租", mutableListOf())
        val calls = listOf(
            """{"goal":"交房租","repeatAt":"10:00","weekdays":["FRI"]}""",
            """{"goal":"交房租","repeatAt":"10:00","repeatTimes":["10:00"]}""",
            """{"goal":"交房租","repeatAt":"10:00","weekdays":["FRI"]}""",
            """{"goal":"交房租","repeatAt":"10:00","repeatTimes":["10:00"]}""",
        )
        for (c in calls) assertEquals("false", t.execute(Part.ToolCall("c", "schedule_task", c), ActionPass()).content["counts_as_failure"].toString())
        t.ctx.scheduleRefusals.clear()
        assertEquals("false", t.execute(Part.ToolCall("c", "schedule_task", calls[0]), ActionPass()).content["counts_as_failure"].toString())
    }

    @Test fun explicitRepeatStillCreatesARepeatingPlan() = runBlocking {
        for (words in listOf("每天早上8点和晚上9点提醒我吃药", "从明天开始每天早上8点和晚上9点提醒我吃药")) {
            val saved = mutableListOf<TriggerDefinition>()
            val r = tools(words, saved).execute(Part.ToolCall("r", "schedule_task",
                """{"goal":"提醒吃药","reminder":"该吃药了","repeatTimes":["08:00","21:00"],"repeatZone":"Asia/Shanghai"}"""), ActionPass()).content
            assertEquals(words, "true", r["scheduled"].toString())
            assertEquals("true", r["repeats"].toString())
            assertEquals(listOf("08:00", "21:00"), saved.single().calendarClocks())
        }
        val saved = mutableListOf<TriggerDefinition>()
        val weekly = tools("每周一早上9点提醒我交周报", saved).execute(Part.ToolCall("w", "schedule_task",
            """{"goal":"交周报","reminder":"交周报","repeatAt":"09:00","weekdays":["MON"]}"""), ActionPass()).content
        assertEquals("true", weekly["scheduled"].toString())
        assertEquals(listOf(1), saved.single().calendarDays)
    }
}
