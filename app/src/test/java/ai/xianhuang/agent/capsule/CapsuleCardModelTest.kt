package ai.xianhuang.agent.capsule

import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.cap.web.KeptPage
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.ui.Exchange
import ai.xianhuang.agent.ui.ExchangeStatus
import ai.xianhuang.agent.ui.StepRow
import ai.xianhuang.agent.ui.StepState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleCardModelTest {
    @get:Rule val texts = ChineseTexts()

    private fun card(
        key: String, state: TaskState, kind: CapsuleKind = CapsuleKind.Running, line: String = "", ahead: Int = 0, behind: Int = 0,
        exchange: Exchange? = null, onScreen: Boolean = true,
    ) = CardRun(CapsuleRun(key, "c-$key", state, goal = "目标$key", exchange = exchange, onScreen = onScreen), kind, line, ahead = ahead, behind = behind)

    /** 卡片说的是哪一件(任务卡片或对话卡片)。 */
    private fun keyOf(v: CardView?): String? = when (v) {
        is CardView.Detail -> v.run.run.key
        is CardView.Chat -> v.run?.run?.key
        else -> null
    }

    private val running = TaskState.Running(2, "note", "tap")

    // ---------- 只说一件 ----------

    @Test fun keptPageCardWhenNothingElse() {
        val kept = KeptPage(3, "c-k", "r-k", "播放课程", "course.example.com", null, null, 0, 7_200_000)
        val v = CapsuleCards.of(emptyList(), null, idle = CardView.Chat("c-x"), kept = kept)
        assertEquals(CardView.Kept(kept), v)
        // 卡片上没有输入框、没有停止;「打开对话」去它来自的对话
        assertNull(CapsuleCards.input(v!!))
        assertNull(CapsuleCards.stopKey(v))
        assertEquals("c-k", CapsuleCards.conversationOf(v))
        // 有任务(进行中或刚结束)时还是说任务
        assertEquals("a", keyOf(CapsuleCards.of(listOf(card("a", running)), null, kept = kept)))
    }

    @Test fun oneRunOpensItsDetailDirectly() {
        val v = CapsuleCards.of(listOf(card("a", running)), null) as CardView.Detail
        assertEquals("a", v.run.run.key)
    }

    @Test fun severalRunsShowOnlyTheFirstInImportanceOrder() {
        // 按 cardRuns 的先后(要你处理、进行中、刚结束)只取第一件,没有列表
        val need = card("n", TaskState.WaitingInput("几点？"), CapsuleKind.NeedAnswer)
        val done = card("d", TaskState.Succeeded("好了"), CapsuleKind.Done)
        assertEquals("n", keyOf(CapsuleCards.of(listOf(need, card("a", running), done))))
        assertEquals("a", keyOf(CapsuleCards.of(listOf(card("a", running), done))))
        // 只剩刚结束的:也是一件,不是列表
        assertEquals("d", keyOf(CapsuleCards.of(listOf(done, card("e", TaskState.Cancelled, CapsuleKind.Cancelled)))))
        assertNull(CapsuleCards.of(emptyList(), "c-a"))
    }

    // ---------- 任务卡片还是对话卡片 ----------

    @Test fun taskCardOnlyWhileOperatingAScreenNow() {
        val waits = listOf(
            running to CapsuleKind.Running,
            TaskState.Held(GateReason("q")) to CapsuleKind.Held,
            TaskState.WaitingTakeover("login", "登录") to CapsuleKind.NeedTakeover,
            TaskState.WaitingInput("几点？") to CapsuleKind.NeedAnswer,
            TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "张三", "明天见", null, "com.chat")) to CapsuleKind.NeedConfirm,
        )
        for ((s, k) in waits) {
            assertTrue("$s on screen", CapsuleCards.of(listOf(card("a", s, k)), null) is CardView.Detail)
            // 纯聊天(没有虚拟屏、没开网页)同样的状态是对话卡片
            val chat = CapsuleCards.of(listOf(card("a", s, k, onScreen = false)), null) as CardView.Chat
            assertEquals("c-a", chat.target)
            assertEquals(CapsuleCards.content(card("a", s, k)), chat.content)
        }
    }

    @Test fun finishedAppTaskIsAChatCard() {
        // 操作过 App、办完回了话:按此刻的状态,是对话卡片(画面还没放掉也一样)
        for ((s, k) in listOf(
            TaskState.Succeeded("好了") to CapsuleKind.Done,
            TaskState.Failed("没找到", FailKind.GaveUp) to CapsuleKind.Failed,
            TaskState.Cancelled to CapsuleKind.Cancelled,
        )) {
            assertTrue("$s", CapsuleCards.of(listOf(card("a", s, k, onScreen = true)), null) is CardView.Chat)
            assertTrue(!CapsuleCards.taskCard(card("a", s, k, onScreen = true)))
        }
        // 正在操作的那件变成纯聊天(画面放掉了):马上换成对话卡片
        assertTrue(CapsuleCards.taskCard(card("a", running)))
        assertTrue(!CapsuleCards.taskCard(card("a", running, onScreen = false)))
    }

    @Test fun stopKeyWhileStillGoing() {
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", running)), null)!!))
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", running, onScreen = false)), null)!!))
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.WaitingInput("几点？"), CapsuleKind.NeedAnswer, onScreen = false)), null)!!))
        assertNull(CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.Succeeded("好了"), CapsuleKind.Done)), null)!!))
        assertNull(CapsuleCards.stopKey(CardView.Chat("c1")))
    }

    // 用户要求:等你接管时输入栏右边也有停止键(同对话页),接管卡三个按钮不变
    @Test fun stopKeyWhileWaitingForTakeover() {
        val takeover = TaskState.WaitingTakeover("login", "登录")
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", takeover, CapsuleKind.NeedTakeover)), null)!!))
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", takeover, CapsuleKind.NeedTakeover, onScreen = false)), null)!!))
        // 排在别的接管后面时也能停
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", takeover, CapsuleKind.NeedTakeover, ahead = 1)), null)!!))
    }

    @Test fun noStopKeyOnceFinished() {
        assertNull(CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.Succeeded("好了"), CapsuleKind.Done)), null)!!))
        assertNull(CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.Failed("x", FailKind.Model), CapsuleKind.Failed)), null)!!))
        assertNull(CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.Cancelled, CapsuleKind.Cancelled)), null)!!))
    }

    // 0.7.1 用户要求:大窗在任务进行中的任何子状态都能一步停,等你同意(没有输入框)、等条件 / 暂停、
    // 不在操作画面(对话卡片)时也给;停的就是卡片上这一件
    @Test fun stopKeyInEverySubStateWhileGoing() {
        val confirm = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "店", "两支牙膏", "¥19.9", "com.shop"))
        val held = TaskState.Held(GateReason("q", "等你解锁手机", resumable = true))
        val paused = TaskState.Held(GateReason("q"))
        listOf(
            running to CapsuleKind.Running,
            confirm to CapsuleKind.NeedConfirm,
            held to CapsuleKind.Held,
            paused to CapsuleKind.Held,
            TaskState.WaitingInput("几点？", listOf("八点", "九点")) to CapsuleKind.NeedAnswer,
            TaskState.WaitingTakeover("login", "登录") to CapsuleKind.NeedTakeover,
        ).forEach { (s, k) ->
            for (onScreen in listOf(true, false)) {
                val v = CapsuleCards.of(listOf(card("a", s, k, onScreen = onScreen)), null)!!
                assertEquals("$s onScreen=$onScreen", "a", CapsuleCards.stopKey(v))
            }
        }
        // 等你同意时卡片没有输入框:停止不靠输入栏
        assertNull(CapsuleCards.input(CapsuleCards.of(listOf(card("a", confirm, CapsuleKind.NeedConfirm)), null)!!))
    }

    @Test fun noStopKeyOnIdleOrKeptCard() {
        assertNull(CapsuleCards.stopKey(CardView.Chat("c1", title = "买牙膏")))
        assertNull(CapsuleCards.stopKey(CardView.Chat(null, fresh = true)))
    }

    // ---------- 每种状态放什么 ----------

    @Test fun workingListsAllStepsEndingWithTheCurrentLine() {
        val ex = Exchange("g", listOf("打开购物", "点搜索框", "输入牙膏", "看结果").map { StepRow(1, it, "", StepState.Ok) }, ExchangeStatus.Working, live = true)
        assertEquals(listOf("打开购物", "点搜索框", "输入牙膏", "看结果", "挑销量高的"), CapsuleCards.steps(ex, "挑销量高的"))
        // 此刻那句就是最后一步:不重复
        assertEquals(listOf("打开购物", "点搜索框", "输入牙膏", "看结果"), CapsuleCards.steps(ex, "看结果"))
        assertEquals(listOf("在想下一步"), CapsuleCards.steps(null, "在想下一步"))
        assertEquals(CardContent.Working(listOf("在想")), CapsuleCards.content(card("a", running, line = "在想")))
    }

    @Test fun takeoverSaysWhyWithPaymentAndQueue() {
        val s = TaskState.WaitingTakeover("payment", "请输入支付密码", item = "牙膏", amount = "¥19.9", address = "家")
        val first = CapsuleCards.content(card("a", s, CapsuleKind.NeedTakeover, "需要你：付款", behind = 2)) as CardContent.Takeover
        assertEquals("需要你：付款", first.need)
        assertEquals("请输入支付密码\n商品:牙膏\n金额:¥19.9\n地址:家\n很多付款页面本身禁止截屏,付完点「已付款」即可。", first.body)
        assertEquals("处理好这件后，还有 2 件等你", first.queueLine)
        assertTrue(first.canTakeOver)
        val queued = CapsuleCards.content(card("b", s, CapsuleKind.NeedTakeover, ahead = 1)) as CardContent.Takeover
        assertEquals(CapsuleCards.QUEUED_AHEAD, queued.queueLine)
        assertTrue(!queued.canTakeOver)
        assertNull((CapsuleCards.content(card("c", s, CapsuleKind.NeedTakeover)) as CardContent.Takeover).queueLine)
    }

    @Test fun confirmUsesTheChatCardCopy() {
        val s = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "店", "两支牙膏", "¥19.9", "com.shop"))
        val ex = Exchange("g", emptyList(), ExchangeStatus.NeedsConfirmation("要你同意:下单", "在 购物\n金额:¥19.9", 42), live = true)
        assertEquals(
            CardContent.Confirm("要你同意:下单", "在 购物\n金额:¥19.9", 42, note = "花钱的操作每次都要你同意。"),
            CapsuleCards.content(card("a", s, CapsuleKind.NeedConfirm, exchange = ex)),
        )
        // 还没有这一问一答时也能同意:编号和对话页、通知用的同一个
        val raw = CapsuleCards.content(card("a", s, CapsuleKind.NeedConfirm)) as CardContent.Confirm
        assertEquals(ConfirmationNotifier.requestKey(s), raw.key)
        assertTrue(raw.body.contains("金额:¥19.9"))
    }

    /**
     * 0.7.3.5 真机回归 F-03(荣耀):从悬浮胶囊打开的删除确认卡,选项上面写的是「花钱的操作每次都要你同意。」。
     * 提示语按这次申报的动作类别取,和对话页那张卡是同一句;有没有推出这一问一答都一样。
     */
    @Test fun confirmNoteFollowsTheActionLikeTheChatCard() {
        fun notes(r: ConfirmationRequest): List<String?> {
            val s = TaskState.WaitingConfirmation(r, taskWide = r.action == IrrevAction.delete)
            // 对话页那张卡的提示语(ChatViewModel 推出这一问一答时写进去的)
            val chat = ai.xianhuang.agent.confirm.ConfirmationCopy.note(r)
            val ex = Exchange("g", emptyList(), ExchangeStatus.NeedsConfirmation("t", "b", 7, chat, taskWide = s.taskWide), live = true)
            // 存下来再读回的一问一答不带提示语:胶囊照样按动作取,不退回「花钱」那句
            val bare = Exchange("g", emptyList(), ExchangeStatus.NeedsConfirmation("t", "b", 7), live = true)
            return listOf(chat) + listOf(ex, bare, null).map { (CapsuleCards.content(card("a", s, CapsuleKind.NeedConfirm, exchange = it)) as CardContent.Confirm).note }
        }
        // 报告里的那一步:删备忘录里的一条笔记
        val delete = ConfirmationRequest(IrrevAction.delete, "手机备忘录 全部笔记列表", "删除笔记「hn测试」（内容：全量回归 12345）。另一条「欢迎使用荣耀备忘录」保留不动。", null, "com.hihonor.notepad")
        assertEquals(List(4) { "删除后找不回来，所以先问你这一次。" }, notes(delete))
        val pay = ConfirmationRequest(IrrevAction.pay, "店", "两支牙膏", "¥19.9", "com.shop")
        assertEquals(List(4) { "花钱的操作每次都要你同意。" }, notes(pay))
        val cancel = ConfirmationRequest(IrrevAction.order, "订单", "取消订单", null, "com.shop")
        assertEquals(List(4) { "取消订单不收费，但改不回来，所以先问你这一次。" }, notes(cancel))
        // 删除的卡带「本次任务内都允许」(三项),提示语不因此变
        val s = TaskState.WaitingConfirmation(delete, taskWide = true)
        assertTrue((CapsuleCards.content(card("a", s, CapsuleKind.NeedConfirm)) as CardContent.Confirm).taskWide)
    }

    @Test fun questionHeldAndResults() {
        assertEquals(CardContent.Question("要哪个？", listOf("大", "小")), CapsuleCards.content(card("a", TaskState.WaitingInput(" 要哪个？ ", listOf("大", "", "小")))))
        assertEquals(CardContent.Question("几点？", emptyList()), CapsuleCards.content(card("a", TaskState.WaitingInput("几点？"))))
        assertEquals(CardContent.Held("排队中", true), CapsuleCards.content(card("a", TaskState.Held(GateReason("q", "排队中", resumable = true)))))
        assertEquals(CardContent.Held("先等等", false), CapsuleCards.content(card("a", TaskState.Held(GateReason("q")))))
        assertEquals(CardContent.Result(CapsuleKind.Done), CapsuleCards.content(card("a", TaskState.Succeeded("下单了"))))
        assertEquals(CardContent.Result(CapsuleKind.Failed), CapsuleCards.content(card("a", TaskState.Failed("没找到", FailKind.GaveUp))))
        assertEquals(CardContent.Result(CapsuleKind.Cancelled), CapsuleCards.content(card("a", TaskState.Cancelled)))
    }

    @Test fun workingStepsAreCappedKeepingTheNewest() {
        val ex = Exchange("g", (1..80).map { StepRow(1, "第 $it 步", "", StepState.Ok) }, ExchangeStatus.Working, live = true)
        val steps = CapsuleCards.steps(ex, "在想下一步")
        assertEquals(CapsuleCards.STEPS, steps.size)
        assertEquals("第 32 步", steps.first())
        assertEquals("在想下一步", steps.last())
    }

    @Test fun screenOnlyBesideWorkTakeoverAndHeld() {
        assertTrue(CapsuleCards.showsScreen(CardContent.Working(emptyList())))
        assertTrue(CapsuleCards.showsScreen(CardContent.Takeover("", "", null, true)))
        assertTrue(CapsuleCards.showsScreen(CardContent.Held("", false)))
        assertTrue(!CapsuleCards.showsScreen(CardContent.Question("", emptyList())))
        assertTrue(!CapsuleCards.showsScreen(CardContent.Result(CapsuleKind.Done)))
    }

    /** 前台模式:小画面截的是主屏,展开的胶囊卡自己就在上面;不放截图,写占位(0.6.14 荣耀 S2 套娃)。 */
    @Test fun foregroundCardShowsPlaceholderInsteadOfItself() {
        val takeover = CardContent.Takeover("", "", null, true)
        assertTrue(CapsuleCards.screenPlaceholder(CapsuleRun("a", "c", TaskState.WaitingTakeover("other", "x"), foregroundPhone = true), takeover))
        assertTrue(!CapsuleCards.screenPlaceholder(CapsuleRun("a", "c", TaskState.WaitingTakeover("other", "x")), takeover))
        assertTrue(!CapsuleCards.screenPlaceholder(CapsuleRun("a", "c", TaskState.Succeeded("ok"), foregroundPhone = true), CardContent.Result(CapsuleKind.Done)))
    }

    /** 接管没成(挪不到主屏):卡片正文如实加一句,不静默。 */
    @Test fun takeoverProblemIsShownOnTheCard() {
        val r = CardRun(CapsuleRun("a", "c", TaskState.WaitingTakeover("other", "请确认 WLAN"), takeoverNote = "没能把 App 挪到主屏"), CapsuleKind.NeedTakeover, "需要你")
        val body = (CapsuleCards.content(r) as CardContent.Takeover).body
        assertTrue(body, body.startsWith("请确认 WLAN") && body.endsWith("没能把 App 挪到主屏"))
        val clean = (CapsuleCards.content(r.copy(run = r.run.copy(takeoverNote = null))) as CardContent.Takeover).body
        assertEquals("请确认 WLAN", clean)
    }

    // ---------- 输入框 ----------

    @Test fun inputGoesToTheRightPlace() {
        fun inputOf(state: TaskState, kind: CapsuleKind) = CapsuleCards.input(CapsuleCards.of(listOf(card("a", state, kind)), null)!!)?.kind
        assertEquals(CardInputKind.Steer, inputOf(running, CapsuleKind.Running))
        assertEquals(CardInputKind.Steer, inputOf(TaskState.Held(GateReason("q")), CapsuleKind.Held))
        assertEquals(CardInputKind.Answer, inputOf(TaskState.WaitingInput("几点？", listOf("8 点")), CapsuleKind.NeedAnswer))
        assertEquals(CardInputKind.Continue, inputOf(TaskState.Succeeded("好了"), CapsuleKind.Done))
        assertEquals(CardInputKind.Continue, inputOf(TaskState.Failed("x", FailKind.Model), CapsuleKind.Failed))
        // 要你接管时同对话页:输入栏照常在(插话),右边有停止;要你同意时先处理那件事,不给输入框
        assertEquals(CardInputKind.Steer, inputOf(TaskState.WaitingTakeover("login", "登录"), CapsuleKind.NeedTakeover))
        val confirm = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "张三", "明天见", null, "com.chat"))
        assertNull(inputOf(confirm, CapsuleKind.NeedConfirm))
        assertEquals(CardInput(CapsuleCards.HINT_START, CardInputKind.Start), CapsuleCards.input(CardView.Chat(null)))
        assertEquals(CardInput(CapsuleCards.HINT_CONTINUE, CardInputKind.Continue), CapsuleCards.input(CapsuleCards.of(listOf(card("a", TaskState.Succeeded("好了"), CapsuleKind.Done)), null)!!))
        // 纯聊天在回答时也能插话;要你同意时先处理那件事
        assertEquals(CardInputKind.Steer, CapsuleCards.input(CapsuleCards.of(listOf(card("a", running, onScreen = false)), null)!!)?.kind)
        assertNull(CapsuleCards.input(CapsuleCards.of(listOf(card("a", confirm, CapsuleKind.NeedConfirm, onScreen = false)), null)!!))
    }

    @Test fun afterSendingTheCardFollowsThatConversation() {
        val done = card("a", TaskState.Succeeded("好了"), CapsuleKind.Done)
        val other = card("b", running)
        // 发完话、新任务还没起来:跟着的对话里只有结束的那件
        assertEquals("a", keyOf(CapsuleCards.of(listOf(other, done), follow = "c-a")))
        // 新任务起来了:进行中的优先
        val again = card("a2", running).let { it.copy(run = it.run.copy(conversationId = "c-a")) }
        assertEquals("a2", keyOf(CapsuleCards.of(listOf(other, done, again), follow = "c-a")))
        // 跟着的对话里已经没有任务:按先后取第一件
        assertEquals("b", keyOf(CapsuleCards.of(listOf(other, done), follow = "c-gone")))
    }

    @Test fun idleCardWhenNoRuns() {
        val idle = CardView.Chat("c1", title = "买牙膏")
        assertEquals(idle, CapsuleCards.of(emptyList(), null, idle = idle))
        assertEquals("c1", idle.target)
        assertNull(idle.copy(fresh = true).target)
        // 有任务时不显示空闲卡片
        assertTrue(CapsuleCards.of(listOf(card("a", running)), null, idle = idle) is CardView.Detail)
    }

    /**
     * 用户此刻在的对话比别的对话里已结束、还挂着的那件优先:否则在对话页新开一个对话以后,点开胶囊还是那个旧对话的结果卡片。
     * 同一对话里刚结束的照旧算它的,进行中的任务照旧优先。
     */
    @Test fun idleCardOfTheConversationOnScreenBeatsAnEndedRunFromAnother() {
        val ended = card("a", TaskState.Succeeded("好了"), CapsuleKind.Done)
        val fresh = CardView.Chat(null, fresh = true, current = true)
        assertEquals(fresh, CapsuleCards.of(listOf(ended), null, idle = fresh))
        // 新对话发出去了、正在跑:任务卡片照旧
        assertTrue(CapsuleCards.of(listOf(card("r", running)), null, idle = fresh) is CardView.Detail)
        // 同一对话里刚结束的那件:显示它(带结果),不换成空卡片
        assertEquals("a", keyOf(CapsuleCards.of(listOf(ended), null, idle = CardView.Chat("c-a", current = true))))
        // 兜底那张「最近对话」不抢:它不是用户此刻在的
        assertEquals("a", keyOf(CapsuleCards.of(listOf(ended), null, idle = CardView.Chat("c-z", title = "别的"))))
        // 没有任务、后台还留着一页:照旧是那一页的卡片,不被空闲卡片顶掉
        val kept = KeptPage(3, "c-k", "r-k", "播放课程", "course.example.com", null, null, 0, 7_200_000)
        assertEquals(CardView.Kept(kept), CapsuleCards.of(emptyList(), null, idle = fresh, kept = kept))
    }
}
