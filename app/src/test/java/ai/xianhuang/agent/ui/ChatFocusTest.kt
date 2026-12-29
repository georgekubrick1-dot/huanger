package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.BodyMessage
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.biz.TrackNames
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.coroutines.CoroutineContext

/** 0.6.17:晃儿通知 / 安排点进对话时定位到哪条消息,以及「闲晃天数」显示名。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatFocusTest {
    @get:Rule val texts = ChineseTexts()
    @get:Rule val tmp = TemporaryFolder()

    private fun msg(id: String, run: String, at: Long, author: String = "assistant") =
        BodyMessage(id, at, at, "c", run, "progress", id, author)

    private val body = listOf(
        msg("u1", "run-1", 1, "user"),
        msg("a1", "run-1", 2),
        msg("a1b", "run-1", 3),
        msg("r-old", "reminder:t1:100", 10),
        msg("r-new", "reminder:t1:200", 20),
        msg("fail", "schedule-failed:t2:300", 30, "user"),
        msg("u2", "run-2", 40, "user"),
    )

    @Test fun buildsFocusStrings() {
        assertEquals("run:r1", ChatFocus.run(" r1 "))
        assertNull(ChatFocus.run(""))
        assertEquals("trigger:t1", ChatFocus.trigger("t1"))
        assertEquals("trigger:t1|run:r1", ChatFocus.of(null, "trigger:t1", "run:", "run:r1", "trigger:t1"))
        assertNull(ChatFocus.of(null, "run:"))
        assertEquals(
            "run:reminder:t1:100|run:schedule-failed:t1:100|run:schedule-uncertain:t1:100",
            ChatFocus.window("t1:100"),
        )
        assertEquals("run:k9", ChatFocus.fromDelivery("result:k9"))
        assertEquals("run:k9", ChatFocus.fromDelivery("condition:k9"))
        assertNull(ChatFocus.fromDelivery("route:k9"))
        assertNull(ChatFocus.fromDelivery(null))
    }

    @Test fun runPicksTheLastAssistantMessageOtherwiseTheLastOne() {
        assertEquals("a1b", ChatFocus.eventId(body, "run:run-1"))
        assertEquals("u2", ChatFocus.eventId(body, "run:run-2"))
        assertEquals("r-old", ChatFocus.eventId(body, "run:reminder:t1:100"))
    }

    @Test fun triggerPicksTheLatestDeliveredReminderThenFailedRuns() {
        assertEquals("r-new", ChatFocus.eventId(body, "trigger:t1"))
        assertEquals("fail", ChatFocus.eventId(body, "trigger:t2"))
        assertNull(ChatFocus.eventId(body, "trigger:t3"))
    }

    @Test fun candidatesAreTriedInOrderAndMissingFallsBackToNull() {
        // 那一轮删了:退到这个计划最近一次
        assertEquals("r-new", ChatFocus.eventId(body, "run:reminder:t1:999|trigger:t1"))
        assertEquals("a1b", ChatFocus.eventId(body, "run:run-1|trigger:t1"))
        assertNull(ChatFocus.eventId(body, "run:gone|trigger:gone"))
        assertNull(ChatFocus.eventId(body, null))
        assertNull(ChatFocus.eventId(body, "weird"))
        assertNull(ChatFocus.eventId(emptyList(), "run:run-1"))
    }

    @Test fun activeDaysTrackShowsAsDayCountLabel() {
        assertEquals("闲晃天数", TrackNames.display("ACTIVE_DAYS", "闲晃 X 天"))
        assertEquals("闲晃天数", TrackNames.display("ACTIVE_DAYS", "闲晃x天"))
        assertEquals("闲晃天数", TrackNames.display("ACTIVE_DAYS", ""))
        assertEquals("常来常往", TrackNames.display("ACTIVE_DAYS", "常来常往"))
        assertEquals("闲晃 X 天", TrackNames.display("DINING_RADAR", "闲晃 X 天"))
        assertEquals("闲晃 X 天", TrackNames.display(null, "闲晃 X 天"))
    }

    // ---------- ChatViewModel.focusMessage ----------

    private class HeldIo : CoroutineDispatcher() {
        private val jobs = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { jobs.addLast(block) }
        val size get() = jobs.size
        fun next() { check(jobs.isNotEmpty()); jobs.removeFirst().run() }
    }
    private fun TestScope.drain(io: HeldIo) {
        repeat(100) { runCurrent(); if (io.size == 0) return; io.next() }
        error("IO did not settle")
    }
    private fun TestScope.vm(store: ConversationStore, io: HeldIo) = ChatViewModel(
        backgroundScope, MutableStateFlow<TaskState>(TaskState.Idle), MutableStateFlow<Takeover.Stage>(Takeover.Stage.None),
        object : TaskActions {
            override fun start(goal: String, conversationId: String) {}
            override fun cancel() {}
            override fun resume() {}
            override fun takeOver() {}
            override fun handBack() {}
            override fun finishedMyself() {}
            override fun skip() {}
            override fun answer(text: String) {}
            override fun approve(key: Int) {}
            override fun decline(key: Int) {}
        }, store, io = io).also { runCurrent() }

    @Test fun focusMessageLeavesAFlashingJumpOnlyWhenTheMessageIsFound() = runTest {
        val io = HeldIo()
        val store = ConversationStore(tmp.newFolder())
        store.append("c", Turn("提醒我喝水", "", "succeeded", runKey = "reminder:t1:100", at = 1))
        store.publishBody(RunEvent.BodyMessage(10, "e-remind", 1, "c", "reminder:t1:100", "progress", "该喝水了"))
        val vm = vm(store, io)
        vm.openConversation("c"); drain(io)

        // 不是屏上这个对话:不留跳转
        assertFalse(vm.focusMessage("other", "trigger:t1"))
        assertNull(vm.jump.value)
        // 找不到:不留跳转,对话照常停在末尾
        assertFalse(vm.focusMessage("c", "run:gone"))
        assertNull(vm.jump.value)

        assertTrue(vm.focusMessage("c", "run:reminder:t1:999|trigger:t1"))
        val j = vm.jump.value!!
        assertEquals("c", j.conversationId)
        assertEquals("e-remind", j.eventId)
        assertTrue(j.flash)
        vm.consumeJump(j)
        assertNull(vm.jump.value)
    }

    /**
     * bug A(0.6.17 模拟器):从通知点进来时正文还在后台读,当场找不到那条;不能就此放弃,
     * 要等这个对话的正文读到后再定位并闪烁。IO 没放行时调用,放行后才出跳转。
     */
    @Test fun focusWaitsForBodyThatIsStillLoading() = runTest {
        val io = HeldIo()
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        store.append("c", Turn("提醒我喝水", "", "succeeded", runKey = "run-1", at = 1))
        val vm = vm(store, io)
        vm.openConversation("c"); drain(io)
        // 提醒那一轮的正文由别处(定时提醒)写进来,这个 ViewModel 还没读到
        ConversationStore(dir).publishBody(RunEvent.BodyMessage(10, "e-remind", 1, "c", "reminder:t1:100", "progress", "该喝水了"))
        store.append("c", Turn("提醒用户喝水", "该喝水了", "succeeded", runKey = "reminder:t1:100", at = 10))
        runCurrent()
        assertFalse("正文还没读到:当场找不到", vm.focusMessage("c", "run:reminder:t1:100|trigger:t1"))
        assertNull(vm.jump.value)
        drain(io) // 放行后台读
        val j = vm.jump.value
        assertEquals("e-remind", j?.eventId)
        assertTrue(j!!.flash)
        // 只跳一次:之后正文再变不重复跳
        vm.consumeJump(j)
        store.publishBody(RunEvent.BodyMessage(20, "e-more", 2, "c", "run-1", "progress", "别的"))
        drain(io)
        assertNull(vm.jump.value)
    }

    @Test fun pendingFocusIsDroppedWhenTheBodyLoadsWithoutItOrTheChatChanges() = runTest {
        val io = HeldIo()
        val store = ConversationStore(tmp.newFolder())
        store.append("c", Turn("a", "", "succeeded", runKey = "run-1", at = 1))
        store.append("d", Turn("b", "", "succeeded", runKey = "run-2", at = 1))
        val vm = vm(store, io)
        vm.openConversation("c"); drain(io)
        assertFalse(vm.focusMessage("c", "run:gone"))
        drain(io)
        assertNull(vm.jump.value)
        // 换到别的对话后,迟到的正文不再触发上一个对话的定位
        assertFalse(vm.focusMessage("c", "run:late"))
        vm.openConversation("d")
        store.publishBody(RunEvent.BodyMessage(10, "late", 1, "c", "late", "progress", "x"))
        vm.openConversation("c"); drain(io)
        assertNull(vm.jump.value)
    }

    /** 0721 线上:锚点那条已不在(删了、旧记录)时不能静默停在末尾,要提示一句「原消息已不在」。 */
    @Test fun missingAnchorTellsTheUser() = runTest {
        val io = HeldIo()
        val store = ConversationStore(tmp.newFolder())
        store.append("c", Turn("a", "", "succeeded", runKey = "run-1", at = 1))
        val vm = vm(store, io)
        val said = mutableListOf<String>()
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { vm.notices.collect { said += it } }
        vm.openConversation("c"); drain(io)
        assertFalse(vm.focusMessage("c", "run:gone"))
        drain(io)
        assertNull(vm.jump.value)
        assertEquals(listOf("原消息已不在"), said)
    }

    // ---------- 0.7.2.1 chat-focus:0721 线上「交物业费」 ----------

    /** 照线上那段对话:建提醒那一轮(k-create)的回复引用了提醒原文,后面又聊了经期几轮。 */
    private val case = listOf(
        msg("u-create", "k-create", 100, "user"),
        msg("a-create", "k-create", 110).copy(text = "已经帮你建好了…到点时你会收到这句：「该交物业费了，记得去缴费哦。」"),
        msg("u-p1", "k-p1", 200, "user"),
        msg("a-p1", "k-p1", 210).copy(text = "好了，已经取消隐藏，姨妈期重新在日程里正常显示了。"),
        msg("u-p2", "k-p2", 300, "user"),
        msg("a-p2", "k-p2", 310).copy(text = "已经帮你停了经期关怀"),
    )

    @Test fun reminderNoticeLandsOnTheMessageThatCreatedIt() {
        // 改前晃儿通知给的是 run:reminder:t1:<到点>|trigger:t1,0.6.17 起提醒不写进对话,永远找不到
        assertNull(ChatFocus.eventId(case, "run:reminder:t1:1000|trigger:t1"))
        val f = ChatFocus.reminder("t1", 1000, "k-create", "该交物业费了，记得去缴费哦。")
        assertEquals("a-create", ChatFocus.eventId(case, f))
        // 旧计划没记建它的那一轮:按提醒原文找到建它时那条回复
        assertEquals("a-create", ChatFocus.eventId(case, ChatFocus.reminder("t1", 1000, null, "该交物业费了，记得去缴费哦。")))
        // 系统通知的定位串同一套
        assertEquals("a-create", ChatFocus.eventId(case, ChatFocus.of(ChatFocus.run("k-create"), ChatFocus.window("t1:1000"))))
    }

    @Test fun planFocusUsesSourceRunForRecurringPlans() {
        val p = ai.xianhuang.agent.core.trigger.TriggerDefinition("t1", "c", "提醒交物业费", 1000, intervalMs = 86_400_000,
            reminderText = "该交物业费了", sourceRun = "k-create")
        assertEquals("k-create", p.anchorRun())
        assertEquals("a-create", ChatFocus.eventId(case, ChatFocus.plan(p)))
        assertEquals("a-create", ChatFocus.eventId(case, ChatFocus.plans(listOf(p))))
        // originRun 优先
        assertEquals("k-p1", p.copy(originRun = "k-p1").anchorRun())
    }

    @Test fun agendaWithoutRunFallsBackToTheNearestReplyAfterCreation() {
        assertEquals("a-p1", ChatFocus.eventId(case, ChatFocus.agenda(null, 205)))
        // 之后 30 分钟内没有回复:取最近的晃儿回复
        assertEquals("a-p2", ChatFocus.eventId(case, ChatFocus.agenda(null, 10_000_000)))
        assertEquals("a-create", ChatFocus.eventId(case, ChatFocus.agenda("k-create", 205)))
        assertNull(ChatFocus.agenda(null, null))
    }

    @Test fun eventTextAndUserMessagesCanBeTargets() {
        assertEquals("u-p1", ChatFocus.eventId(case, ChatFocus.event("u-p1")))
        assertNull(ChatFocus.eventId(case, ChatFocus.event("gone")))
        // 原文只认晃儿说的,用户的话里出现不算
        assertNull(ChatFocus.eventId(listOf(msg("u", "r", 1, "user").copy(text = "该交物业费了")), ChatFocus.text("该交物业费了")))
        assertNull(ChatFocus.text("x"))
        assertEquals("text:ab", ChatFocus.text("a | b"))
    }

    @Test fun deliveryIdsOfNoticesMapToTheirRun() {
        assertEquals("run:k1", ChatFocus.fromDelivery("interrupted:k1"))
        assertEquals("run:k1", ChatFocus.fromDelivery("failed:result:k1"))
        assertEquals("run:k1", ChatFocus.fromDelivery("uncertain:result:k1"))
    }

    @Test fun roundsWithoutBodyFallBackToTheirRow() {
        val runs = listOf<Pair<String?, String?>>("k0" to "rec0", null to "rec1", "k2" to null)
        assertEquals("row:r0", ChatFocus.rowOf(runs, "run:k0"))
        assertEquals("row:r1", ChatFocus.rowOf(runs, "trigger:x|run:rec1"))
        assertNull(ChatFocus.rowOf(runs, "run:gone|text:abc"))
        assertEquals("r1", jumpKey(emptySet(), ChatJump("c", "row:r1", 1), listOf("u0", "r1")))
        assertNull(jumpKey(emptySet(), ChatJump("c", "row:r9", 1), listOf("u0", "r1")))
        assertEquals("body-e", jumpKey(setOf("e"), ChatJump("c", "e", 1), listOf("r1")))
    }

    @Test fun jumpCentersTheRowOrAlignsLongOnesToTop() {
        // 视口 0..1000,行在 100 高 200:中心 200 → 挪到 500,要往上滚 -300
        assertEquals(-300, jumpCenterShift(100, 200, 0, 1000))
        assertEquals(0, jumpCenterShift(400, 200, 0, 1000))
        // 比视口高:顶边对齐
        assertEquals(50, jumpCenterShift(50, 1500, 0, 1000))
        assertEquals(0, jumpCenterShift(10, 10, 0, 0))
    }

    @Test fun focusFromAnEntryAlreadyOpenFindsCardRound() = runTest {
        val io = HeldIo()
        val store = ConversationStore(tmp.newFolder())
        // 只有结果卡、没发布正文的一轮(旧记录不迁移时也有):正文里找不到,退到它那一行
        store.append("c", Turn("", "", "succeeded", runKey = "k-card", at = 1))
        val vm = vm(store, io)
        vm.openConversation("c"); drain(io)
        vm.focusMessage("c", "run:k-card")
        drain(io)
        assertEquals("row:r0", vm.jump.value?.eventId)
    }
}
