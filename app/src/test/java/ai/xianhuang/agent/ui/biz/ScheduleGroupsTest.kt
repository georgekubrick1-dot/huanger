package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.followup.DeliveryFollowup
import ai.xianhuang.agent.core.trigger.MemoryTriggerStore
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.core.trigger.TriggerWindow
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.i18n.ChineseTexts
import java.time.ZoneId
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 安排页里同组的定时任务(外卖跟进的查单 + 问反馈)合成一张卡、整组删除;没有组的照旧。 */
class ScheduleGroupsTest {
    @get:Rule val texts = ChineseTexts()

    private val zone = ZoneId.systemDefault()
    private val now = ScheduleCopy.parse("2026-11-10 12:00")!!
    private val order = DeliveryFollowup.Order("com.sankuai.meituan", "美团", "老王面馆", now + 40 * 60_000L, orderId = "8899")
    private val followups = DeliveryFollowup.plan("c1", order, now, zone)
    private val group = followups.first().group!!
    private val water = TriggerDefinition("w", "c2", "提醒喝水", nextAtMs = now + 60 * 60_000L, reminderText = "喝水")

    @Test fun deliveryPlansMergeIntoOneTimelineCard() {
        assertEquals(2, followups.size)
        val data = PlanTimeline.build(followups + water, emptyList(), emptyList(), now, zone)
        val entries = data.days.single().entries
        assertEquals(2, entries.size)
        val g = (entries[0] as PlanEntry.Group).group
        assertEquals(group, g.group)
        assertEquals(listOf(DeliveryFollowup.checkId(group), DeliveryFollowup.feedbackId(group)), g.members.map { it.plan.id })
        // 位置按还开着的最早一条(查单)
        assertEquals(now + 35 * 60_000L, entries[0].atMs)
        assertEquals("外卖跟进 · 老王面馆", ScheduleGroups.title(g))
        assertEquals("查单 · 2026-11-10 12:35", ScheduleGroups.memberLine(g.members[0]).replace(Regex(" · 还没执行过$"), ""))
        assertEquals("问反馈", ScheduleGroups.memberLabel(g.members[1].plan))
        assertEquals("w", (entries[1] as PlanEntry.Schedule).plan.id)
    }

    /** 晃儿替用户发起的一轮在对话里给人看的那句:不露内部指令原文(0.6.13 实测显示了英文「Look-only follow-up of …」)。 */
    @Test fun systemNoteNamesTheFollowupWithoutTheInternalPrompt() {
        val check = followups.first { it.id.endsWith("#check") }
        val feedback = followups.first { it.id.endsWith("#feedback") }
        assertEquals("查看「老王面馆」的外卖进度", ScheduleGroups.systemNote("${check.id}:${check.nextAtMs}", check.goal))
        assertEquals("问问「老王面馆」吃得怎么样", ScheduleGroups.systemNote("${feedback.id}:${feedback.nextAtMs}", feedback.goal))
        assertEquals("按计划：每天早上看天气", ScheduleGroups.systemNote("t1:${now}", "每天早上看天气\n然后发我"))
        assertEquals("按计划：随便", ScheduleGroups.systemNote(null, "随便"))
    }

    /** 0.6.14 之前开始的跟进轮:内部指令记成了用户原话,对话里认出来换成跟进行;用户自己说的话不动。 */
    @Test fun legacyFollowupPromptIsRecognized() {
        val feedback = followups.first { it.id.endsWith("#feedback") }
        val check = followups.first { it.id.endsWith("#check") }
        assertEquals("问问「老王面馆」吃得怎么样", ScheduleGroups.legacyNote(feedback.goal))
        assertEquals("查看「老王面馆」的外卖进度", ScheduleGroups.legacyNote(check.goal))
        // 真机截图里的那段(没有 the)
        assertEquals("问问「黄焖鸡米饭(中城时代店)」吃得怎么样", ScheduleGroups.legacyNote(
            "Feedback follow-up of 黄焖鸡米饭(中城时代店) order in 淘宝闪购 (me.ele, order -, items 黄焖鸡小份 ×1, expected 16:20).\n- Cancelled or refunded: …"))
        assertEquals(null, ScheduleGroups.legacyNote("帮我点个黄焖鸡米饭"))
        assertEquals(null, ScheduleGroups.legacyNote("我说 Feedback follow-up of the 老王面馆 order in 美团 (x) 是什么意思"))
    }

    @Test fun titleFallsBackToOrderWhenShopIsUnreadable() {
        val plan = TriggerDefinition("delivery:me.ele:123#feedback", "c1", "问一下", now, group = "delivery:me.ele:123")
        val g = ScheduleGroup(plan.group!!, listOf(PlanEntry.Schedule(plan, null)))
        assertEquals("外卖跟进 · 123", ScheduleGroups.title(g))
    }

    @Test fun groupMovesToPastOnlyWhenAllMembersAreDone() {
        val check = followups[0].copy(enabled = false)
        val feedback = followups[1]
        val later = now + 50 * 60_000L
        val running = PlanTimeline.build(listOf(check, feedback), listOf(TriggerWindow(check.id, check.nextAtMs, check.nextAtMs,
            state = TriggerWindowState.Skipped)), emptyList(), later, zone)
        assertTrue(running.past.isEmpty())
        assertEquals(feedback.nextAtMs, running.days.single().entries.single().atMs)
        val done = PlanTimeline.build(listOf(check, feedback.copy(enabled = false)), emptyList(), emptyList(), now + 200 * 60_000L, zone)
        assertTrue(done.days.isEmpty())
        assertEquals(1, done.past.size)
    }

    @Test fun rnSnapshotCarriesGroupsAndRemovesWholeGroup() {
        val store = MemoryTriggerStore(TriggerSnapshot(followups + water, emptyList()))
        val plans = RnPlans(
            read = { store.snapshot() }, exact = { true }, agenda = MemoryAgendaStore(emptyList()),
            changeEnabled = { _, _ -> }, delete = store::remove, changeTime = { _, _ -> }, executeNow = {},
            now = { now }, deleteGroup = { store.removeGroup(it) },
        )
        val o = plans.snapshot()
        val g = o["groups"]!!.jsonArray.single().jsonObject
        assertEquals(group, g["group"]!!.jsonPrimitive.content)
        assertEquals("外卖跟进 · 老王面馆", g["title"]!!.jsonPrimitive.content)
        val members = o["schedules"]!!.jsonArray.map { it.jsonObject }.filter { it["group"] != null }
        assertEquals(setOf("查单", "问反馈"), members.map { it["memberLabel"]!!.jsonPrimitive.content }.toSet())
        assertFalse(o["schedules"]!!.jsonArray.map { it.jsonObject }.single { it["id"]!!.jsonPrimitive.content == "w" }.containsKey("group"))
        // 进行中按卡数:一组算一张
        assertEquals("进行中 2", o["labels"]!!.jsonObject["running"]!!.jsonPrimitive.content)

        val after = plans.removeGroup(group)
        assertEquals(listOf("w"), after["schedules"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        assertTrue(after["groups"]!!.jsonArray.isEmpty())
    }
}
