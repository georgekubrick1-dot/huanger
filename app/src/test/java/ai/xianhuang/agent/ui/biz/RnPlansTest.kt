package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.trigger.MemoryTriggerStore
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.core.trigger.rescheduledTo
import ai.xianhuang.agent.i18n.ChineseTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** RN 安排页经原生桥的读写(RnPlans):整份安排的形状与文字、开关 / 立即执行 / 改时间 / 删除、记下的事,和失败时给的话。 */
class RnPlansTest {
    @get:Rule val texts = ChineseTexts()

    // 改时间按手机时区解析,日历计划也用手机时区,跑在哪个时区都一样
    private val zone = java.time.ZoneId.systemDefault().id
    private val now = ScheduleCopy.parse("2026-11-08 10:00")!!
    private val store = MemoryTriggerStore(TriggerSnapshot(
        listOf(
            TriggerDefinition("t1", "c1", "看天气", nextAtMs = now + 3_600_000, calendarTime = "11:00", calendarZone = zone),
            TriggerDefinition("t2", "c2", "提醒喝水", nextAtMs = now - 60_000, enabled = false, reminderText = "喝水"),
        ),
        listOf(TriggerWindow("t2", now - 60_000, now - 60_000, state = TriggerWindowState.Delivered)),
    ))
    private val agenda = MemoryAgendaStore(listOf(
        AgendaItem("a1", "c3", title = "G1234 上海→北京", atMs = now + 7_200_000, place = "虹桥站", kind = AgendaKind.Ticket, createdAtMs = now),
    ))
    private var exact = false
    private val ran = mutableListOf<String>()
    private val plans = RnPlans(
        read = { store.snapshot() },
        exact = { exact },
        agenda = agenda,
        changeEnabled = { id, on -> store.get(id)?.let { store.upsert(it.copy(enabled = on)) } },
        delete = store::remove,
        changeTime = { id, at -> store.get(id)?.let { store.upsert(it.rescheduledTo(at)) } },
        executeNow = { id -> if (id == "t2") error("这条任务仍在执行") else ran += id },
        now = { now },
    )

    private fun schedules(o: JsonObject) = o["schedules"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun businessSnapshotPreservesPendingTimeExpiryAndConflict() {
        agenda.add(AgendaItem("coupon", "c3", title = "餐券", createdAtMs = now,
            businessKind = ai.xianhuang.agent.core.agenda.AgendaBusinessKind.ORDER,
            status = ai.xianhuang.agent.core.agenda.AgendaStatus.READY_TO_USE,
            expiresAtMs = now - 1, amountCents = 1601,
            syncState = ai.xianhuang.agent.core.agenda.AgendaSyncState.CONFLICT))
        val a = plans.snapshot()["agenda"]!!.jsonArray.map { it.jsonObject }.first { it.str("id") == "coupon" }
        assertTrue(a["atMs"] is kotlinx.serialization.json.JsonNull)
        assertEquals("READY_TO_USE", a.str("status"))
        assertEquals("CONFLICT", a.str("syncState"))
        assertEquals(now - 1, a["expiresAtMs"]!!.jsonPrimitive.long)
        assertEquals("ORDER", a.str("businessKind"))
        assertEquals("时间待定", a.str("when"))
        assertFalse(a.containsKey("payUrl"))
        plans.markAgendaDone("coupon")
        assertEquals(ai.xianhuang.agent.core.agenda.AgendaSyncState.PENDING, agenda.get("coupon")!!.syncState)
    }

    // 0.6.14 RC1 vivo X60:在安排页删提醒,同一轮记的同名安排也一起删
    @Test fun removingReminderAlsoRemovesItsSameRunAgendaItem() {
        store.upsert(TriggerDefinition("t3", "c3", "提醒用户取快递", nextAtMs = now + 60_000, reminderText = "该取快递啦", originRun = "r1"))
        agenda.add(AgendaItem("a2", "c3", runId = "r1", title = "取快递", atMs = now + 60_000, createdAtMs = now))
        plans.remove("t3")
        assertNull(store.get("t3"))
        assertNull(agenda.get("a2"))
        assertTrue(agenda.get("a1") != null)
    }

    @Test fun snapshotCarriesTheSameTextsAsTheComposePage() {
        val o = plans.snapshot()
        assertFalse(o["exact"]!!.jsonPrimitive.boolean)
        val (daily, once) = schedules(o)
        assertEquals("看天气", daily.str("title"))
        assertEquals("每天", daily.str("tag"))
        assertEquals("2026-11-08 11:00", daily.str("editTime"))
        assertTrue(daily.str("line"), daily.str("line").startsWith("每天 11:00 ($zone) · 下次 "))
        assertEquals("还没执行过", daily.str("last"))
        // 提醒用提醒原文当标题、删除确认用要做的事;做完的一次性不能再打开、上次已送达
        assertEquals("喝水", once.str("title"))
        assertEquals("提醒喝水", once.str("goal"))
        assertFalse(once["canToggle"]!!.jsonPrimitive.boolean)
        assertTrue(once["delivered"]!!.jsonPrimitive.boolean)
        assertEquals("仅一次 · 已完成", once.str("line"))
        assertTrue(once["tag"] is kotlinx.serialization.json.JsonNull)
        val a = o["agenda"]!!.jsonArray.single().jsonObject
        assertEquals("车票", a.str("kind"))
        assertEquals("ticket", a.str("kindKey"))
        assertEquals("虹桥站", a.str("place"))
        assertEquals(PlanTimeline.agendaWhen(agenda.all().single()), a.str("when"))
        assertEquals(now + 7_200_000, a["atMs"]!!.jsonPrimitive.long)
        val labels = o["labels"]!!.jsonObject
        assertEquals("进行中 1", labels.str("running"))
        assertEquals("已停用 1", labels.str("stopped"))
        assertEquals("立即执行", labels.str("runNow"))
        // 0.7.3.8:标题改成「到点提醒」,日程提醒、外卖跟进、定时任务都靠它
        assertEquals("到点提醒需要「闹钟和提醒」权限", labels.str("alarmTitle"))
        // 桥上传的是 JSON 文本,JS 那边 JSON.parse
        assertEquals(o, Json.parseToJsonElement(o.toString()))
    }

    @Test fun togglesRunsAndRemovesThroughTheExistingRuntime() {
        assertFalse(schedules(plans.setEnabled("t1", false)).first { it.str("id") == "t1" }["enabled"]!!.jsonPrimitive.boolean)
        plans.runNow("t1")
        assertEquals(listOf("t1"), ran)
        assertEquals(listOf("t2"), schedules(plans.remove("t1")).map { it.str("id") })
    }

    @Test fun failuresCarryTheMessageTheUserSees() {
        val busy = RnPlans.call { plans.runNow("t2") }
        assertEquals(RnPlans.FAILED, busy.code)
        assertEquals("这条任务仍在执行", busy.message)
        assertNull(busy.json)
        val blank = RnPlans.call { throw IllegalStateException("") }
        assertEquals("操作失败", blank.message)
        val ok = RnPlans.call { plans.snapshot() }
        assertNull(ok.code)
        assertTrue(ok.json!!.startsWith("{"))
    }

    @Test fun rescheduleNeedsAFutureTimeAndPreviewMatchesWhatIsSaved() {
        listOf("明天早上", "2026-11-08 09:59", "2026-11-08 10:00").forEach { v ->
            val r = RnPlans.call { plans.reschedule("t1", v) }
            assertEquals(v, RnPlans.BAD_TIME, r.code)
            assertEquals("请输入未来的有效时间", r.message)
            assertFalse(plans.preview("t1", v)["valid"]!!.jsonPrimitive.boolean)
        }
        assertEquals(now + 3_600_000, store.get("t1")!!.nextAtMs)

        val p = plans.preview("t1", "2026-11-09 07:30")
        assertTrue(p["valid"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("2026-11-09 07:30", "2026-11-10 07:30", "2026-11-11 07:30"), p["times"]!!.jsonArray.map { it.jsonPrimitive.content })
        val saved = schedules(plans.reschedule("t1", " 2026-11-09 07:30 ")).first { it.str("id") == "t1" }
        assertEquals("2026-11-09 07:30", saved.str("editTime"))
        assertEquals("07:30", store.get("t1")!!.calendarTime)
        // 没有这条计划:预览只说时间合法,不给几次
        assertEquals(0, plans.preview("nope", "2026-11-09 07:30")["times"]!!.jsonArray.size)
    }

    @Test fun agendaMarkDoneAndRemove() {
        val done = plans.markAgendaDone("a1")["agenda"]!!.jsonArray.single().jsonObject
        assertTrue(done["done"]!!.jsonPrimitive.boolean)
        assertTrue(agenda.get("a1")!!.done)
        assertEquals(0, plans.removeAgenda("a1")["agenda"]!!.jsonArray.size)
    }

    @Test fun planTabUsesNativeSuperAgendaWhileKeepingPlanConst() {
        assertNull(RnBizPages.forTab(BizTab.Plan))
        assertEquals("XhPlan", RnBizPages.PLAN)
    }

    @Test fun exactAlarmFlagFollowsTheSystem() {
        exact = true
        assertTrue(plans.snapshot()["exact"]!!.jsonPrimitive.boolean)
    }

    /** 「时间线 | 重复的」:页面报的切换写进 nav.planView、不重建页面;从外面切到「重复的」才换属性。 */
    @Test fun planViewSyncsBetweenPageAndNavigator() {
        val nav = BizNavigator(listOf(BizPage.Tab(BizTab.Plan)))
        val sync = RnPlanViewSync(nav.planView)
        val first = sync.props
        assertEquals(mapOf("view" to "Timeline", "seq" to 0), first)
        sync.reported("Repeating", nav)
        assertEquals(PlanView.Repeating, nav.planView)
        sync.observed(nav.planView)
        assertEquals(first, sync.props)
        sync.reported("nope", nav)
        assertEquals(PlanView.Repeating, nav.planView)

        sync.reported("Timeline", nav)
        sync.observed(nav.planView)
        // 通知打开旧的定时任务页:BizNavigator 换成安排页并切到「重复的」
        nav.start(BizPage.Schedules)
        sync.observed(nav.planView)
        assertEquals(mapOf("view" to "Repeating", "seq" to 1), sync.props)
    }
}
