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
        assertTrue(text, "not the home city in memory" in text)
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
        assertTrue(Whereabouts.render(inf, zone).contains("Never fall back to an older or remembered city"))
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
}
