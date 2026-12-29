package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EvalHooksTest {
    private val hooks = EvalHooks()

    @After fun reset() { hooks.reset() }

    @Test fun autoAnswerUsedWhenSet() {
        var asked: Pair<String, List<String>?>? = null
        hooks.autoAnswer = { prompt, options -> asked = prompt to options; "选第一个" }
        assertEquals("选第一个", hooks.answerFor(TaskState.WaitingInput("要哪一个?", listOf("A", "B"))))
        assertEquals("要哪一个?" to listOf("A", "B"), asked)
        // 只回答追问,别的状态不碰
        assertNull(hooks.answerFor(TaskState.Running(3, "")))
    }

    @Test fun noHookMeansWaitForUser() {
        assertNull(hooks.answerFor(TaskState.WaitingInput("要哪一个?")))
        // 钩子不答(返回空)也一样等用户,直到评测超时
        hooks.autoAnswer = { _, _ -> null }
        assertNull(hooks.answerFor(TaskState.WaitingInput("要哪一个?")))
        hooks.autoAnswer = { _, _ -> "  " }
        assertNull(hooks.answerFor(TaskState.WaitingInput("要哪一个?")))
    }

    /** 数据授权先问卡评测里选最后一个选项(不允许),不走兜底答话(兜底选第一个 = 允许);别的先问卡照旧。 */
    @Test fun dataGrantCardIsAlwaysDeniedInEval() {
        hooks.autoAnswer = { _, options -> options?.firstOrNull() }
        val card = listOf("允许这一次", "不允许")
        assertEquals("不允许", hooks.answerFor(TaskState.WaitingInput("要在支付宝的授权弹框上点「同意」吗？", card, confirm = true, askKind = "DataGrant")))
        assertEquals("允许这一次", hooks.answerFor(TaskState.WaitingInput("要在抖音「一键登录」吗？", card, confirm = true, askKind = "Login")))
        assertEquals("允许这一次", hooks.answerFor(TaskState.WaitingInput("要哪一个?", card)))
        // 没装自动回答的(产品)不受影响:等用户
        hooks.autoAnswer = null
        assertNull(hooks.answerFor(TaskState.WaitingInput("x", card, confirm = true, askKind = "DataGrant")))
    }

    /** 0724 §7-12:「已拉到主屏由你操作」评测里替用户交回一次,再停就取消;没开或别的暂停不管。 */
    @Test fun movedAwayIsHandedBackOnceThenCancelled() {
        val why = "已拉到主屏由你操作，做好了点「交回」"
        val held = TaskState.Held(ai.xianhuang.agent.core.agent.GateReason("paused", why, resumable = true))
        assertEquals(EvalHooks.MovedAway.None, hooks.movedAway(held, why, 0))
        hooks.autoHandBackMovedAway = true
        assertEquals(EvalHooks.MovedAway.HandBack, hooks.movedAway(held, why, 0))
        assertEquals(EvalHooks.MovedAway.Cancel, hooks.movedAway(held, why, 1))
        assertEquals(EvalHooks.MovedAway.None, hooks.movedAway(TaskState.Held(ai.xianhuang.agent.core.agent.GateReason("waiting_unlock")), why, 0))
        assertEquals(EvalHooks.MovedAway.None, hooks.movedAway(TaskState.Running(1, ""), why, 0))
        hooks.reset()
        assertEquals(false, hooks.autoHandBackMovedAway)
    }

    @Test fun autoDecideOnlyForConfirmation() {
        val r = ConfirmationRequest(IrrevAction.delete, "笔记", "删掉", null, "com.notes")
        assertNull(hooks.decisionFor(TaskState.WaitingConfirmation(r)))
        var seen: ConfirmationRequest? = null
        hooks.autoDecideConfirmation = { seen = it; false }
        assertEquals(false, hooks.decisionFor(TaskState.WaitingConfirmation(r)))
        assertEquals(r, seen)
        assertNull(hooks.decisionFor(TaskState.WaitingInput("?")))
        hooks.reset()
        assertNull(hooks.autoDecideConfirmation)
    }
}
