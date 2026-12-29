package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlowRunner
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.vision.FRAME_A
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.vision.LocScreen
import ai.xianhuang.agent.core.vision.VisionService
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 给模型(或看图模型)看过的画面都要进运行记录:判分([RunJudge.pickImages])和 App 里的任务回看都只认媒体事件。
 * 12-24 荣耀经期 honor-hhealth-11-s3r30a1-102335(规则流走完 1 步作答)、Phigros vivo-phigros-1-s3r30a2-222620(phone_describe)
 * 的记录里一张图都没有,判分因此降成「未核实」。
 */
class ShownFramesRecordedTest {
    private class Saved : RunSink {
        val events = mutableListOf<RunEvent>()
        val pictures = LinkedHashMap<Int, ByteArray>()
        override fun event(e: RunEvent) { events += e }
        override fun media(mediaId: Int, png: ByteArray) { pictures[mediaId] = png }
        val media get() = events.filterIsInstance<RunEvent.Media>()
    }

    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    @Test fun routeReplayKeepsTheFrameItHandsBack() = runTest {
        val sink = Saved()
        val pages = Notes.screen()
        val screen = object : ScreenPort by pages { override suspend fun screenshotPng() = FRAME_A }
        val main = FakeModel(text("写好了,屏上有新笔记"))
        AgentLoop(main, toolDispatcher(screen, visionEnabled = true), "BASE", sink = sink, flags = SpeedFlags(replay = true),
            routes = RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["今天天气不错"]}""")), MemRoutes(Notes.route()), null)).run("在备忘录里写今天天气不错")
        // 主模型真的收到了一张图
        assertEquals(1, main.requests.first().flatMap { it.parts }.count { it is Part.Image })
        val m = sink.media.single()
        assertTrue(sink.pictures.getValue(m.mediaId).contentEquals(FRAME_A))
        assertEquals(listOf(m.mediaId), RunJudge.pickImages(sink.events, "屏上有新笔记"))
    }

    @Test fun ruleFlowKeepsTheFrameItHandsBack() = runTest {
        val sink = Events()
        val pages = Notes.screen()
        val screen = object : ScreenPort by pages { override suspend fun screenshotPng() = FRAME_A }
        val tools = toolDispatcher(screen, visionEnabled = true)
        val kept = mutableListOf<Pair<ByteArray, Place?>>()
        val rules = RuleTakeover(tools, ActionExecutor(tools, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink)), sink::event, { 0L },
            keepFrame = { png, place -> kept += png to place })
        rules.lastRead = JsonObject(mapOf("ok" to JsonPrimitive(true), "snapshotId" to JsonPrimitive("s1")))
        fun hb(reason: String, ok: Boolean) = RuleFlowRunner.Handback("honor.read.period", 4, listOf("生理周期·统计 读到：10月17日-11月2日 | 17 天"), reason, ok, "s1", emptyList())
        val history = mutableListOf<Message>()
        rules.handBack(history, hb("stop:read: 历史记录", true), "read_period")
        assertEquals(1, history.flatMap { it.parts }.count { it is Part.Image })
        assertTrue(kept.single().first.contentEquals(FRAME_A))
        // 没给模型图的(半路停下)也不记
        rules.handBack(mutableListOf(), hb("unexpected_page", false), "read_period")
        assertEquals(1, kept.size)
    }

    @Test fun descriptionKeepsTheFrameTheVisionModelSaw() = runTest {
        val sink = Saved()
        val vision = VisionService(FakeModel(text("[屏幕] 单曲 精选集")), JvmTestImageOps)
        val ask = ModelReply(listOf(Part.ToolCall("d1", "phone_describe", """{"task":"看第一个章节叫什么","reason":"读屏是空的"}""")), StopReason.ToolUse, null)
        val main = FakeModel(ask, text("第一个是「单曲 精选集」"))
        AgentLoop(main, toolDispatcher(LocScreen(emptyList(), FRAME_A), vision = vision), "BASE", sink = sink).run("Phigros 第一个章节叫什么")
        // 主模型只收到文字描述,图只进记录
        assertTrue(main.requests.last().flatMap { it.parts }.none { it is Part.Image })
        val m = sink.media.single()
        assertEquals(1, m.step)
        assertTrue(sink.pictures.getValue(m.mediaId).contentEquals(FRAME_A))
        assertEquals(m.mediaId, sink.events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "phone_describe" }.screenshotId)
        assertEquals(listOf(m.mediaId), RunJudge.pickImages(sink.events, "第一个是「单曲 精选集」"))
    }
}
