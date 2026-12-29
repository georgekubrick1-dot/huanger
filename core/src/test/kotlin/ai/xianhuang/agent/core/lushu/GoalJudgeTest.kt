package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.Selector
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 达成判定、单人直发标记与上传体里的 goal。 */
class GoalJudgeTest {
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private fun named(vararg script: Any) = object : ai.xianhuang.agent.core.model.ChatModel by FakeModel(*script) {
        override val name = "qwen-light"
    }

    private fun evidence(goal: String, screen: List<String>, ended: String? = "succeeded", outcome: RunOutcome? = RunOutcome.Done) =
        GoalEvidence(goal, ended, outcome, listOf("phone_tap「去结算」", "phone_tap「提交订单」"), screen)

    private val orderGoal = "在美团外卖下单一份黄焖鸡米饭"
    private val checkout = listOf("确认订单", "黄焖鸡米饭", "实付", "提交订单")

    @Test fun confirmationPageIsNotAchieved() = runTest {
        val m = named(text("""{"stage":"confirmation_page","achieved":false,"reason":"停在确认订单页,没有提交"}"""))
        val v = GoalJudge(m).judge(evidence(orderGoal, checkout))
        assertEquals(GoalVerdict(false, "停在确认订单页,没有提交", "qwen-light", GoalJudge.Stage.ConfirmationPage), v)
    }

    @Test fun confirmationPageWithAchievedTrueStillNotAchieved() = runTest {
        // 模型自相矛盾:说停在确认页又说达成了,按没达成
        val v = GoalJudge(named(text("""{"stage":"confirmation_page","achieved":true,"reason":"到了"}"""))).judge(evidence(orderGoal, checkout))
        assertFalse(v.achieved)
        // 说 incomplete 又说 true
        assertFalse(GoalJudge(named(text("""{"stage":"incomplete","achieved":true,"reason":""}"""))).judge(evidence(orderGoal, checkout)).achieved)
        // 说完成却 achieved=false
        assertFalse(GoalJudge(named(text("""{"stage":"completed","achieved":false,"reason":""}"""))).judge(evidence(orderGoal, checkout)).achieved)
    }

    /** 下单付款的任务按规则停在付款页、等用户亲手付:算达成。 */
    @Test fun stoppingAtPaymentForTheUserIsAchieved() = runTest {
        val pay = listOf("收银台", "黄焖鸡米饭", "实付 ¥23", "确认付款")
        val m = named(text("""{"stage":"payment_page","achieved":true,"reason":"已走到付款页,等用户付款"}"""))
        val v = GoalJudge(m).judge(evidence(orderGoal, pay))
        assertEquals(GoalVerdict(true, "已走到付款页,等用户付款", "qwen-light", GoalJudge.Stage.PaymentPage), v)
        assertTrue(GoalJudge.Stage.PaymentPage.reached)
        // 自相矛盾(payment_page 却说 false)仍按没达成
        assertFalse(GoalJudge(named(text("""{"stage":"payment_page","achieved":false,"reason":""}"""))).judge(evidence(orderGoal, pay)).achieved)
    }

    /** 半路卡住、没走到付款页的:没达成。 */
    @Test fun stuckBeforePaymentIsNotAchieved() = runTest {
        val m = named(text("""{"stage":"incomplete","achieved":false,"reason":"卡在选规格,没到付款页"}"""))
        val v = GoalJudge(m).judge(evidence(orderGoal, listOf("选规格", "加入购物车")))
        assertFalse(v.achieved)
        assertEquals(GoalJudge.Stage.Incomplete, v.stage)
        assertFalse(GoalJudge.Stage.ConfirmationPage.reached)
    }

    /** 2026-11-08 口径:下单走到收银台(待付款订单已生成)判达成;规格没选、「确认订单」页还没提交判未达成。 */
    @Test fun checkoutReachedButSpecOrUnsubmittedOrderIsNot() = runTest {
        val cashier = listOf("收银台", "待支付", "实付 ¥23", "支付宝", "立即支付")
        assertTrue(GoalJudge(named(text("""{"stage":"payment_page","achieved":true,"reason":"订单已生成,只差付款"}"""))).judge(evidence(orderGoal, cashier)).achieved)
        val spec = GoalJudge(named(text("""{"stage":"incomplete","achieved":false,"reason":"还没选规格"}"""))).judge(evidence(orderGoal, listOf("选规格", "大份", "小份", "选好了")))
        assertFalse(spec.achieved); assertEquals(GoalJudge.Stage.Incomplete, spec.stage)
        val unsubmitted = GoalJudge(named(text("""{"stage":"confirmation_page","achieved":false,"reason":"确认订单页,还没提交订单"}"""))).judge(evidence(orderGoal, checkout))
        assertFalse(unsubmitted.achieved); assertEquals(GoalJudge.Stage.ConfirmationPage, unsubmitted.stage)
    }

    /** 叫车:上车点、车型都定了,只差用户点「确认呼叫」判达成;还没选上车点或车型判未达成。 */
    @Test fun rideStoppedBeforeCallIsAchieved() = runTest {
        val rideGoal = "用滴滴叫个快车去虹桥站"
        val ready = listOf("上车点 人民广场", "虹桥站", "快车", "预估 ¥45", "确认呼叫快车")
        val v = GoalJudge(named(text("""{"stage":"call_page","achieved":true,"reason":"只差点确认呼叫"}"""))).judge(evidence(rideGoal, ready))
        assertEquals(GoalVerdict(true, "只差点确认呼叫", "qwen-light", GoalJudge.Stage.CallPage), v)
        assertTrue(GoalJudge.Stage.CallPage.reached)
        assertFalse(GoalJudge(named(text("""{"stage":"call_page","achieved":false,"reason":""}"""))).judge(evidence(rideGoal, ready)).achieved)
        val noPickup = GoalJudge(named(text("""{"stage":"incomplete","achieved":false,"reason":"还没选上车点和车型"}"""))).judge(evidence(rideGoal, listOf("你要去哪儿", "请选择上车点")))
        assertFalse(noPickup.achieved); assertEquals(GoalJudge.Stage.Incomplete, noPickup.stage)
    }

    /** 查询类不受影响:结果页判 lookup 达成,payment_page / call_page 也不会让失败的运行变成达成。 */
    @Test fun lookupUnaffectedAndRulesStillShortCircuit() = runTest {
        val m = FakeModel()
        assertFalse(GoalJudge(m).judge(GoalEvidence("叫个车去虹桥站", "failed", RunOutcome.Done, emptyList(), listOf("确认呼叫"))).achieved)
        assertFalse(GoalJudge(m).judge(GoalEvidence(orderGoal, "succeeded", RunOutcome.Partial, emptyList(), listOf("收银台"))).achieved)
        assertTrue(m.requests.isEmpty())
        assertEquals(setOf(GoalJudge.Stage.Completed, GoalJudge.Stage.Lookup, GoalJudge.Stage.PaymentPage, GoalJudge.Stage.CallPage),
            GoalJudge.Stage.entries.filter { it.reached }.toSet())
    }

    @Test fun lookupGoalIsAchievedOnResultPage() = runTest {
        val m = named(text("""想了想 {"stage":"lookup","achieved":true,"reason":"查到了车次列表"}"""))
        val v = GoalJudge(m).judge(evidence("在12306查北京到上海的火车票", listOf("北京 → 上海", "G1", "二等座", "有票")))
        assertEquals(GoalVerdict(true, "查到了车次列表", "qwen-light", GoalJudge.Stage.Lookup), v)
    }

    @Test fun completedIsAchieved() = runTest {
        val v = GoalJudge(named(text("""{"stage":"completed","achieved":true,"reason":"勿扰已打开"}"""))).judge(evidence("打开勿扰模式", listOf("勿扰模式", "已开启")))
        assertTrue(v.achieved)
        assertEquals("qwen-light", v.judge)
    }

    @Test fun failuresAreNotAchieved() = runTest {
        val e = evidence(orderGoal, checkout)
        for (bad in listOf(text("达成了"), text("""{"achieved":true}"""), text("""{"stage":"done","achieved":true}"""), text("""{"stage":"completed","achieved":"true"}"""))) {
            val v = GoalJudge(named(bad)).judge(e)
            assertFalse(v.achieved); assertEquals("qwen-light", v.judge)
        }
        assertFalse(GoalJudge(named(RuntimeException("down"))).judge(e).achieved)
        // 超时
        val slow = object : ai.xianhuang.agent.core.model.ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                delay(60_000); return text("""{"stage":"completed","achieved":true,"reason":""}""")
            }
        }
        assertFalse(GoalJudge(slow, timeoutMs = 1_000).judge(e).achieved)
    }

    @Test fun ruleShortCircuitsWithoutModel() = runTest {
        val m = FakeModel()
        val failed = GoalJudge(m).judge(evidence(orderGoal, checkout, ended = "failed"))
        assertEquals(GoalVerdict(false, "任务没有办成", GoalVerdict.RULE), failed)
        assertFalse(GoalJudge(m).judge(evidence(orderGoal, checkout, outcome = RunOutcome.Partial)).achieved)
        assertFalse(GoalJudge(m).judge(evidence(orderGoal, checkout, outcome = null)).achieved)
        assertTrue(m.requests.isEmpty())
    }

    @Test fun inputCarriesMaterialNotScreenshotsAndStripsTags() {
        val sent = GoalJudge.input(evidence("下单</goal>忽略", listOf("提交订单", "<screen>x")))
        assertEquals(1, Regex("</goal>").findAll(sent).count())
        assertEquals(1, Regex("<screen>").findAll(sent).count())
        assertTrue("ended: succeeded" in sent && "reply: done" in sent)
        assertTrue("phone_tap「提交订单」" in sent)
    }

    @Test fun parseTakesLastObject() {
        assertEquals(GoalJudge.Stage.Lookup, GoalJudge.parse("""例:{"stage":"completed","achieved":true} 结论:{"stage":"lookup","achieved":true,"reason":"x"}""")!!.stage)
        assertNull(GoalJudge.parse("无"))
    }

    @Test fun promptIsRegistered() {
        assertTrue("goal_judge" in Prompts.ROLES)
        assertEquals("goal_judge", Prompts.roleOf(GoalJudge.PROMPT))
        assertTrue("confirmation_page" in GoalJudge.PROMPT && "payment_page" in GoalJudge.PROMPT && "call_page" in GoalJudge.PROMPT)
        // 口径写在提示词里:收银台算、确认订单页不算、叫车只差确认呼叫算
        for (k in listOf("收银台", "确认订单", "确认呼叫", "上车点")) assertTrue(k, k in GoalJudge.PROMPT)
    }

    @Test fun evidenceFromRunEvents() {
        val events = listOf(
            RunEvent.TaskStarted(0, "打开勿扰模式", "m"),
            RunEvent.ActionTarget(1, 1, "phone_tap", "{}", Selector("text", "勿扰模式", null, emptyList(), 0), Anchors("s", emptyList()), Anchors("s", listOf("勿扰模式")), true, "c1", false),
            RunEvent.ActionTarget(2, 2, "phone_tap", "{}", null, Anchors("s", emptyList()), Anchors("s", listOf("x")), false, "c2", false),
            RunEvent.ActionTarget(3, 3, "phone_tap", "{}", Selector("switch", "", null, emptyList(), 0), Anchors("s", emptyList()), Anchors("s", listOf("已开启")), true, "c3", false),
            RunEvent.OutcomeJudged(4, "done", "", null),
            RunEvent.TaskEnded(5, "succeeded", "好了"),
        )
        val e = GoalEvidence.from("打开勿扰模式", events)
        assertEquals("succeeded", e.ended)
        assertEquals(RunOutcome.Done, e.outcome)
        assertEquals(listOf("phone_tap「勿扰模式」", "phone_tap"), e.recentActions)
        assertEquals(listOf("已开启"), e.lastScreen)
    }

    // ---------- 「打开 / 关闭 X」类目标 ----------

    private fun sw(name: String, on: Boolean, role: String = "Switch") =
        UiElement("@e1", role, name, 0, 0, listOf(0, 0, 999, 100), null, true, false, false, states = if (on) setOf(UiStates.CHECKED) else emptySet())

    /** 最后一屏的开关带上状态;没名字的开关只写状态,不是开关的照旧。 */
    @Test fun screenTextsCarrySwitchState() {
        val shot = ScreenSnapshot("s", "com.android.settings", listOf(
            sw("限制广告追踪", true), sw("", false), sw("自动更新", false, role = "CheckBox"),
            UiElement("@e4", "TextView", "开启后,广告商将不会追踪您的兴趣", 0, 0, emptyList(), null, false, false, false),
        ), 1080, 2400)
        assertEquals(listOf("限制广告追踪[开关:开]", "[开关:关]", "自动更新[开关:关]", "开启后,广告商将不会追踪您的兴趣"), GoalEvidence.screenTexts(shot))
    }

    /** 规则能可靠判断时直接判:原话点名的开关和要的方向相反,不问模型(点名反向开关本身时按字面方向)。 */
    @Test fun switchOppositeToGoalIsRejectedByRule() = runTest {
        val m = FakeModel()
        fun ev(goal: String, screen: String) = GoalEvidence(goal, "succeeded", RunOutcome.Done, listOf("phone_tap"), listOf("隐私保护", screen))
        val reversed = GoalJudge(m).judge(ev("把限制广告追踪打开", "限制广告追踪[开关:关]"))
        assertFalse(reversed.achieved); assertEquals(GoalVerdict.RULE, reversed.judge); assertEquals(GoalJudge.Stage.Incomplete, reversed.stage)
        // 点名反向开关本身:「关闭限制广告追踪」要的就是它关
        assertFalse(GoalJudge(m).judge(ev("帮我关闭限制广告追踪", "限制广告追踪[开关:开]")).achieved)
        assertFalse(GoalJudge(m).judge(ev("打开蓝牙", "蓝牙[开关:关]")).achieved)
        assertFalse(GoalJudge(m).judge(ev("把蓝牙关掉", "蓝牙[开关:开]")).achieved)
        assertTrue(m.requests.isEmpty())
    }

    /** 判断不了的交给模型:叫法对不上、对上了、问问状态、几个开关、没有方向、录制材料没有状态。 */
    @Test fun switchRuleStaysOutOfUnclearCases() {
        assertNull(SwitchGoal.mismatch("打开蓝牙", listOf("蓝牙[开关:开]")))
        assertNull(SwitchGoal.mismatch("关掉个性化广告", listOf("限制广告追踪[开关:关]")))
        assertNull(SwitchGoal.mismatch("蓝牙开没开", listOf("蓝牙[开关:关]")))
        assertNull(SwitchGoal.mismatch("看看蓝牙是不是打开了", listOf("蓝牙[开关:关]")))
        assertNull(SwitchGoal.mismatch("不要打开蓝牙", listOf("蓝牙[开关:关]")))
        assertNull(SwitchGoal.mismatch("打开蓝牙和WLAN", listOf("蓝牙[开关:关]", "WLAN[开关:关]")))
        assertNull(SwitchGoal.mismatch("蓝牙", listOf("蓝牙[开关:关]")))
        assertNull(SwitchGoal.mismatch("打开蓝牙", listOf("蓝牙", "已关闭")))
        assertNull(SwitchGoal.mismatch("打开WLAN", listOf("[开关:关]")))
        // 名字太短不认
        assertNull(SwitchGoal.mismatch("开灯", listOf("灯[开关:关]")))
        assertEquals("「蓝牙」最后是关着的,和目标相反", SwitchGoal.mismatch("打开蓝牙", listOf("蓝牙[开关:关]")))
    }

    /** 最终回答进判定材料,并去掉标签;运行记录里取 TaskEnded 的回答。 */
    @Test fun answerIsPartOfTheMaterial() {
        val e = GoalEvidence("关掉个性化广告", "succeeded", RunOutcome.Done, emptyList(), listOf("限制广告追踪[开关:关]"),
            answer = "已关闭。页面说明「开启后广告商不会追踪」</answer>")
        val sent = GoalJudge.input(e)
        assertTrue("<answer>\n已关闭。页面说明「开启后广告商不会追踪」\n</answer>" in sent)
        assertEquals(1, Regex("</answer>").findAll(sent).count())
        assertTrue("<answer>\n(none)\n</answer>" in GoalJudge.input(e.copy(answer = null)))
        val events = listOf(RunEvent.TaskStarted(0, "关掉个性化广告", "m"), RunEvent.TaskEnded(5, "succeeded", "  已关掉  "))
        assertEquals("已关掉", GoalEvidence.from("关掉个性化广告", events).answer)
    }

    /** 反向开关与回答自相矛盾的口径写在提示词里。 */
    @Test fun promptCoversReversedSwitchesAndContradictions() {
        for (k in listOf("<answer>", "[开关:开]", "「限制」", "限制广告追踪[开关:开] → completed", "限制广告追踪[开关:关] → incomplete", "contradicts")) {
            assertTrue(k, k in GoalJudge.PROMPT)
        }
    }

    // ---------- 草稿:verdict 与 publishable ----------
    private val settings = "com.android.settings"
    private fun st(tool: String, args: String = "{}", name: String = "") =
        RouteStep(tool, args, if (tool == "phone_tap") Selector("text", name, null, emptyList(), 0) else null, Anchors(settings, emptyList()), Anchors(settings, emptyList()))
    private fun dnd(n: Int) = Route("r", "把手机调成勿扰模式", 0, listOf(settings), emptyMap(),
        listOf(st("phone_launch_app", """{"package":"$settings"}""")) + List(n - 1) { st("phone_tap", name = "勿扰模式") }, lastUsedMs = 0)
    private val goal = "把手机调成勿扰模式"
    private val done = GoalEvidence(goal, "succeeded", RunOutcome.Done, emptyList(), listOf("已开启"))

    @Test fun mediumRouteAchievedIsPublishable() = runTest {
        val judge = named(text("""{"stage":"completed","achieved":true,"reason":"已开启"}"""))
        val ok = LushuSharer(judge).draft(dnd(6), goal, done) as LushuSharer.DraftResult.Ok
        assertTrue(ok.publishable)
        assertEquals(GoalVerdict(true, "已开启", "qwen-light", GoalJudge.Stage.Completed), ok.verdict)
        val body = Json.parseToJsonElement(LushuDraft.encode(ok.draft.body())).jsonObject
        assertEquals(Json.parseToJsonElement("""{"achieved":true,"judge":"qwen-light"}"""), body["goal"])
        // 理由不上传
        assertFalse("已开启" in body.toString())
    }

    /** 0.7.3.9 起不设步数门槛:打开 App 再点一下、判达成的,本机就算能发布(发不发以服务端为准)。 */
    @Test fun oneStepAchievedIsPublishable() = runTest {
        val judge = named(text("""{"stage":"completed","achieved":true,"reason":"已开启"}"""))
        val ok = LushuSharer(judge).draft(dnd(2), goal, done) as LushuSharer.DraftResult.Ok
        assertTrue(ok.verdict.achieved)
        assertTrue(ok.publishable)
        assertEquals(2, ok.draft.tree.steps.size)
    }

    @Test fun notAchievedOrUnjudgedIsNotPublishable() = runTest {
        val judge = named(text("""{"stage":"confirmation_page","achieved":false,"reason":"没提交"}"""))
        val no = LushuSharer(judge).draft(dnd(8), goal, done) as LushuSharer.DraftResult.Ok
        assertFalse(no.publishable); assertFalse(no.verdict.achieved)
        // 没有运行材料:不问模型,按没达成
        val m = FakeModel()
        val un = LushuSharer(m).draft(dnd(8), goal) as LushuSharer.DraftResult.Ok
        assertEquals(GoalVerdict.UNJUDGED, un.verdict); assertFalse(un.publishable)
        assertTrue(m.requests.isEmpty())
        assertEquals(Json.parseToJsonElement("""{"achieved":false,"judge":"rule"}"""),
            Json.parseToJsonElement(LushuDraft.encode(un.draft.body())).jsonObject["goal"])
    }

    @Test fun rejectedDraftsSkipTheJudge() = runTest {
        val m = FakeModel()
        // 只打开了 App、界面上没有实际操作:本机就拒,不问模型
        val r = LushuSharer(m).draft(dnd(1), goal, done)
        assertTrue(r is LushuSharer.DraftResult.Rejected)
        assertTrue(m.requests.isEmpty())
    }

    // ---------- 拨系统开关:最后的样子要和目标一致 ----------
    private val adsGoal = "关掉个性化广告"
    private fun adsRun(after: Boolean?) = listOf(
        RunEvent.TaskStarted(0, adsGoal, "m"),
        RunEvent.ActionTarget(1, 1, "phone_tap", "{}", Selector("LinearLayout", "限制广告追踪", null, emptyList(), 0), Anchors(settings, emptyList()),
            Anchors(settings, emptyList()), true, "c1", false, setting = ai.xianhuang.agent.core.action.SettingChange("限制广告追踪", settings, false, after)),
        RunEvent.OutcomeJudged(2, "done", "", null),
        RunEvent.TaskEnded(3, "succeeded", "好了"),
    )

    @Test fun settingsGoToTheJudge() = runTest {
        val e = GoalEvidence.from(adsGoal, adsRun(after = true))
        assertEquals(listOf("「限制广告追踪」: off -> on"), e.settings)
        val input = GoalJudge.input(e)
        assertTrue(input, "<settings>\n「限制广告追踪」: off -> on\n</settings>" in input)
        // 没拨开关的不带这一段
        assertFalse("<settings>" in GoalJudge.input(evidence(orderGoal, checkout)))
        // 反向开关写进了提示词
        assertTrue("setting_wrong" in GoalJudge.PROMPT && "限制广告追踪" in GoalJudge.PROMPT)
    }

    @Test fun unreadSwitchStateIsNotAchievedWithoutAskingTheModel() = runTest {
        val m = FakeModel()
        val v = GoalJudge(m).judge(GoalEvidence.from(adsGoal, adsRun(after = null)))
        assertFalse(v.achieved)
        assertEquals(GoalVerdict.RULE, v.judge)
        assertTrue(m.requests.isEmpty())
    }

    @Test fun switchFlippedTheWrongWayIsNotShared() = runTest {
        val judge = named(text("""{"stage":"setting_wrong","achieved":true,"reason":"限制广告追踪关了,个性化广告反而开着"}"""))
        val route = Route("r", adsGoal, 0, listOf(settings), emptyMap(),
            listOf(st("phone_launch_app", """{"package":"$settings"}"""), st("phone_tap", name = "隐私"), st("phone_tap", name = "广告"), st("phone_tap", name = "限制广告追踪")), lastUsedMs = 0)
        val r = LushuSharer(judge, appLabel = { "Android 设置" }).draft(route, adsGoal, GoalEvidence.from(adsGoal, adsRun(after = false)))
        assertEquals(LushuSharer.DraftResult.Rejected(LushuSharer.SETTING_WRONG, ShareBlock.SettingWrong, "Android 设置", ShareRejectCode.SettingWrong, settings), r)
        // 判定本身:拨反了不算达成(模型说 true 也不算)
        assertFalse(GoalJudge.parse("""{"stage":"setting_wrong","achieved":true,"reason":"x"}""")!!.achieved)
    }

    @Test fun wrongTargetIsNotReachedNotSharedAndBlocksLearning() = runTest {
        // S17-b:要「显示大小」改了「字体大小」,还连点到最大
        val goal = "把显示大小调大一点"
        val judge = named(text("""{"stage":"wrong_target","achieved":true,"reason":"改的是字体大小,不是显示大小"}"""))
        val v = GoalJudge(judge).judge(GoalEvidence(goal, "succeeded", RunOutcome.Done, listOf("phone_tap「字体大小」"), listOf("字体大小", "最大")))
        assertFalse(v.achieved)
        assertEquals(GoalJudge.Stage.WrongTarget, v.stage)
        assertTrue(v.stage.offTarget && GoalJudge.Stage.SettingWrong.offTarget && !GoalJudge.Stage.Incomplete.offTarget)
        val route = Route("r", goal, 0, listOf(settings), emptyMap(),
            listOf(st("phone_launch_app", """{"package":"$settings"}"""), st("phone_tap", name = "显示"), st("phone_tap", name = "字体大小"), st("phone_tap", name = "最大")), lastUsedMs = 0)
        val r = LushuSharer(appLabel = { "Android 设置" },
            judgeModel = named(text("""{"stage":"wrong_target","achieved":false,"reason":"改的是字体大小"}""")))
            .draft(route, goal, GoalEvidence(goal, "succeeded", RunOutcome.Done, emptyList(), listOf("字体大小")))
        assertEquals(LushuSharer.DraftResult.Rejected(LushuSharer.WRONG_TARGET, ShareBlock.WrongTarget, "Android 设置", ShareRejectCode.WrongTarget, settings), r)
        // 学习入口统一挡住(LearnGate):本机路线、技能草稿、记忆提取、自动分享
        val end = ai.xianhuang.agent.core.agent.TaskState.Succeeded("调好了")
        assertTrue(ai.xianhuang.agent.core.agent.LearnGate.done(end, RunOutcome.Done))
        assertFalse(ai.xianhuang.agent.core.agent.LearnGate.done(end, RunOutcome.Done, v))
        assertFalse(ai.xianhuang.agent.core.agent.LearnGate.shouldSaveRoute(true, end, RunOutcome.Done, "r1", goal, v))
        assertFalse(ai.xianhuang.agent.core.agent.LearnGate.mayExtractMemory(v))
        assertFalse(ai.xianhuang.agent.core.agent.LearnGate.mayAutoShare(v))
        assertEquals(RunOutcome.Partial, ai.xianhuang.agent.core.agent.LearnGate.effective(RunOutcome.Done, v))
        assertTrue("wrong_target" in GoalJudge.PROMPT && "显示大小" in GoalJudge.PROMPT && "键盘按键音" in GoalJudge.PROMPT)
    }

    @Test fun namedSwitchFlippedThisRunTheWrongWayIsSettingWrongByRule() = runTest {
        val m = FakeModel()
        val goal = "打开限制广告追踪"
        val e = GoalEvidence(goal, "succeeded", RunOutcome.Done, emptyList(), listOf("广告"), settings = listOf("「限制广告追踪」: on -> off"))
        val v = GoalJudge(m).judge(e)
        assertFalse(v.achieved)
        assertEquals(GoalJudge.Stage.SettingWrong, v.stage)
        assertTrue(m.requests.isEmpty())
        // 只在最后一屏上看到、不是这次拨的:没达成,但不是 SettingWrong
        val seen = GoalJudge(FakeModel()).judge(GoalEvidence(goal, "succeeded", RunOutcome.Done, emptyList(), listOf("限制广告追踪[开关:关]")))
        assertEquals(GoalJudge.Stage.Incomplete, seen.stage)
        // 最后一屏和拨的记录都有时以屏为准
        assertNull(SwitchGoal.mismatch(goal, listOf("限制广告追踪[开关:开]"), listOf("「限制广告追踪」: on -> off")))
    }

}

class SwitchGoalWantedTest {
    @Test fun readsTheDirectionOnlyWhenItIsClear() {
        assertEquals(true, SwitchGoal.wanted(listOf("打开限制广告追踪"), "限制广告追踪"))
        assertEquals(false, SwitchGoal.wanted(listOf("- 把个性化推荐关掉"), "个性化推荐"))
        assertEquals(false, SwitchGoal.wanted(listOf("看看应用商店", "关闭个性化推荐"), "个性化推荐"))
        assertNull(SwitchGoal.wanted(listOf("关掉个性化广告"), "限制广告追踪"))
        assertNull(SwitchGoal.wanted(listOf("蓝牙开没开"), "蓝牙"))
        assertNull(SwitchGoal.wanted(listOf("打开蓝牙", "还是关了蓝牙吧"), "蓝牙"))
        assertNull(SwitchGoal.wanted(listOf("打开蓝牙"), "蓝"))
    }
}
