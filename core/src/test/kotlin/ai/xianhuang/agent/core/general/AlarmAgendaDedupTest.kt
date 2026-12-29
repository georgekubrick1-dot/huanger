package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.AgendaBusinessKind
import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaReminder
import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.phone.systemActionTools
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 0.7.2 线上 c0a46013:14:58 的「拿衣服」日程和 15:00 的闹钟都留着。闹钟设好后,同一件事的闲晃日程连同提醒撤掉([AlarmAgendaDedup])。
 */
class AlarmAgendaDedupTest {
    private val zone = ZoneId.systemDefault()
    // 被测代码按系统时钟判「今天 / 明天」:基准要留在今天、又在现在之后,否则 22 点后跑 now+2h 跨到明天,「明天」判错(0.7.2.5 门禁 23:56 两次)。
    // 22 点后取今天 23:59 前的下一分钟;23:58 以后才跑的极少情况跳过(见 assumeTrue)。
    private val base: LocalDateTime = LocalDateTime.now(zone).withSecond(0).withNano(0).let { now ->
        val two = now.plusHours(2)
        if (two.toLocalDate() == now.toLocalDate()) two else now.plusMinutes(1)
    }
    @org.junit.Before fun notAtMidnight() = org.junit.Assume.assumeTrue("23:58 以后跳过(基准会跨日)", base.toLocalDate() == LocalDateTime.now(zone).toLocalDate() && base.hour * 60 + base.minute < 23 * 60 + 59)
    private fun ms(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()

    private class Plans(val plans: MutableList<TriggerDefinition> = mutableListOf()) : ScheduleAdmin {
        override fun list(threadId: String) = plans.toList()
        override fun all() = plans.toList()
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
        override fun remove(threadId: String, id: String) = plans.removeIf { it.id == id }
        override fun removeAny(id: String) = plans.removeIf { it.id == id }
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
    }
    private class Clock : ScreenPort by FakeScreen() {
        var ok = true
        val asked = mutableListOf<SystemAction>()
        override suspend fun systemAction(action: SystemAction): SystemActionResult {
            asked += action
            return if (ok) SystemActionResult(ActionResult.Ok(), "com.clock") else SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
        }
    }

    private fun item(id: String, title: String, at: LocalDateTime, thread: String = "c1", kind: AgendaBusinessKind = AgendaBusinessKind.TASK) =
        AgendaItem(id, thread, title = title, atMs = ms(at), createdAtMs = 0, businessKind = kind, reminderTriggerId = "t-$id")
    private fun plan(id: String, at: LocalDateTime, thread: String = "c1") =
        TriggerDefinition("t-$id", thread, "x", ms(at), reminderText = "x", group = AgendaReminder.group(id))

    private fun setAlarm(
        store: MemoryAgendaStore, plans: Plans, h: Int, m: Int, label: String?, said: List<String>, clock: Clock = Clock(),
        extra: String = "",
    ): JsonObject = runBlocking {
        val words = UserUtterances().also { u -> said.forEach { u.add(it) } }
        val args = buildString { append("""{"hour":$h,"minute":$m"""); label?.let { append(""","label":"$it"""") }; append(extra); append("}") }
        toolDispatcher(clock, conversationId = "c1", agendaStore = store, scheduleAdmin = plans, utterances = words)
            .execute(Part.ToolCall("x", "phone_set_alarm", args), ActionPass()).content
    }

    @Test fun theSameThingsAgendaReminderIsReplaced() {
        val at = base
        val store = MemoryAgendaStore(listOf(item("a", "拿衣服", at), item("b", "和王总开会", at.plusMinutes(2))))
        val plans = Plans(mutableListOf(plan("a", at), plan("b", at.plusMinutes(2))))
        val ring = at.plusMinutes(2)
        val r = setAlarm(store, plans, ring.hour, ring.minute, "拿衣服、烘衣服", listOf("40分钟后提醒我拿衣服。", "要定个闹钟提醒"))
        assertEquals("a", r["sameAgenda"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        // 0732 F6:工具只报出同一件事的日程,不替用户删(删由模型按用户的话走 plan_add delete)
        assertEquals("false", r["sameAgenda"]!!.jsonObject["removed"]!!.jsonPrimitive.content)
        assertEquals(listOf("a", "b"), store.all().map { it.id })
        assertEquals(listOf("t-a", "t-b"), plans.plans.map { it.id })
    }

    @Test fun keepsItWhenTheUserWantsBothOrNothingMatches() {
        val at = base
        fun fresh() = MemoryAgendaStore(listOf(item("a", "拿衣服", at))) to Plans(mutableListOf(plan("a", at)))
        // 用户说另外再加
        fresh().let { (s, p) -> assertNull(setAlarm(s, p, at.hour, at.minute, "拿衣服", listOf("另外再加个闹钟提醒我拿衣服"))["sameAgenda"]); assertEquals(1, s.all().size) }
        // 时间差太多
        fresh().let { (s, p) -> val far = at.plusMinutes(30); assertNull(setAlarm(s, p, far.hour, far.minute, "拿衣服", listOf("定个闹钟"))["sameAgenda"]); assertEquals(1, s.all().size) }
        // 说的是别的事
        fresh().let { (s, p) -> assertNull(setAlarm(s, p, at.hour, at.minute, "开会", listOf("定个闹钟提醒我开会"))["sameAgenda"]); assertEquals(1, s.all().size) }
        // 闹钟没设上:原日程不动
        fresh().let { (s, p) -> val c = Clock().also { it.ok = false }; setAlarm(s, p, at.hour, at.minute, "拿衣服", listOf("定个闹钟"), c); assertEquals(1, s.all().size); assertEquals(1, p.plans.size) }
    }

    @Test fun otherConversationsAndOrdersAreNotTouched() {
        val at = base
        val store = MemoryAgendaStore(listOf(item("a", "拿衣服", at, thread = "c2"), item("o", "拿衣服 干洗店取件", at, kind = AgendaBusinessKind.ORDER)))
        val r = setAlarm(store, Plans(), at.hour, at.minute, "拿衣服", listOf("定个闹钟提醒我拿衣服"))
        assertNull(r["sameAgenda"])
        assertEquals(2, store.all().size)
    }

    @Test fun instantRemindersPreloadTheAlarmTool() {
        assertEquals(listOf("phone_set_alarm"), systemActionTools("40分钟后提醒我拿衣服。"))
        assertEquals(listOf("phone_set_alarm"), systemActionTools("半小时后叫我关火"))
        assertTrue(systemActionTools("明天下午三点开会提醒我").isEmpty())
        assertFalse("phone_set_alarm" in systemActionTools("帮我记一下明天的日程：3 点开会"))
    }

    /*
     * 0.7.2.1 回归 P1:01:58 说「明天上午 9 点提醒我交电费」(日程 11-23 09:00),再说「改成闹钟吧」,
     * 系统闹钟只能定到下一个 09:00(11-22),日程提醒还被撤了。定不到那天就不定、日程不动。
     */
    private val tomorrow get() = base.plusDays(1)
    private fun bill() = MemoryAgendaStore(listOf(item("a", "交电费", tomorrow))) to Plans(mutableListOf(plan("a", tomorrow)))
    private val said = listOf("明天上午 9 点提醒我交电费", "改成闹钟吧")

    @Test fun anAlarmForTomorrowWithDateIsRefused() {
        val (s, p) = bill(); val c = Clock()
        val r = setAlarm(s, p, base.hour, base.minute, "交电费", said, c, ""","date":"${tomorrow.toLocalDate()}"""")
        assertEquals("alarm_wrong_day", r["error"]!!.jsonPrimitive.content)
        assertTrue(r["message"]!!.jsonPrimitive.content, "${tomorrow.toLocalDate()}" in r["message"]!!.jsonPrimitive.content)
        assertTrue(c.asked.isEmpty())
        assertEquals(listOf("a"), s.all().map { it.id }); assertEquals(listOf("t-a"), p.plans.map { it.id })
    }

    @Test fun withoutDateATomorrowAgendaOfTheSameThingBlocksIt() {
        val (s, p) = bill(); val c = Clock()
        val r = setAlarm(s, p, base.hour, base.minute, null, said, c)
        assertEquals("alarm_wrong_day", r["error"]!!.jsonPrimitive.content)
        assertTrue(c.asked.isEmpty())
        assertEquals(listOf("a"), s.all().map { it.id }); assertEquals(listOf("t-a"), p.plans.map { it.id })
        // 用户说也留着:定错日期的闹钟照样不定
        val (s2, p2) = bill(); val c2 = Clock()
        assertEquals("alarm_wrong_day", setAlarm(s2, p2, base.hour, base.minute, "交电费", listOf("明天 9 点提醒我交电费", "另外再加个闹钟"), c2)["error"]!!.jsonPrimitive.content)
        assertTrue(c2.asked.isEmpty()); assertEquals(1, s2.all().size)
    }

    @Test fun withoutDateAndWithoutAnAgendaItemTheUsersTomorrowStillBlocksIt() {
        // 0.7.2.1 魅族回归:模型没带 date,日程里也没有同名的那条(标题对不上),用户却说过「明天」
        val s = MemoryAgendaStore(emptyList()); val p = Plans(mutableListOf()); val c = Clock()
        val r = setAlarm(s, p, base.hour, base.minute, "起床", listOf("明天早上叫我起床", "改成闹钟吧"), c)
        assertEquals("alarm_wrong_day", r["error"]!!.jsonPrimitive.content)
        assertTrue(c.asked.isEmpty())
    }

    @Test fun tomorrowNineIsNotReachedWithARepeatingAlarm() {
        // 0.7.2.1 荣耀回归问题 8:「明天 9 点」→「改成闹钟吧」,模型定成每周一 09:00 重复来凑
        val (s, p) = bill(); val c = Clock()
        val r = setAlarm(s, p, 9, 0, "交电费", said, c, ""","days":["MON"]""")
        assertEquals("alarm_repeat_not_asked", r["error"]!!.jsonPrimitive.content)
        assertTrue(c.asked.isEmpty())
        assertEquals(listOf("a"), s.all().map { it.id })
        // 用户亲口要每周一:照常定
        val c2 = Clock()
        val ok = setAlarm(MemoryAgendaStore(emptyList()), Plans(mutableListOf()), 9, 0, "交电费", listOf("每周一早上9点提醒我交电费，定个闹钟"), c2, ""","days":["MON"]""")
        assertTrue(ok.toString(), ok["error"] == null)
        assertEquals(1, c2.asked.size)
    }

    @Test fun laterTodayStillSetsAndReplaces() {
        val s = MemoryAgendaStore(listOf(item("a", "交电费", base))); val p = Plans(mutableListOf(plan("a", base))); val c = Clock()
        val r = setAlarm(s, p, base.hour, base.minute, "交电费", listOf("一会儿提醒我交电费", "改成闹钟吧"), c, ""","date":"${base.toLocalDate()}"""")
        assertEquals(1, c.asked.size)
        assertEquals("a", r["sameAgenda"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(1, s.all().size)
    }

    @Test fun repeatingAlarmsTheUserAskedForAreNotAffected() {
        val (s, p) = bill(); val c = Clock()
        val r = setAlarm(s, p, base.hour, base.minute, "交电费", listOf("明天上午 9 点提醒我交电费", "以后每周一周二都定个闹钟"), c, ""","days":["MON","TUE"]""")
        assertEquals(true, r["ok"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(1, c.asked.size); assertEquals(1, s.all().size)
    }
}
