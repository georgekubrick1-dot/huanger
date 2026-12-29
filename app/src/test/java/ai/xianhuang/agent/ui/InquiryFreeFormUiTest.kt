package ai.xianhuang.agent.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 询问卡也能自己写(0.7.3.1):「其他」一个框、没有备注,写了字按钮换成「发送」,走和决策卡一样的 onFree;输入栏灰字跟着回答态。 */
class InquiryFreeFormUiTest {
    private fun src(name: String) = File("src/main/java/ai/xianhuang/agent/ui/$name").readText()

    @Test fun inquiryCardIsFreeFormAndWiresOnFree() {
        val inquiry = src("InquiryCard.kt").substringAfter("internal fun InquiryDecision(").substringBefore("internal fun InquiryDecided(")
        assertTrue(inquiry.contains("onFree: (String) -> Unit = onReply"))
        assertTrue(inquiry.contains("onFree = onFree,"))
        assertTrue(inquiry.contains("freeForm = true,"))
        assertFalse(inquiry.contains("freeForm = false"))
        // 已答过的只读卡不变
        val decided = src("InquiryCard.kt").substringAfter("internal fun InquiryDecided(")
        assertTrue(decided.contains("freeForm = false, readOnly = true"))
    }

    @Test fun oneTapCardShowsOnlyOtherFieldAndSendButton() {
        val card = src("DecisionCard.kt")
        assertTrue(card.contains("if (item.oneTap) R.string.inquiry_other_hint else R.string.decision_other_hint"))
        assertTrue(card.contains("if (!item.oneTap) DecisionField(state.note"))
        assertTrue(card.contains("if (item.oneTap && !readOnly && item.freeForm && typed.isNotEmpty())"))
        assertTrue(card.contains("modifier = Modifier.testTag(DECISION_SEND)) { item.onFree(typed) }"))
    }

    @Test fun chatScreenRoutesInquiryFreeAnswerLikeDecisionCard() {
        val chat = src("ChatScreen.kt")
        val call = chat.substringAfter("InquiryDecision(Pii.maskPhones(status.prompt)").substringBefore("} else if")
        assertTrue(call.contains("onFree = { text -> if (check != null) vm.sendFromCard(text, check) else vm.answer(text) }"))
        assertTrue(chat.contains("hint = ChatCopy.composerHint(mode, store = ai.xianhuang.agent.BuildConfig.STORE)"))
    }
}
