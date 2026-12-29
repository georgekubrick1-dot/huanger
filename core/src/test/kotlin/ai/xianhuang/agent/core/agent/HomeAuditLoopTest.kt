package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.uistate.HomeAudit
import ai.xianhuang.agent.core.uistate.SimLauncher
import ai.xianhuang.agent.core.uistate.SimPort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * 编辑过桌面的任务交回答前,引擎逐页重读、拿变动和回答对(ADR 0081 第四轮):没提到的退回一次,还没提到的由程序补在回答后面。
 * 假桌面每次拖动后自己把「丁」挪到第 5 排(模拟挤开别的图标)。
 */
class HomeAuditLoopTest {
    private fun pages() = mutableListOf(
        mutableMapOf((1 to 1) to "甲", (1 to 2) to "乙", (3 to 3) to "丙"),
        mutableMapOf((1 to 1) to "时钟", (1 to 2) to "丁", (2 to 1) to "戊", (4 to 4) to "己"),
    )
    private fun call(id: String, name: String, args: String) = ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)
    private val goal = "把桌面第 2 页的「时钟」挪到这一页最下面一排的空位上"
    private val drag = """{"from":"时钟","to":"r6c1"}"""

    private fun loop(model: FakeModel, port: SimPort, events: MutableList<RunEvent>): AgentLoop {
        val spec = RunSpec(RunId("r"), goal, "c", emptyList())
        return AgentLoop(model, toolDispatcher(port, runSpec = spec), "B", zone = ZoneOffset.UTC,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
    }
    private fun shove(sim: SimLauncher) { sim.pages[1].remove(1 to 2)?.let { sim.pages[1][5 to 2] = it } }
    private fun List<RunEvent>.audits() = filterIsInstance<RunEvent.State>().filter { it.name == "home_audit" }

    @Test fun unmentionedChangeIsBouncedOnceThenAppended() = runBlocking {
        val port = SimPort(SimLauncher(pages(), page = 2), onDrag = ::shove)
        val model = FakeModel(call("1", "phone_home_screen", "{}"), call("2", "phone_drag", drag),
            answerReply("已把「时钟」挪到第 2 页最下面一排。"), answerReply("已把「时钟」挪到第 2 页最下面一排,别的没动。"))
        val events = mutableListOf<RunEvent>()
        val end = loop(model, port, events).run(goal) as TaskState.Succeeded
        // 退回了一次:第 4 次请求里有那条提醒,点了名、给了从哪到哪
        assertEquals(4, model.requests.size)
        val notice = model.requests[3].flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.first { "home_screen_check" in it || "「丁」" in it && "moved" in it }
        assertTrue(notice, "「丁」 moved: p2 r1c2 -> p2 r5c2" in notice)
        // 第二次还是没说:事实清单接在回答后面,只列没说的那一样
        assertTrue(end.answer, end.answer.startsWith("已把「时钟」挪到第 2 页最下面一排,别的没动。"))
        assertTrue(end.answer, HomeAudit.HEAD in end.answer && "「丁」从第 2 页第 1 排第 2 格到了第 2 页第 5 排第 2 格" in end.answer)
        assertFalse(end.answer, "「时钟」从" in end.answer)
        assertEquals(3, events.audits().size)
    }

    @Test fun anAnswerThatNamesEveryChangeGoesStraightThrough() = runBlocking {
        val port = SimPort(SimLauncher(pages(), page = 2), onDrag = ::shove)
        val said = "已把「时钟」挪到第 2 页最下面一排;腾位置时「丁」从第 1 排挪到了第 5 排。"
        val model = FakeModel(call("1", "phone_home_screen", "{}"), call("2", "phone_drag", drag), answerReply(said))
        val events = mutableListOf<RunEvent>()
        val end = loop(model, port, events).run(goal) as TaskState.Succeeded
        assertEquals(said, end.answer)
        assertEquals(3, model.requests.size)
    }

    /** 退回后模型把它挪回去了:再核对时没有没说的,不补。 */
    @Test fun puttingItBackAfterTheBounceLeavesNothingToAppend() = runBlocking {
        var first = true
        val port = SimPort(SimLauncher(pages(), page = 2), onDrag = { if (first) shove(it); first = false })
        val model = FakeModel(call("1", "phone_home_screen", "{}"), call("2", "phone_drag", drag), answerReply("挪好了。"),
            call("3", "phone_drag", """{"from":"丁","to":"r1c2"}"""), answerReply("已把「时钟」挪到第 2 页最下面一排。"))
        val events = mutableListOf<RunEvent>()
        val end = loop(model, port, events).run(goal) as TaskState.Succeeded
        assertEquals("已把「时钟」挪到第 2 页最下面一排。", end.answer)
        assertEquals(2 to (1 to 2), port.sim.where("丁"))
    }

    /** 没编辑桌面的任务不翻页、不核对。 */
    @Test fun tasksThatDidNotEditTheHomeScreenAreNotAudited() = runBlocking {
        val port = SimPort(SimLauncher(pages(), page = 2))
        val model = FakeModel(call("1", "phone_home_screen", "{}"), answerReply("第 2 页有时钟、丁、戊、己。"))
        val events = mutableListOf<RunEvent>()
        val end = loop(model, port, events).run("看看我桌面第 2 页有哪些应用") as TaskState.Succeeded
        assertEquals("第 2 页有时钟、丁、戊、己。", end.answer)
        assertTrue(events.audits().isEmpty())
    }
}
