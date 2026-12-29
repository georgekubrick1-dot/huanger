package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.access.AppAccessPolicy
import ai.xianhuang.agent.core.access.AppAccessState
import ai.xianhuang.agent.core.access.AppCategory
import ai.xianhuang.agent.core.access.AppTier
import ai.xianhuang.agent.core.access.AppTierAdvice
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.1 安全设置呈现:应用访问三档(中间档 0.7.3.4 起是「单个任务询问」,ADR 0063,细节见 AppTaskAskTest)、解除限制、
 * 确认卡超时按取消(Expired)。默认值(名单空、解除限制全关、不超时)下判定和以前一字不差。
 */
class SafetySettingsTest {
    private var n = 0
    private fun el(name: String, y: Int) = UiElement("@e${++n}", "button", name, 500, y + 20, listOf(20, y, 980, y + 40), null, true, false, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private val WX = "com.tencent.mm"

    private class Phone(var now: ScreenSnapshot) {
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += aiming!!; return ActionResult.Ok(changed = true) }
        }
    }

    private class Cards(var answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher)

    private fun run(phone: Phone, access: AppAccessState, answer: AskFirstChoice?, provenance: RunProvenance = RunProvenance(),
                    unlocks: SafetyUnlocks = SafetyUnlocks.NONE, self: String? = null): Run {
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add("给张三发个微信说我晚点到") })
        val cards = Cards(answer)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, selfPackage = self, askFirstConfirm = cards, appAccess = AppAccessPolicy { access }, unlocks = { unlocks })
        return Run(phone, ex, cards, tools)
    }

    private var call = 0
    private suspend fun Run.tap(label: String): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = phone.now.elements.first { it.name == label }
        phone.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
    }

    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    private fun chat() = screen(WX, el("张三", 100), el("发送", 900))

    // ---------- 三档与建议 ----------

    @Test fun tiersAndAdvice() {
        val s = AppAccessState(blocked = setOf("bank"), stepConfirm = setOf(WX))
        assertEquals(AppTier.Off, s.tier("bank"))
        assertEquals(AppTier.StepConfirm, s.tier(WX))
        assertEquals(AppTier.Normal, s.tier("other"))
        assertTrue(AppTier.Off.loosens(AppTier.Normal))
        assertTrue(AppTier.StepConfirm.loosens(AppTier.Normal))
        assertFalse(AppTier.Normal.loosens(AppTier.StepConfirm))
        assertEquals(AppTier.Off, AppTierAdvice.suggested("x.bank", AppCategory.Finance))
        assertEquals(AppTier.StepConfirm, AppTierAdvice.suggested(WX, AppCategory.Social))
        assertEquals(AppTier.Normal, AppTierAdvice.suggested("x.game", AppCategory.Game))
        // 「单个任务询问」不等于禁止访问:禁止访问的判定照旧只看 blocked
        assertNull(s.denial(WX))
    }

    // ---------- 单个任务询问(原「每一步都确认」) ----------

    @Test fun defaultNormalDoesNotAsk() = runTest {
        val r = run(Phone(chat()), AppAccessState(), answer = AskFirstChoice.Deny)
        assertNull(error(r.tap("发送")))
        assertTrue(r.cards.asked.isEmpty())
    }

    // 0.7.3.4(ADR 0063):不再每一步都问。同意一次,到任务结束这个 App 里不再问
    @Test fun perTaskAppAsksOnceNotBeforeEveryTap() = runTest {
        val r = run(Phone(chat()), AppAccessState(stepConfirm = setOf(WX)), answer = AskFirstChoice.Once)
        assertNull(error(r.tap("张三")))
        assertNull(error(r.tap("发送")))
        assertEquals(1, r.cards.asked.size)
        assertEquals(AskFirst.Kind.AppStep, r.cards.asked.first().kind)
        assertEquals(listOf("张三", "发送"), r.phone.taps)
    }

    @Test fun perTaskAgreementCoversOnlyThisTask() = runTest {
        val access = AppAccessState(stepConfirm = setOf(WX))
        val r = run(Phone(chat()), access, answer = AskFirstChoice.Always)
        r.tap("张三"); r.tap("发送")
        assertEquals(1, r.cards.asked.size)
        // 新任务重新问
        val r2 = run(Phone(chat()), access, answer = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r2.tap("发送")))
        assertTrue(r2.phone.taps.isEmpty())
    }

    @Test fun perTaskAppUnattendedIsNotDone() = runTest {
        val r = run(Phone(chat()), AppAccessState(stepConfirm = setOf(WX)), answer = AskFirstChoice.Once,
            provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(r.tap("发送")))
        assertTrue(r.phone.taps.isEmpty())
        assertTrue(r.cards.asked.isEmpty())
    }

    // ---------- 确认卡超时按取消 ----------

    // U-10:超时只取消这一下,不算拒绝;再到同类动作照常再问(拒绝才是本任务不再问)
    @Test fun expiredCardCancelsThisStepButAsksAgainNextTime() = runTest {
        val r = run(Phone(chat()), AppAccessState(stepConfirm = setOf(WX)), answer = AskFirstChoice.Expired)
        assertEquals(Refusals.ASK_FIRST_EXPIRED, error(r.tap("发送")))
        assertEquals(Refusals.ASK_FIRST_EXPIRED, error(r.tap("发送")))
        assertEquals(2, r.cards.asked.size)
        assertTrue(r.phone.taps.isEmpty())
        // 不同于没答(unconfirmed):模型不可恢复地被告知按取消
        val content = Refusals.askFirst(Refusals.ASK_FIRST_EXPIRED, AskFirst.appStep(WX))
        assertEquals(JsonPrimitive(false), content["recoverable"])
    }

    // ---------- 解除限制 ----------

    private fun permission() = screen("com.android.permissioncontroller",
        el("要允许“高德地图”获取此设备的位置信息吗？", 100), el("仅在使用该应用时允许", 600), el("不允许", 700))

    @Test fun systemUnlockSkipsPermissionCardOnlyWhenAttended() = runTest {
        val locked = run(Phone(permission()), AppAccessState(), answer = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(locked.tap("仅在使用该应用时允许")))

        val open = run(Phone(permission()), AppAccessState(), answer = AskFirstChoice.Deny, unlocks = SafetyUnlocks(systemSettings = true))
        assertNull(error(open.tap("仅在使用该应用时允许")))
        assertTrue(open.cards.asked.isEmpty())

        // 无人值守、定时:解除限制不生效
        val night = run(Phone(permission()), AppAccessState(), answer = AskFirstChoice.Once, unlocks = SafetyUnlocks(systemSettings = true),
            provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(night.tap("仅在使用该应用时允许")))
        assertTrue(night.phone.taps.isEmpty())
    }

    @Test fun unlocksNeverCoverPaymentOrPerTaskApp() {
        val all = SafetyUnlocks(true, true, true)
        assertFalse(all.covers(AskFirst.Kind.Payment))
        assertFalse(all.covers(AskFirst.Kind.AppStep))
        assertFalse(all.covers(AskFirst.Kind.DeleteReminder))
        assertTrue(all.covers(AskFirst.Kind.SendCode))
        assertFalse(SafetyUnlocks.NONE.any)
    }

    @Test fun ownAppNeedsUnlock() = runTest {
        val self = "xianhuang.mobile.dev"
        val own = screen(self, el("设置", 100))
        val locked = run(Phone(own), AppAccessState(), answer = null, self = self)
        assertEquals(Refusals.OWN_APP, error(locked.tap("设置")))
        val open = run(Phone(screen(self, el("设置", 100))), AppAccessState(), answer = null, self = self, unlocks = SafetyUnlocks(ownApp = true))
        assertNull(error(open.tap("设置")))
        val night = run(Phone(screen(self, el("设置", 100))), AppAccessState(), answer = null, self = self, unlocks = SafetyUnlocks(ownApp = true),
            provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        assertEquals(Refusals.OWN_APP, error(night.tap("设置")))
    }
}
