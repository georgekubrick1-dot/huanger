package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.agent.TopicScope.Topic
import ai.xianhuang.agent.core.agent.TopicScope.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicScopeTest {
    private fun t(s: String) = Turn(s, "答:$s", "succeeded")

    // 0、1 订餐厅;2、3 查天气;下一句回到订餐厅
    private val turns = listOf(t("帮我订明晚两人的川菜馆"), t("要靠窗的"), t("明天武汉天气"), t("要带伞吗"))
    private val topics = listOf(Topic(0, "订川菜馆"), Topic(2, "武汉天气"))
    private val owners = TopicScope.owners(turns.size, topics, emptyMap())

    @Test fun ownersFollowRangesWhenNothingRecorded() {
        assertEquals(listOf(0, 0, 2, 2), owners)
        // 记下的覆盖区间推断:第 4 轮回到了话题 0
        assertEquals(listOf(0, 0, 2, 2, 0), TopicScope.owners(5, topics, mapOf(4 to 0)))
    }

    @Test fun sameKeepsEverythingAsBefore() {
        val s = TopicScope.select(turns, owners, topics, Verdict.Same)
        assertEquals(turns, s.turns)
        assertNull(s.note)
        assertEquals(turns, TopicScope.priorFor(turns, owners, topics, Verdict.Same))
    }

    @Test fun backOnlyHandsOverThatTopicAndNamesWhatWasSkipped() {
        val s = TopicScope.select(turns, owners, topics, Verdict.Back(0))
        assertEquals(turns.take(2), s.turns)
        assertTrue(s.note!!.contains("武汉天气"))
        val prior = TopicScope.priorFor(turns, owners, topics, Verdict.Back(0))
        assertEquals(3, prior.size)
        assertTrue(TopicScope.isNote(prior[0]))
        assertTrue(TopicScope.notUserTurn(prior[0]))
        assertEquals(turns.take(2), prior.drop(1))
    }

    @Test fun backAfterComingBackKeepsBothSegmentsOfTheTopic() {
        // 0、1 餐厅;2 天气;3 又回餐厅;4 天气;下一句回到餐厅
        val ts = turns.take(3) + t("那家几点关门") + t("后天呢")
        val own = TopicScope.owners(ts.size, topics, mapOf(3 to 0, 4 to 2))
        val s = TopicScope.select(ts, own, topics, Verdict.Back(0))
        assertEquals(listOf(ts[0], ts[1], ts[3]), s.turns)
        assertTrue(s.note!!.contains("武汉天气"))
    }

    @Test fun newHandsOverNothingButTheTitles() {
        val s = TopicScope.select(turns, owners, topics, Verdict.New("做红烧肉"))
        assertTrue(s.turns.isEmpty())
        assertTrue(s.note!!.contains("订川菜馆") && s.note!!.contains("武汉天气"))
        assertFalse(s.note!!.contains("靠窗"))
        // 上一话题最后一轮的结局留一句
        assertTrue(s.note!!.contains(TopicScope.LAST_NOTE + turns.last().outcome.trim().take(TopicScope.LAST_OUTCOME_CHARS)))
    }

    @Test fun backToUnknownTopicFallsBackToSame() {
        val s = TopicScope.select(turns, owners, topics, Verdict.Back(7))
        assertEquals(turns, s.turns)
        assertNull(s.note)
    }

    @Test fun noteTurnIsRenderedAsHuangerNoteNotUserWords() {
        val prior = TopicScope.priorFor(turns, owners, topics, Verdict.Back(0))
        val text = (Conversation.context(prior)!!.parts.first() as ai.xianhuang.agent.core.model.Part.Text).text
        assertTrue(text.contains("Note from Huanger, not a user message"))
        assertFalse(text.contains("明天武汉天气"))
        assertTrue(text.contains("要靠窗的"))
    }
}
