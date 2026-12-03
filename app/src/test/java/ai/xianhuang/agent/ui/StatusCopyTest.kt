package ai.xianhuang.agent.ui

import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.core.agent.RunProgress
import ai.xianhuang.agent.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import ai.xianhuang.agent.settings.Problem
import org.junit.Test

class StatusCopyTest {
    @get:Rule val texts = ChineseTexts()

    // 频道设置页打不开时依次退回,第一个能开的就停
    @Test
    fun firstThatStartsFallsBack() {
        val tried = mutableListOf<String>()
        assertTrue(firstThatStarts(listOf("channel", "app")) { tried += it; it == "app" })
        assertEquals(listOf("channel", "app"), tried)
        tried.clear()
        assertTrue(firstThatStarts(listOf("channel", "app")) { tried += it; true })
        assertEquals(listOf("channel"), tried)
        assertFalse(firstThatStarts(listOf("channel", "app")) { false })
    }

    @Test
    fun paymentLinesOnePerField() {
        assertEquals("商品:拿铁 大杯\n金额:¥18\n地址:公司前台", StatusCopy.paymentLines("拿铁 大杯", "¥18", "公司前台"))
        assertEquals("金额:¥18", StatusCopy.paymentLines(null, "¥18", " "))
        assertNull(StatusCopy.paymentLines(null, null, null))
    }

    // XH4-001:付款卡片末尾说明付款页本身禁止截屏;别的接管不加
    @Test
    fun paymentSecureNoteOnlyForPayment() {
        assertEquals("很多付款页面本身禁止截屏,付完点「已付款」即可。", StatusCopy.paymentNote("payment"))
        assertNull(StatusCopy.paymentNote("login"))
        assertNull(StatusCopy.paymentNote(null))
    }

    // 付款说明里叫用户点的按钮,和付款接管卡上那个按钮(takeover_card_paid「已付款」,0.7.1)同一个说法,10 种语言都一样;
    // 不再说别的接管卡上的「已完成，交回」(r5 13R:按钮是「已付款」,提示语却写「已完成，交回」)
    @Test
    fun paymentNoteNamesTheHandBackButtonInEveryLanguage() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")
        folders.forEach { f ->
            val t = ai.xianhuang.agent.i18n.ResFileTexts(f, java.util.Locale.ROOT)
            val note = t.strings.getValue("takeover_payment_secure_note")
            val button = t.strings.getValue("takeover_card_paid")
            org.junit.Assert.assertTrue("$f: 说明「$note」里没有按钮「$button」", button in note)
            val other = t.strings.getValue("takeover_card_hand_back")
            org.junit.Assert.assertFalse("$f: 说明「$note」里还写着「$other」", other in note)
        }
    }

    // 照着记住的路线做、一次做几步时,卡片上写明在干什么
    @Test
    fun replayAndBatchCopy() {
        assertEquals("照你以前走通的路快速执行中(第 2/5 步)", StatusCopy.progress(RunProgress.Replay(2, 5)))
        assertEquals("一次执行 3 步", StatusCopy.progress(RunProgress.Batch(3)))
        assertEquals("参考了 12 位晃友的路书", StatusCopy.progress(RunProgress.Reference(12)))
        assertEquals("参考了 1 位晃友的路书", StatusCopy.progress(RunProgress.Reference(0)))

        val ex = Exchange("查电量", emptyList(), ExchangeStatus.Working, live = true)
        val replaying = ChatViewModel.reduce(ex, TaskState.Running(0, "照以前走通的路线操作", progress = RunProgress.Replay(2, 5)))
        assertEquals("照你以前走通的路快速执行中(第 2/5 步)", liveLine(replaying))
        val batching = ChatViewModel.reduce(replaying, TaskState.Running(1, "一起做", "do_steps", RunProgress.Batch(3)))
        assertEquals("一次执行 3 步", liveLine(batching))
        // 步骤列表只列实际做过的事
        assertEquals(emptyList<StepRow>(), batching.steps)
    }

    @Test
    fun headsUpCopyForEachCombination() {
        val both = Problem.AttentionLowered(attention = true, result = true)
        val b = StatusCopy.banner(both)
        assertEquals("「需要你处理」的通知不会弹出", b.title)
        assertEquals(
            "要你接手或同意时，这类通知现在只安静地进通知栏，容易错过。「任务结果」的通知也一样。点「去打开」，打开「在屏幕上弹出」。\n" +
                "系统设置 › 应用 › 闲晃 › 通知 › 需要你处理 › 在屏幕上弹出（有的系统叫「横幅」「悬浮通知」）",
            b.detail,
        )
        assertEquals("去打开", b.link)
        assertEquals(Fix.OpenAttentionChannel, StatusCopy.directFix(both))
        assertEquals(Fix.OpenAttentionChannel, StatusCopy.explain(both, "14").fix)

        val attentionOnly = StatusCopy.banner(Problem.AttentionLowered(true, false))
        assertFalse(attentionOnly.detail.contains("也一样"))

        val resultOnly = Problem.AttentionLowered(attention = false, result = true)
        assertEquals("「任务结果」的通知不会弹出", StatusCopy.banner(resultOnly).title)
        assertTrue(StatusCopy.banner(resultOnly).detail.contains("通知 › 任务结果 › 在屏幕上弹出"))
        assertEquals(Fix.OpenResultChannel, StatusCopy.directFix(resultOnly))
        val e = StatusCopy.explain(resultOnly, "14")
        assertEquals("去打开", e.action)
        assertEquals(Fix.OpenResultChannel, e.fix)
    }
}
