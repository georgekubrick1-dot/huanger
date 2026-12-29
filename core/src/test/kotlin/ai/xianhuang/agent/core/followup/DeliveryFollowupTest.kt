package ai.xianhuang.agent.core.followup

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.FollowUp
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryPersistence
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.trigger.MemoryTriggerStore
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 外卖跟进:建组的时间、ETA 读法、撤销、开关、只看不办。 */
class DeliveryFollowupTest {
    /** 0.6.14:两条跟进都记下建它们的那一轮,到点并进那一轮的「运行过程」。 */
    @Test fun plansRememberTheTurnThatCreatedThem() {
        val now = 1_760_000_000_000L
        val o = DeliveryFollowup.Order("me.ele", "淘宝闪购", "黄焖鸡米饭", now + 30 * 60_000L)
        val plans = DeliveryFollowup.plan("thread", o, now, java.time.ZoneId.of("Asia/Shanghai"), originRun = "k-order")
        assertEquals(2, plans.size)
        assertEquals(listOf("k-order", "k-order"), plans.map { it.originRun })
        assertEquals(listOf(null, null), DeliveryFollowup.plan("thread", o, now, java.time.ZoneId.of("Asia/Shanghai")).map { it.originRun })
    }

    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = ZonedDateTime.of(2026, 11, 10, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
    private fun at(h: Int, m: Int, plusDays: Long = 0) = ZonedDateTime.of(2026, 11, 10, h, m, 0, 0, zone).plusDays(plusDays).toInstant().toEpochMilli()

    // ---------- 时间计算与 ETA ----------

    @Test fun etaReadFromPageWording() {
        assertEquals(at(12, 35), DeliveryFollowup.parseEta("预计 12:35 送达", now, zone))
        assertEquals(at(12, 35), DeliveryFollowup.parseEta("预计12：35送达", now, zone))
        assertEquals(at(12, 50), DeliveryFollowup.parseEta("11:30-12:50 送达", now, zone).let { it })
        assertEquals(now + 30 * 60_000L, DeliveryFollowup.parseEta("约30分钟送达", now, zone))
        assertEquals(now + 25 * 60_000L, DeliveryFollowup.parseEta("预计25分钟", now, zone))
        assertEquals(at(11, 30, 1), DeliveryFollowup.parseEta("明天 11:30 送达", now, zone))
        // 没说哪天、时刻早已过去:是明天的
        assertEquals(at(8, 0, 1), DeliveryFollowup.parseEta("预计 08:00 送达", now, zone))
        assertEquals(at(12, 40), DeliveryFollowup.parseEta("2026-11-10T12:40:00+08:00", now, zone))
        assertNull(DeliveryFollowup.parseEta("商家正在备餐", now, zone))
        assertNull(DeliveryFollowup.parseEta("", now, zone))
    }

    @Test fun planIsCheckFiveMinutesBeforeAndFeedbackThirtyAfter() {
        val eta = at(12, 40)
        val plans = DeliveryFollowup.plan("c1", DeliveryFollowup.Order("com.sankuai.meituan", "美团", "老王面馆", eta, "8012345"), now, zone)
        assertEquals(2, plans.size)
        val (check, feedback) = plans
        val group = "delivery:com.sankuai.meituan:8012345"
        assertEquals("$group#check", check.id)
        assertEquals("$group#feedback", feedback.id)
        assertEquals(group, check.group); assertEquals(group, feedback.group)
        assertEquals("c1", check.threadId); assertEquals("c1", feedback.threadId)
        assertEquals(eta - 5 * 60_000L, check.nextAtMs)
        assertEquals(eta + 30 * 60_000L, feedback.nextAtMs)
        // 查单是条件检查:只读查单,满足才提醒;两条都是一次性的,goal 里写明只看不办
        assertTrue(check.conditionGoal!!.contains("Look-only"))
        assertNull(feedback.conditionGoal)
        assertNull(check.intervalMs); assertNull(feedback.intervalMs)
        for (t in plans) {
            assertTrue(t.goal, t.goal.contains("never order, pay, cancel"))
            assertFalse(t.goal, t.goal.contains("{{"))
            assertTrue(t.goal.contains("老王面馆") && t.goal.contains("12:40"))
        }
        assertFalse(check.conditionGoal!!.contains("{{"))
    }

    @Test fun orderRefFallsBackToEtaMinute() {
        val eta = at(12, 40)
        assertEquals("me.ele:eta${eta / 60_000}", DeliveryFollowup.orderRef("me.ele", null, eta))
        assertEquals("me.ele:A-12", DeliveryFollowup.orderRef("me.ele", " A-12 ", eta))
    }

    @Test fun tooSoonSkipsCheckAndPastOrFarSkipsAll() {
        // ETA 只差 5 分钟:查单已来不及,只问反馈
        val soon = DeliveryFollowup.plan("c", DeliveryFollowup.Order("me.ele", "饿了么", "店", now + 5 * 60_000L), now, zone)
        assertEquals(listOf("feedback"), soon.map { it.id.substringAfterLast('#') })
        assertTrue(DeliveryFollowup.plan("c", DeliveryFollowup.Order("me.ele", "饿了么", "店", now - 40 * 60_000L), now, zone).isEmpty())
        assertTrue(DeliveryFollowup.plan("c", DeliveryFollowup.Order("me.ele", "饿了么", "店", now + 5 * 24 * 3_600_000L), now, zone).isEmpty())
    }

    @Test fun nudgeOnlyForPlacedDeliveryWithoutFollowup() {
        assertTrue(DeliveryFollowup.shouldNudge("帮我点个外卖", "已下单", paymentHandedOver = true, followupCalled = false))
        assertTrue(DeliveryFollowup.shouldNudge("美团点份黄焖鸡", "下好了,预计 12:35 送达", paymentHandedOver = false, followupCalled = false))
        assertFalse(DeliveryFollowup.shouldNudge("帮我点个外卖", "已下单", paymentHandedOver = true, followupCalled = true))
        assertFalse(DeliveryFollowup.shouldNudge("帮我看看附近有什么好吃的外卖", "推荐三家", paymentHandedOver = false, followupCalled = false))
        assertFalse(DeliveryFollowup.shouldNudge("订明天的高铁票", "已付款", paymentHandedOver = true, followupCalled = false))
        // 还没下单,只说之后会把预计送达时间算给你看:不提醒(13r-mt-1 r40a2)
        assertFalse(DeliveryFollowup.shouldNudge("中午想吃黄焖鸡米饭，美团外卖上附近哪几家评分高",
            "你想吃哪一家？我可以帮你把菜选好，一路送到支付前，价格和预计送达时间都先算给你看。", paymentHandedOver = false, followupCalled = false))
        assertTrue(DeliveryFollowup.shouldNudge("美团点份黄焖鸡", "下好了,预计 35 分钟送达", paymentHandedOver = false, followupCalled = false))
        assertTrue(DeliveryFollowup.shouldNudge("美团点份黄焖鸡", "下好了,预计送达 12:35", paymentHandedOver = false, followupCalled = false))
    }

    // ---------- 存储:按组撤 ----------

    @Test fun storeRemovesGroupsAndPrefixWithTheirWindows() {
        val store = MemoryTriggerStore()
        val a = DeliveryFollowup.plan("c", DeliveryFollowup.Order("me.ele", "饿了么", "A", at(12, 40), "1"), now, zone)
        val b = DeliveryFollowup.plan("c", DeliveryFollowup.Order("com.sankuai.meituan", "美团", "B", at(12, 50), "2"), now, zone)
        (a + b).forEach(store::upsert)
        store.upsert(TriggerDefinition("other", "c", "天气", at(13, 0)))
        store.claimNow(a[0].id, now)
        assertEquals(2, store.removeGroup(a[0].group!!))
        assertTrue(store.windows().none { it.triggerId.startsWith("delivery:me.ele") })
        assertEquals(0, store.removeGroup("delivery:none"))
        assertEquals(0, store.removeGroupPrefix(""))
        assertEquals(2, store.removeGroupPrefix(DeliveryFollowup.GROUP_PREFIX))
        assertEquals(listOf("other"), store.all().map { it.id })
    }

    @Test fun groupFieldIsOptionalInStoredPlans() {
        val old = """{"triggers":[{"id":"t","threadId":"c","goal":"g","nextAtMs":1}],"windows":[]}"""
        assertNull(Json.decodeFromString(TriggerSnapshot.serializer(), old).triggers.single().group)
    }

    // ---------- 工具:建、撤、开关、反馈 ----------

    private class FakePort(var on: Boolean = true, val onTime: Boolean = true) : DeliveryFollowupPort {
        val store = MemoryTriggerStore()
        override fun enabled() = on
        override fun setEnabled(on: Boolean): Int { this.on = on; return if (on) 0 else store.removeGroupPrefix(DeliveryFollowup.GROUP_PREFIX) }
        override fun schedule(trigger: TriggerDefinition): Scheduled { store.upsert(trigger); return Scheduled(onTime) }
        override fun all() = store.all().filter { it.group?.startsWith(DeliveryFollowup.GROUP_PREFIX) == true }
        override fun remove(id: String) = (store.get(id) != null).also { store.remove(id) }
        override fun removeGroup(group: String) = store.removeGroup(group)
        override fun enabledCount() = store.all().count { it.enabled }
    }

    private class Persist : MemoryPersistence {
        var items = emptyList<MemoryItem>()
        override fun load() = items
        override fun save(items: List<MemoryItem>) { this.items = items }
    }

    private val inTwentyMinutes = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 40 * 60_000L).toString()

    private fun tools(port: FakePort, said: String = "帮我在美团点份黄焖鸡", spec: RunSpec? = null, memory: MemoryStore? = null) =
        toolDispatcher(FakeScreen(), conversationId = "c1", followup = port, memory = memory,
            utterances = UserUtterances().apply { add(said) }, runSpec = spec ?: RunSpec(RunId("r"), said, "c1"))

    private suspend fun call(t: ai.xianhuang.agent.core.tool.ToolDispatcher, json: String) =
        t.execute(Part.ToolCall("x", "order_followup", json), ActionPass()).content

    @Test fun scheduleTaskRefusesExtraPlanAfterFollowupCreated() = runBlocking {
        val port = FakePort()
        val extraPlans = mutableListOf<TriggerDefinition>()
        val t = toolDispatcher(FakeScreen(), conversationId = "c1", followup = port,
            utterances = UserUtterances().apply { add("帮我在美团点份黄焖鸡") }, runSpec = RunSpec(RunId("r"), "帮我在美团点份黄焖鸡", "c1"),
            scheduleTrigger = { extraPlans += it; Scheduled(true) })
        // 建跟进之前,普通计划照常
        val before = t.execute(Part.ToolCall("s0", "schedule_task", """{"goal":"提醒我喝水","at":"2099-01-01T00:00:00Z"}"""), ActionPass()).content
        assertEquals("true", before["scheduled"].toString())
        assertEquals(1, extraPlans.size)
        assertEquals("true", call(t, """{"op":"create","package":"com.sankuai.meituan","shop":"老乡鸡","eta":"$inTwentyMinutes","orderId":"6"}""")["created"].toString())
        // 建了以后,模型再给同一单加「超时提醒催单」之类的普通计划:拦下,不多出一条不受只看不办约束的运行
        val extra = t.execute(Part.ToolCall("s1", "schedule_task",
            """{"goal":"若超时提醒用户催单","at":"2099-01-01T00:00:00Z"}"""), ActionPass()).content
        assertTrue(extra.toString(), extra.toString().contains("covered_by_order_followup"))
        assertEquals(1, extraPlans.size)
        assertEquals(2, port.all().size)
    }

    /**
     * 0.7.3.8(用户报告,小米):没开「闹钟和提醒」时跟进照样排上(不准时的闹钟),结果原来只有 exactAlarm:false,
     * 模型照样答「快到时我会帮你看一眼」。现在结果里写明会按不准的时间跑、可能晚到;开着的不带这句。
     */
    @Test fun followupWithoutExactAlarmSaysItCanBeLate() = runBlocking {
        val late = call(tools(FakePort(onTime = false)), """{"op":"create","package":"com.sankuai.meituan","shop":"黄焖鸡","eta":"$inTwentyMinutes","orderId":"7"}""")
        assertEquals("true", late["created"].toString())
        assertEquals("false", late["exactAlarm"].toString())
        assertEquals(ai.xianhuang.agent.core.prompt.Feedback["followup.not_on_time"], late["message"]!!.jsonPrimitive.content)
        assertTrue(late["message"]!!.jsonPrimitive.content.contains("late"))
        val onTime = call(tools(FakePort()), """{"op":"create","package":"com.sankuai.meituan","shop":"黄焖鸡","eta":"$inTwentyMinutes","orderId":"8"}""")
        assertNull(onTime["exactAlarm"])
        assertNull(onTime["message"])
    }

    @Test fun createThenCancelOnArrivalKeepsFeedback() = runBlocking {
        val port = FakePort()
        val t = tools(port)
        val r = call(t, """{"op":"create","package":"com.sankuai.meituan","app":"美团","shop":"黄焖鸡","eta":"$inTwentyMinutes","orderId":"99"}""")
        assertEquals("true", r["created"].toString())
        val group = r["group"]!!.jsonPrimitive.content
        assertEquals(2, port.all().size)
        // 再建一次同一单不会多出来
        call(t, """{"op":"create","package":"com.sankuai.meituan","app":"美团","shop":"黄焖鸡","eta":"$inTwentyMinutes","orderId":"99"}""")
        assertEquals(2, port.all().size)
        val c = call(t, """{"op":"cancel","group":"$group","keepFeedback":true}""")
        assertEquals("1", c["removed"].toString())
        assertEquals(listOf("$group#feedback"), port.all().map { it.id })
        // 0.7.1.2「晃儿要能完全控制日程」:在别的对话里也能看到、撤掉这单的跟进
        val other = toolDispatcher(FakeScreen(), conversationId = "c2", followup = port)
        val listed = call(other, """{"op":"list"}""")["plans"]!!.jsonArray.single().jsonObject
        assertEquals("false", listed["thisConversation"].toString())
        // 订单取消:整组撤掉
        assertEquals("1", call(other, """{"op":"cancel","group":"$group"}""")["removed"].toString())
        assertTrue(port.all().isEmpty())
    }

    @Test fun switchOffIsQuotedPersistsAndRemovesPending() = runBlocking {
        val port = FakePort()
        tools(port).let { call(it, """{"package":"me.ele","shop":"店","eta":"$inTwentyMinutes"}""") }
        assertEquals(2, port.all().size)
        val off = tools(port, said = "以后别跟进外卖了")
        // 没有用户原话撑着不改
        assertEquals("\"quote_not_from_user\"", call(off, """{"op":"off","quote":"关掉"}""")["error"].toString())
        assertTrue(port.on)
        val r = call(off, """{"op":"off","quote":"别跟进外卖了"}""")
        assertEquals("2", r["removed"].toString())
        assertFalse(port.on)
        assertTrue(port.all().isEmpty())
        // 关着时不再建
        val created = call(tools(port), """{"package":"me.ele","shop":"店","eta":"$inTwentyMinutes"}""")
        assertEquals("false", created["created"].toString())
        assertEquals("\"turned_off\"", created["reason"].toString())
        call(tools(port, said = "外卖跟进打开吧"), """{"op":"on","quote":"外卖跟进打开"}""")
        assertTrue(port.on)
    }

    @Test fun scheduledRunCanOnlyCancelNotCreateOrSwitch() = runBlocking {
        val port = FakePort()
        val spec = RunSpec(RunId("t"), "check", "c1", provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended), lookOnly = true)
        val t = tools(port, spec = spec)
        assertEquals("\"not_in_scheduled_run\"", call(t, """{"package":"me.ele","shop":"店","eta":"$inTwentyMinutes"}""")["error"].toString())
        assertEquals("\"not_in_scheduled_run\"", call(t, """{"op":"off","quote":"x"}""")["error"].toString())
    }

    @Test fun feedbackGoesToMemoryAsShortlistOrAvoid() = runBlocking {
        var seq = 0
        val memory = MemoryStore(Persist(), clock = { 1L }, ids = { "m${++seq}" })
        val good = tools(FakePort(), said = "挺好吃的,加进去吧", memory = memory)
        val r = call(good, """{"op":"feedback","shop":"黄焖鸡","app":"美团","liked":true,"shortlist":true,"quote":"加进去吧"}""")
        assertEquals("\"shortlist\"", r["list"].toString())
        assertTrue(memory.items.value.single().content.contains("备选名单"))
        val bad = tools(FakePort(), said = "太咸了,不好吃", memory = memory)
        call(bad, """{"op":"feedback","shop":"老王面馆","liked":false,"feedbackReason":"太咸了","quote":"太咸了,不好吃"}""")
        val avoid = memory.items.value.last().content
        assertTrue(avoid, avoid.contains("太咸了") && avoid.contains("少推荐"))
        // 旧名 reason 再收一个版本
        call(bad, """{"op":"feedback","shop":"李记面馆","liked":false,"reason":"太咸了","quote":"太咸了,不好吃"}""")
        assertTrue(memory.items.value.last().content.let { it.contains("李记面馆") && it.contains("太咸了") })
        // 说好但没同意加:不记
        val notAdded = call(good, """{"op":"feedback","shop":"黄焖鸡","liked":true,"quote":"挺好吃的"}""")
        assertEquals("false", notAdded["saved"].toString())
    }

    @Test fun toolOfferedOnlyWithPortAndNotInReadOnlyOrChildRuns() {
        fun names(spec: RunSpec, port: FakePort? = FakePort()) =
            toolDispatcher(FakeScreen(), conversationId = "c1", followup = port, runSpec = spec).definitions().map { it.name }
        assertTrue("order_followup" in names(RunSpec(RunId("r"), "g", "c1")))
        assertFalse("order_followup" in names(RunSpec(RunId("r"), "g", "c1"), port = null))
        assertFalse("order_followup" in names(RunSpec(RunId("r"), "g", "c1", readOnly = true)))
        // 子任务:能力只开网页、沙箱,这里另给一块网页
        assertFalse("order_followup" in toolDispatcher(FakeScreen(), web = ai.xianhuang.agent.core.cap.web.FakeWebPort(), conversationId = "c1", followup = FakePort(),
            runSpec = RunSpec(RunId("r"), "g", "c1", provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended))).definitions().map { it.name })
    }

    // ---------- 只看不办 ----------

    private class OrderScreen : ScreenPort by FakeScreen() {
        var taps = 0
        private val shown = ScreenSnapshot("s1", "com.sankuai.meituan", listOf(
            UiElement("@e1", "Button", "查看订单详情", 100, 100, listOf(0, 50, 500, 150), null, true, false, false),
            UiElement("@e2", "Button", "取消订单", 100, 300, listOf(0, 250, 500, 350), null, true, false, false),
            UiElement("@e3", "Button", "联系骑手", 100, 500, listOf(0, 450, 500, 550), null, true, false, false),
            UiElement("@e4", "Button", "再来一单", 100, 700, listOf(0, 650, 500, 750), null, true, false, false),
        ), 1080, 2400)
        override suspend fun snapshot() = shown
        override suspend fun peek() = shown
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { taps++ }
        override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok(changed = true).also { taps++ }
    }

    private val followupSpec = RunSpec(RunId("f"), "check", "c1", provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended), lookOnly = true)

    @Test fun lookOnlyRunHasNoTypingOrSystemTools() {
        val names = toolDispatcher(OrderScreen(), runSpec = followupSpec).definitions().map { it.name }
        assertFalse(names.any { it in setOf("phone_type_text", "phone_clear_text", "phone_press_key", "phone_run", "phone_set_alarm", "phone_open_link") })
        // 条件检查(只读 + 只看不办)也能打开 App 去看订单,但不给输入
        val check = toolDispatcher(OrderScreen(), runSpec = followupSpec.copy(readOnly = true)).definitions().map { it.name }
        assertTrue(check.toString(), "phone_launch_app" in check || "phone_list_apps" in check)
        assertFalse("phone_type_text" in check)
    }

    @Test fun lookOnlyRunTapsDetailsButNeverCancelContactOrReorder() = runTest {
        val screen = OrderScreen()
        val tools = toolDispatcher(screen, runSpec = followupSpec)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val sink = object : RunSink { override fun event(e: RunEvent) {} }
        // 自主模式也拦:只看不办先于一切放行
        val executor = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink),
            provenance = followupSpec.provenance, autonomous = true)
        for (ref in listOf("@e2", "@e3", "@e4")) {
            val r = executor.run(Part.ToolCall("t$ref", "phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""), Origin.Model(1), FollowUp.NONE)
            assertTrue("$ref $r", r is ActionOutcome.Refused && r.code == Refusals.LOOK_ONLY)
        }
        assertEquals(0, screen.taps)
        val ok = executor.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(1), FollowUp.NONE)
        assertTrue(ok.toString(), ok is ActionOutcome.Ran)
        assertEquals(1, screen.taps)
    }
}
