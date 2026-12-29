package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * plan_add op=list_all:用户问「我这周有什么日程」时,看得到全账号没结束的日程(别的对话记的也算)、提醒和手机日历;
 * 只读,改动仍只限本对话的条目。
 */
class PlanAddListAllTest {
    private class Plans(val plans: MutableList<TriggerDefinition> = mutableListOf()) : ai.xianhuang.agent.core.trigger.ScheduleAdmin {
        override fun list(threadId: String) = plans.toList()
        override fun all() = plans.toList()
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
        override fun remove(threadId: String, id: String) = plans.removeIf { it.id == id }
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
    }

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private suspend fun call(store: AgendaStore, json: String, thread: String = "c1", plans: Plans? = null,
                             calendar: CalendarEventsPort? = null): JsonObject =
        toolDispatcher(FakeScreen(), conversationId = thread, agendaStore = store, scheduleAdmin = plans, calendarEvents = calendar)
            .execute(Part.ToolCall("x", "plan_add", json), ActionPass()).content

    private fun item(id: String, thread: String, title: String, at: String?, status: AgendaStatus = AgendaStatus.SCHEDULED) =
        AgendaItem(id, thread, title = title, atMs = at?.let { ms(it) }, createdAtMs = 0, status = status, done = status == AgendaStatus.DONE)

    private val window = """"from":"2099-11-20T00:00:00+08:00","to":"2099-11-27T00:00:00+08:00""""

    @Test fun seesItemsFromOtherConversationsWithinTheWindow() = runBlocking {
        val store = MemoryAgendaStore(listOf(
            item("a", "c1", "和王总开会", "2099-11-21T07:00:00Z"),
            item("b", "c2", "G584 武汉→北京西", "2099-11-22T00:15:00Z"),
            item("c", "c2", "待定的体检", null),
            item("d", "c3", "下个月的牙医", "2099-12-20T02:00:00Z"),
            item("e", "c3", "已经办完的", "2099-11-21T03:00:00Z", AgendaStatus.DONE),
            item("f", "c3", "取消了的", "2099-11-21T04:00:00Z", AgendaStatus.CANCELLED),
        ))
        store.add(item("g", "c3", "删了的", "2099-11-21T05:00:00Z")); store.remove("g")
        val r = call(store, """{"op":"list_all",$window}""")
        assertEquals(JsonPrimitive(true), r["ok"])
        val items = r["items"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("a", "b", "c"), items.map { it["id"]!!.jsonPrimitive.content })
        assertEquals(JsonPrimitive(true), items[0]["fromThisConversation"])
        assertEquals(JsonPrimitive(false), items[1]["fromThisConversation"])
        assertEquals(JsonPrimitive("c2"), items[1]["threadId"])
        // 本地时间按任务时区给(测试机时区不定,只核对有值)
        assertTrue(items[0]["atLocal"]!!.jsonPrimitive.content.startsWith("2099-11-2"))
        assertEquals(JsonNull, items[2]["atLocal"])
        assertNull(r["truncated"])
        // 没给手机日历端口(没权限):明确是 null,不是空数组
        assertEquals(JsonNull, r["systemCalendar"])
        // 普通 list 仍只看本对话
        assertEquals(1, call(store, """{"op":"list"}""")["items"]!!.jsonArray.size)
    }

    @Test fun defaultWindowIsTodayPlusSevenDaysAndUndatedItems() = runBlocking {
        val now = System.currentTimeMillis()
        val day = 24L * 3_600_000
        val store = MemoryAgendaStore(listOf(
            item("soon", "c2", "后天的事", Instant.ofEpochMilli(now + 2 * day).toString()),
            item("far", "c2", "半个月后", Instant.ofEpochMilli(now + 15 * day).toString()),
            item("old", "c2", "上周的", Instant.ofEpochMilli(now - 8 * day).toString()),
            item("open", "c2", "没定时间", null),
        ))
        val ids = call(store, """{"op":"list_all"}""")["items"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals(listOf("soon", "open"), ids)
    }

    @Test fun capsAtThirtyAndSaysTruncated() = runBlocking {
        val store = MemoryAgendaStore((0 until 35).map { i ->
            item("i$i", "c${i % 3}", "事情$i", Instant.ofEpochMilli(ms("2099-11-21T00:00:00Z") + i * 60_000L).toString())
        })
        val r = call(store, """{"op":"list_all",$window}""")
        assertEquals(30, r["items"]!!.jsonArray.size)
        assertEquals(JsonPrimitive(true), r["truncated"])
    }

    @Test fun includesStandaloneRemindersAndPhoneCalendarButNotCycleCare() = runBlocking {
        val store = MemoryAgendaStore(listOf(item("a", "c1", "和王总开会", "2099-11-21T07:00:00Z")))
        val plans = Plans(mutableListOf(
            // 挂在日程上的提醒:并到那条日程里,不另列
            TriggerDefinition("ra", "c1", "和王总开会", ms("2099-11-21T06:45:00Z"), reminderText = "和王总开会", group = AgendaReminder.group("a")),
            TriggerDefinition("r1", "c9", "每天查天气", ms("2099-11-22T00:00:00Z"), intervalMs = 24L * 3_600_000),
            TriggerDefinition("cyc", "c9", "经期关怀", ms("2099-11-22T01:00:00Z"), group = CycleCareFollowup.GROUP),
            TriggerDefinition("off", "c9", "停了的", ms("2099-11-22T02:00:00Z"), enabled = false),
        ))
        var asked: Pair<Long, Long>? = null
        val calendar: CalendarEventsPort = { from, to ->
            asked = from to to
            listOf(CalendarEventBrief("部门周会", ms("2099-11-24T02:00:00Z"), ms("2099-11-24T03:00:00Z"), location = "3楼会议室"))
        }
        val r = call(store, """{"op":"list_all",$window}""", plans = plans, calendar = calendar)
        val agendaItem = r["items"]!!.jsonArray.single().jsonObject
        assertEquals("提前15分钟提醒", agendaItem["reminder"]!!.jsonObject["label"]!!.jsonPrimitive.content)
        val reminders = r["reminders"]!!.jsonArray.map { it.jsonObject["triggerId"]!!.jsonPrimitive.content }
        assertEquals(listOf("r1"), reminders)
        assertFalse(r.toString().contains("经期"))
        val cal = r["systemCalendar"] as JsonArray
        assertEquals("部门周会", cal.single().jsonObject["title"]!!.jsonPrimitive.content)
        assertEquals(ms("2099-11-19T16:00:00Z") to ms("2099-11-26T16:00:00Z"), asked)
    }

    @Test fun listAllIsReadOnlyAndEditsWorkByIdAcrossConversations() = runBlocking {
        val store = MemoryAgendaStore(listOf(item("b", "c2", "G584 武汉→北京西", "2099-11-22T00:15:00Z")))
        val r = call(store, """{"op":"list_all",$window}""")
        assertEquals("b", r["items"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
        // list_all 本身只读;改动走 update/delete。合版后以 cycle-care(ea08fc72f)为准:按 id 可改别的对话记下的日程
        assertEquals("G584 武汉→北京西", store.get("b")!!.title)
        val update = call(store, """{"op":"update","id":"b","title":"改了"}""")
        assertEquals(update.toString(), JsonPrimitive(true), update["ok"])
        assertEquals("改了", store.get("b")!!.title)
        assertEquals("c2", store.get("b")!!.threadId)
        // from 晚于 to:参数错
        assertEquals(JsonPrimitive(false), call(store, """{"op":"list_all","from":"2099-11-27T00:00:00+08:00","to":"2099-11-20T00:00:00+08:00"}""")["ok"])
    }
}
