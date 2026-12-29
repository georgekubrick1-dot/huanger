package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionCardCopyTest {
    @Test fun withTaskName() = assertEquals("决策卡·rb4 评测", DecisionCardCopy.kind("决策卡", "rb4 评测"))

    @Test fun blankTaskNameFallsBackToLabel() {
        assertEquals("决策卡", DecisionCardCopy.kind("决策卡", null))
        assertEquals("决策卡·请你处理", DecisionCardCopy.kind("决策卡", "请你处理"))
        assertEquals("决策", DecisionCardCopy.kind("决策", "   "))
    }

    /** 「·」后是动态内容:有任务名 / 原因就写它,空时才回退「请你选择」「请你处理」。 */
    @Test fun dynamicTailWithFallback() {
        assertEquals("决策卡·订明晚杭州的酒店", DecisionCardCopy.kind("决策卡", "订明晚杭州的酒店", "请你选择"))
        assertEquals("决策卡·请你选择", DecisionCardCopy.kind("决策卡", null, "请你选择"))
        assertEquals("决策卡·请你选择", DecisionCardCopy.kind("决策卡", "  \n ", "请你选择"))
        assertEquals("决策卡·需要授权位置权限", DecisionCardCopy.kind("决策卡", "需要授权位置权限", "请你处理"))
        assertEquals("决策卡·请你处理", DecisionCardCopy.kind("决策卡", "", "请你处理"))
    }

    @Test fun collapsesWhitespace() = assertEquals("决策·今天 中午", DecisionCardCopy.kind("决策", " 今天\n中午 "))

    /** 付款卡(0.7.2.0 验收返工):类型行是「付款卡·<任务名>」,不挂在「决策卡·」下;一点即生效、付款图标。 */
    @Test fun payCardKindIsPayCardNotDecisionCard() {
        assertEquals("付款卡·点两杯杨枝甘露", DecisionCardCopy.kind("付款卡", "点两杯杨枝甘露"))
        assertEquals("付款卡", DecisionCardCopy.kind("付款卡", null))
        val src = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
            .resolve("ai/xianhuang/agent/ui/PayCardDecision.kt").readText()
        assertFalse("付款卡不该再用 decision_kind", "R.string.decision_kind" in src)
        assertTrue("付款卡要一点即生效", "oneTap = true" in src)
        assertTrue("付款卡用付款图标", "HuangerIcons.Payment" in src)
    }

    /** 作废 / 被替换的卡:按钮保留原文案(提交决定或自定义),不写「已作废」「已更新」;交过的只读卡写「已提交」。 */
    @Test fun closedCardKeepsOriginalButtonLabel() {
        fun label(closed: Boolean, readOnly: Boolean, replied: Boolean, custom: String? = null) =
            DecisionCardCopy.submitLabel(closed, readOnly, replied, custom, "提交决定", "已提交")
        assertEquals("提交决定", label(closed = true, readOnly = true, replied = false))
        assertEquals("提交决定", label(closed = true, readOnly = true, replied = true))
        assertEquals("去付款", label(closed = true, readOnly = true, replied = false, custom = "去付款"))
        assertEquals("已提交", label(closed = false, readOnly = true, replied = true))
        assertEquals("提交决定", label(closed = false, readOnly = true, replied = false))
        assertEquals("提交决定", label(closed = false, readOnly = false, replied = true))
        listOf(true, false).forEach { replied ->
            val s = label(closed = true, readOnly = true, replied = replied)
            assertFalse(s.contains("已作废") || s.contains("已更新"))
        }
    }

    /** 任务没做完那张决策卡:从断点继续(推荐)在前、重新开始在后,提交哪项走哪条,和原来两个按钮一样。 */
    @Test fun recoveryChoiceKeepsOldBehavior() {
        val options = RecoveryChoice.options("从断点继续（推荐）", "重新开始")
        assertEquals(listOf("从断点继续（推荐）", "重新开始"), options)
        assertEquals(true, RecoveryChoice.resume(options, "从断点继续（推荐）"))
        assertEquals(false, RecoveryChoice.resume(options, "重新开始"))
        assertEquals(null, RecoveryChoice.resume(options, "别的"))
    }

    /** 换任务那张决策卡:做完当前再做(推荐)在前、停掉当前在后;提交哪项走哪条,和原来两个按钮一样。 */
    @Test fun switchChoiceKeepsOldBehavior() {
        val options = SwitchChoice.options("做完当前再做（推荐）", "停掉当前去做这个")
        assertEquals(listOf("做完当前再做（推荐）", "停掉当前去做这个"), options)
        assertEquals(false, SwitchChoice.stopCurrent(options, "做完当前再做（推荐）"))
        assertEquals(true, SwitchChoice.stopCurrent(options, "停掉当前去做这个"))
        assertEquals(null, SwitchChoice.stopCurrent(options, "别的"))
    }

    /** 花钱确认那张卡:允许这一次在前、拒绝在后,只认这两项。 */
    @Test fun confirmChoiceOnlyAllowOnceOrRefuse() {
        val options = ConfirmChoice.options("允许这一次", "拒绝")
        assertEquals(listOf("允许这一次", "拒绝"), options)
        assertEquals(true, ConfirmChoice.approve(options, "允许这一次"))
        assertEquals(false, ConfirmChoice.approve(options, "拒绝"))
        assertEquals(null, ConfirmChoice.approve(options, "以后都允许"))
    }

    /** 不花钱的删除(ADR 0062):中间多一项「本次任务内都允许」;没给时只认两项。 */
    @Test fun confirmChoiceOffersTaskWideOnlyWhenGiven() {
        assertEquals(listOf("允许这一次", "拒绝"), ConfirmChoice.options("允许这一次", "拒绝", null))
        val three = ConfirmChoice.options("允许这一次", "拒绝", "本次任务内都允许")
        assertEquals(listOf("允许这一次", "本次任务内都允许", "拒绝"), three)
        assertEquals(ai.xianhuang.agent.core.action.ConfirmChoice.Once, ConfirmChoice.choice(three, "允许这一次"))
        assertEquals(ai.xianhuang.agent.core.action.ConfirmChoice.Task, ConfirmChoice.choice(three, "本次任务内都允许"))
        assertEquals(ai.xianhuang.agent.core.action.ConfirmChoice.Deny, ConfirmChoice.choice(three, "拒绝"))
        val two = ConfirmChoice.options("允许这一次", "拒绝")
        assertEquals(null, ConfirmChoice.choice(two, "本次任务内都允许"))
        // 已决定的卡:选过「本次任务内都允许」按三项画,选中中间那项
        assertEquals(true, DecidedAnswer.confirmForTask(DecidedAnswer.CONFIRM_APPROVED_TASK))
        assertEquals(1, DecidedAnswer.confirm(DecidedAnswer.CONFIRM_APPROVED_TASK).picked)
        assertEquals(false, DecidedAnswer.confirmForTask(DecidedAnswer.CONFIRM_APPROVED))
    }

    /** 应用访问禁用 / 未授权卡识别(APP-8):覆盖 3 项未授权、2 项未授权、2 项禁用,不误认普通决策卡和单个任务询问卡。 */
    @Test fun isBlockedAppAskMatchesOnlyBlockedAndNotAllowedCards() {
        fun check(opts: List<String>) = AskFirstChoiceCopy.isBlockedAppAsk(
            opts, "开启权限", "不开，别用它", "授权该应用", "授权全部应用", "取消",
        )
        assertTrue(check(listOf("授权该应用", "授权全部应用", "取消")))
        assertTrue(check(listOf("授权该应用", "取消")))
        assertTrue(check(listOf("开启权限", "不开，别用它")))
        assertFalse(check(listOf("同意，这个任务里可以操作", "不同意，这个任务里别操作")))
        assertFalse(check(listOf("2 人", "4 人")))
        assertFalse(check(emptyList()))
    }
}
