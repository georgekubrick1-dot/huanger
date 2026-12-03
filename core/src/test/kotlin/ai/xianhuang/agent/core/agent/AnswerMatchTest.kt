package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 多选一的追问:「是/好/嗯」对不上任何选项,不当成选了哪一个(0.6.13 OPPO 回归 P6)。 */
class AnswerMatchTest {
    private val q = "信息应用在主屏,要你自己发还是等我?"
    private val opts = listOf("我自己发", "等我")

    @Test fun bareAcknowledgementsDoNotPickAChoice() {
        for (a in listOf("是", "是的", "是。", "嗯", "嗯嗯", "好", "好的呀", "对", "行", "可以", "OK", "ok!", "随便", "听你的", "不", "不要")) {
            assertTrue(a, AnswerMatch.vague(q, opts, a))
        }
    }

    @Test fun answersThatNameAChoiceAreNotVague() {
        for (a in listOf("我自己发", "自己发", "等我", "等我吧", "我自己发吧。")) assertFalse(a, AnswerMatch.vague(q, opts, a))
        assertEquals("等我", AnswerMatch.matchedOption("等我吧", opts))
        assertEquals("我自己发", AnswerMatch.matchedOption("自己发", opts))
    }

    @Test fun freeAnswersGoToTheModelUnchanged() {
        // 不是光秃秃的应答:原话交给模型理解,不在这里猜
        assertFalse(AnswerMatch.vague(q, opts, "就第一个吧"))
        assertFalse(AnswerMatch.vague(q, opts, "都不要,改发给李四"))
    }

    @Test fun choiceAskedOnlyInTheQuestionTextCountsToo() {
        // 没给选项按钮,问话是「A 还是 B」
        assertTrue(AnswerMatch.vague("你自己发还是等我?", null, "是"))
        assertTrue(AnswerMatch.vague("Send it yourself or wait for me?", null, "yes"))
    }

    @Test fun yesNoQuestionsStillTakeYes() {
        // 选项本身就是「是/否」,或根本不是多选一的问题:照常收下
        assertFalse(AnswerMatch.vague("要继续吗?", listOf("是", "否"), "是"))
        assertFalse(AnswerMatch.vague("要继续吗?", listOf("是", "否"), "是的"))
        assertFalse(AnswerMatch.vague("要继续吗?", null, "嗯"))
        assertFalse(AnswerMatch.vague("闹钟具体设在几点几分?", null, "好"))
    }

    @Test fun ambiguousMatchesAreNotAMatch() {
        assertNull(AnswerMatch.matchedOption("发", listOf("我来发", "你来发")))
        assertTrue(AnswerMatch.vague("谁来发?", listOf("确认发送", "取消"), "好"))
    }
}
