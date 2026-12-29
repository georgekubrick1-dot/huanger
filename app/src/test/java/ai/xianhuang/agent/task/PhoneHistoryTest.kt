package ai.xianhuang.agent.task

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.trace.TraceStore
import ai.xianhuang.agent.record.RunStore
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 「允许电脑查看历史记录」:手机上发起的对话读得到,别的对话、别的账号、第三方通知和密钥读不到。 */
class PhoneHistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val chats by lazy { ConversationStore(tmp.root.resolve("conversations")) }
    private val runs by lazy { RunStore(tmp.root, { null }, 30, { 1_780_000_000_000L }) { it } }
    private val traces by lazy { TraceStore(tmp.root.resolve("traces")) }
    private var on = true
    private fun history() = PhoneHistory({ chats }, { runs }, { traces }) { on }
    private fun JsonObject.turns() = getValue("turns").jsonArray.map { it.jsonObject }
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    @Test fun theSwitchIsReadOnEveryRequest() {
        val h = history()
        assertTrue(h.enabled); on = false; assertFalse(h.enabled)
    }

    @Test fun conversationsStartedOnThePhoneAreListedAndPaged() {
        repeat(24) { chats.append("phone", Turn("q$it", "a$it", "unverified")) }
        val h = history()
        assertEquals("phone", h.conversations(0, 20).getValue("conversations").jsonArray.single().jsonObject.str("id"))
        val recent = h.turns("phone", 0, 20)!!
        assertEquals("q4", recent.turns().first().str("goal"))
        assertEquals(20, recent.getValue("next_offset").jsonPrimitive.int)
        val older = h.turns("phone", 20, 20)!!
        assertEquals(listOf("q0", "q1", "q2", "q3"), older.turns().map { it.str("goal") })
        assertEquals(JsonNull, older["next_offset"])
        assertNull(h.turns("missing", 0, 20))
    }

    @Test fun aRunIsReadableOnlyThroughItsOwnConversation() {
        val run = runs.open("a task")
        run.event(RunEvent.TaskStarted(1, "a task", "model"))
        run.event(RunEvent.ToolResult(2, 1, "tool", """[{"password":"hunter2"}]""", null, 1))
        run.close()
        chats.append("phone", Turn("a task", "done", "unverified", runId = run.runId))
        chats.append("other", Turn("different", "done", "unverified"))
        val h = history()
        val first = h.run("phone", run.runId, 0, 1)!!
        assertTrue(first.getValue("record_available").jsonPrimitive.boolean)
        assertEquals(1, first.getValue("next_offset").jsonPrimitive.int)
        assertEquals("task_started", first.getValue("events").jsonArray.single().jsonObject.str("type"))
        val all = h.run("phone", run.runId, 0, 20)!!.toString()
        assertTrue(all.contains("password")); assertFalse(all.contains("hunter2"))
        assertNull(h.run("other", run.runId, 0, 20))
        assertNull(h.body("other", run.runId, "0123456789abcdef", 0, 3000))
        chats.delete("phone")
        assertNull(h.run("phone", run.runId, 0, 20))
    }

    @Test fun noticeTextStaysOnThePhone() {
        chats.append("talk", Turn("", "1. 微信 某人:明天来吗", "succeeded", runId = "notice:n1"))
        chats.append("talk", Turn("回个好的", "已回复", "succeeded"))
        assertEquals(listOf("", "已回复"), history().turns("talk", 0, 20)!!.turns().map { it.str("answer") })
    }

    @Test fun longTextIsMarkedAndNeverSplitsAnEmoji() {
        chats.append("phone", Turn("a".repeat(7_999) + "😀" + "b", "done", "unverified"))
        val t = history().turns("phone", 0, 20)!!.turns().single()
        assertTrue(t.getValue("text_truncated").jsonPrimitive.boolean)
        assertEquals("a".repeat(7_999), t.str("goal"))
    }
}
