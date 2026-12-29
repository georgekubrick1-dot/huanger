package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Interaction
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 决定之后那张只读卡上摆什么:只看记下的来回,所以刚提交、重进页面、杀进程重开、云同步回来都一样。 */
class DecidedAnswerTest {
    private val withNote = { a: String, n: String -> "$a\n备注：$n" }
    private val options = listOf("先暂停\n暂停 Harness；准备好再继续。", "同意花费，继续跑", "取消 rb4")

    @Test fun pickedOptionIsHighlighted() {
        assertEquals(DecidedAnswer.Shown(picked = 1), DecidedAnswer.ask(options, "同意花费，继续跑", withNote))
        // 带副标题的选项:发出去的是完整的选项文字
        assertEquals(DecidedAnswer.Shown(picked = 0), DecidedAnswer.ask(options, " 先暂停\n暂停 Harness；准备好再继续。 ", withNote))
    }

    @Test fun optionWithNoteSplitsBackIntoOptionAndNote() {
        assertEquals(DecidedAnswer.Shown(picked = 2, note = "预算不够"), DecidedAnswer.ask(options, withNote("取消 rb4", "预算不够"), withNote))
    }

    /** 在输入框里打字回答的(对不上任何选项):不高亮任何选项,原话留在「其他」里;同样算有结果。 */
    @Test fun typedAnswerHighlightsNothingAndIsKeptAsOther() {
        val shown = DecidedAnswer.ask(options, "先暂停，等我确认预算后再跑。", withNote)
        assertEquals(DecidedAnswer.Shown(other = "先暂停，等我确认预算后再跑。"), shown)
        assertTrue(shown.answered)
    }

    /** 超时、任务被停掉或换掉:没有回答,什么都不选。 */
    @Test fun unansweredShowsNothingPicked() {
        assertEquals(DecidedAnswer.Shown(), DecidedAnswer.ask(options, null, withNote))
        assertEquals(DecidedAnswer.Shown(), DecidedAnswer.ask(options, "  ", withNote))
        assertFalse(DecidedAnswer.Shown().answered)
    }

    /**
     * 只读卡只有两种样式(0.6.18):已决定(null)和作废(灰、提示行「已作废」/「已更新」)。
     * 运行结束仍没作答的(pending、旧记录 state 为空且没回答)并入作废,不再有「没有作答 · 已结束」。
     */
    @Test fun closedLabelMergesUnansweredIntoVoided() {
        val voided = ai.xianhuang.agent.R.string.decision_card_voided
        val superseded = ai.xianhuang.agent.R.string.decision_card_superseded
        fun q(state: String?, answer: String? = null) = Interaction("ask", "去哪家", options, answer = answer, state = state)
        assertEquals(voided, DecidedAnswer.closedLabel(q("voided")))
        assertEquals(superseded, DecidedAnswer.closedLabel(q("superseded")))
        assertEquals(voided, DecidedAnswer.closedLabel(q("pending")))
        assertEquals(voided, DecidedAnswer.closedLabel(q(null)))
        assertEquals(voided, DecidedAnswer.closedLabel(q(null, "  ")))
        assertEquals(null, DecidedAnswer.closedLabel(q("chosen", "取消 rb4")))
        assertEquals(null, DecidedAnswer.closedLabel(q(null, "取消 rb4")))
        // 作废后又补了回答的(不会发生)仍按作废,去向优先
        assertEquals(voided, DecidedAnswer.closedLabel(q("voided", "取消 rb4")))
        // 调用方按拆出来的回答判断(花钱确认的回答是写死的字)
        assertEquals(voided, DecidedAnswer.closedLabel(Interaction("confirm", "PAY", emptyList(), answer = "超时"), answered = false))
    }

    @Test fun confirmMapsToAllowOrRefuse() {
        assertEquals(DecidedAnswer.Shown(picked = 0), DecidedAnswer.confirm("同意这一次"))
        assertEquals(DecidedAnswer.Shown(picked = 1), DecidedAnswer.confirm("不同意"))
        // 没点(超时、被新的一次申报顶掉)、或等确认时在输入框发了新指令(执行层当作不同意并记下原话):都不高亮
        assertEquals(DecidedAnswer.Shown(), DecidedAnswer.confirm(null))
        assertEquals(DecidedAnswer.Shown(), DecidedAnswer.confirm("算了，换一家"))
        assertEquals("pay" to "茶百道\n¥36\n美团", DecidedAnswer.confirmParts("pay · 茶百道 · ¥36 · 美团"))
        assertEquals("pay" to null, DecidedAnswer.confirmParts("pay"))
    }

    /** 杀进程重开、云同步回灌:来回是按 JSON 存取的,读回来摆出来的和刚提交时一样。 */
    @Test fun survivesBeingStoredAndReadBack() {
        val list = listOf(
            Interaction("ask", "rb4 的费用要继续花吗？", options, answer = "取消 rb4", at = 10, answeredAt = 20),
            Interaction("confirm", "pay · 茶百道", listOf("同意这一次", "不同意"), answer = "同意这一次", at = 30, answeredAt = 40),
            Interaction("ask", "几号走？", options, at = 50),
        )
        val json = Json.encodeToString(ListSerializer(Interaction.serializer()), list)
        val back = Json.decodeFromString(ListSerializer(Interaction.serializer()), json)
        assertEquals(list, back)
        assertEquals(DecidedAnswer.Shown(picked = 2), DecidedAnswer.ask(back[0].options, back[0].answer, withNote))
        assertEquals(DecidedAnswer.Shown(picked = 0), DecidedAnswer.confirm(back[1].answer))
        assertEquals(DecidedAnswer.Shown(), DecidedAnswer.ask(back[2].options, back[2].answer, withNote))
    }
}

/** 先问用户卡决定后按同一种卡只读:认得出执行层写的两项(付款、发验证码)或三项。 */
class AskFirstDecidedTest {
    @org.junit.Test fun recognisesAskFirstOptions() {
        org.junit.Assert.assertTrue(AskFirstChoiceCopy.isAskFirst(listOf("允许这一次", "以后都允许晃儿替我点定位权限", "不允许"), "允许这一次", "不允许"))
        org.junit.Assert.assertTrue(AskFirstChoiceCopy.isAskFirst(listOf("允许这一次", "不允许"), "允许这一次", "不允许"))
        org.junit.Assert.assertFalse(AskFirstChoiceCopy.isAskFirst(listOf("同事张伟", "同学张伟"), "允许这一次", "不允许"))
    }

    // 清数据、停用 App 这类每次都问的卡只有两项,卡底下原来仍写「『以后都允许』可在应用权限关掉」,卡上和那一页都没有这一项
    @org.junit.Test fun onlyCardsWithAlwaysMentionWhereToTurnItOff() {
        org.junit.Assert.assertTrue(AskFirstChoiceCopy.offersAlways(listOf("允许这一次", "以后都允许晃儿拨蓝牙开关", "不允许")))
        org.junit.Assert.assertFalse(AskFirstChoiceCopy.offersAlways(listOf("允许这一次", "不允许")))
    }
}

/** 决策卡选项打码显示,提交时换回原选项(0.7.0.1 g2-B2)。 */
class DecisionAnswerResolveTest {
    private val note = { a: String, n: String -> "$a\n备注:$n" }
    @org.junit.Test fun pickedMaskedOptionMapsBackToRaw() {
        val raw = listOf("用 18512345028 登录", "换个号")
        val shown = raw.map(ai.xianhuang.agent.core.privacy.Pii::maskPhones)
        org.junit.Assert.assertEquals("用 185****5028 登录", shown[0])
        org.junit.Assert.assertEquals(raw[0], DecisionAnswer.resolvePicked(raw, shown, shown[0], note))
        org.junit.Assert.assertEquals("用 18512345028 登录\n备注:快点", DecisionAnswer.resolvePicked(raw, shown, "用 185****5028 登录\n备注:快点", note))
        org.junit.Assert.assertEquals("我自己写的", DecisionAnswer.resolvePicked(raw, shown, "我自己写的", note))
    }
}
