package ai.xianhuang.agent.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import ai.xianhuang.agent.core.cap.calls.PhoneCallTask
import org.junit.Test
import java.io.File

/** 通话后的整理:模型输出怎么读、漏项怎么记、给人看的文档和给模型看的结果里有什么。示例都是虚构的。 */
class CallSummariesTest {
    private val questions = listOf("带过多少人的班组？", "库存盘点是本人负责吗？", "两周内能到岗吗？")

    @Test fun parsesAnswersInQuestionOrderAndMarksVagueOnesUnconfirmed() {
        val made = CallSummaries.parse("""整理如下：
            {"result":"completed","answers":[
              {"status":"answered","points":"带过 8 人","quote":"带过八个人"},
              {"status":"unconfirmed","points":"回答含糊","quote":"还行吧"},
              {"status":"answered","points":"能到岗","quote":"可以"}],
             "callee_questions":[{"question":"工作地点在哪里？","answered":true,"reply":"市区门店"},{"question":"","answered":false}],
             "follow_up":["核实库存盘点"],"conclusion":"两项已确认，一项未确认"}""", questions)!!
        assertEquals(CallRecord.COMPLETED, made.result)
        assertEquals(questions, made.summary.answers.map { it.question })
        assertEquals(listOf("answered", "unconfirmed", "answered"), made.summary.answers.map { it.status })
        assertEquals("还行吧", made.summary.answers[1].quote)
        assertEquals(1, made.summary.calleeQuestions.size)
        assertTrue(made.summary.calleeQuestions[0].answered)
        assertEquals(listOf("核实库存盘点"), made.summary.followUp)
        assertTrue(made.summary.generated)
    }

    @Test fun missingOrOddItemsBecomeUnconfirmed() {
        // 模型只给了一题、状态写了别的词:没有确切「answered」的一律未确认
        val made = CallSummaries.parse("""{"result":"??","answers":[{"status":"yes","points":"好像可以"}]}""", questions)!!
        assertEquals(CallRecord.CUT_OFF, made.result)
        assertEquals(3, made.summary.answers.size)
        assertTrue(made.summary.answers.all { it.status == CallAnswer.UNCONFIRMED })
        assertNull(CallSummaries.parse("整理不出来", questions))
        assertNull(CallSummaries.parse("{坏的", questions))
    }

    @Test fun inconvenientIsKept() {
        assertEquals(CallRecord.INCONVENIENT, CallSummaries.parse("""{"result":"inconvenient","answers":[]}""", questions)!!.result)
    }

    private fun record(summary: CallSummary, connected: Boolean = true, status: String = CallRecord.COMPLETED) = CallRecord(
        id = "20260101-100000-abcdef", number = "13800138000", startedAt = 1_000_000L, connectedAt = if (connected) 1_010_000L else null,
        endedAt = 1_100_000L, status = status, goal = "确认张同学的情况", questions = questions,
        transcript = if (connected) listOf(CallLine(CallLine.AI, "您好", 1), CallLine(CallLine.OTHER, "你好 | 请说", 2)) else emptyList(),
        summary = summary, recording = connected, summaryFile = "/workspace/calls/call-x.md")

    @Test fun toolResultCarriesAnswersButNoNumber() {
        val made = CallSummaries.parse("""{"result":"completed","answers":[{"status":"answered","points":"8 人"}],"conclusion":"好"}""", questions)!!
        val r = CallSummaries.result(record(made.summary)).toString()
        assertFalse("结果里不带号码", "13800138000" in r)
        assertTrue(""""durationSec":90""" in r)
        assertTrue(""""status":"unconfirmed"""" in r)
        assertTrue(""""recordingSaved":true""" in r)
        assertTrue(""""summaryFile":"/workspace/calls/call-x.md"""" in r)
    }

    @Test fun unansweredCallReportsEveryQuestionUnconfirmed() {
        val s = CallSummaries.unconfirmed(questions, "没有接通", "没有接通")
        val r = CallSummaries.result(record(s, connected = false, status = CallRecord.NO_ANSWER)).toString()
        assertTrue(""""connected":false""" in r)
        assertFalse("没接通不提示整理失败", "summaryNote" in r)
        assertEquals(3, Regex(""""status":"unconfirmed"""").findAll(r).count())
    }

    /** 0.7.3.20 真机:响铃时接管,模型看到 connected=false 就说「没有接通、通话已结束」。 */
    @Test fun takenOverSaysTheCallIsStillWithTheUser() {
        val s = CallSummaries.unconfirmed(listOf("两周内能到岗吗？"), "你接过去之前还没问到", "你接管了")
        val taken = CallSummaries.result(record(s, connected = false, status = CallRecord.TAKEN_OVER)).toString()
        assertTrue(taken, "It was not hung up" in taken && "nothing to redial" in taken)
        val missed = CallSummaries.result(record(s, connected = false, status = CallRecord.NO_ANSWER)).toString()
        assertFalse(missed, "took this call over" in missed)
    }

    @Test fun markdownShowsMaskedNumberAndUnconfirmed() {
        val made = CallSummaries.parse("""{"result":"completed","answers":[{"status":"answered","points":"8 人"},{"status":"unconfirmed","points":"含糊"}],
            "callee_questions":[{"question":"薪资多少？","answered":false}],"follow_up":["回复薪资"],"conclusion":"待核实"}""", questions)!!
        val md = CallSummaries.markdown(record(made.summary), "138****8000", "已问完")
        assertFalse("13800138000" in md)
        assertTrue("- 号码：138****8000" in md)
        assertTrue("| 2 | 库存盘点是本人负责吗？ | 未确认 | 含糊 | — |" in md)
        assertTrue("- 薪资多少？：未答，待回复" in md)
        assertTrue("## 需要人工跟进" in md)
        assertTrue("表格里的竖线要换掉", "对方：你好 | 请说" in md)
    }

    @Test fun historyKeepsRecordsAndDeletesThem() {
        val dir = File.createTempFile("calls", "").apply { delete(); mkdirs() }
        try {
            val h = CallHistory(dir, null)
            val made = CallSummaries.parse("""{"result":"completed","answers":[]}""", questions)!!
            val r = record(made.summary)
            h.save(r)
            assertEquals(r, h.get(r.id))
            assertEquals(listOf(r.id), h.list().map { it.id })
            assertNull("不合规的记录号不读文件", h.get("../x"))
            h.delete(r.id)
            assertTrue(h.list().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun markdownFollowsTheResultLanguage() {
        val r = record(CallSummary(listOf(CallAnswer(questions[0], CallAnswer.ANSWERED, "Eight people", "eight")), conclusion = "All confirmed.")).copy(language = PhoneCallTask.LANG_EN)
        val en = CallSummaries.markdown(r, "138****8000", "Completed", CallSummaries.Words.EN, "Assistant")
        assertTrue(en.startsWith("# Phone check result"))
        assertTrue(en.contains("- Conclusion: All confirmed."))
        assertTrue(en.contains("| 1 | ${questions[0]} | Confirmed | Eight people | eight |"))
        assertTrue(en.contains("Assistant: 您好"))
        assertTrue(en.contains("Other person: 你好 | 请说"))
        // 英文版里不该露出中文的固定说法
        assertFalse(Regex("电话确认结果|逐题结果|已确认 \\||通话转写|对方：").containsMatchIn(en))
        val zh = CallSummaries.markdown(r, "138****8000", "已问完")
        assertTrue(zh.contains("# 电话确认结果") && zh.contains("| 已确认 |") && zh.contains("对方：你好 | 请说"))
    }

    @Test fun resultLanguageFollowsTheUiLanguage() {
        assertSame(CallSummaries.Words.ZH, CallSummaries.Words.of("zh"))
        assertSame(CallSummaries.Words.EN, CallSummaries.Words.of("en"))
        assertSame(CallSummaries.Words.EN, CallSummaries.Words.of("ja"))
        assertSame(CallSummaries.Words.EN, CallSummaries.Words.of(null))
    }
}
