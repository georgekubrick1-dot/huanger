package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.AttentionButtons.Button
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/**
 * 「需要你回答」通知上的选项按钮(0.7.3.5,红米真机 R6):应用访问询问卡的两项「同意，这个任务里可以操作 / 不同意，这个任务里别操作」
 * 在 720 宽的屏上被截成「同意，这个任… / 不同意，这个…」。按钮上改写短说法,点了回的仍是卡上的原话;十种语言都要放得下。
 */
class AttentionButtonsTest {
    @get:Rule val zhTexts = ChineseTexts()

    private val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")

    /** 把界面文字换成 [folder] 那种语言跑 [block],跑完换回来。 */
    private fun <T> inLanguage(folder: String, block: () -> T): T {
        val before = UiText.source
        UiText.source = ResFileTexts(folder, Locale.ROOT)
        try { return block() } finally { UiText.source = before }
    }

    private fun appStep() = TaskState.WaitingInput(
        tr(R.string.askfirst_title_app_step, "计算器") + "\n" + tr(R.string.askfirst_detail_app_step, "计算器"),
        listOf(tr(R.string.askfirst_app_agree), tr(R.string.askfirst_app_decline)), confirm = true, askKind = AskFirst.Kind.AppStep.name,
    )

    private fun askFirst(vararg options: String, kind: AskFirst.Kind = AskFirst.Kind.Toggle) =
        TaskState.WaitingInput("要拨系统开关「蓝牙」吗？", options.toList(), confirm = true, askKind = kind.name)

    @Test fun appAccessAskCardUsesShortButtonsAndStillAnswersWithTheCardsWords() {
        val buttons = AttentionButtons.of(appStep())
        assertEquals(listOf(Button("同意", "同意，这个任务里可以操作"), Button("不同意", "不同意，这个任务里别操作")), buttons)
        // 中文不超过 4 个字;连「回复」一行放得下
        assertTrue(buttons.all { it.title.length <= 4 })
        assertTrue(AttentionButtons.fits(buttons.map { it.title }))
        // 原话当按钮放不下(R6 就是这样被截的)
        assertFalse(AttentionButtons.fits(buttons.map { it.answer }))
    }

    @Test fun appAccessAskCardFitsInEveryLanguage() {
        folders.forEach { f ->
            inLanguage(f) {
                val state = appStep()
                val buttons = AttentionButtons.of(state)
                assertEquals(f, state.options, buttons.map { it.answer })
                assertEquals(f, listOf(tr(R.string.action_approve), tr(R.string.action_decline)), buttons.map { it.title })
                assertTrue("$f 短说法是空的", buttons.all { it.title.isNotBlank() })
                assertTrue("$f 「${tr(R.string.action_reply)} / ${buttons.joinToString(" / ") { it.title }}」放不下", AttentionButtons.fits(buttons.map { it.title }))
                assertFalse("$f 原话本来就放得下的话不用换", AttentionButtons.fits(state.options!!))
                // 范围写在通知正文里:标题问的是这个任务、这个 App
                assertTrue(f, "计算器" in state.prompt)
            }
        }
    }

    @Test fun cardOptionsInAnotherLanguageFallBackToTheirOwnWords() {
        // 卡是英文时出的,界面后来换成了中文:认不出哪项是同意,按钮照原话,不乱写
        val english = inLanguage("values") { appStep() }
        assertEquals(english.options!!.map { Button(it, it) }, AttentionButtons.of(english))
    }

    @Test fun threeOptionAskFirstCardSwapsTheLongAlwaysForDenyOnlyWhenItDoesNotFit() {
        val once = tr(R.string.askfirst_once); val deny = tr(R.string.askfirst_deny)
        // 「回复 / 允许这一次 / 以后都允许晃儿拨蓝牙开关」放不下:第二个按钮换成「不允许」
        val toggle = tr(R.string.askfirst_always_toggle, "蓝牙")
        assertFalse(AttentionButtons.fits(listOf(once, toggle)))
        assertEquals(listOf(Button(once, once), Button(deny, deny)), AttentionButtons.of(askFirst(once, toggle, deny)))
        val delete = tr(R.string.askfirst_always_delete)
        assertEquals(listOf(Button(once, once), Button(deny, deny)), AttentionButtons.of(askFirst(once, delete, deny, kind = AskFirst.Kind.DeleteReminder)))
        // 「回复 / 允许这一次 / 允许晃儿智能授权」放得下:不动
        val smart = tr(R.string.askfirst_always_permission)
        assertTrue(AttentionButtons.fits(listOf(once, smart)))
        assertEquals(listOf(Button(once, once), Button(smart, smart)), AttentionButtons.of(askFirst(once, smart, deny, kind = AskFirst.Kind.Permission)))
        // 只有两项的先问卡本来就是「允许这一次 / 不允许」
        assertEquals(listOf(Button(once, once), Button(deny, deny)), AttentionButtons.of(askFirst(once, deny, kind = AskFirst.Kind.Call)))
    }

    @Test fun notYetAllowedCardKeepsCancelReachableWhenTheTwoAllowsDoNotFit() {
        fun card() = TaskState.WaitingInput(tr(R.string.appaccess_ask_new, "计算器"),
            listOf(tr(R.string.appaccess_ask_allow_one), tr(R.string.appaccess_ask_allow_all), tr(R.string.appaccess_ask_cancel)))
        // 简体放得下:照旧前两项
        assertEquals(listOf("授权该应用", "授权全部应用"), AttentionButtons.of(card()).map { it.title })
        // 繁体两项加起来放不下:留第一项和「取消」
        inLanguage("values-b+zh+Hant") { assertEquals(listOf("授權該應用程式", "取消"), AttentionButtons.of(card()).map { it.title }) }
    }

    @Test fun otherCardsKeepTheirFirstTwoOptionsWordForWord() {
        // 模型自己写的选项:再长也照原话(改不了别人的话),第三项在「回复」的快捷选项里
        val asked = TaskState.WaitingInput("订哪一家？", listOf("就订离我最近的那一家海底捞", "换一家评分更高的火锅店", "先不订了"))
        assertEquals(asked.options!!.take(2).map { Button(it, it) }, AttentionButtons.of(asked))
        // 付款卡、禁用卡、验证码卡:照旧
        val pay = TaskState.WaitingInput("付款", listOf(tr(R.string.pay_card_confirm), tr(R.string.pay_card_deny)), confirm = true, askKind = AskFirst.Kind.Payment.name)
        assertEquals(listOf("确认付款", "不付了"), AttentionButtons.of(pay).map { it.title })
        val blocked = TaskState.WaitingInput("被禁用了", listOf(tr(R.string.appaccess_ask_allow), tr(R.string.appaccess_ask_decline)))
        assertEquals(listOf("开启权限", "不开，别用它"), AttentionButtons.of(blocked).map { it.title })
        val code = TaskState.WaitingInput("验证码", listOf(tr(R.string.verify_card_fill), tr(R.string.verify_card_read_once), tr(R.string.verify_card_read_always)), confirm = true)
        assertEquals(listOf("填写验证码", "本次允许读短信"), AttentionButtons.of(code).map { it.title })
        // 没有选项(在输入框里回答):没有选项按钮
        assertEquals(emptyList<Button>(), AttentionButtons.of(TaskState.WaitingInput("你的手机号是？")))
    }

    @Test fun widthCountsWideCharactersAsOneAndLatinAsAboutHalf() {
        assertEquals(2.0, AttentionButtons.width("回复"), 1e-9)
        assertEquals(12.0, AttentionButtons.width("同意，这个任务里可以操作"), 1e-9)
        assertEquals(0.65 + 4 * 0.55, AttentionButtons.width("Reply"), 1e-9)
        assertEquals(2.0, AttentionButtons.width("답장"), 1e-9)
        assertEquals(2.0, AttentionButtons.width("返信"), 1e-9)
        // 截图里的两种情况:确认卡通知三个按钮 13 个字没被截;询问卡原话 26 个字被截
        assertTrue(AttentionButtons.fits(listOf("本次任务内都允许", "不同意"), reply = "同意"))
        assertFalse(AttentionButtons.fits(listOf("同意，这个任务里可以操作", "不同意，这个任务里别操作")))
    }
}
