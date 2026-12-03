package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.FakeDecisionModel
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftReplayTest {
    private val goal = "在备忘录里写今天天气不错"

    /** 首页被一层广告盖住:路线第 2 步(点「新建」)的锚点对不上;点「关闭」回到首页。 */
    private fun popupScreen(vararg extra: UiElement) = Notes.screen().apply {
        pages["popup"] = listOf(
            ui("@e51", "text", "新用户专享", listOf(100, 300, 900, 360), clickable = false),
            ui("@e52", "button", "关闭", listOf(850, 250, 950, 300)),
        ) + extra
        links["popup" to "关闭"] = "home"
        // 打开 App 后先到广告页
        pagesAfterLaunch = "popup"
    }

    private class Rig(val soft: SoftReplay, val replayer: Replayer, val fake: FakeDecisionModel, val sink: Events, val screen: PagedScreen)

    private fun rig(screen: PagedScreen, fake: FakeDecisionModel = FakeDecisionModel(), mode: DecisionMode = DecisionMode.On): Rig {
        val sink = Events()
        val d = toolDispatcher(screen).also { it.captureTargets = true }
        val executor = ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink))
        val replayer = Replayer(d, executor, gate = {}, sink = sink)
        val decider = Decider(fake, DecisionPolicy.of(mode).copy(softReplay = true), sink)
        return Rig(SoftReplay(replayer, d, executor, decider, {}, sink), replayer, fake, sink, screen)
    }

    private val choiceOf = RouteChoice(Notes.route(), listOf("今天天气不错"))

    private suspend fun Rig.go(): SoftResult = soft.run(goal, choiceOf, replayer.run(choiceOf))

    private fun snap(vararg e: UiElement, pkg: String = "com.notes") = ScreenSnapshot("x1", pkg, e.toList(), 1000, 1000)

    // ---------- 宿主侧的确定性检测(不问决策模型) ----------

    @Test fun blockerScreensHandBackWithoutAskingTheDecisionModel() = runTest {
        val words = listOf("请输入验证码", "向右拖动滑块完成拼图", "登录后查看更多", "请输入支付密码", "请进行刷脸验证", "去支付",
            "授权手机号", "本机号码一键登录", "允许访问你的位置", "Sign in to continue")
        for (w in words) {
            val s = popupScreen(ui("@e59", "text", w, listOf(100, 400, 900, 460), clickable = false))
            // 决策模型就算 0.99 把握选点「关闭」也不该被问到
            val r = rig(s, FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.99)))
            val out = r.go()
            assertEquals(w, SoftReplay.BLOCKED, out.reason)
            assertTrue(w, r.fake.calls.isEmpty())
            assertTrue(w, r.screen.taps.isEmpty())
            assertTrue(w, out.steps.isEmpty())
        }
    }

    @Test fun blockerCoversPasswordFieldsAndPaymentPages() {
        assertNotNull(SoftReplayScreen.blocker(snap(UiElement("@a", "edit", "", 1, 1, listOf(0, 0, 9, 9), null, true, true, false, secret = true))))
        assertNotNull(SoftReplayScreen.blocker(snap(ui("@a", "text", "确认支付 ¥12.00", listOf(0, 0, 999, 60)))))
        assertNotNull(SoftReplayScreen.blocker(ScreenSnapshot("x", "com.a", emptyList(), 1000, 1000, protected = true)))
        assertNull(SoftReplayScreen.blocker(snap(*Notes.home.toTypedArray())))
    }

    @Test fun consentAndIrreversibleControlsNeverBecomeCandidates() {
        val s = snap(
            ui("@a", "button", "立即领取", listOf(0, 100, 300, 160)),
            ui("@b", "button", "领取", listOf(0, 160, 300, 220)),
            ui("@c", "button", "同意", listOf(0, 220, 300, 280)),
            ui("@d", "button", "授权", listOf(0, 280, 300, 340)),
            ui("@e", "button", "提交订单", listOf(0, 340, 300, 400)),
            ui("@f", "button", "发送", listOf(0, 400, 300, 460)),
            ui("@g", "button", "删除", listOf(0, 460, 300, 520)),
            ui("@h", "button", "关闭", listOf(0, 520, 300, 580)),
            ui("@i", "button", "跳过", listOf(0, 580, 300, 640)),
            ui("@j", "switch", "自动同步", listOf(0, 640, 300, 700)),
            ui("@k", "edit", "标题", listOf(0, 700, 300, 760), editable = true),
            ui("@l", "text", "说明文字", listOf(0, 760, 300, 820), clickable = false),
        )
        val names = SoftReplayScreen.candidates(s, listOf("新建")) { false }.map { it.element.name }
        assertEquals(listOf("关闭", "跳过"), names)
    }

    @Test fun questionNeverOffersConsentEvenIfTheModelWouldPickIt() = runTest {
        val s = popupScreen(ui("@e53", "button", "立即领取", listOf(100, 700, 900, 780)))
        val r = rig(s, FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.95, "escalate_to_llm" to 0.01)))
        r.go()
        val q = r.fake.calls.first().questions.getValue(SoftReplay.QUESTION) as ai.xianhuang.agent.core.decision.DecisionQuestion.Choice
        assertTrue(q.options.values.none { "领取" in it })
        assertFalse("立即领取" in r.screen.taps)
    }

    // ---------- 候选与问题的写法 ----------

    @Test fun candidatesSkipStepsAlreadyDoneAndRankByRoute() = runTest {
        val r = rig(Notes.screen())
        val home = snap(*Notes.home.toTypedArray(), ui("@e70", "button", "设置", listOf(0, 900, 200, 999)))
        // 路线第 2 步(点「新建」)已经做过:它的控件不再给
        val ask = r.soft.prepare(goal, choiceOf, 2, home, listOf("tap a"))
        assertTrue(ask.candidates.none { it.element.name == "新建" })
        assertEquals(listOf("设置"), ask.candidates.map { it.element.name })
        // 还没做:「新建」是路线下一步(route_next),也不重复成候选
        val ask2 = r.soft.prepare(goal, choiceOf, 1, home, emptyList())
        assertTrue(ask2.routeNextOffered)
        assertEquals("新建", ask2.routeTarget?.name)
        assertTrue(ask2.candidates.none { it.element.name == "新建" })
        assertEquals(listOf("route_next", "c1", "back", "done", "escalate_to_llm"), ask2.question.options.keys.toList())
    }

    @Test fun instructionsCarryGoalAndScreenStateCarriesOnlyCandidatesAndHistory() = runTest {
        val r = rig(Notes.screen())
        val history = (1..12).map { "step $it" }
        val ask = r.soft.prepare(goal, choiceOf, 1, snap(*Notes.home.toTypedArray()), history)
        val ins = ask.question.instructions
        assertTrue(ins, goal in ins && "全部笔记" in ins && "phone_tap 「新建」" in ins)
        assertEquals(setOf("candidates", "history"), ask.state.keys)
        // 历史完整不截断
        assertEquals(history, (ask.state["history"] as JsonArray).map { it.jsonPrimitive.content })
    }

    // ---------- 执行与各交还条件 ----------

    @Test fun closesPopupThenResumesRouteThroughTheSameExecutor() = runTest {
        val r = rig(popupScreen(), FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.95, "escalate_to_llm" to 0.02)))
        val out = r.go()
        assertEquals(out.steps.toString(), SoftReplay.ROUTE_COMPLETED, out.reason)
        assertEquals(ReplayOutcome.Completed(3), out.outcome)
        assertEquals(listOf("关闭", "新建"), r.screen.taps)
        assertEquals(listOf("今天天气不错"), r.screen.typed)
        assertEquals(1, out.steps.size)
        // 软回放的点击经执行入口,记录来源是 soft_replay
        assertTrue(r.sink.all.filterIsInstance<RunEvent.ToolResult>().any { it.source == "soft_replay" && it.tool == "phone_tap" })
        val d = r.sink.all.filterIsInstance<RunEvent.Decision>().single()
        assertEquals("soft_replay", d.role); assertTrue(d.adopted)
    }

    @Test fun belowTheSoftReplayThresholdHandsBack() = runTest {
        // 默认门槛(0.75)够了,软回放的门槛(0.9 且领先 0.4)不够
        for (a in listOf(choice("c1", 0.85, "back" to 0.05), choice("c1", 0.92, "back" to 0.6))) {
            val r = rig(popupScreen(), FakeDecisionModel().answer(SoftReplay.QUESTION, a))
            val out = r.go()
            assertEquals(SoftReplay.NOT_CONFIDENT, out.reason)
            assertTrue(r.screen.taps.isEmpty())
            assertFalse(r.sink.all.filterIsInstance<RunEvent.Decision>().single().adopted)
        }
    }

    @Test fun thresholdIsPerRoleAndConfigurable() {
        val p = DecisionPolicy.of(DecisionMode.On)
        val a = choice("c1", 0.85, "back" to 0.05)
        assertTrue(p.confident(a))
        assertFalse(p.confident(a, SoftReplay.ROLE))
        val loose = p.copy(roleChoice = mapOf(SoftReplay.ROLE to DecisionPolicy.ChoiceThreshold(0.8, 0.3)))
        assertTrue(loose.confident(a, SoftReplay.ROLE))
    }

    @Test fun escalateHandsBack() = runTest {
        val r = rig(popupScreen(), FakeDecisionModel().answer(SoftReplay.QUESTION, choice("escalate_to_llm", 0.97)))
        assertEquals(SoftReplay.ESCALATED, r.go().reason)
        assertTrue(r.screen.taps.isEmpty())
    }

    @Test fun doneIsNeverAdoptedButHandedToTheModelForChecking() = runTest {
        val r = rig(popupScreen(), FakeDecisionModel().answer(SoftReplay.QUESTION, choice("done", 0.99)))
        val out = r.go()
        assertEquals(SoftReplay.CLAIMED_DONE, out.reason)
        assertTrue(out.claimedDone)
        // 路线结局不变:不当成走完,交还主模型看屏幕、经完成核查
        assertTrue(out.outcome is ReplayOutcome.Diverged)
        assertTrue(r.screen.taps.isEmpty())
        assertFalse(r.sink.all.filterIsInstance<RunEvent.Decision>().single().adopted)
    }

    @Test fun dispatchedWriteWithoutVisiblePostconditionIsNotAutomaticallyRetried() = runTest {
        val s = Notes.screen()
        s.links.clear() // 新建接到了点击，但页面没有给出预期变化。
        val r = rig(s, FakeDecisionModel().answer(SoftReplay.QUESTION, choice("route_next", 0.99)))
        val first = r.replayer.run(choiceOf)
        assertTrue(first is ReplayOutcome.Diverged && first.executed)
        assertEquals(listOf("新建"), s.taps)
        val out = r.soft.run(goal, choiceOf, first)
        assertEquals(SoftReplay.ACTION_FAILED, out.reason)
        assertEquals(listOf("新建"), s.taps)
        assertTrue(r.fake.calls.isEmpty())
    }

    @Test fun routeNextWithUnknownWriteResultStopsAfterOneDispatch() = runTest {
        val s = Notes.screen().apply { links.clear(); page = "home"; pkg = "com.notes" }
        val r = rig(s, FakeDecisionModel().answer(SoftReplay.QUESTION, choice("route_next", 0.99)))
        val first = ReplayOutcome.Diverged(1, "home", "home", executed = false)
        val out = r.soft.run(goal, choiceOf, first)
        assertEquals(SoftReplay.ACTION_FAILED, out.reason)
        assertTrue((out.outcome as ReplayOutcome.Diverged).executed)
        assertEquals(1, out.outcome.done)
        assertEquals(listOf("新建"), s.taps)
        assertEquals(1, r.fake.calls.size)
    }

    @Test fun resumedRouteWithUnknownWriteResultDoesNotReenterDecisionLoop() = runTest {
        val s = popupScreen().apply { links.remove("home" to "新建") }
        val r = rig(s, FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.99)))
        val out = r.go()
        assertEquals(SoftReplay.ACTION_FAILED, out.reason)
        assertTrue((out.outcome as ReplayOutcome.Diverged).executed)
        assertEquals(listOf("关闭", "新建"), s.taps)
        assertEquals(1, r.fake.calls.size)
    }

    @Test fun twoUnchangedActionsHandBack() = runTest {
        val s = popupScreen(ui("@e54", "button", "跳过", listOf(100, 800, 300, 860)))
        s.links.clear()
        val r = rig(s, FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.95)))
        val out = r.go()
        assertEquals(SoftReplay.NO_CHANGE, out.reason)
        assertEquals(2, out.steps.size)
        // 点过的不再给:两次点的是不同的控件
        assertEquals(2, r.screen.taps.toSet().size)
    }

    @Test fun stepLimitHandsBack() = runTest {
        val s = Notes.screen()
        s.pagesAfterLaunch = "p0"
        for (i in 0..SoftReplay.MAX_STEPS + 1) {
            s.pages["p$i"] = listOf(ui("@e6$i", "button", "下一页$i", listOf(100, 500, 900, 560)))
            s.links["p$i" to "下一页$i"] = "p${i + 1}"
        }
        val r = rig(s, FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.95)))
        val out = r.go()
        assertEquals(SoftReplay.STEP_LIMIT, out.reason)
        assertEquals(SoftReplay.MAX_STEPS, out.steps.size)
    }

    @Test fun decisionErrorHandsBack() = runTest {
        val fake = FakeDecisionModel().apply { failWith = ModelError.Network(java.io.IOException("timeout")) }
        val r = rig(popupScreen(), fake)
        assertEquals(SoftReplay.DECISION_FAILED, r.go().reason)
        assertNotNull(r.sink.all.filterIsInstance<RunEvent.Decision>().single().error)
    }

    @Test fun shadowModeDoesNotExecute() = runTest {
        val r = rig(popupScreen(), FakeDecisionModel().answer(SoftReplay.QUESTION, choice("c1", 0.99)), DecisionMode.Shadow)
        assertFalse(r.soft.executes)
        assertTrue(r.soft.shadows)
        val first = r.replayer.run(choiceOf)
        val snap = r.replayer.read()!!
        val sh = r.soft.shadowAsk(goal, choiceOf, first, snap)!!
        assertEquals("c1", sh.choice)
        sh.compare("c1")
        assertTrue(r.screen.taps.isEmpty())
        val d = r.sink.all.filterIsInstance<RunEvent.Decision>().single()
        assertEquals("soft_replay", d.role); assertEquals("c1", d.llmChoice); assertEquals(true, d.agrees); assertFalse(d.adopted)
    }

    @Test fun llmChoiceMapsTheMainModelsStepOntoTheSameOptions() = runTest {
        val r = rig(Notes.screen())
        val home = snap(*Notes.home.toTypedArray(), ui("@e70", "button", "设置", listOf(0, 900, 200, 999)))
        val ask = r.soft.prepare(goal, choiceOf, 1, home, emptyList())
        fun tap(ref: String, sid: String = "x1") = JsonObject(mapOf("ref" to JsonPrimitive(ref), "snapshotId" to JsonPrimitive(sid)))
        assertEquals("route_next", SoftReplay.llmChoice(ask, Verb.Tap, tap("@e2")))
        assertEquals("c1", SoftReplay.llmChoice(ask, Verb.Tap, tap("@e70")))
        assertEquals("other", SoftReplay.llmChoice(ask, Verb.Tap, tap("@e70", "old")))
        assertEquals("back", SoftReplay.llmChoice(ask, Verb.Back, null))
        assertEquals("done", SoftReplay.llmChoice(ask, null, null))
        assertEquals("escalate_to_llm", SoftReplay.llmChoice(ask, Verb.AskUser, null))
        assertEquals("other", SoftReplay.llmChoice(ask, Verb.TypeText, null))
    }

    @Test fun softReplayFollowsItsOwnRoleMode() {
        fun soft(policy: DecisionPolicy): SoftReplay {
            val d = toolDispatcher(popupScreen())
            val executor = ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(Events()))
            return SoftReplay(Replayer(d, executor, gate = {}, sink = Events()), d, executor,
                Decider(FakeDecisionModel(), policy.copy(softReplay = true), Events()), {}, Events())
        }
        val shadowRole = soft(DecisionPolicy(DecisionMode.On, roles = mapOf(SoftReplay.ROLE to DecisionMode.Shadow, "message_route" to DecisionMode.On)))
        assertFalse(shadowRole.executes)
        assertTrue(shadowRole.shadows)
        val offRole = soft(DecisionPolicy(DecisionMode.On, roles = mapOf("message_route" to DecisionMode.On)))
        assertFalse(offRole.executes)
        assertFalse(offRole.shadows)
        assertTrue(soft(DecisionPolicy(DecisionMode.On, roles = mapOf(SoftReplay.ROLE to DecisionMode.On))).executes)
    }
}
