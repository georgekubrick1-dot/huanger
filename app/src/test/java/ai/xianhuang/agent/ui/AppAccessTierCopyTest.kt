package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.settings.AskFirstCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/**
 * 0.7.3.4 产品要求(ADR 0063):应用访问三档改名「禁止访问 / 单个任务询问 / 授权访问」;中间档不再每一步都问,
 * 询问卡问「这个任务里可以在 XX 里操作吗」、只有同意 / 不同意两项,而且不和先问卡、确认卡、付款卡的选项同字
 * (确认卡的「本次任务内都允许」是另一份记录,ADR 0062)。10 种语言都要齐,旧叫法不留。
 */
class AppAccessTierCopyTest {
    @get:Rule val zhTexts = ChineseTexts()

    private val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")
    private fun strings(folder: String) = ResFileTexts(folder, Locale.ROOT).strings
    private val tiers = listOf("appaccess_tier_off", "appaccess_tier_step", "appaccess_tier_normal")

    @Test fun tierNamesInChineseAndEnglish() {
        val zh = strings("values-zh")
        assertEquals(listOf("禁止访问", "单个任务询问", "授权访问"), tiers.map { zh[it] })
        val en = strings("values")
        assertEquals(listOf("No access", "Ask once per task", "Access allowed"), tiers.map { en[it] })
        val hant = strings("values-b+zh+Hant")
        assertEquals(listOf("禁止存取", "單個任務詢問", "授權存取"), tiers.map { hant[it] })
    }

    /** 旧叫法(不碰 / 每一步都确认 / 照常,和各语言当时的译名)在这一组文案里一处不留。 */
    @Test fun oldNamesAreGoneInEveryLanguage() {
        val old = mapOf(
            "values" to listOf("Off limits", "Confirm every step", "confirm every step", "Normal"),
            "values-zh" to listOf("不碰", "每一步都确认", "照常"),
            "values-b+zh+Hant" to listOf("不碰", "每一步都確認", "照常"),
            "values-ja" to listOf("触らない", "毎回確認", "通常"),
            "values-ko" to listOf("건드리지 않음", "매 단계 확인", "보통"),
            "values-es" to listOf("No tocar", "Confirmar cada paso", "confirmar cada paso", "Normal"),
            "values-pt" to listOf("Não mexer", "Confirmar cada passo", "confirmar cada passo", "Normal"),
            "values-ru" to listOf("Не трогать", "Подтверждать каждый шаг", "подтверждение каждого шага", "Обычно"),
            "values-in" to listOf("Jangan sentuh", "Konfirmasi tiap langkah", "setiap langkah dikonfirmasi", "Normal"),
            "values-ar" to listOf("عدم اللمس", "تأكيد كل خطوة", "عادي"),
        )
        val keys = tiers + listOf("appaccess_apply_advice_body", "askfirst_title_app_step", "askfirst_detail_app_step",
            "askfirst_app_agree", "askfirst_app_decline", "askfirst_app_note")
        folders.forEach { f ->
            val t = strings(f)
            keys.forEach { k ->
                val text = t[k].orEmpty()
                assertTrue("$f $k", text.isNotBlank())
                old.getValue(f).forEach { o -> assertFalse("$f $k 还留着旧叫法「$o」: $text", o in text) }
            }
            assertFalse("$f 旧的「本任务里…都允许」选项已删", "askfirst_always_app_step" in t)
        }
    }

    @Test fun everyLanguageNamesTheThreeTiersAndUsesThemInTheAdvice() {
        folders.forEach { f ->
            val t = strings(f)
            val names = tiers.map { t.getValue(it) }
            assertEquals("$f 三档各有各的名字", 3, names.toSet().size)
            val advice = t.getValue("appaccess_apply_advice_body")
            assertTrue("$f 建议文案用新名字: $advice", names[0] in advice && names[1] in advice)
            // 询问卡的说明里写的是这一档的新名字
            assertTrue("$f ${t["askfirst_detail_app_step"]}", names[1] in t.getValue("askfirst_detail_app_step"))
            // 放宽规则的确认弹窗用的是档名参数,不另写旧名
            assertTrue(f, "%2\$s" in t.getValue("appaccess_loosen_body") && "%3\$s" in t.getValue("appaccess_loosen_body"))
        }
    }

    /** 询问卡的两项和别的卡的选项都不同字:允许这一次 / 不允许(先问卡)、本次任务内都允许 / 拒绝(确认卡)、确认付款 / 不付了(付款卡)。 */
    @Test fun appAskOptionsNeverCollideWithOtherCards() {
        val others = listOf("askfirst_once", "askfirst_deny", "confirm_allow_task", "chat_allow_once", "chat_refuse", "pay_card_confirm", "pay_card_deny",
            "askfirst_always_permission", "askfirst_always_delete", "appaccess_ask_allow", "appaccess_ask_decline",
            "appaccess_ask_allow_one", "appaccess_ask_allow_all", "appaccess_ask_cancel")
        folders.forEach { f ->
            val t = strings(f)
            val agree = t.getValue("askfirst_app_agree")
            val decline = t.getValue("askfirst_app_decline")
            assertTrue(f, agree != decline)
            // 固定的两句,不带 App 名:决定后的卡靠这两句认(AskFirstChoiceCopy.isAppAsk)
            assertFalse(f, "%" in agree || "%" in decline)
            others.forEach { k ->
                val o = t.getValue(k)
                assertTrue("$f askfirst_app_agree 和 $k 同字", agree.trim() != o.trim())
                assertTrue("$f askfirst_app_decline 和 $k 同字", decline.trim() != o.trim())
            }
        }
    }

    @Test fun cardAsksAboutTheTaskWithTwoOptions() {
        val card = AskFirstCard { if (it == "com.tencent.mm") "微信" else it }
        val hit = AskFirst.appStep("com.tencent.mm")
        assertEquals("这个任务里可以在微信里操作吗？", card.title(hit))
        val detail = card.detail(hit)
        assertTrue(detail, "「单个任务询问」" in detail && "这个任务结束前" in detail && "照旧另外问" in detail && "下个任务会重新问" in detail)
        // 只说得出口的:原本就要先问的照旧问。发消息原本不另问,卡上不许诺「发送另外确认」
        assertFalse(detail, "发送" in detail || "下单" in detail)
        assertEquals("同意，这个任务里可以操作", card.appAgree)
        assertEquals("不同意，这个任务里别操作", card.appDecline)
        // 和先问卡、确认卡的字分得开
        assertTrue(card.appAgree != card.once && card.appDecline != card.deny)
        assertTrue(card.appAgree != DecidedAnswer.CONFIRM_APPROVED_TASK && card.appAgree != DecidedAnswer.CONFIRM_APPROVED)
        assertTrue(card.appDecline != DecidedAnswer.CONFIRM_DECLINED)
    }

    /**
     * 0.7.3.5:拦下时给模型的说明原样带上界面上的档名和询问卡的两个选项(0.7.3.4 真机:模型把英文说明转述成「每次操作前都问」、
     * 让用户去点卡上没有的「允许 / 确认」)。卡片给的就是界面上那几个字;没有界面文案的入口用的默认值和简体中文界面一字不差。
     */
    @Test fun wordsForTheModelAreTheOnesOnScreen() {
        val card = AskFirstCard()
        assertEquals("单个任务询问", card.appTier)
        val words = ai.xianhuang.agent.core.action.AppStepWords.of(card)
        assertEquals(AskFirstCard.stepWords(), words)
        assertEquals(ai.xianhuang.agent.core.action.AppStepWords.DEFAULT, words)
        val zh = strings("values-zh")
        assertEquals(ai.xianhuang.agent.core.action.AppStepWords(zh.getValue("appaccess_tier_step"), zh.getValue("askfirst_app_agree"), zh.getValue("askfirst_app_decline")),
            ai.xianhuang.agent.core.action.AppStepWords.DEFAULT)
    }

    /** 决定前后都按同一种卡画:认得出这两项,不标「推荐」;别的先问卡、模型自己问的两项卡不会被认成它。 */
    @Test fun decidedCardRecognisesTheAppAskPair() {
        val card = AskFirstCard()
        val options = listOf(card.appAgree, card.appDecline)
        assertTrue(AskFirstChoiceCopy.isAppAsk(options, card.appAgree, card.appDecline))
        assertFalse(AskFirstChoiceCopy.isAskFirst(options, card.once, card.deny))
        assertFalse(AskFirstChoiceCopy.isAppAsk(listOf(card.once, card.deny), card.appAgree, card.appDecline))
        assertFalse(AskFirstChoiceCopy.isAppAsk(listOf("同意", "不同意"), card.appAgree, card.appDecline))
        assertFalse(AskFirstChoiceCopy.isAppAsk(listOf(card.appAgree, "再想想", card.appDecline), card.appAgree, card.appDecline))
        // 决定后的选中项按原字对上(不带「推荐」后缀)
        assertEquals(0, DecidedAnswer.ask(options, card.appAgree) { a, n -> "$a\n$n" }.picked)
        assertEquals(1, DecidedAnswer.ask(options, card.appDecline) { a, n -> "$a\n$n" }.picked)
    }
}
