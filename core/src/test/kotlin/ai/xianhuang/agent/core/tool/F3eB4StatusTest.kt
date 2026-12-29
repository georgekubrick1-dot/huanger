package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.agenda.CycleCareFollowup
import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareStage
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePredictionWindow
import ai.xianhuang.agent.core.agenda.CycleRecord
import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.ProfileBackend
import ai.xianhuang.agent.core.memory.ProfileEntry
import ai.xianhuang.agent.core.memory.ProfileStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.settings.SETTINGS_SET
import ai.xianhuang.agent.core.settings.SelfConfig
import ai.xianhuang.agent.core.trigger.EditedSchedule
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3E B4:通用、业务、经期工具显式声明统一返回约定(status + executed)。每个工具三条模式:
 * 自核通过 → done_verified;只派发 / 读不回 → dispatched;拒绝 → refused。测的是工具直接给出的结果(on 档,模型看得到 status)。
 * 原句和反例写在每条用例的注释里。
 */
class F3eB4StatusTest {
    @After fun reset() { Rules.overrides = { emptyMap() } }
    private fun on() { Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.On) } }

    private fun JsonObject.status() = this["status"]?.jsonPrimitive?.content
    private fun JsonObject.declared() = ToolStatus.declared(this)

    // ---------- plan_add ----------

    @Test fun planAddVerifiedByStoreIdAndDuplicateIsRefusedNotFailed() = runBlocking {
        on()
        val store = MemoryAgendaStore()
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", agendaStore = store)
        // 原句:「记一下明天下午三点去虹桥站」→ 条目存进本机日程库,按编号核实
        val first = d.execute(Part.ToolCall("a", "plan_add", """{"title":"去虹桥站","at":"2099-11-12T15:00:00+08:00"}""")).content
        assertEquals(ToolStatusKind.DoneVerified, first.declared())
        assertEquals("store_id", first["evidence"]!!.jsonObject["by"]!!.jsonPrimitive.content)
        val e = d.ctx.effects.all.single()
        assertEquals(EffectKind.Create, e.kind); assertEquals(EffectStatus.DoneVerified, e.status)
        // F4 回归(反例):同一件再加一次是 refused,不是 failed,也不进账本
        val again = d.execute(Part.ToolCall("b", "plan_add", """{"title":"去虹桥站","at":"2099-11-12T07:00:00Z"}""")).content
        assertEquals(ToolStatusKind.Refused, again.declared())
        assertEquals(ToolStatusKind.Refused, ToolStatus.of(again).kind)
        assertFalse(ToolStatus.of(again).countsAsFailure)
        assertEquals(1, d.ctx.effects.all.size)
    }

    @Test fun planAddWithReminderThatCouldNotBeSetIsPartial() = runBlocking {
        on()
        // 原句:「记一下,提前十分钟提醒我」但这次任务没有定时能力:条目在,提醒没设上 → partial(反例:不带提醒的是 done_verified,见上一条)
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", agendaStore = MemoryAgendaStore())
        val r = d.execute(Part.ToolCall("a", "plan_add", """{"title":"开会","at":"2099-11-12T15:00:00+08:00","remindBeforeMinutes":10}""")).content
        assertEquals(ToolStatusKind.Partial, r.declared())
        assertTrue(r["missing"].toString().contains("reminder"))
    }

    // ---------- schedule_task ----------

    @Test fun scheduleCreateIsVerifiedAndMissingGoalIsRefused() = runBlocking {
        on()
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", scheduleTrigger = { Scheduled(true) })
        // 原句:「明早八点提醒我喝水」
        val ok = d.execute(Part.ToolCall("a", "schedule_task", """{"goal":"提醒我喝水","at":"2099-01-01T00:00:00Z"}""")).content
        assertEquals(ToolStatusKind.DoneVerified, ok.declared())
        assertEquals("store_id", ok["evidence"]!!.jsonObject["by"]!!.jsonPrimitive.content)
        // 反例:没给 goal → refused、不算失败、不进账本
        val bad = d.execute(Part.ToolCall("b", "schedule_task", """{"at":"2099-01-01T00:00:00Z"}""")).content
        assertEquals(ToolStatusKind.Refused, bad.declared())
        assertEquals(1, d.ctx.effects.all.size)
    }

    // ---------- settings_set ----------

    private class Settings(var stuck: Boolean = false) : SelfConfig {
        var value = "system"
        override fun options() = listOf(SelfConfig.Option("appearance", "外观", value, listOf("system", "light", "dark")))
        override fun set(key: String, value: String): String? { if (!stuck) this.value = value; return null }
    }

    @Test fun settingsSetVerifiedOnlyWhenReadBackMatches() = runBlocking {
        on()
        // 原句:「把闲晃改成深色」→ 读回 dark,done_verified
        val good = Settings()
        val r = toolDispatcher(FakeScreen(), selfConfig = good).execute(Part.ToolCall("a", SETTINGS_SET, """{"key":"appearance","value":"dark"}""")).content
        assertEquals(ToolStatusKind.DoneVerified, r.declared())
        // 反例:端口没报错但读回还是旧值 → 只算 dispatched,结果里给读回的值,不给请求值
        val stuck = Settings(stuck = true)
        val s = toolDispatcher(FakeScreen(), selfConfig = stuck).execute(Part.ToolCall("b", SETTINGS_SET, """{"key":"appearance","value":"dark"}""")).content
        assertEquals(ToolStatusKind.Dispatched, s.declared())
        assertEquals("system", s["value"]!!.jsonPrimitive.content)
    }

    // ---------- profile_edit ----------

    private class Profiles : ProfileBackend {
        var rows = emptyList<ProfileEntry>()
        override fun read() = rows
        override fun write(entries: List<ProfileEntry>) { rows = entries }
    }

    @Test fun profileEditReadsBackAndRejectionIsNotVerified() = runBlocking {
        on()
        var n = 0
        val profile = ProfileStore(Profiles(), { 1L }, { "p${++n}" })
        val said = UserUtterances().apply { add("以后记住我不吃辣") }
        val d = toolDispatcher(FakeScreen(), profile = profile, utterances = said)
        // 原句:「以后记住我不吃辣」→ 写后读回画像,条目在
        val r = d.execute(Part.ToolCall("a", "profile_edit", """{"op":"add","text":"我不吃辣。","quote":"以后记住我不吃辣"}""")).content
        assertEquals(ToolStatusKind.DoneVerified, r.declared())
        // 反例:引文不是用户说的 → failed(没写),账本里只有前面那一笔
        val bad = d.execute(Part.ToolCall("b", "profile_edit", """{"op":"add","text":"我爱吃辣。","quote":"我爱吃辣"}""")).content
        assertEquals(ToolStatusKind.Failed, ToolStatus.of(bad).kind)
        assertEquals(1, d.ctx.effects.all.size)
    }

    // ---------- 只显示的工具 ----------

    @Test fun displayOnlyResultsAreVerifiedButNotLedgerWrites() = runBlocking {
        on()
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", agendaStore = MemoryAgendaStore())
        // 原句:「我这周有什么安排」→ 只读列表:done_verified、executed=false、不进账本
        val r = d.execute(Part.ToolCall("a", "plan_add", """{"op":"list"}""")).content
        assertEquals(ToolStatusKind.DoneVerified, r.declared())
        assertEquals("false", r["executed"]!!.jsonPrimitive.content)
        assertTrue(d.ctx.effects.isEmpty)
    }

    // ---------- shadow 档:模型看到的 status 不变 ----------

    @Test fun shadowHidesDeclaredStatusFromModelButKeepsLedger() = runBlocking {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.Shadow) }
        // shadow:显式 status/evidence/expect 挪进运行记录,模型只多看到 executed;账本照记
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", scheduleTrigger = { Scheduled(true) })
        val r = d.execute(Part.ToolCall("a", "schedule_task", """{"goal":"提醒我喝水","at":"2099-01-01T00:00:00Z"}"""))
        assertNull(r.content["status"]); assertNull(r.content["evidence"])
        assertEquals("done_verified", r.record[STATUS_RECORD]!!.jsonObject["status"]!!.jsonPrimitive.content)
        assertEquals(1, d.ctx.effects.all.size)
    }

    // ---------- cycle_care ----------

    private class CyclePort(var p: CycleProfile, var c: CycleCareState = CycleCareState()) : CycleCarePort {
        val triggers = mutableListOf<TriggerDefinition>()
        override fun profile() = p
        override fun careState() = c
        override fun saveState(profile: CycleProfile, care: CycleCareState) { p = profile; c = care }
        override fun schedule(trigger: TriggerDefinition): Scheduled { triggers.removeAll { it.id == trigger.id }; triggers += trigger; return Scheduled(true) }
        override fun allTriggers() = triggers.toList()
        override fun removeGroup(group: String): Int { val n = triggers.count { it.group == group }; triggers.removeAll { it.group == group }; return n }
    }

    private val today = LocalDate.now(ZoneId.systemDefault())

    private fun meiyouProfile() = CycleProfile(enabled = true, records = listOf(CycleRecord("r", today.minusDays(10).toString())),
        externalWindows = listOf(CyclePredictionWindow(today.plusDays(18).toString(), today.plusDays(22).toString(), CyclePhaseKind.PredictedPeriod, "meiyou")))

    @Test fun cycleStartIsVerifiedAndFertileOnlyComesWithStatus() = runBlocking {
        on()
        val port = CyclePort(meiyouProfile())
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port)
        // 原句:「我今天来了」→ 记录并排好提醒,读回计划库里有那条:done_verified
        val r = d.execute(Part.ToolCall("a", "cycle_care", """{"op":"period_started"}""")).content
        assertEquals(ToolStatusKind.DoneVerified, r.declared())
        // T-18 去硬编码:写操作的结果不再默认带易孕期(原来每次都带 fertileNote/fertileStart)
        assertNull(r["fertileStart"]); assertNull(r["fertileNote"])
        // 反例:她问状态(status)时照给,标明是按规则推算
        val port2 = CyclePort(meiyouProfile())
        val s = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port2)
            .execute(Part.ToolCall("b", "cycle_care", """{"op":"status"}""")).content
        assertEquals("estimated_by_rule", s["fertileBasis"]!!.jsonPrimitive.content)
        assertEquals("false", s["executed"]!!.jsonPrimitive.content)
    }

    @Test fun cyclePauseVerifiedWithRemovedTriggersAndMissingQuoteIsNot() = runBlocking {
        on()
        val port = CyclePort(meiyouProfile(), CycleCareState(active = true, threadId = "c1"))
        val said = UserUtterances().apply { add("经期提醒先别发了") }
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port, utterances = said)
        d.execute(Part.ToolCall("s", "cycle_care", """{"op":"resume"}"""))
        // 反例:没带原话 → 没停,不是 done_verified
        val bad = d.execute(Part.ToolCall("a", "cycle_care", """{"op":"pause"}""")).content
        assertEquals(ToolStatusKind.Failed, ToolStatus.of(bad).kind)
        assertTrue(port.c.active)
        // T-17:原句「经期提醒先别发了」→ 停,读回状态 + evidence 列出撤掉几条
        val r = d.execute(Part.ToolCall("b", "cycle_care", """{"op":"pause","quote":"经期提醒先别发了"}""")).content
        assertEquals(ToolStatusKind.DoneVerified, r.declared())
        assertTrue(r["evidence"]!!.jsonObject["what"]!!.jsonPrimitive.content.contains("removedTriggers=1"))
    }

    // ---------- T-21:删单条经期提醒,结果按计划库实际情况给 ----------

    private class Admin(val port: CyclePort) : ScheduleAdmin {
        override fun list(threadId: String) = port.triggers.toList()
        override fun all() = port.triggers.toList()
        override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
        override fun remove(threadId: String, id: String) = port.triggers.removeAll { it.id == id }
        override fun reschedule(threadId: String, id: String, atMs: Long) = false
        override fun runNow(threadId: String, id: String) = false
        override fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? = null
    }

    @Test fun deletingOneCycleReminderReportsWhatIsActuallyLeft() = runBlocking {
        on()
        val port = CyclePort(meiyouProfile(), CycleCareState(active = true, threadId = "c1"))
        val (care, t) = CycleCareFollowup.planNext(port.p, port.c, "c1", System.currentTimeMillis(), ZoneId.systemDefault())
        port.c = care; port.triggers += t!!
        val d = toolDispatcher(FakeScreen(), conversationId = "c1", cycleCare = port, scheduleAdmin = Admin(port))
        // 原句:「把那条经期提醒删了」→ 删掉后组里没剩:nextCycleReminderScheduled=false(由计划库读出,不再写死)
        val r = d.execute(Part.ToolCall("a", "schedule_task", """{"op":"delete","triggerId":"${t.id}"}""")).content
        assertEquals("false", r["nextCycleReminderScheduled"]!!.jsonPrimitive.content)
        assertEquals(ToolStatusKind.DoneVerified, r.declared())
        assertTrue(r["evidence"]!!.jsonObject["what"]!!.jsonPrimitive.content.contains("left: none"))
        assertEquals(EffectKind.Delete, d.ctx.effects.all.single().kind)
        // 反例:组里还有别的经期提醒时如实给 true,并在 evidence 里列出那一条
        val other = t.copy(id = CycleCareFollowup.triggerId(CycleCareStage.Day2Care))
        port.triggers += t; port.triggers += other
        val r2 = d.execute(Part.ToolCall("b", "schedule_task", """{"op":"delete","triggerId":"${t.id}"}""")).content
        assertEquals("true", r2["nextCycleReminderScheduled"]!!.jsonPrimitive.content)
        assertTrue(r2["evidence"]!!.jsonObject["what"]!!.jsonPrimitive.content.contains(other.id))
    }
}
