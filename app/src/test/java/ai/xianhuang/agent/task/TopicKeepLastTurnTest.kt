package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.TopicScope
import ai.xianhuang.agent.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Test

/** U-14:判成新话题时上一轮照样交给模型,话题判错时「那就第二个吧」还有上文可接。 */
class TopicKeepLastTurnTest {
    private val earlier = Turn("杭州天气怎么样", "晴", "succeeded", runId = "r0")
    private val last = Turn("附近有哪几家咖啡店", "1. 瑞幸 2. 星巴克", "succeeded", runId = "r1")

    // 原句:「那就第二个吧」被判成新话题,原来一轮上文都不交
    @Test fun newTopicStillCarriesTheLastTurn() {
        val all = listOf(earlier, last)
        val scoped = TopicScope.priorFor(all, listOf(0, 0), listOf(TopicScope.Topic(0, "咖啡店")), TopicScope.Verdict.New("点咖啡"))
        val out = TaskService.keepLastTurn(all, scoped, TopicScope.Verdict.New("点咖啡"))
        assertEquals(last, out.last())
        // 更早的轮次仍不交(只多带紧挨着的一轮)
        assertEquals(false, earlier in out)
    }

    // 反例:同一话题、回到旧话题时不动
    @Test fun sameOrBackIsUnchanged() {
        val all = listOf(earlier, last)
        assertEquals(all, TaskService.keepLastTurn(all, all, TopicScope.Verdict.Same))
        assertEquals(listOf(earlier), TaskService.keepLastTurn(all, listOf(earlier), TopicScope.Verdict.Back(0)))
    }
}
