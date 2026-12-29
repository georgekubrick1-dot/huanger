package ai.xianhuang.agent.core.agent

import org.junit.Assert.*
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch

/** 0.7.1.2 问题 1:界面是中文、旁白写成英文时显示工具说法,不重问模型;英文界面不过滤。 */
class NarrationLanguageTest {
    private val zh = "Simplified Chinese"

    @Test fun englishNarrationUnderChineseUiIsReplacedByTheToolLabel() {
        val t = "Opening Taobao to search for the tissue the user asked for"
        assertTrue(NarrationLanguage.foreign(t, zh))
        assertEquals("打开 App", NarrationLanguage.shown(t, zh, "打开 App"))
        assertEquals("没有工具说法时不显示", "", NarrationLanguage.shown(t, zh, null))
    }

    @Test fun chineseNarrationAndQuotedProductNamesStay() {
        for (t in listOf("我先打开淘宝搜纸巾", "找到了「Vinda Super Soft Tissue」，看看价格", "点「Buy now」进下单页", "OK")) {
            assertFalse(t, NarrationLanguage.foreign(t, zh))
            assertEquals(t, NarrationLanguage.shown(t, zh, "点击"))
        }
    }

    @Test fun englishUiOrEnglishUserIsNotFiltered() {
        val t = "Opening Taobao to search for tissues"
        assertFalse(NarrationLanguage.foreign(t, "English"))
        assertFalse("用户自己用英文说的", NarrationLanguage.foreign(t, zh, "please buy me some tissues on taobao"))
        assertTrue("没给界面语言按默认简体中文", NarrationLanguage.foreign(t, null))
    }

    @Test fun loopShowsTheToolLabelAndNeverRecordsTheEnglishNarration() = runTest {
        val events = mutableListOf<RunEvent>()
        val states = mutableListOf<TaskState>()
        val main = FakeModel(
            ModelReply(listOf(Part.Text("Opening Taobao to search for the tissue"), Part.ToolCall("l1", "phone_launch_app", """{"package":"com.taobao.taobao"}""")), StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("打开了淘宝"),
        )
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } },
            streamReplies = true, replyLanguage = zh)
        val job = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { l.state.collect { states += it } }
        l.run("打开淘宝")
        job.cancel()
        val narrations = states.filterIsInstance<TaskState.Running>().mapNotNull { it.narration }
        assertTrue(narrations.toString(), narrations.none { "Opening" in it } && "打开 App" in narrations)
        val body = events.filterIsInstance<RunEvent.BodyMessage>().map { it.text }
        assertTrue(body.toString(), body.none { "Opening" in it })
    }
}
