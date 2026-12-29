package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 等模型回答时的占位气泡(0.6.18):什么时候画占位、什么时候画字、什么时候都不画;点的动画不改变尺寸。 */
class ThinkingRowTest {
    private fun ex(status: ExchangeStatus, waiting: Boolean = false, draft: String? = null) =
        Exchange("帮我订个座", emptyList(), status, live = true, waitingForModel = waiting, draft = draft)

    @Test fun waitingForModelWithoutTextShowsPlaceholder() {
        assertEquals(DraftRow.Thinking, draftRow(ex(ExchangeStatus.Working, waiting = true), null, hasCards = false))
        assertEquals(DraftRow.Thinking, draftRow(ex(ExchangeStatus.Working, waiting = true), "   ", hasCards = false))
    }

    /** 开始出字:同一行换成字(调用方用同一个 key),不另起气泡。 */
    @Test fun firstTokenReplacesPlaceholderInSameRow() {
        val e = ex(ExchangeStatus.Working, waiting = true, draft = "好")
        assertEquals(DraftRow.Draft, draftRow(e, e.draft, hasCards = false))
        assertEquals(DraftRow.Draft, draftRow(ex(ExchangeStatus.Working, waiting = true), null, hasCards = true))
    }

    /** 还没等过模型就在执行工具(回放路线开局等):不画占位。 */
    @Test fun runningToolBeforeAnyModelCallShowsNoPlaceholder() {
        assertEquals(DraftRow.None, draftRow(ex(ExchangeStatus.Working, waiting = false), null, hasCards = false))
    }

    /** 0.7.1.2:等过模型之后执行工具,占位不撤(不再一会有一会没)。 */
    @Test fun runningToolAfterModelKeepsPlaceholder() {
        val e = ex(ExchangeStatus.Working, waiting = false).copy(thinking = true)
        assertEquals(DraftRow.Thinking, draftRow(e, null, hasCards = false))
    }

    /** 等你回答(决策卡 / 提问 / 确认 / 接管)、模型停了(完成 / 出错 / 取消)、暂停排队:都不画占位。 */
    @Test fun stoppedOrWaitingForUserShowsNoPlaceholder() {
        val statuses = listOf(
            ExchangeStatus.NeedsInput("选哪家", listOf("A", "B")),
            ExchangeStatus.NeedsConfirmation("要你同意", "付款", 1),
            ExchangeStatus.NeedsTakeover("pay", "请付款"),
            ExchangeStatus.Done("好了", null),
            ExchangeStatus.Failed("网络断了"),
            ExchangeStatus.Cancelled(),
            ExchangeStatus.Paused("锁屏"),
            ExchangeStatus.Queued("排队"),
            ExchangeStatus.WaitingUnlock,
        )
        // 即使 waitingForModel 残留为 true(状态切换的那一下),也只认 Working
        statuses.forEach { s -> assertEquals(s.toString(), DraftRow.None, draftRow(ex(s, waiting = true), null, hasCards = false)) }
    }

    /** 重试 / 连续多轮:新一轮回到 Working + 等模型时又出占位,上一轮结束的不再画。 */
    @Test fun retryAndMultiTurn() {
        val first = ex(ExchangeStatus.Failed("超时"))
        val retry = ex(ExchangeStatus.Working, waiting = true)
        assertEquals(DraftRow.None, draftRow(first, null, false))
        assertEquals(DraftRow.Thinking, draftRow(retry, null, false))
        // 同一轮里工具调用后又去问模型:再次出现占位
        assertEquals(DraftRow.Thinking, draftRow(retry.copy(waitingForModel = false).copy(waitingForModel = true), null, false))
    }

    // ---------- 0.7.1.2:占位出现后常驻到出字 / 出卡片,按执行层真实状态序列走 reduce ----------

    private val model = TaskState.Running(1, "")
    private fun tool(step: Int) = TaskState.Running(step, "", "phone_tap")
    private fun modelAgain(step: Int) = TaskState.Running(step, "")
    private fun start() = Exchange("打开设置看看", emptyList(), ExchangeStatus.Working, live = true)

    /** 依次喂状态,每一步记下这一行画什么(没有卡片)。 */
    private fun rows(vararg states: TaskState, cardsAt: Int = -1): List<DraftRow> {
        var e = start()
        return states.mapIndexed { i, s ->
            e = ChatViewModel.reduce(e, s)
            draftRow(e, e.draft, hasCards = i >= cardsAt && cardsAt >= 0)
        }
    }

    @Test fun modelToolModelThenText() {
        val got = rows(model, tool(1), tool(2), modelAgain(3), TaskState.Running(3, "", preview = "设置里"), TaskState.Succeeded("设置里有这些"))
        assertEquals(listOf(DraftRow.Thinking, DraftRow.Thinking, DraftRow.Thinking, DraftRow.Thinking, DraftRow.Draft, DraftRow.None), got)
    }

    @Test fun modelToolThenCards() {
        val got = rows(model, tool(1), modelAgain(2), tool(2), cardsAt = 3)
        assertEquals(listOf(DraftRow.Thinking, DraftRow.Thinking, DraftRow.Thinking, DraftRow.Draft), got)
    }

    /** 结束了也没有任何字和卡:兜底消失;失败、取消同样。 */
    @Test fun modelToolThenEndWithoutOutput() {
        listOf(TaskState.Succeeded(""), TaskState.Failed("网络断了", ai.xianhuang.agent.core.agent.FailKind.GaveUp), TaskState.Cancelled).forEach { end ->
            val got = rows(model, tool(1), end)
            assertEquals(end.toString(), listOf(DraftRow.Thinking, DraftRow.Thinking, DraftRow.None), got)
        }
    }

    /** 停下来等你:决策卡已经摆着,占位隐藏;回答后任务接着跑(先执行工具也算),占位恢复,出字后换成字。 */
    @Test fun modelDecisionResumeThenText() {
        val got = rows(
            model, tool(1), TaskState.WaitingInput("选哪家", listOf("A", "B")),
            tool(2), modelAgain(3), TaskState.Running(3, "", preview = "选好了"),
        )
        assertEquals(listOf(DraftRow.Thinking, DraftRow.Thinking, DraftRow.None, DraftRow.Thinking, DraftRow.Thinking, DraftRow.Draft), got)
    }

    /** 暂停 / 排队 / 等解锁 / 接管 / 花钱确认:同样隐藏,恢复跑时回来。 */
    @Test fun heldAndTakeoverHideThenResume() {
        val waits = listOf(
            TaskState.WaitingTakeover("pay", "请付款"),
            TaskState.Held(ai.xianhuang.agent.task.TaskGate.LOCKED),
        )
        waits.forEach { w ->
            assertEquals(w.toString(), listOf(DraftRow.Thinking, DraftRow.None, DraftRow.Thinking), rows(model, w, tool(2)))
        }
    }

    /** 新一轮(插话另起一轮、下一句话)从头按同样规则:开局执行工具不画,等过模型才画。 */
    @Test fun newExchangeStartsFresh() {
        var e = ChatViewModel.reduce(start(), model)
        e = ChatViewModel.reduce(e, TaskState.Succeeded("好了"))
        assertEquals(DraftRow.None, draftRow(e, e.draft, false))
        var next = ChatViewModel.reduce(start(), tool(1))
        assertEquals(DraftRow.None, draftRow(next, next.draft, false))
        next = ChatViewModel.reduce(next, modelAgain(2))
        next = ChatViewModel.reduce(next, tool(2))
        assertEquals(DraftRow.Thinking, draftRow(next, next.draft, false))
    }

    @Test fun dotsAnimateWithinFixedBox() {
        for (p in 0..100) for (i in 0 until ThinkingDots.COUNT) {
            val phase = p / 100f
            val l = ThinkingDots.lift(phase, i)
            assertTrue(l in 0f..1f)
            assertTrue(ThinkingDots.alpha(phase, i) in 0.35f..1f)
        }
        // 固定内容区装得下三个点和间距;起伏不超出一行字高
        val needed = ThinkingDots.Dot * ThinkingDots.COUNT + ThinkingDots.Gap * (ThinkingDots.COUNT - 1)
        assertTrue(needed <= ThinkingDots.Width)
        assertTrue(ThinkingDots.Dot.value + 2 * ThinkingDots.LIFT_DP <= ThinkingDots.Height.value)
    }
}
