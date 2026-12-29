package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.memory.memStore
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * 0.6.18.1 先看上下文再办:接任务时先读定位、安排里的行程、记忆,推断用户此刻和办事时在哪个城市。
 * 现场:用户说「去上海出差」,安排里有杭州→上海的车票,用户此刻不在武汉,晃儿却要把外卖送到武汉(记忆里的常住地)。
 */
class WhereaboutsTest {
    private val hour = 3_600_000L
    private val now = 1_800_000_000_000L
    private val zone = ZoneId.of("Asia/Shanghai")
    private val wuhanMemory = listOf("用户住在武汉", "常用收货地址：武汉市洪山区珞喻路 1037 号")
    private val hangzhouFix = "浙江省杭州市西湖区文三路 90 号"

    private fun ticket(title: String, at: Long, end: Long? = null, id: String = "t1", thread: String = "c-other") =
        AgendaItem(id, thread, title = title, atMs = at, endMs = end, kind = AgendaKind.Ticket, createdAtMs = now - 48 * hour)

    private fun hotel(title: String, place: String, at: Long, end: Long, id: String = "h1") =
        AgendaItem(id, "c-other", title = title, place = place, atMs = at, endMs = end, kind = AgendaKind.Booking, createdAtMs = now - 48 * hour)

    // ---- 纯推断 ----

    /** 用户的例子:安排里有明早杭州→上海的车票、定位在杭州、说「点外卖」→ 按杭州办,绝不用武汉。 */
    @Test fun userExampleDeliveryGoesToHangzhouNotWuhan() {
        val agenda = listOf(ticket("G7512 杭州东→上海虹桥 二等座 05车12F", now + 15 * hour, now + 16 * hour))
        val inf = Whereabouts.infer("帮我点个外卖", hangzhouFix, agenda, wuhanMemory, now)!!
        assertEquals("杭州", inf.locationCity)
        assertEquals("杭州", inf.agendaCity)
        assertEquals("杭州", inf.nowCity)
        assertEquals("杭州", inf.taskCity)
        assertFalse(inf.uncertain)
        assertTrue(inf.needsPlace)
        assertEquals("武汉", inf.homeCity)
        assertNotEquals("武汉", inf.taskCity)
        val text = Whereabouts.render(inf, zone)
        assertTrue(text, "Best guess for now: 杭州" in text)
        assertTrue(text, "杭州 → 上海" in text)
        // 记忆里的武汉只作常住地,明说不是此刻
        assertTrue(text, "not proof of where they are now" in text)
        assertTrue(text, "the home city in memory, a saved address in another city and the app's default city are not it" in text)
    }

    /** 同一例子没有定位:只按安排(下一段行程的出发地)也是杭州,不是武汉。 */
    @Test fun noLocationFallsBackToAgenda() {
        val agenda = listOf(ticket("G7512 杭州东→上海虹桥", now + 15 * hour))
        val inf = Whereabouts.infer("点外卖", null, agenda, wuhanMemory, now)!!
        assertNull(inf.locationCity)
        assertEquals("杭州", inf.nowCity)
        assertEquals(Whereabouts.NowSource.TripUpcoming, inf.nowSource)
        assertEquals("杭州", inf.taskCity)
        assertFalse(inf.uncertain)
        assertTrue(Whereabouts.render(inf, zone), "Do not request the permission" in Whereabouts.render(inf, zone))
    }

    /** 已经坐车到了上海(车票到达时间已过),没有定位:按上海办。 */
    @Test fun arrivedTripMeansDestination() {
        val agenda = listOf(ticket("G7512 杭州东→上海虹桥", now - 5 * hour, now - 4 * hour))
        val inf = Whereabouts.infer("附近有什么好吃的", null, agenda, wuhanMemory, now)!!
        assertEquals("上海", inf.nowCity)
        assertEquals(Whereabouts.NowSource.TripArrived, inf.nowSource)
    }

    /** 安排里订了上海的酒店、正在住:没有定位时按上海。 */
    @Test fun currentHotelStay() {
        val agenda = listOf(hotel("全季酒店 2 晚", "上海市黄浦区南京东路", now - 10 * hour, now + 30 * hour))
        val inf = Whereabouts.infer("帮我叫个车", null, agenda, wuhanMemory, now)!!
        assertEquals("上海", inf.nowCity)
        assertEquals(Whereabouts.NowSource.Stay, inf.nowSource)
    }

    /** 没有安排、只有定位:按定位。 */
    @Test fun noAgendaUsesLocation() {
        val inf = Whereabouts.infer("点外卖", hangzhouFix, emptyList(), wuhanMemory, now)!!
        assertEquals("杭州", inf.nowCity)
        assertEquals(Whereabouts.NowSource.Location, inf.nowSource)
        assertFalse(inf.uncertain)
    }

    /** 没有安排、也没有定位:读不到就保持现状(返回 null,什么都不注入、不问、不申请权限)。 */
    @Test fun nothingReadableKeepsCurrentBehaviour() {
        assertNull(Whereabouts.infer("点外卖", null, emptyList(), wuhanMemory, now))
        // 过期太久或太远的行程说明不了此刻
        assertNull(Whereabouts.infer("点外卖", null, listOf(ticket("杭州→上海", now - 30 * 24 * hour)), wuhanMemory, now))
        // 没有城市的安排条目不算
        assertNull(Whereabouts.infer("点外卖", null, listOf(ticket("周会", now + hour)), wuhanMemory, now))
    }

    /** 定位和安排冲突:定位在杭州,但安排说昨天已到上海 → 拿不准,候选两个城市,先问。 */
    @Test fun conflictIsUncertain() {
        val agenda = listOf(ticket("G7512 杭州东→上海虹桥", now - 20 * hour, now - 19 * hour))
        val inf = Whereabouts.infer("点外卖", hangzhouFix, agenda, wuhanMemory, now)!!
        assertTrue(inf.uncertain)
        assertNull(inf.nowCity)
        assertNull(inf.taskCity)
        assertEquals(listOf("杭州", "上海"), inf.candidates)
        assertFalse("武汉" in inf.candidates)
        val (q, opts) = Whereabouts.question(inf)
        assertTrue(q, "哪个城市" in q)
        assertEquals(listOf("杭州（手机定位）", "上海（按日程里的行程）"), opts)
        assertTrue(Whereabouts.render(inf, zone).contains("An older or remembered city is not one of them"))
        assertEquals("上海", Whereabouts.answeredCity("我在上海了", inf))
    }

    /** 正在路上(出发了还没到)又没有定位:拿不准,候选出发地和目的地。 */
    @Test fun inTransitWithoutLocationIsUncertain() {
        val agenda = listOf(ticket("G7512 杭州东→上海虹桥", now - hour, now + hour))
        val inf = Whereabouts.infer("点外卖", null, agenda, wuhanMemory, now)!!
        assertTrue(inf.uncertain)
        assertEquals(listOf("杭州", "上海"), inf.candidates)
    }

    /** 订到了以后的事(到上海订酒店):办事城市是行程目的地,此刻仍是杭州。 */
    @Test fun taskAfterArrivalUsesDestination() {
        val agenda = listOf(ticket("G7512 杭州东→上海虹桥", now + 15 * hour))
        val inf = Whereabouts.infer("帮我订个酒店", hangzhouFix, agenda, wuhanMemory, now)!!
        assertEquals("杭州", inf.nowCity)
        assertEquals("上海", inf.taskCity)
        assertEquals(Whereabouts.TaskSource.TripDestination, inf.taskSource)
        assertTrue(Whereabouts.render(inf, zone).contains("do it in 上海"))
    }

    @Test fun parsesCitiesAndTasks() {
        assertEquals("杭州", Whereabouts.cityOf("浙江省杭州市西湖区"))
        assertEquals("武汉", Whereabouts.homeCity("用户住在武汉"))
        assertEquals("绍兴", Whereabouts.cityOf("绍兴市越城区"))
        assertNull(Whereabouts.cityOf("超市"))
        val trip = Whereabouts.trip(ticket("G7512 杭州东→上海虹桥 二等座", now))!!
        assertEquals("杭州", trip.from); assertEquals("上海", trip.to)
        assertTrue(Whereabouts.needsPlace("帮我点外卖"))
        assertTrue(Whereabouts.needsPlace("明天上海天气怎么样"))
        assertTrue(Whereabouts.needsPlace("帮我打车去虹桥"))
        assertFalse(Whereabouts.needsPlace("帮我写一首诗"))
        assertTrue(Whereabouts.mentionsTravel("我要去上海出差"))
    }

    // ---- 主循环 ----

    private val manual = MemorySource("manual", atMs = 1)

    private fun loopFor(location: LocationSource?, agenda: List<AgendaItem>, sink: RunSink, model: FakeModel): AgentLoop {
        val mem = memStore().apply { wuhanMemory.forEach { add(MemoryKind.fact, it, listOf("武汉"), manual).getOrThrow() } }
        val tools = toolDispatcher(FakeScreen(), memory = mem, utterances = UserUtterances(), conversationId = "c1",
            agendaStore = MemoryAgendaStore(agenda), location = location)
        return AgentLoop(model, tools, "B", memory = mem, sink = sink, clock = { now }, zone = zone)
    }

    private fun located(address: String?, granted: Boolean = true) = object : LocationSource {
        var prompted = 0
        override suspend fun current(): LocationResult { prompted++; return LocationResult.NoPermission }
        override suspend fun ifGranted(): LocationResult =
            if (!granted) LocationResult.NoPermission else LocationResult.Ok(DeviceLocation(30.27, 120.15, 20f, now, address))
    }

    private fun firstRequestText(model: FakeModel): String =
        model.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }

    /** 用户例子走完整主循环:开局就把「此刻在杭州」交给模型,里面不出现「按武汉办」,也不弹定位授权。 */
    @Test fun loopInjectsHangzhouForDelivery() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好的"))
        val loc = located(hangzhouFix)
        val loop = loopFor(loc, listOf(ticket("G7512 杭州东→上海虹桥", now + 15 * hour)), sink, model)
        loop.run("帮我点个外卖")
        val text = firstRequestText(model)
        assertTrue(text, "Best guess for now: 杭州" in text)
        assertFalse(text, "Best guess for now: 武汉" in text)
        assertEquals(0, loc.prompted)
        val ev = events.filterIsInstance<RunEvent.State>().single { it.name == "whereabouts" }
        assertTrue(ev.detail, "now=杭州" in ev.detail && "task=杭州" in ev.detail && "uncertain=false" in ev.detail)
    }

    /** 没有定位权限:不申请权限(不调 current),只按安排推断杭州。 */
    @Test fun loopWithoutPermissionDoesNotPrompt() = runBlocking {
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好的"))
        val loc = located(null, granted = false)
        loopFor(loc, listOf(ticket("G7512 杭州东→上海虹桥", now + 15 * hour)), RunSink.NONE, model).run("点外卖")
        assertEquals(0, loc.prompted)
        assertTrue(firstRequestText(model).contains("Best guess for now: 杭州"))
    }

    /** 没有安排也没有定位:和以前一样,不注入、不问。 */
    @Test fun loopWithNothingReadableIsUnchanged() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好的"))
        loopFor(null, emptyList(), sink, model).run("点外卖")
        assertFalse(firstRequestText(model).contains("Where the user is"))
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name.startsWith("whereabouts") })
    }

    /** 定位和安排冲突:开工前先问在哪个城市,候选不含武汉;答了上海就按上海办。 */
    @Test fun loopAsksWhenConflicting() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好的"))
        val loop = loopFor(located(hangzhouFix), listOf(ticket("G7512 杭州东→上海虹桥", now - 20 * hour, now - 19 * hour)), sink, model)
        val run = async { loop.run("点外卖") }
        val waiting = withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } } as TaskState.WaitingInput
        assertTrue(waiting.prompt, "哪个城市" in waiting.prompt)
        assertEquals(listOf("杭州（手机定位）", "上海（按日程里的行程）"), waiting.options)
        assertTrue(model.requests.isEmpty())
        loop.answerInput("上海（按日程里的行程）")
        run.await()
        val text = firstRequestText(model)
        assertTrue(text, "Best guess for now: 上海" in text)
        assertFalse(text, "武汉 (" in text)
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "whereabouts_asked" })
    }

    /** 不要地址的事(写诗)不读定位、不注入。 */
    @Test fun unrelatedTaskSkipsReading() = runBlocking {
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("好的"))
        var read = 0
        val loc = object : LocationSource {
            override suspend fun current() = LocationResult.NoPermission
            override suspend fun ifGranted(): LocationResult { read++; return LocationResult.NoPermission }
        }
        loopFor(loc, listOf(ticket("G7512 杭州东→上海虹桥", now + 15 * hour)), RunSink.NONE, model).run("帮我写一首诗")
        assertEquals(0, read)
        assertFalse(firstRequestText(model).contains("Where the user is"))
    }

    // ---- 无人值守 + 城市冲突:执行层不下单(F5 B9,原来只有 whereabouts.unattended 一句文案) ----

    /** 确认订单页:「提交订单」「去结算」两个按钮,点了就记一次派发。 */
    private class Checkout : ai.xianhuang.agent.core.uistate.ScreenPort by FakeScreen() {
        var dispatches = 0
        override suspend fun snapshot() = ai.xianhuang.agent.core.uistate.ScreenSnapshot("s1", "merchant", listOf(
            ai.xianhuang.agent.core.uistate.UiElement("@e1", "button", "提交订单", 500, 900, listOf(0, 800, 999, 999), null, true, false, false),
            ai.xianhuang.agent.core.uistate.UiElement("@e2", "text", "实付 ¥8.60", 500, 300, listOf(0, 250, 999, 350), null, false, false, false),
            ai.xianhuang.agent.core.uistate.UiElement("@e3", "text", "订单提交后仍需手动付款，不会自动扣款", 500, 100, listOf(0, 50, 999, 150), null, false, false, false),
            ai.xianhuang.agent.core.uistate.UiElement("@e4", "button", "去结算", 500, 600, listOf(0, 550, 999, 650), null, true, false, false),
        ), 1000, 1000)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String): ai.xianhuang.agent.core.uistate.ActionResult {
            dispatches++
            return ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true)
        }
    }

    private suspend fun executor(screen: Checkout, attendance: ai.xianhuang.agent.core.run.Attendance, conflict: String?): ai.xianhuang.agent.core.action.ActionExecutor {
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        tools.ctx.cityConflict = conflict
        return ai.xianhuang.agent.core.action.ActionExecutor(tools, ai.xianhuang.agent.core.guard.OperationGuards(), null, gate = {},
            recorder = ai.xianhuang.agent.core.action.ActionRecorder(RunSink.NONE), autonomous = true,
            provenance = ai.xianhuang.agent.core.run.RunProvenance(ai.xianhuang.agent.core.run.RunOrigin.Ui, attendance))
    }

    private fun tap(ref: String) = Part.ToolCall("t-$ref", "phone_tap", """{"ref":"$ref","snapshotId":"s1"}""")

    /** 原句(whereabouts.unattended):「Do not place an order or book anything that depends on the city」——现在由执行层拦,不靠模型照做。 */
    @Test fun unattendedConflictRefusesSubmitOrder() = runBlocking {
        val screen = Checkout()
        val e = executor(screen, ai.xianhuang.agent.core.run.Attendance.Unattended, "杭州、上海")
        val r = e.run(tap("@e1"), ai.xianhuang.agent.core.action.Origin.Model(1))
        assertTrue("$r", r is ai.xianhuang.agent.core.action.ActionOutcome.Refused)
        r as ai.xianhuang.agent.core.action.ActionOutcome.Refused
        assertEquals(ai.xianhuang.agent.core.action.Refusals.CITY_CONFLICT, r.code)
        assertEquals(0, screen.dispatches)
        assertTrue(r.content.toString(), "杭州、上海" in r.content.toString())
        // 交给模型、不结束任务(和预算、防重复下单一样)
        assertTrue(ai.xianhuang.agent.core.action.Refusals.CITY_CONFLICT in ai.xianhuang.agent.core.action.Refusals.HANDED_TO_MODEL)
    }

    /** 门禁挂规则档位(中间合版3):登记在 EffectRules,默认 on;不动 r2 的 106 条、不进 safetyKeys。 */
    @Test fun cityGateIsRegisteredOnByDefault() {
        val key = ai.xianhuang.agent.core.rules.EffectRules.CITY_CONFLICT
        val r = ai.xianhuang.agent.core.rules.LoopRuleRegistry.byKey[key]
        assertTrue("$key 要登记", r != null && r.tier == ai.xianhuang.agent.core.rules.Tier.On && !r.safety && r.counter != null)
        assertEquals(ai.xianhuang.agent.core.rules.Tier.On, ai.xianhuang.agent.core.rules.Rules.tier(key))
        assertTrue(ai.xianhuang.agent.core.rules.LoopRuleControls.KEY.matches(key))
        assertEquals("r2 普查条数扣减 0.7.3.6 删除的 M7-01 与 M8-01 后为 104", 104, ai.xianhuang.agent.core.rules.LoopRuleRegistry.all.size)
        assertFalse(key in ai.xianhuang.agent.core.rules.LoopRuleRegistry.safetyKeys)
        assertFalse(key in ai.xianhuang.agent.core.rules.LoopRuleRegistry.all.map { it.key })
    }

    /** 反例:运营把档位降到 shadow / off 时只记不拦,同一下照常派发(回退开关)。 */
    @Test fun cityGateShadowOrOffDoesNotBlock() = runBlocking {
        val key = ai.xianhuang.agent.core.rules.EffectRules.CITY_CONFLICT
        try {
            for (tier in listOf(ai.xianhuang.agent.core.rules.Tier.Shadow, ai.xianhuang.agent.core.rules.Tier.Off)) {
                ai.xianhuang.agent.core.rules.Rules.overrides = { mapOf(key to tier) }
                val screen = Checkout()
                val r = executor(screen, ai.xianhuang.agent.core.run.Attendance.Unattended, "杭州、上海").run(tap("@e1"), ai.xianhuang.agent.core.action.Origin.Model(1))
                assertFalse("$tier: $r", r is ai.xianhuang.agent.core.action.ActionOutcome.Refused && r.code == ai.xianhuang.agent.core.action.Refusals.CITY_CONFLICT)
            }
        } finally { ai.xianhuang.agent.core.rules.Rules.overrides = { emptyMap() } }
    }

    /** 反例:有人在看(开局已经问过城市)时同一下照常派发。 */
    @Test fun attendedRunIsNotBlockedByTheCityGate() = runBlocking {
        val screen = Checkout()
        val e = executor(screen, ai.xianhuang.agent.core.run.Attendance.Present, "杭州、上海")
        assertTrue(e.run(tap("@e1"), ai.xianhuang.agent.core.action.Origin.Model(1)) is ai.xianhuang.agent.core.action.ActionOutcome.Ran)
        assertEquals(1, screen.dispatches)
    }

    /** 反例:无人值守但城市不冲突;以及冲突时只是「去结算」换页(还没成交):都照常做。 */
    @Test fun noConflictOrCheckoutEntryStillRuns() = runBlocking {
        val calm = Checkout()
        val r0 = executor(calm, ai.xianhuang.agent.core.run.Attendance.Unattended, null).run(tap("@e1"), ai.xianhuang.agent.core.action.Origin.Model(1))
        assertFalse("$r0", r0 is ai.xianhuang.agent.core.action.ActionOutcome.Refused && r0.code == ai.xianhuang.agent.core.action.Refusals.CITY_CONFLICT)
        val entry = Checkout()
        val r = executor(entry, ai.xianhuang.agent.core.run.Attendance.Unattended, "杭州、上海").run(tap("@e4"), ai.xianhuang.agent.core.action.Origin.Model(1))
        assertTrue("$r", r is ai.xianhuang.agent.core.action.ActionOutcome.Ran)
        assertEquals(1, entry.dispatches)
    }

    /** 主循环:无人值守、定位和安排冲突 → 不问(问不到人),记下冲突城市给执行层;有人在看时不记。 */
    @Test fun unattendedLoopArmsTheCityGate() = runBlocking {
        val agenda = listOf(ticket("G7512 杭州东→上海虹桥", now - 20 * hour, now - 19 * hour))
        val model = FakeModel(ai.xianhuang.agent.core.testing.answerReply("杭州和上海对不上,没下单"))
        val mem = memStore()
        val tools = toolDispatcher(FakeScreen(), memory = mem, utterances = UserUtterances(), conversationId = "c1",
            agendaStore = MemoryAgendaStore(agenda), location = located(hangzhouFix))
        val loop = AgentLoop(model, tools, "B", memory = mem, clock = { now }, zone = zone)
        loop.run(ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("u"), "点外卖", "c1",
            provenance = ai.xianhuang.agent.core.run.RunProvenance(ai.xianhuang.agent.core.run.RunOrigin.Trigger, ai.xianhuang.agent.core.run.Attendance.Unattended)),
            ai.xianhuang.agent.core.run.RunInbox())
        assertEquals("杭州、上海", tools.ctx.cityConflict)
        assertTrue(firstRequestText(model).contains("city_conflict_unattended"))
    }
}
