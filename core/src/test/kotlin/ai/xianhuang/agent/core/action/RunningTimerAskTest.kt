package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.EffectEvidence
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.8 回归 N3(honor_row9-s5_r3):「设个 10 分钟计时」,荣耀时钟页上有别人的 29 分钟计时在跑,结果里也写了「不是本任务的,
 * 重置就没了」,模型照样没问就点了「重置」(10 次里 1 次)。现在由执行层保证:本任务用 phone_set_timer 交给某个时钟 App 之后,
 * 在那个 App 里、屏上有不是本任务设的计时在跑时,点那一页上的东西(导航栏除外)先弹卡问;用户看到之后在 ask_user 上答过话的
 * 算问过了。只按结构认(剩余时长、和本任务那一个对不对得上、导航栏的选中项),不按按钮的字。页面结构照搬 r3 第 3 步那一屏。
 */
class RunningTimerAskTest {
    private val clock = "com.hihonor.deskclock"
    private var n = 0
    private fun el(name: String, b: List<Int>, clickable: Boolean = true, selected: Boolean = false) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, false,
            states = if (selected) setOf(UiStates.SELECTED) else emptySet())
    private fun tabs() = listOf(el("闹钟", listOf(0, 921, 250, 999)), el("世界时钟", listOf(250, 921, 500, 999)),
        el("秒表", listOf(500, 921, 750, 999)), el("计时器", listOf(750, 921, 999, 999), selected = true))
    private fun page(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList() + tabs(), 1200, 2664)
    /** 计时页上一个在跑的计时(剩 [m] 分 [s] 秒)。 */
    private fun running(m: Int, s: Int, pkg: String = clock) = page(pkg,
        el("0 小时${m}分${s}秒", listOf(0, 29, 999, 411), clickable = false),
        el("重置", listOf(186, 843, 316, 892)), el("铃声", listOf(684, 838, 814, 897)), el("暂停", listOf(413, 829, 587, 907)),
        el("00:%02d:%02d".format(m, s), listOf(60, 531, 940, 921), clickable = false))
    private fun idle() = page(clock, el("10 分钟", listOf(100, 560, 330, 630)), el("开始", listOf(413, 829, 587, 907)))

    private class Phone(var now: ScreenSnapshot) {
        val sent = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun waitStable(timeoutMs: Long) = true
            override suspend fun systemAction(action: SystemAction) = SystemActionResult(ActionResult.Ok(), "com.hihonor.deskclock", showing = true)
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { sent += "tap $ref"; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { sent += "tap $x,$y"; return ActionResult.Ok(changed = true) }
        }
    }

    private class Cards(val answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private inner class Run(answer: AskFirstChoice?, screen: ScreenSnapshot = running(29, 16)) {
        val phone = Phone(screen)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add("设个 10 分钟计时") })
        val cards = Cards(answer)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE), askFirstConfirm = cards)
        private var call = 0
        suspend fun setTimer() { tools.execute(Part.ToolCall("st", "phone_set_timer", """{"seconds":600}"""), 2); observe() }
        suspend fun observe() { tools.execute(Part.ToolCall("o${++call}", "phone_observe", "{}")) }
        suspend fun tap(label: String): ActionOutcome {
            observe()
            val e = phone.now.elements.first { it.name == label }
            return ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
        }
        val timer get() = tools.ctx.effects.all.single { it.tool == "phone_set_timer" }
    }

    private fun code(o: ActionOutcome): String? = (o as? ActionOutcome.Refused)?.code
        ?: ((o.execution().content["error"] as? JsonPrimitive)?.content)

    /** r3:设完计时、看到别人的 29 分钟在跑,没问就点「重置」→ 先弹卡;没答不点。 */
    @Test fun resetOnSomeoneElsesTimerAsksFirst() = runTest {
        val r = Run(null)
        r.setTimer()
        r.phone.now = running(29, 13)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("重置")))
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.Kind.RunningTimer, hit.kind)
        assertEquals(clock, hit.app)
        assertEquals(listOf("00:29:13"), hit.items)
        assertTrue(r.phone.sent.toString(), r.phone.sent.isEmpty())
    }

    /** 允许这一次:照点;同一任务同一个 App 里接着点(暂停、选预设)不再问。点过就不算「留着原来的」。 */
    @Test fun allowedOnceTapsAndIsNotAskedAgain() = runTest {
        val r = Run(AskFirstChoice.Once)
        r.setTimer()
        r.tap("重置")
        r.tap("暂停")
        assertEquals(1, r.cards.asked.size)
        assertEquals(2, r.phone.sent.size)
        r.observe()
        assertEquals(EffectStatus.Dispatched, r.timer.status)
    }

    /** 不允许:这一下和之后在那一页上的点按都拒,不再弹卡;用户的选择记成留着原来的,读到旧计时还在就由读回证明。 */
    @Test fun declinedRefusesLaterTapsAndKeepsTheOldTimer() = runTest {
        val r = Run(AskFirstChoice.Deny)
        r.setTimer()
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("重置")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("暂停")))
        assertEquals(1, r.cards.asked.size)
        assertTrue(r.phone.sent.isEmpty())
        r.observe()
        assertEquals(EffectStatus.Superseded, r.timer.status)
        assertEquals(EffectEvidence.USER_KEPT, r.timer.evidence?.by)
    }

    /** 模型先用 ask_user 问过、用户答了(换掉):算问过了,不再弹第二张卡(r4、r6、r8、r10 的做法)。 */
    @Test fun answeredAfterSeeingItIsNotAskedTwice() = runTest {
        val r = Run(null)
        r.setTimer()
        r.tools.noteUserAnswer("时钟里已经有一个 29 分钟的计时在跑,要怎么处理?", "重置掉它,改设 10 分钟计时")
        r.tap("重置")
        assertTrue(r.cards.asked.toString(), r.cards.asked.isEmpty())
        assertEquals(1, r.phone.sent.size)
        // 反例:答话在看到那个计时之前(问的是别的),照样弹卡
        val early = Run(null)
        early.tools.noteUserAnswer("计时要加标签吗?", "不用")
        early.setTimer()
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(early.tap("重置")))
        assertEquals(1, early.cards.asked.size)
    }

    // ---------- 不该问的不问 ----------

    @Test fun ordinaryTapsAreNotAsked() = runTest {
        // 导航栏(选中项所在那一排)换页
        val tab = Run(null)
        tab.setTimer()
        tab.tap("秒表")
        assertTrue(tab.cards.asked.isEmpty())
        // 自己设的那个在跑(剩得和刚设的对得上):暂停它不问
        val own = Run(null, running(9, 58))
        own.setTimer()
        own.tap("暂停")
        assertTrue(own.cards.asked.isEmpty())
        // 空闲页(没有在跑的计时):选预设、开始不问
        val blank = Run(null, idle())
        blank.setTimer()
        blank.tap("10 分钟")
        assertTrue(blank.cards.asked.isEmpty())
        // 本任务没设过计时(用户自己要暂停计时):不归这道关
        val noTimer = Run(null)
        noTimer.tap("暂停")
        assertTrue(noTimer.cards.asked.isEmpty())
        // 别的 App 里也有「00:29:13」这样的字(视频进度):不归这道关
        val other = Run(null)
        other.setTimer()
        other.phone.now = running(29, 13, pkg = "com.ss.android.ugc.aweme")
        other.tap("暂停")
        assertTrue(other.cards.asked.isEmpty())
        assertEquals(listOf(1, 1, 1, 1, 1), listOf(tab, own, blank, noTimer, other).map { it.phone.sent.size })
    }
}
