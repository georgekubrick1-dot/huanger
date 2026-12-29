package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.2.2 backlog:删用户自己刚建的日程、提醒不先问;别的对话、早先建的照旧先问(ADR 0030 不放宽)。
 * 以及 0.7.2.1 回归 rm:输入框旁无障碍名叫「删除按钮」的 × 是清空键,不进确认关卡;列表里的「删除按钮」照旧判删除。
 */
class OwnFreshDeleteTest {
    private class Asker : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return AskFirstChoice.Deny }
    }

    private val run = RunSpec(RunId("r1"), "改成闹钟", "c")
    private val now = System.currentTimeMillis()

    private fun item(id: String, thread: String = "c", runId: String? = null, ageMs: Long = 60_000) =
        AgendaItem(id = id, threadId = thread, runId = runId, title = "交电费", atMs = now + 86_400_000, createdAtMs = now - ageMs)

    private fun executor(store: MemoryAgendaStore? = null, admin: ScheduleAdmin? = null, asker: Asker) =
        ActionExecutor(toolDispatcher(FakeScreen(), conversationId = "c", runSpec = run, agendaStore = store, scheduleAdmin = admin), OperationGuards(), null, gate = {},
            recorder = ActionRecorder(RunSink.NONE), autonomous = true, askFirstConfirm = asker, askFirstGrants = AskFirstGrants.NONE)

    private fun error(o: ActionOutcome) = ((o as? ActionOutcome.Refused)?.content?.get("error") as? JsonPrimitive)?.content

    private suspend fun deleteAgenda(store: MemoryAgendaStore, id: String): Pair<ActionOutcome, Asker> {
        val asker = Asker()
        return executor(store, asker = asker).run(Part.ToolCall("d", "plan_add", """{"op":"delete","id":"$id"}"""), Origin.Model(1)) to asker
    }

    @Test fun deletingAnItemThisConversationJustAddedIsNotAsked() = runTest {
        val store = MemoryAgendaStore(listOf(item("a1")))
        val (out, asker) = deleteAgenda(store, "a1")
        assertTrue(asker.asked.isEmpty())
        assertTrue(out !is ActionOutcome.Refused)
    }

    @Test fun deletingAnItemThisRunAddedIsNotAskedEvenIfOlder() = runTest {
        val store = MemoryAgendaStore(listOf(item("a2", runId = "r1", ageMs = 3 * 3_600_000)))
        val (_, asker) = deleteAgenda(store, "a2")
        assertTrue(asker.asked.isEmpty())
    }

    @Test fun deletingAnOldItemOrOneFromAnotherConversationStillAsks() = runTest {
        for (it in listOf(item("b1", ageMs = 3 * 3_600_000), item("b2", thread = "other"))) {
            val store = MemoryAgendaStore(listOf(it))
            val (out, asker) = deleteAgenda(store, it.id)
            assertEquals(it.id, AskFirst.DELETE_REMINDER, asker.asked.single().category)
            assertEquals(Refusals.ASK_FIRST_DECLINED, error(out))
            assertNotNull(store.get(it.id))
        }
    }

    private fun admin(plan: TriggerDefinition, removed: MutableList<String>) = object : ScheduleAdmin {
        override fun list(threadId: String) = emptyList<TriggerDefinition>()
        override fun all() = listOf(plan)
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
        override fun remove(threadId: String, id: String): Boolean { removed += id; return true }
        override fun removeAny(id: String): Boolean { removed += id; return true }
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
    }

    @Test fun deletingAReminderThisRunScheduledIsNotAskedButOthersAre() = runTest {
        val mine = TriggerDefinition("t1", "c", "提醒交电费", now + 86_400_000, reminderText = "交电费", sourceRun = "r1")
        val removed = mutableListOf<String>(); val a1 = Asker()
        executor(admin = admin(mine, removed), asker = a1).run(Part.ToolCall("d", "schedule_task", """{"op":"delete","triggerId":"t1"}"""), Origin.Model(1))
        assertTrue(a1.asked.isEmpty())
        assertEquals(listOf("t1"), removed)

        val older = TriggerDefinition("t2", "c", "提醒喝水", now + 86_400_000, reminderText = "喝水", sourceRun = "r0")
        val removed2 = mutableListOf<String>(); val a2 = Asker()
        val out = executor(admin = admin(older, removed2), asker = a2).run(Part.ToolCall("d", "schedule_task", """{"op":"delete","triggerId":"t2"}"""), Origin.Model(1))
        assertEquals(1, a2.asked.size)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(out))
        assertTrue(removed2.isEmpty())
    }

    // ---- 检测器:「删除按钮」 ----

    private fun e(ref: String, role: String, name: String, b: List<Int>, clickable: Boolean = true, editable: Boolean = false) =
        UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, editable, false)

    private fun tap(ref: String, s: ScreenSnapshot) =
        IrreversibleDetector.classify(GateTarget.Tap, Json.parseToJsonElement("""{"ref":"$ref","snapshotId":"${s.snapshotId}"}""").jsonObject, s, s)

    @Test fun clearButtonNamedDeleteButtonBesideTheBoxIsAnEdit() {
        // 小米应用商店:AutoCompleteTextView 中心 x=484,× 中心 x=799,× 不在框的 bounds 里
        val s = ScreenSnapshot("m1", "com.xiaomi.market", listOf(
            e("@e1", "ImageView", "返回", listOf(0, 60, 80, 120)),
            e("@e2", "AutoCompleteTextView", "微信", listOf(190, 62, 778, 118), editable = true),
            e("@e3", "View", "删除按钮", listOf(780, 70, 818, 110)),
            e("@e4", "ImageView", "下载管理", listOf(900, 60, 980, 120)),
        ), 1080, 2400)
        assertNull(tap("@e3", s))
    }

    @Test fun deleteButtonOnAListRowStillCounts() {
        val s = ScreenSnapshot("m2", "com.example.notes", listOf(
            e("@e1", "EditText", "搜索笔记", listOf(40, 60, 900, 120), editable = true),
            e("@e2", "TextView", "购物清单", listOf(40, 400, 700, 460), clickable = false),
            e("@e3", "View", "删除按钮", listOf(880, 400, 960, 460)),
        ), 1080, 2400)
        assertNotNull(tap("@e3", s))
        // 「删除账号」「清空聊天记录」不受影响
        val acct = ScreenSnapshot("m3", "com.example", listOf(
            e("@e1", "EditText", "", listOf(40, 60, 900, 120), editable = true),
            e("@e2", "Button", "删除账号按钮", listOf(905, 62, 975, 118)),
        ), 1080, 2400)
        assertNotNull(tap("@e2", acct))
    }
}
