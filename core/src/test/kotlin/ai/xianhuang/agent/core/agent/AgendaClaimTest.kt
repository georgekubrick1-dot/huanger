package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 0.7.2.1 正式服冒烟 58:用户已在日程页删了「交电费」,放弃决策卡后晃儿仍答「还在日程里」。 */
class AgendaClaimTest {
    private val smoke = "明白，这件事就停在这里。我之前在时钟 App 里填过时间和名称，但没点保存，所以没有为明天（11月23日）9点建任何闹钟。\n" +
        "现有的安排没有变动：明天上午 9:00「交电费」的日程提醒还在日程里，到点会提醒你一次。如果你也不想要这条提醒，跟我说一声，我就把它删掉。"

    @Test fun namedItemThatIsGoneIsMisstated() {
        assertNotNull(AgendaClaim.misstated(smoke, emptyList(), 0, threadHad = false))
        assertNotNull(AgendaClaim.misstated(smoke, listOf("周五 取快递"), 0, threadHad = false))
    }

    @Test fun namedItemThatStillExistsIsFine() {
        assertNull(AgendaClaim.misstated(smoke, listOf("交电费"), 1, threadHad = true))
        assertNull(AgendaClaim.misstated(smoke, listOf("明天交电费"), 1, threadHad = true))
    }

    @Test fun unnamedClaimOnlyWrongWhenThreadHadItemsAndNoneLeft() {
        val a = "你的日程没有变动，到点会提醒你。"
        assertNotNull(AgendaClaim.misstated(a, emptyList(), 0, threadHad = true))
        assertNull(AgendaClaim.misstated(a, listOf("交电费"), 1, threadHad = true))
        assertNull(AgendaClaim.misstated(a, emptyList(), 0, threadHad = false))
    }

    @Test fun quotedPageNameIsNotAnItem() {
        val a = "刚才确认删除时，你选择了不允许，所以「开会」那条日程（明天 11月28日 15:00，含 14:45 提醒）**没有删掉**，还留在「日程」里。"
        assertNull(AgendaClaim.misstated(a, listOf("开会", "喝水"), 1, threadHad = true))
        assertNotNull(AgendaClaim.misstated(a, listOf("喝水"), 0, threadHad = true))
    }

    @Test fun answersThatDoNotClaimAnythingPass() {
        assertNull(AgendaClaim.misstated("已经帮你建好，明天 9:00 提醒你交电费。", emptyList(), 0, threadHad = true))
        assertNull(AgendaClaim.misstated("「交电费」已经从日程里删掉了。", emptyList(), 0, threadHad = true))
    }
}

/** 整条主循环:回答说「交电费」还在,可日程页里已经没有了 → 退回一次,第二版照实交出。 */
class AgendaClaimLoopTest {
    @Test fun answerClaimingADeletedItemIsSentBackOnce() = kotlinx.coroutines.runBlocking {
        val store = ai.xianhuang.agent.core.agenda.MemoryAgendaStore()
        val tools = ai.xianhuang.agent.core.assembly.toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen(), conversationId = "c", agendaStore = store)
        val wrong = "好的，不设闹钟了。明天上午 9:00「交电费」的日程提醒还在日程里。"
        val right = "好的，不设闹钟了。「交电费」已经不在日程里了。"
        val main = FakeModel(ai.xianhuang.agent.core.testing.answerReply(wrong), ai.xianhuang.agent.core.testing.answerReply(right))
        val evs = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        val sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { evs += e } }
        val end = AgentLoop(main, tools, "B", sink = sink).run("不用继续了，放弃这件事，也不要设闹钟")
        org.junit.Assert.assertTrue("$end", end is TaskState.Succeeded)
        org.junit.Assert.assertEquals(2, main.requests.size)
        org.junit.Assert.assertTrue(evs.any { it is ai.xianhuang.agent.core.record.RunEvent.State && it.name == "agenda_claim_nudged" })
        org.junit.Assert.assertTrue((end as TaskState.Succeeded).toString().contains("已经不在日程里"))
    }
}
