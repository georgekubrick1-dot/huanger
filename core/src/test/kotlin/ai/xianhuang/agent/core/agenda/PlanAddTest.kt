package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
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

/** plan_add:把办成的带时间的事记进安排;去重;按 id 能动安排页的任一条。 */
class PlanAddTest {
    private fun tools(store: AgendaStore?, thread: String? = "c1") = toolDispatcher(FakeScreen(), conversationId = thread, agendaStore = store)
    private suspend fun call(store: AgendaStore, json: String, thread: String = "c1") =
        tools(store, thread).execute(Part.ToolCall("x", "plan_add", json), ActionPass()).content

    @Test fun addsWithTimezoneAndDeduplicates() = runBlocking {
        val store = MemoryAgendaStore()
        val first = call(store, """{"title":"G1234 上海→北京 二等座 12车05F","at":"2026-11-12T15:00:00+08:00","place":"上海虹桥站","kind":"ticket"}""")
        assertEquals(JsonPrimitive(true), first["added"])
        val item = store.all().single()
        assertEquals(Instant.parse("2026-11-12T07:00:00Z").toEpochMilli(), item.atMs)
        assertEquals(AgendaKind.Ticket, item.kind)
        assertEquals("上海虹桥站", item.place)
        assertEquals("c1", item.threadId)
        // 同一对话同标题同时间:返回已有的 id,不再加
        val again = call(store, """{"title":"G1234 上海→北京 二等座 12车05F","at":"2026-11-12T07:00:00Z"}""")
        assertEquals(JsonPrimitive(false), again["added"])
        assertEquals(first["id"], again["id"])
        assertEquals(1, store.all().size)
        // 别的对话里同样的一件(看了两次携程):不再建,告诉模型已有的那条;用户说是另一单才建(0.6.18.4)
        val other = call(store, """{"title":"G1234 上海→北京 二等座 12车05F","at":"2026-11-12T07:00:00Z"}""", thread = "c2")
        assertEquals(JsonPrimitive(true), other["duplicate"])
        assertEquals(JsonPrimitive(false), other["sameConversation"])
        assertEquals(1, store.all().size)
        call(store, """{"title":"G1234 上海→北京 二等座 12车05F","at":"2026-11-12T07:00:00Z","allowDuplicate":true}""", thread = "c2")
        assertEquals(2, store.all().size)
    }

    @Test fun sameTrainFromTwoCtripLooksIsOneItem() = runBlocking {
        val store = MemoryAgendaStore()
        call(store, """{"title":"G584 武汉→北京西 二等座","at":"2026-11-20T08:15:00+08:00","kind":"ticket","sourceApp":"携程"}""", thread = "a")
        // 第二次换了说法、没写座位,时间也按页面写成发车前的检票时间
        val again = call(store, """{"title":"携程火车票 G584 武汉-北京西","at":"2026-11-20T07:55:00+08:00","kind":"ticket","sourceApp":"携程"}""", thread = "b")
        assertEquals(JsonPrimitive(true), again["duplicate"])
        // 0732 F4:重复没加,ok 为 false 且不算失败
        assertEquals(JsonPrimitive(false), again["ok"])
        assertEquals(JsonPrimitive(false), again["counts_as_failure"])
        assertEquals(1, store.all().size)
        // 同一订单号也算同一件
        call(store, """{"title":"酒店 汉口 1 晚","at":"2026-11-20T14:00:00+08:00","sourceApp":"携程","sourceOrderNo":"CT123"}""", thread = "a")
        assertEquals(JsonPrimitive(true), call(store, """{"title":"全季酒店入住","at":"2026-11-20T15:00:00+08:00","sourceApp":"携程","sourceOrderNo":"CT123"}""", thread = "b")["duplicate"])
        // 同一车次换一天、别的车次同一天,都是另一件
        assertEquals(JsonPrimitive(true), call(store, """{"title":"G584 武汉→北京西","at":"2026-11-21T08:15:00+08:00"}""", thread = "b")["added"])
        assertEquals(JsonPrimitive(true), call(store, """{"title":"G586 武汉→北京西","at":"2026-11-20T09:15:00+08:00"}""", thread = "b")["added"])
        // 取消了的不挡新的
        val cancelled = store.all().first { it.title.startsWith("G586") }
        store.update(cancelled.id) { it.copy(status = AgendaStatus.CANCELLED) }
        assertEquals(JsonPrimitive(true), call(store, """{"title":"G586 武汉→北京西","at":"2026-11-20T09:15:00+08:00"}""", thread = "c")["added"])
    }

    @Test fun dedupMatchesWordingButNotDifferentThings() {
        assertTrue(AgendaDedup.similar("打车去中山公园（滴滴出租车）", "打车去中山公园"))
        assertFalse(AgendaDedup.similar("海底捞 4 人", "西贝 2 人"))
        assertEquals(setOf("G584"), AgendaDedup.codes("携程 G584 2026年11月20日 1205"))
        assertEquals(setOf("CA1234", "3U8888"), AgendaDedup.codes("CA1234 转 3U8888"))
    }

    @Test fun refusesTimeWithoutZoneAndMissingTitle() = runBlocking {
        val store = MemoryAgendaStore()
        val local = call(store, """{"title":"给妈妈打电话","at":"2026-11-12T15:00:00"}""")
        assertEquals(JsonPrimitive(false), local["ok"])
        val noTitle = call(store, """{"at":"2026-11-12T15:00:00+08:00"}""")
        assertEquals(JsonPrimitive(false), noTitle["ok"])
        val badKind = call(store, """{"title":"x","at":"2026-11-12T15:00:00+08:00","kind":"flight"}""")
        assertEquals(JsonPrimitive(false), badKind["ok"])
        val backwards = call(store, """{"title":"x","at":"2026-11-12T15:00:00+08:00","end":"2026-11-12T14:00:00+08:00"}""")
        assertEquals(JsonPrimitive(false), backwards["ok"])
        assertTrue(store.all().isEmpty())
    }

    @Test fun listUpdateDoneDeleteAcrossConversationsById() = runBlocking {
        val store = MemoryAgendaStore()
        val id = call(store, """{"title":"海底捞 4 人","at":"2026-11-10T18:00:00+08:00","kind":"booking"}""")["id"]!!.jsonPrimitive.content
        val listed = call(store, """{"op":"list"}""")["items"]!!.jsonArray
        assertEquals(id, listed.single().jsonObject["id"]!!.jsonPrimitive.content)
        val otherConversation = call(store, """{"op":"list"}""", thread = "c2")
        assertTrue(otherConversation["items"]!!.jsonArray.isEmpty())
        assertEquals(JsonPrimitive("current_conversation"), otherConversation["scope"])
        val guidance = otherConversation["guidance"]!!.jsonPrimitive.content
        assertTrue(guidance.contains("current conversation"))
        assertTrue(guidance.contains("scope=all"))
        assertFalse(otherConversation.toString().contains("海底捞"))
        assertNull(call(store, """{"op":"list"}""")["guidance"])
        // 0.7.1.2「晃儿要能完全控制日程」:scope=all 列出整个安排页,别的对话按 id 也能改
        val all = call(store, """{"op":"list","scope":"all"}""", thread = "c2")["items"]!!.jsonArray.single().jsonObject
        assertEquals(id, all["id"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), all["thisConversation"])
        val fromOther = call(store, """{"op":"update","id":"$id","note":"改自别的对话"}""", thread = "c2")
        assertEquals(JsonPrimitive(true), fromOther["changed"])
        assertEquals("c1", store.get(id)!!.threadId)
        assertEquals(JsonPrimitive("item_not_found"), call(store, """{"op":"done","id":"nope"}""", thread = "c2")["error"])
        val moved = call(store, """{"op":"update","id":"$id","at":"2026-11-10T19:00:00+08:00","note":"订单 123"}""")
        assertEquals(JsonPrimitive(true), moved["changed"])
        assertEquals(Instant.parse("2026-11-10T11:00:00Z").toEpochMilli(), store.get(id)!!.atMs)
        assertEquals("订单 123", store.get(id)!!.note)
        assertEquals("海底捞 4 人", store.get(id)!!.title)
        call(store, """{"op":"done","id":"$id"}""")
        assertTrue(store.get(id)!!.done)
        assertEquals(JsonPrimitive(true), call(store, """{"op":"delete","id":"$id"}""")["deleted"])
        assertNull(store.get(id))
    }

    @Test fun offeredOnlyWithStoreAndConversation() {
        val names = { d: ai.xianhuang.agent.core.tool.ToolDispatcher -> d.definitions().map { it.name } }
        assertTrue("plan_add" in names(tools(MemoryAgendaStore())))
        assertFalse("plan_add" in names(tools(null)))
        assertFalse("plan_add" in names(tools(MemoryAgendaStore(), thread = null)))
    }

    @Test fun usableVoucherHasNoInventedTimeAndRetainsExpiry() = runBlocking {
        val store = MemoryAgendaStore()
        val result = call(store, """{"title":"景区券","kind":"ORDER","status":"READY_TO_USE","at":null,"expiresAt":"2026-12-01T23:59:59+08:00","merchant":"景区","quantity":2,"amountCents":1600,"sourceOrderNo":"order-1"}""")
        assertEquals(JsonPrimitive(true), result["savedLocally"])
        assertEquals(JsonPrimitive("PENDING"), result["syncState"])
        val item = store.all().single()
        assertNull(item.atMs)
        assertEquals(AgendaStatus.READY_TO_USE, item.status)
        assertFalse(item.done)
        assertEquals(2, item.quantity)
        assertEquals("order-1", item.sourceOrderNo)
        assertEquals(Instant.parse("2026-12-01T15:59:59Z").toEpochMilli(), item.expiresAtMs)
        call(store, """{"op":"update","id":"${item.id}","at":"2026-11-20T10:00:00+08:00"}""")
        call(store, """{"op":"update","id":"${item.id}","at":null}""")
        assertNull(store.get(item.id)!!.atMs)
        call(store, """{"op":"complete","id":"${item.id}"}""")
        assertTrue(store.get(item.id)!!.done)
        assertEquals(JsonPrimitive(false), call(store, """{"op":"update","id":"${item.id}","status":"PAID"}""")["ok"])
    }

    @Test fun awaitingPaymentCannotBeCompletedAndUntimedVouchersAreSeparate() = runBlocking {
        val store = MemoryAgendaStore()
        call(store, """{"title":"券","status":"AWAITING_PAYMENT"}""")
        val id = store.all().single().id
        assertEquals(JsonPrimitive(false), call(store, """{"op":"complete","id":"$id"}""")["ok"])
        call(store, """{"title":"券","status":"READY_TO_USE"}""")
        assertEquals(2, store.all().size)
        call(store, """{"op":"update","id":"$id","status":"PAID"}""")
        assertFalse(store.get(id)!!.done)
    }

    @Test fun stableClientIdRetriesUntimedAndNeverResurrects() = runBlocking {
        val store = MemoryAgendaStore()
        val args = """{"clientId":"voucher-1","title":"券","status":"READY_TO_USE"}"""
        val first = call(store, args)
        assertEquals(JsonPrimitive(false), call(store, args)["added"])
        assertEquals(1, store.all().size)
        assertEquals(JsonPrimitive(false), call(store, args, "foreign")["ok"])
        call(store, """{"op":"delete","id":${first["id"]}}""")
        assertEquals(JsonPrimitive(false), call(store, args)["added"])
        assertTrue(store.all().isEmpty())
    }

    @Test fun differentExplicitIdsPreserveIdenticalTimedVouchers() = runBlocking {
        val store = MemoryAgendaStore()
        fun args(id: String) = """{"clientId":"$id","title":"券","at":"2026-12-01T12:00:00+08:00","status":"READY_TO_USE"}"""
        assertEquals(JsonPrimitive(true), call(store, args("voucher1"))["added"])
        assertEquals(JsonPrimitive(true), call(store, args("voucher2"))["added"])
        assertEquals(JsonPrimitive(false), call(store, args("voucher1"))["added"])
        assertEquals(2, store.all().size)
    }

    @Test fun memoryStoreKeepsIdentityOnUpdate() {
        val store = MemoryAgendaStore()
        val item = AgendaItem("a", "c1", null, "t", 1, createdAtMs = 5)
        store.add(item)
        val changed = store.update("a") { it.copy(id = "b", threadId = "c9", createdAtMs = 0, title = "u") }!!
        assertEquals(listOf("a", "c1", 5L, "u"), listOf(changed.id, changed.threadId, changed.createdAtMs, changed.title))
        assertNull(store.update("missing") { it })
        assertFalse(store.remove("missing"))
    }

    // ---- 一件事一条:提醒挂在日程上(组 agenda:<id>) ----
    private class Plans : ai.xianhuang.agent.core.trigger.ScheduleAdmin {
        val plans = mutableListOf<ai.xianhuang.agent.core.trigger.TriggerDefinition>()
        override fun list(threadId: String) = plans.toList()
        override fun all() = plans.toList()
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
        override fun remove(threadId: String, id: String) = plans.removeIf { it.id == id }
        override fun removeAny(id: String) = plans.removeIf { it.id == id }
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
        override fun removeGroup(threadId: String, group: String): Int {
            val n = plans.count { it.group == group }; plans.removeIf { it.group == group }; return n
        }
        override fun edit(threadId: String, id: String, change: (ai.xianhuang.agent.core.trigger.TriggerDefinition) -> ai.xianhuang.agent.core.trigger.TriggerDefinition): ai.xianhuang.agent.core.trigger.EditedSchedule? {
            val i = plans.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return null
            plans[i] = change(plans[i])
            return ai.xianhuang.agent.core.trigger.EditedSchedule(plans[i], ai.xianhuang.agent.core.trigger.Scheduled(true))
        }
    }

    private suspend fun callWithPlans(store: AgendaStore, plans: Plans, json: String) =
        toolDispatcher(FakeScreen(), conversationId = "c1", agendaStore = store, scheduleAdmin = plans,
            scheduleTrigger = { plans.plans += it; ai.xianhuang.agent.core.trigger.Scheduled(true) })
            .execute(Part.ToolCall("x", "plan_add", json), ActionPass()).content

    @Test fun reminderIsPartOfTheItemAndFollowsIt() = runBlocking {
        val store = MemoryAgendaStore(); val plans = Plans()
        val r = callWithPlans(store, plans, """{"title":"和王总开会","at":"2099-11-21T15:00:00+08:00","remindBeforeMinutes":15}""")
        val item = store.all().single()
        val plan = plans.plans.single()
        assertEquals("agenda:${item.id}", plan.group)
        assertEquals(plan.id, item.reminderTriggerId)
        assertEquals("和王总开会", plan.reminderText)
        assertEquals(Instant.parse("2099-11-21T06:45:00Z").toEpochMilli(), plan.nextAtMs / 60_000 * 60_000)
        assertEquals("提前15分钟提醒", r["reminder"]!!.jsonObject["label"]!!.jsonPrimitive.content)
        // 改时间:提醒按原来的提前量跟着挪
        callWithPlans(store, plans, """{"op":"update","id":"${item.id}","at":"2099-11-21T16:00:00+08:00"}""")
        assertEquals(1, plans.plans.size)
        assertEquals(Instant.parse("2099-11-21T07:45:00Z").toEpochMilli(), plans.plans.single().nextAtMs / 60_000 * 60_000)
        // 显式改提醒时刻(到点提醒)
        callWithPlans(store, plans, """{"op":"update","id":"${item.id}","remindAt":"2099-11-21T16:00:00+08:00"}""")
        assertEquals(Instant.parse("2099-11-21T08:00:00Z").toEpochMilli(), plans.plans.single().nextAtMs / 60_000 * 60_000)
        // 完成:提醒撤掉
        callWithPlans(store, plans, """{"op":"complete","id":"${item.id}"}""")
        assertTrue(plans.plans.isEmpty())
    }

    @Test fun deleteDropsReminderAndNoReminderMeansNoPlan() = runBlocking {
        val store = MemoryAgendaStore(); val plans = Plans()
        val id = callWithPlans(store, plans, """{"title":"拿烘干的衣服","at":"2099-11-21T15:50:00+08:00","remindBeforeMinutes":0}""")["id"]!!.jsonPrimitive.content
        assertEquals(1, plans.plans.size)
        callWithPlans(store, plans, """{"op":"delete","id":"$id"}""")
        assertTrue(plans.plans.isEmpty())
        // 没给提醒:只记日程
        val plain = callWithPlans(store, plans, """{"title":"体检","at":"2099-11-22T09:00:00+08:00"}""")
        assertTrue(plans.plans.isEmpty())
        assertNull(store.get(plain["id"]!!.jsonPrimitive.content)!!.reminderTriggerId)
        // 取消状态也撤
        val id2 = callWithPlans(store, plans, """{"title":"看牙","at":"2099-11-23T10:00:00+08:00","remindBeforeMinutes":30}""")["id"]!!.jsonPrimitive.content
        callWithPlans(store, plans, """{"op":"update","id":"$id2","status":"CANCELLED"}""")
        assertTrue(plans.plans.isEmpty())
        // remindAt=null 撤掉提醒、留着日程
        val id3 = callWithPlans(store, plans, """{"title":"交物业费","at":"2099-11-24T10:00:00+08:00","remindAt":"2099-11-24T10:00:00+08:00"}""")["id"]!!.jsonPrimitive.content
        assertEquals(1, plans.plans.size)
        callWithPlans(store, plans, """{"op":"update","id":"$id3","remindAt":null}""")
        assertTrue(plans.plans.isEmpty())
        assertNull(store.get(id3)!!.reminderTriggerId)
    }

    @Test fun withoutSchedulerItemIsSavedAndSaysNoReminder() = runBlocking {
        val store = MemoryAgendaStore()
        val r = call(store, """{"title":"和王总开会","at":"2099-11-21T15:00:00+08:00","remindBeforeMinutes":15}""")
        assertEquals(JsonPrimitive(true), r["added"])
        assertEquals(JsonPrimitive("reminder_unavailable"), r["reminderNotSet"])
    }
}
