package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 0.7.3.7 G3(R4-11 m):回车只有在明确的会话输入框里才计进每日私信配额(和不可逆账本同一口径);
 * QQ 浏览器地址栏一类焦点不明的回车以前被记成私信,一天累计 154 条触发配额确认。会话输入框里的回车照旧计。
 */
class EnterQuotaTest {
    private class Page(val pkg: String, val shown: List<UiElement>) : ScreenPort by FakeScreen() {
        val keys = mutableListOf<Int>()
        override suspend fun snapshot() = ScreenSnapshot("s1", pkg, shown, 1080, 2400)
        override suspend fun peek() = snapshot()
        override suspend fun pressKey(keyCode: Int): ActionResult { keys += keyCode; return ActionResult.Ok(changed = true) }
    }

    private class Counting : ActionQuota {
        val done = mutableListOf<Pair<String, SocialKind>>()
        override fun state(site: String, kind: SocialKind) = QuotaState.Ok
        override fun done(site: String, kind: SocialKind) { done += site to kind }
    }

    private suspend fun enter(page: Page): Counting {
        val quota = Counting()
        val tools = toolDispatcher(page)
        val sink = object : RunSink { override fun event(e: RunEvent) {} }
        val ex = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = ActionRecorder(sink, { 0L }), autonomous = true,
            provenance = RunProvenance(RunOrigin.Ui, Attendance.Present), quota = quota)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        ex.run(Part.ToolCall("k", "phone_press_key", """{"key":"KEYCODE_ENTER"}"""), Origin.Model(1))
        return quota
    }

    @Test fun addressBarEnterIsNotCountedAsAMessage() = runTest {
        val bar = Page("com.tencent.mtt", listOf(UiElement("@e1", "android.widget.EditText", "m.example.com", 500, 150, listOf(100, 40, 900, 90), null,
            clickable = true, editable = true, scrollable = false, focused = true)))
        val q = enter(bar)
        assertEquals(listOf(66), bar.keys)
        assertEquals(emptyList<Pair<String, SocialKind>>(), q.done)
    }

    /** 照计:会话输入框里的回车是发了一条私信。 */
    @Test fun chatEnterIsStillCounted() = runTest {
        val chat = Page("com.tencent.mm", listOf(UiElement("@e1", "android.widget.EditText", "", 500, 2300, listOf(0, 900, 800, 999), "com.chat:id/chat_input",
            clickable = true, editable = true, scrollable = false, focused = true)))
        val q = enter(chat)
        assertEquals(listOf("com.tencent.mm" to SocialKind.Message), q.done)
    }
}
