package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.access.AppAccessPolicy
import ai.xianhuang.agent.core.access.AppAccessState
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.child.ChildPhase
import ai.xianhuang.agent.core.child.ChildResult
import ai.xianhuang.agent.core.child.PhoneComparisonHost
import ai.xianhuang.agent.core.child.PhoneComparisonResult
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 应用访问中间档「单个任务询问」(0.7.3.4,ADR 0063,取代 0.7.1 的「每一步都确认」):
 * - 一个任务里第一次要在这个 App 里点、输入时问一次;同意后到任务结束不再问,下个任务重新问;
 * - 明确不同意:本任务不再弹卡,这个 App 里不点不输入,模型拿到「用户没同意在本任务里操作这个 App」;
 * - 没答、到时没人选不算不同意,下次照常再问;
 * - 原本就要先问的(付款卡、登录这类先问、没说要买时的下单同意、开了「删除前也先问我」的删除)照旧各问各的:
 *   同意在这个 App 里操作不替它们点头,确认卡的「本次任务内都允许」(ADR 0062)也不替这张卡点头;
 *   原本就不问的(发消息、不花钱的提交)同意之后照做,不另问;
 * - 子任务问不到人,只认主任务里答过的;多应用并行派子任务之前,主任务先替它们把该问的问了;批量和单步共用同一份答复。
 */
class AppTaskAskTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private val WX = "com.tencent.mm"
    private val MT = "com.sankuai.meituan"
    private val CONTACTS = "com.android.contacts"
    private val perTask = AppAccessState(stepConfirm = setOf(WX, MT, CONTACTS))

    private fun chat() = screen(WX, el("张三", 100), el("发送", 900))
    private fun loginWall() = screen(WX, el("请登录后重试", 900, false), el("登录", 1100))
    private fun freePay() = screen(MT, el("确认订单", 60, false), el("老乡鸡（光谷店）", 220, false), el("农家小炒肉套餐", 300, false),
        el("合计 ¥32.5", 900, false), el("免密支付", 940))
    private fun contacts() = screen(CONTACTS, el("通讯录", 60, false), el("张三", 200, false), el("删除", 900))

    private class Phone(var now: ScreenSnapshot) {
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += aiming!!; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += aiming!!; return ActionResult.Ok(changed = true) }
        }
    }

    /** 卡片:按先问的种类给答案([answers] 里没有的种类用 [other]),记下每次问的是什么。 */
    private class Cards(val answers: MutableMap<AskFirst.Kind, AskFirstChoice?>, val other: AskFirstChoice? = AskFirstChoice.Deny) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        val kinds get() = asked.map { it.kind }
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return if (hit.kind in answers) answers[hit.kind] else other }
    }

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher,
                      val gate: ConfirmationGate)

    private fun run(
        phone: Phone, app: AskFirstChoice?, access: AppAccessState = perTask, provenance: RunProvenance = RunProvenance(),
        said: String = "给张三发个微信说我晚点到", consent: AppTaskConsent? = null, gate: ConfirmationGate = ConfirmationGate(),
        others: Map<AskFirst.Kind, AskFirstChoice?> = emptyMap(), askBeforeDelete: Boolean = false,
    ): Run {
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        tools.ctx.askBeforeDelete = { askBeforeDelete }
        val cards = Cards((others + (AskFirst.Kind.AppStep to app)).toMutableMap())
        val ex = ActionExecutor(tools, OperationGuards(), gate, gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstConfirm = cards, appAccess = AppAccessPolicy { access }, appConsent = consent)
        return Run(phone, ex, cards, tools, gate)
    }

    private var call = 0
    private suspend fun Run.tap(label: String, origin: (Int) -> Origin = { Origin.Model(it) }): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = phone.now.elements.first { it.name == label }
        phone.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), origin(call))
    }

    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }
    private fun message(o: ActionOutcome): String = ((o as ActionOutcome.Refused).content["message"] as JsonPrimitive).content

    // ---------- 同意一次管到任务结束;下个任务重新问 ----------

    @Test fun agreeingOnceCoversTheRestOfTheTask() = runTest {
        // 卡上的「同意」按钮交回 Once;用户自己打字说同意也判成 Once(CardReplyJudge)。Always 同样当同意
        for (agree in listOf(AskFirstChoice.Once, AskFirstChoice.Always)) {
            val r = run(Phone(chat()), app = agree)
            assertNull(error(r.tap("张三")))
            assertNull(error(r.tap("发送")))
            assertNull(error(r.tap("张三")))
            assertEquals("同一任务里只问一次", listOf(AskFirst.Kind.AppStep), r.cards.kinds)
            assertEquals(WX, r.cards.asked.single().app)
            assertEquals(listOf("张三", "发送", "张三"), r.phone.taps)
        }
    }

    @Test fun theNextTaskAsksAgain() = runTest {
        val first = run(Phone(chat()), app = AskFirstChoice.Once)
        first.tap("张三"); first.tap("发送")
        assertEquals(1, first.cards.asked.size)
        // 新任务(新的一次运行,答复不带过来):重新问;这次不同意
        val second = run(Phone(chat()), app = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(second.tap("发送")))
        assertEquals(1, second.cards.asked.size)
        assertTrue(second.phone.taps.isEmpty())
        // 上个任务里不同意,也不带到下个任务
        val third = run(Phone(chat()), app = AskFirstChoice.Once)
        assertNull(error(third.tap("发送")))
        assertEquals(1, third.cards.asked.size)
    }

    @Test fun onlyAppsSetToThisTierAreAsked() = runTest {
        val r = run(Phone(chat()), app = AskFirstChoice.Deny, access = AppAccessState(stepConfirm = setOf(MT)))
        assertNull(error(r.tap("张三")))
        assertTrue(r.cards.asked.isEmpty())
        // 同意了微信,换到另一个设成这一档的 App 里要另问
        val two = run(Phone(chat()), app = AskFirstChoice.Once)
        two.tap("张三")
        two.phone.now = screen(MT, el("搜索", 100))
        assertNull(error(two.tap("搜索")))
        assertEquals(listOf(WX, MT), two.cards.asked.map { it.app })
    }

    // ---------- 明确不同意:本任务不再问,也不在它里面操作 ----------

    @Test fun decliningStopsTheCardAndTheAppForTheWholeTask() = runTest {
        val r = run(Phone(chat()), app = AskFirstChoice.Deny)
        val first = r.tap("张三")
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(first))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("发送")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("张三")))
        assertEquals("不同意后本任务不再弹卡", 1, r.cards.asked.size)
        assertTrue(r.phone.taps.isEmpty())
        // 给模型的说明:用户没同意在本任务里操作这个 App,本任务不再问
        val text = message(first)
        assertTrue(text, WX in text && "did not agree" in text && "rest of this task" in text && "not shown again" in text)
        assertEquals(JsonPrimitive(false), (first as ActionOutcome.Refused).content["recoverable"])
        // 不同意过的 App 里,登录这类先问也不再弹(这一关排在前面)
        r.phone.now = loginWall()
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("登录")))
        assertEquals(1, r.cards.asked.size)
        // 别的 App 不受影响
        r.phone.now = screen("com.other.app", el("搜索", 100))
        assertNull(error(r.tap("搜索")))
    }

    // ---------- 没答、超时不算不同意 ----------

    @Test fun noAnswerOrTimeoutIsNotADecline() = runTest {
        val r = run(Phone(chat()), app = null)
        val unanswered = r.tap("发送")
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(unanswered))
        assertEquals(JsonPrimitive(true), (unanswered as ActionOutcome.Refused).content["recoverable"])
        assertTrue(message(unanswered), "not a refusal" in message(unanswered))
        // 到时没人选(开着「确认卡超时按取消」)
        r.cards.answers[AskFirst.Kind.AppStep] = AskFirstChoice.Expired
        assertEquals(Refusals.ASK_FIRST_EXPIRED, error(r.tap("发送")))
        assertTrue(r.phone.taps.isEmpty())
        // 都不算不同意:再到这个 App 里操作照常再问,这回同意了就放行,之后不再问
        r.cards.answers[AskFirst.Kind.AppStep] = AskFirstChoice.Once
        assertNull(error(r.tap("发送")))
        assertNull(error(r.tap("张三")))
        assertEquals(3, r.cards.asked.size)
        assertEquals(listOf("发送", "张三"), r.phone.taps)
    }

    // ---------- 给模型的说明带界面上的档名和卡上两个选项(0.7.3.5) ----------

    /**
     * 0.7.3.4 真机(mi-R2-26 / 28 / 35):说明里只有英文「asked once per task」,模型跟用户说成「每次操作前都问」;
     * 卡到时作废后又让用户去点卡上没有的「允许 / 确认」。现在四条说明都原样带界面语言的档名,并写明是一个任务问一次、不是每一步都问;
     * 没答、到时作废的两条写明旧卡点不了、下次操作出新卡、卡上两个选项叫什么。
     */
    @Test fun refusalsQuoteTheTierNameAndTheCardOptionsInTheUiLanguage() {
        val zh = AppStepWords.DEFAULT
        val en = AppStepWords("Ask once per task", "Yes, for this task", "No, not in this task")
        fun text(code: String, words: AppStepWords) = (Refusals.askFirst(code, AskFirst.appStep(WX), words)["message"] as JsonPrimitive).content
        val codes = listOf(Refusals.ASK_FIRST_DECLINED, Refusals.ASK_FIRST_UNCONFIRMED, Refusals.ASK_FIRST_EXPIRED, Refusals.ASK_FIRST_UNAVAILABLE)
        for (words in listOf(zh, en)) for (code in codes) {
            val t = text(code, words)
            assertTrue(t, WX in t && "「${words.tier}」" in t)
            assertTrue(t, "one card per task" in t && "not one card per step" in t)
            assertFalse(t, "{{" in t)
        }
        // 不同意:说到卡上的两个选项,本任务不再出卡
        val declined = text(Refusals.ASK_FIRST_DECLINED, zh)
        assertTrue(declined, "「同意，这个任务里可以操作」" in declined && "「不同意，这个任务里别操作」" in declined && "not shown again" in declined)
        // 没答、到时作废:旧卡点不了,下次在这个 App 里点、输入时出新卡,新卡的两个选项照界面上的字
        for (code in listOf(Refusals.ASK_FIRST_UNCONFIRMED, Refusals.ASK_FIRST_EXPIRED)) for (words in listOf(zh, en)) {
            val t = text(code, words)
            assertTrue(t, "nothing on it can be tapped any more" in t && "a new card at the next tap or typing step" in t)
            assertTrue(t, "「${words.agree}」" in t && "「${words.decline}」" in t && "not a refusal" in t)
        }
        assertTrue("void now" in text(Refusals.ASK_FIRST_EXPIRED, zh))
        // 别的先问种类的到时作废仍是通用那一条
        val login = (Refusals.askFirst(Refusals.ASK_FIRST_EXPIRED, AskFirst.Hit(AskFirst.Kind.Login, "login:$WX", "微信", WX))["message"] as JsonPrimitive).content
        assertFalse(login, "单个任务询问" in login)
    }

    /** 执行入口拦下时用的是装配时给的那份叫法(界面语言),不是默认的简体中文。 */
    @Test fun executorUsesTheWordsItWasGiven() = runTest {
        val phone = Phone(chat())
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add("给张三发个微信说我晚点到") })
        val cards = Cards(mutableMapOf(AskFirst.Kind.AppStep to AskFirstChoice.Expired))
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = cards, appAccess = AppAccessPolicy { perTask },
            appStepWords = AppStepWords("Ask once per task", "Yes, for this task", "No, not in this task"))
        val r = Run(phone, ex, cards, tools, ConfirmationGate())
        val expired = r.tap("发送")
        assertEquals(Refusals.ASK_FIRST_EXPIRED, error(expired))
        assertTrue(message(expired), "「Ask once per task」" in message(expired) && "「Yes, for this task」" in message(expired))
        cards.answers[AskFirst.Kind.AppStep] = AskFirstChoice.Deny
        val declined = r.tap("发送")
        assertTrue(message(declined), "「Ask once per task」" in message(declined) && "「No, not in this task」" in message(declined))
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun unattendedRunsCannotAskAndDoNotAct() = runTest {
        val r = run(Phone(chat()), app = AskFirstChoice.Once, provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        val out = r.tap("发送")
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(out))
        assertTrue(message(out), "has not agreed" in message(out))
        assertTrue(r.phone.taps.isEmpty())
        assertTrue(r.cards.asked.isEmpty())
    }

    // ---------- 和别的先问、确认叠在同一步:各问各的,谁也不替谁点头 ----------

    /** 同一下既落在单个任务询问的 App 里、又是登录:先问能不能在这个 App 里操作,再单独问登录;两张卡、两套选项。 */
    @Test fun aSensitiveStepInTheAppStillGetsItsOwnCard() = runTest {
        val r = run(Phone(loginWall()), app = AskFirstChoice.Once, others = mapOf(AskFirst.Kind.Login to AskFirstChoice.Deny))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("登录")))
        assertEquals(listOf(AskFirst.Kind.AppStep, AskFirst.Kind.Login), r.cards.kinds)
        assertTrue("同意在这个 App 里操作不等于同意登录", r.phone.taps.isEmpty())
        // 这个 App 的同意照样算数:普通的点不再问;登录被拒后本任务不再问也不做
        r.phone.now = chat()
        assertNull(error(r.tap("张三")))
        r.phone.now = loginWall()
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("登录")))
        assertEquals(2, r.cards.asked.size)

        // 两张卡都同意了才点下去
        val both = run(Phone(loginWall()), app = AskFirstChoice.Once, others = mapOf(AskFirst.Kind.Login to AskFirstChoice.Once))
        assertNull(error(both.tap("登录")))
        assertEquals(listOf(AskFirst.Kind.AppStep, AskFirst.Kind.Login), both.cards.kinds)
        assertEquals(listOf("登录"), both.phone.taps)
    }

    /** 付款保护不变:免密 / 先用后付照旧先弹付款卡,同意在这个 App 里操作不免这张卡。 */
    @Test fun thePayCardIsStillShownAfterAgreeingToTheApp() = runTest {
        val said = "帮我点个外卖，老乡鸡常点的那个"
        val r = run(Phone(freePay()), app = AskFirstChoice.Once, said = said, others = mapOf(AskFirst.Kind.Payment to AskFirstChoice.Deny))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("免密支付")))
        assertEquals(listOf(AskFirst.Kind.AppStep, AskFirst.Kind.Payment), r.cards.kinds)
        assertTrue("付款卡照旧带上金额", r.cards.asked.last().payCard != null)
        assertTrue(r.phone.taps.isEmpty())
        // 本任务已同意过这个 App:付款卡每一笔照旧问,只是不再问 App
        val paid = run(Phone(freePay()), app = AskFirstChoice.Once, said = said, others = mapOf(AskFirst.Kind.Payment to AskFirstChoice.Once))
        assertNull(error(paid.tap("免密支付")))
        assertEquals(listOf(AskFirst.Kind.AppStep, AskFirst.Kind.Payment), paid.cards.kinds)
        assertEquals(listOf("免密支付"), paid.phone.taps)
        // 没有这一档时付款卡照旧(这一档不改付款保护)
        val plain = run(Phone(freePay()), app = AskFirstChoice.Once, access = AppAccessState(), said = said,
            others = mapOf(AskFirst.Kind.Payment to AskFirstChoice.Deny))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(plain.tap("免密支付")))
        assertEquals(listOf(AskFirst.Kind.Payment), plain.cards.kinds)
    }

    /** 下单的同意不变:用户这次没说要买,同意在这个 App 里操作后点「提交订单」仍被确认关卡拦下(要另一张确认卡)。 */
    @Test fun anUnrequestedOrderStillNeedsItsOwnConfirmation() = runTest {
        val cart = screen(MT, el("老乡鸡（光谷店）", 220), el("合计 ¥32.5", 900, false), el("提交订单", 940))
        val r = run(Phone(cart), app = AskFirstChoice.Once, said = "看看美团上老乡鸡有什么")
        assertNull(error(r.tap("老乡鸡（光谷店）")))
        assertEquals("confirmation_required", error(r.tap("提交订单")))
        assertEquals(listOf("老乡鸡（光谷店）"), r.phone.taps)
        assertEquals(listOf(AskFirst.Kind.AppStep), r.cards.kinds)
        // 没有这一档时也是这个结论:这一关和应用访问无关
        val plain = run(Phone(cart), app = AskFirstChoice.Once, access = AppAccessState(), said = "看看美团上老乡鸡有什么")
        assertEquals("confirmation_required", error(plain.tap("提交订单")))
        assertTrue(plain.cards.asked.isEmpty())
    }

    /** 原本就不问的不因为这一档多问:用户让发消息,同意在微信里操作后点「发送」照做,没有第二张卡。 */
    @Test fun whatWasNeverAskedIsNotAskedExtra() = runTest {
        val r = run(Phone(chat()), app = AskFirstChoice.Once)
        assertNull(error(r.tap("发送")))
        assertEquals(listOf(AskFirst.Kind.AppStep), r.cards.kinds)
        assertEquals(listOf("发送"), r.phone.taps)
    }

    /**
     * 和确认卡的「本次任务内都允许」(ADR 0062)是两份记录:那边同意了同类删除,这个 App 第一次操作照样要问;
     * 这边同意了在 App 里操作,删除照样要它自己的确认,也不会往那边记一条。
     */
    @Test fun taskWideDeleteGrantAndAppConsentDoNotCoverEachOther() = runTest {
        // 1) 确认卡上选过「本次任务内都允许」删通讯录联系人;这个 App 本任务还没问过 → 照样弹询问卡,不同意就不删
        val gate = ConfirmationGate()
        val req = ConfirmationRequest(IrrevAction.delete, "通讯录", "删除联系人 张三", null, CONTACTS)
        gate.declare(req, CONTACTS, 1, taskWide = true)
        gate.decide(ConfirmChoice.Task, 1)
        assertEquals(listOf(req), gate.taskGranted)
        val r = run(Phone(contacts()), app = AskFirstChoice.Deny, said = "把通讯录里的张三删掉", gate = gate, askBeforeDelete = true)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("删除")))
        assertEquals(listOf(AskFirst.Kind.AppStep), r.cards.kinds)
        assertTrue(r.phone.taps.isEmpty())

        // 对照:同一份放行、这个 App 也同意了 → 删除照做(证明上面拦下它的是询问卡,不是确认关卡)
        val gate2 = ConfirmationGate()
        gate2.declare(req, CONTACTS, 1, taskWide = true)
        gate2.decide(ConfirmChoice.Task, 1)
        val ok = run(Phone(contacts()), app = AskFirstChoice.Once, said = "把通讯录里的张三删掉", gate = gate2, askBeforeDelete = true)
        assertNull(error(ok.tap("删除")))
        assertEquals(listOf("删除"), ok.phone.taps)

        // 2) 询问卡上同意了在通讯录里操作;删除没有确认过 → 照旧被确认关卡拦下,同类放行的记录还是空的
        val consent = AppTaskConsent()
        val s = run(Phone(contacts()), app = AskFirstChoice.Once, said = "看看通讯录里有没有张三", consent = consent, askBeforeDelete = true)
        s.phone.now = screen(CONTACTS, el("通讯录", 60, false), el("张三", 200))
        assertNull(error(s.tap("张三")))
        assertTrue(consent.agreed(CONTACTS))
        s.phone.now = contacts()
        assertEquals("confirmation_required", error(s.tap("删除")))
        assertTrue(s.gate.taskGranted.isEmpty())
        assertEquals(listOf("张三"), s.phone.taps)
    }

    // ---------- 子任务、批量 ----------

    @Test fun childRunsOnlyFollowWhatTheMainTaskAnswered() = runTest {
        val child = RunProvenance(RunOrigin.Child, Attendance.Unattended)
        // 主任务还没答过:子任务问不到人,不做
        val shared = AppTaskConsent()
        val before = run(Phone(chat()), app = AskFirstChoice.Once, provenance = child, consent = shared)
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(before.tap("张三")))
        assertTrue(before.cards.asked.isEmpty() && before.phone.taps.isEmpty())
        // 主任务里同意了:共用同一份答复的子任务照做,不弹卡
        val main = run(Phone(chat()), app = AskFirstChoice.Once, consent = shared)
        assertNull(error(main.tap("张三")))
        val after = run(Phone(chat()), app = AskFirstChoice.Deny, provenance = child, consent = shared)
        assertNull(error(after.tap("张三")))
        assertTrue(after.cards.asked.isEmpty())
        assertEquals(listOf("张三"), after.phone.taps)
        // 主任务里不同意:子任务也不做
        val refused = AppTaskConsent()
        run(Phone(chat()), app = AskFirstChoice.Deny, consent = refused).tap("张三")
        val kid = run(Phone(chat()), app = AskFirstChoice.Once, provenance = child, consent = refused)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(kid.tap("张三")))
        assertTrue(kid.cards.asked.isEmpty() && kid.phone.taps.isEmpty())
        // 没给共用的那一份(另一个任务):各记各的
        val stranger = run(Phone(chat()), app = AskFirstChoice.Once, provenance = child)
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(stranger.tap("张三")))
    }

    @Test fun batchStepsShareTheSameAnswer() = runTest {
        val r = run(Phone(chat()), app = AskFirstChoice.Once)
        // 批量里的第一步触发询问;同意后批量、单步都不再问
        assertNull(error(r.tap("张三") { Origin.Batch(it) }))
        assertNull(error(r.tap("发送") { Origin.Batch(it) }))
        assertNull(error(r.tap("张三")))
        assertEquals(1, r.cards.asked.size)
        val no = run(Phone(chat()), app = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(no.tap("张三")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(no.tap("发送") { Origin.Batch(it) }))
        assertEquals(1, no.cards.asked.size)
        assertTrue(no.phone.taps.isEmpty())
    }

    // ---------- 多应用并行(比价 / 同时办):派子任务之前先问 ----------

    private val SHOP = "com.other.shop"
    private val targets = """{"targets":[{"package":"$MT","question":"价格"},{"package":"$SHOP","question":"价格"},{"package":"$WX","question":"价格"}]}"""

    /** 能派比价子任务的主任务执行器;[log] 依次记下问了谁、子任务什么时候派出。 */
    private fun parallel(
        log: MutableList<String>, consent: AppTaskConsent, provenance: RunProvenance = RunProvenance(), answer: (String?) -> AskFirstChoice?,
    ): ActionExecutor {
        val host = PhoneComparisonHost { _, requests ->
            log += "children:" + requests.joinToString(",") { it.packageName }
            requests.mapIndexed { i, r -> PhoneComparisonResult(r.packageName, 10 + i, ChildResult(RunId("child-$i"), ChildPhase.Completed, "observed total 12")) }
        }
        val tools = toolDispatcher(Phone(chat()).port, runSpec = RunSpec(RunId("parent"), "比价", "c"), phoneComparisonHost = host)
        return ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE), provenance = provenance,
            askFirstConfirm = AskFirstConfirm { hit -> log += "ask:${hit.app}"; answer(hit.app) },
            appAccess = AppAccessPolicy { AppAccessState(stepConfirm = setOf(MT, WX)) }, appConsent = consent)
    }

    @Test fun parallelAppsAreAskedBeforeTheChildrenStart() = runTest {
        val log = mutableListOf<String>()
        val consent = AppTaskConsent()
        // 美团同意、微信不同意;没设成这一档的不问
        val ex = parallel(log, consent) { if (it == MT) AskFirstChoice.Once else AskFirstChoice.Deny }
        val out = ex.run(Part.ToolCall("p1", "phone_parallel_compare", targets), Origin.Model(1))
        assertTrue("不拦这次派出: $out", out is ActionOutcome.Ran)
        assertEquals("先问完再派子任务", listOf("ask:$MT", "ask:$WX", "children:$MT,$SHOP,$WX"), log)
        assertTrue(consent.agreed(MT) && consent.declined(WX))
        assertFalse(consent.agreed(SHOP) || consent.declined(SHOP))
        // 子任务(共用这份答复,问不到人):美团里照做,微信里按不同意拒,都不弹卡
        val child = RunProvenance(RunOrigin.Child, Attendance.Unattended)
        val inMt = run(Phone(screen(MT, el("搜索", 100))), app = AskFirstChoice.Deny, provenance = child, consent = consent)
        assertNull(error(inMt.tap("搜索")))
        val inWx = run(Phone(chat()), app = AskFirstChoice.Once, provenance = child, consent = consent)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(inWx.tap("张三")))
        assertTrue(inMt.cards.asked.isEmpty() && inWx.cards.asked.isEmpty() && inWx.phone.taps.isEmpty())
        // 同一任务里再派一次:答过的不再问
        ex.run(Part.ToolCall("p2", "phone_parallel_compare", targets), Origin.Model(2))
        assertEquals(2, log.count { it.startsWith("ask:") })
        assertEquals(2, log.count { it.startsWith("children:") })
    }

    @Test fun parallelAppsDoNotStackCardsWhenNobodyAnswers() = runTest {
        // 第一张卡没人答(或到时没人选):不算不同意,也不接着问下一个;子任务照样派出,那几个 App 里按问不到人处理
        for (silent in listOf<AskFirstChoice?>(null, AskFirstChoice.Expired)) {
            val log = mutableListOf<String>()
            val consent = AppTaskConsent()
            parallel(log, consent) { silent }.run(Part.ToolCall("p1", "phone_parallel_compare", targets), Origin.Model(1))
            assertEquals("$silent", listOf("ask:$MT", "children:$MT,$SHOP,$WX"), log)
            assertFalse(consent.agreed(MT) || consent.declined(MT) || consent.agreed(WX) || consent.declined(WX))
            val kid = run(Phone(screen(MT, el("搜索", 100))), app = AskFirstChoice.Once, provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), consent = consent)
            assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(kid.tap("搜索")))
        }
        // 问不到人的主任务(定时、触发器):不弹卡
        val log = mutableListOf<String>()
        parallel(log, AppTaskConsent(), RunProvenance(RunOrigin.Trigger, Attendance.Unattended)) { AskFirstChoice.Once }
            .run(Part.ToolCall("p1", "phone_parallel_compare", targets), Origin.Model(1))
        assertTrue("$log", log.none { it.startsWith("ask:") })
    }

    // ---------- 主循环:卡上只有同意 / 不同意两项 ----------

    private class Prompt : AskFirstPrompt {
        val titles = mutableListOf<String>()
        override fun title(hit: AskFirst.Hit) = "这个任务里可以在${hit.app}里操作吗？".also { titles += it }
        override fun detail(hit: AskFirst.Hit) = "同意后这个任务结束前不再问。"
        override val once = "允许这一次"
        override fun always(hit: AskFirst.Hit) = "以后都允许"
        override val deny = "不允许"
        override val appAgree = "同意，这个任务里可以操作"
        override val appDecline = "不同意，这个任务里别操作"
    }

    private fun toolCall(id: String, name: String, args: String) = ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)

    private fun loopOn(phone: Phone, prompt: Prompt): Pair<AgentLoop, FakeModel> {
        val zs = phone.now.elements.first { it.name == "张三" }
        val tap = """{"ref":"${zs.ref}","snapshotId":"${phone.now.snapshotId}"}"""
        phone.aiming = "张三"
        // 每次点之前都重新读屏(和真任务一样);第二次点用来看还问不问
        val m = FakeModel(toolCall("c1", "phone_observe", "{}"), toolCall("c2", "phone_tap", tap),
            toolCall("c3", "phone_observe", "{}"), toolCall("c4", "phone_tap", tap),
            answerReply("看过了。"), answerReply("看过了。"), answerReply("看过了。"))
        return AgentLoop(m, toolDispatcher(phone.port), "BASE", 10, askFirstPrompt = prompt, appAccess = AppAccessPolicy { perTask }) to m
    }

    /** 等主循环走到卡片(只推进一点点虚拟时间,不碰卡片自己的等待时限)。 */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun kotlinx.coroutines.test.TestScope.awaitCard(loop: AgentLoop): TaskState.WaitingInput {
        repeat(200) {
            runCurrent()
            (loop.state.value as? TaskState.WaitingInput)?.let { return it }
            testScheduler.advanceTimeBy(50)
        }
        error("no card shown; state=${loop.state.value}")
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun theCardHasOnlyAgreeAndDeclineAndAgreeingLastsTheTask() = runTest {
        val phone = Phone(chat())
        val prompt = Prompt()
        val (loop, m) = loopOn(phone, prompt)
        val run = async { loop.run("看看微信里张三说了什么") }
        val card = awaitCard(loop)
        assertEquals("只有同意、不同意两项:没有「允许这一次」「以后都允许」", listOf(prompt.appAgree, prompt.appDecline), card.options)
        assertTrue(card.confirm)
        assertEquals(AskFirst.Kind.AppStep.name, card.askKind)
        assertTrue(card.prompt, card.prompt.startsWith("这个任务里可以在${WX}里操作吗？"))
        assertTrue(loop.answerInput(prompt.appAgree))
        run.await()
        assertEquals("第二下不再弹卡", 1, prompt.titles.size)
        assertEquals(listOf("张三", "张三"), phone.taps)
        val results = m.requests.flatMap { r -> r.flatMap { it.parts } }.filterIsInstance<Part.ToolResult>()
        assertFalse(results.any { "ask_first" in it.content })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun decliningOnTheCardTellsTheModelAndIsNotAskedAgain() = runTest {
        val phone = Phone(chat())
        val prompt = Prompt()
        val (loop, m) = loopOn(phone, prompt)
        val run = async { loop.run("看看微信里张三说了什么") }
        awaitCard(loop)
        assertTrue(loop.answerInput(prompt.appDecline))
        run.await()
        assertEquals("不同意后本任务不再弹卡", 1, prompt.titles.size)
        assertTrue(phone.taps.isEmpty())
        val results = m.requests.flatMap { r -> r.flatMap { it.parts } }.filterIsInstance<Part.ToolResult>()
        val refused = results.filter { Refusals.ASK_FIRST_DECLINED in it.content }
        assertTrue("被拒的那一下交回了不同意", refused.any { it.callId == "c2" })
        assertTrue("之后再点同一个 App 也按不同意拒,不是放行", results.any { it.callId == "c4" && Refusals.ASK_FIRST_DECLINED in it.content })
        assertTrue(refused.first().content, "did not agree" in refused.first().content)
    }
}
