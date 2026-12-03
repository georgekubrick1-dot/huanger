package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Conversation
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.followup.FollowupLink
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 0.6.14:同一话题的跟进并进原来那一轮的「运行过程」,步数、用时、点数合起来算。 */
class RunGroupsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ex(goal: String, runId: String?, runKey: String?, parent: String? = null, stages: List<String> = emptyList(),
        status: ExchangeStatus = ExchangeStatus.Done("ok", null)) =
        Exchange(goal, emptyList(), status, live = false, runId = runId, runKey = runKey, parentRunKey = parent, stageRuns = stages)

    private val order = ex("帮我点个外卖", "r-order", "k-order", stages = listOf("r-check"))
    private val chat = ex("今天天气", "r-chat", "k-chat")
    private val followup = ex("查看「黄焖鸡米饭」的外卖进度", "r-follow", "k-follow", parent = "k-order")
    private val list = listOf(order, chat, followup)

    @Test fun followupJoinsTheTurnThatStartedIt() {
        assertEquals(0, RunGroups.rootIndex(list, 2))
        assertEquals(1, RunGroups.rootIndex(list, 1))
        assertEquals(listOf(0, 2), RunGroups.members(list, 0))
        assertEquals(listOf("r-order", "r-check", "r-follow"), RunGroups.recordIds(list, 0))
        val g = WorkPanel.group(list, 2)!!
        assertEquals(0, g.root)
        assertEquals("r-order", g.openRunId)
        assertEquals(followup.status, g.shown.status)
        // 别的话题照旧自成一组
        assertEquals(listOf(1), WorkPanel.group(list, 1)!!.members)
    }

    @Test fun aRunningFollowupIsShownLiveInsideTheGroup() {
        val live = followup.copy(status = ExchangeStatus.Working, runId = null)
        val g = WorkPanel.group(listOf(order, live), 1)!!
        assertEquals(ExchangeStatus.Working, g.shown.status)
        assertEquals(WorkPanel.Mode.Live, WorkPanel.mode(g.shown))
        assertEquals("r-order", g.shown.runId)
    }

    @Test fun oldRecordsWithoutLinksStaySeparate() {
        val old = listOf(ex("a", "r1", null), ex("b", "r2", null))
        assertEquals(listOf(0), WorkPanel.group(old, 0)!!.members)
        assertEquals(listOf(1), WorkPanel.group(old, 1)!!.members)
        assertEquals(old[1], WorkPanel.group(old, 1)!!.shown)
        // 并的那一轮找不到(删了)时也自成一组,不崩
        val orphan = listOf(ex("跟进", "r3", "k3", parent = "gone"))
        assertEquals(listOf(0), WorkPanel.group(orphan, 0)!!.members)
    }

    @Test fun metricsAndPointsAddUp() {
        val found = mapOf(
            "r-order" to RunMetrics("r-order", "帮我点个外卖", totalMs = 24_600, ended = true, modelCalls = 5, inputTokens = 100, outputTokens = 10, shownSteps = 5),
            "r-check" to RunMetrics("r-check", "查单", totalMs = 10_500, ended = true, modelCalls = 2, inputTokens = 40, outputTokens = 4, shownSteps = 2),
        )
        val m = WorkPanel.metrics(listOf("r-order", "r-check", "r-follow"), found)!!
        assertEquals(35_100L, m.totalMs)
        assertEquals(7, m.displaySteps)
        assertEquals(7, m.modelCalls)
        assertEquals(154L, m.tokens)
        assertEquals("帮我点个外卖", m.goal)
        assertNull(WorkPanel.metrics(listOf("x"), found))
        assertEquals(20.2, WorkPanel.sum(listOf(14.0, null, 6.2))!!, 1e-9)
        assertNull(WorkPanel.sum(listOf(null)))
    }

    @Test fun longPressOnAFollowupOpensTheWholeProcess() {
        assertEquals("r-order", processRunOf(list, "r2"))
        assertEquals("r-chat", processRunOf(list, "r1"))
    }

    @Test fun storedTurnsResolveTheGroupForTheProcessPageAndReports() {
        val turns = listOf(
            Turn("帮我点个外卖", "下好了", "succeeded", runId = "r-order", runKey = "k-order", stageRuns = listOf("r-check")),
            Turn("look", "快到了", "succeeded", runId = "r-follow", runKey = "k-follow", parentRunKey = "k-order", systemNote = "查看进度"),
        )
        assertEquals(listOf("r-order", "r-check", "r-follow"), RunGroups.recordIdsOf(turns, "r-follow"))
        assertEquals(listOf("r-order", "r-check", "r-follow"), RunGroups.recordIdsOf(turns, "r-check"))
        assertEquals(listOf("unknown"), RunGroups.recordIdsOf(turns, "unknown"))
        assertEquals(2, RunGroups.memberTurns(turns, RunGroups.rootTurn(turns, "r-follow")!!).size)
    }

    @Test fun returningToAnEarlierTopicGroupsByRecordedOwner() {
        val turns = listOf(
            Turn("订明晚海底捞", "", "succeeded", runId = "r0", runKey = "k0"),
            Turn("明天天气", "", "succeeded", runId = "r1", runKey = "k1"),
            Turn("刚才那家几点关门", "", "succeeded", runId = "r2", runKey = "k2"),
            Turn("改成8点", "", "succeeded", runId = "r3", runKey = "k3"),
        )
        val starts = listOf(0, 1)
        // 只按区间:第 2、3 轮都算天气那个话题,和第 1 轮并成一组
        assertEquals(listOf("r1", "r2", "r3"), RunGroups.recordIdsOf(turns, "r3", starts))
        // 记了回到海底捞:天气单独一组,回来的两轮一组(吊顶不跨着中间的话题往回并),标题取海底捞
        val owners = listOf(0, 1, 0, 0)
        assertEquals(listOf("r1"), RunGroups.recordIdsOf(turns, "r1", starts, owners))
        assertEquals(listOf("r2", "r3"), RunGroups.recordIdsOf(turns, "r3", starts, owners))
        val topics = listOf(ai.xianhuang.agent.chat.Topic(0, "订海底捞", 0), ai.xianhuang.agent.chat.Topic(1, "查天气", 1))
        assertEquals("订海底捞", WorkPanel.topicTitle(topics, 3, owners))
        assertEquals("查天气", WorkPanel.topicTitle(topics, 3))
    }

    @Test fun followupLinkFindsTheOriginTurn() {
        val turns = listOf(
            Turn("帮我点个外卖", "", "succeeded", runKey = "k-order"),
            Turn("look", "", "succeeded", runKey = "k-f1", parentRunKey = "k-order", systemNote = "n"),
            Turn("今天天气", "", "succeeded", runKey = "k-chat"),
        )
        fun plan(id: String, origin: String?, interval: Long? = null) = TriggerDefinition(id, "t", "goal", 1L, interval, originRun = origin)
        assertEquals("k-order", FollowupLink.parent(plan("x", "k-order"), turns))
        // 跟进的跟进归最早那一轮
        assertEquals("k-order", FollowupLink.parent(plan("x", "k-f1"), turns))
        assertNull(FollowupLink.parent(plan("x", "deleted"), turns))
        // 0.6.13 建的外卖跟进没记来处:归最近一轮用户自己发起的
        assertEquals("k-chat", FollowupLink.parent(plan("delivery:me.ele:1#check", null), turns))
        // 别的旧计划、重复的定时任务不并
        assertNull(FollowupLink.parent(plan("daily", null, interval = 60_000), turns))
        assertNull(FollowupLink.parent(null, turns))
        assertEquals(listOf("a", "b"), FollowupLink.withStage(listOf("a", "b"), "a"))
    }

    @Test fun storeLinksStagesAndKeepsThemWhenTheTurnFinishes() {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.startTurn(id, Turn("帮我点个外卖", "", Conversation.RUNNING, runKey = "k-order", at = 1))
        assertEquals(true, store.addStage(id, "k-order", "r-check"))
        assertEquals(true, store.addStage(id, "k-order", "r-check"))
        assertEquals(false, store.addStage(id, "nope", "r-x"))
        store.finishTurn(id, "k-order", Turn("帮我点个外卖", "下好了", "succeeded", runId = "r-order", at = 1))
        store.append(id, Turn("look", "快到了", "succeeded", runId = "r-follow", runKey = "k-follow", parentRunKey = "k-order"))
        val turns = store.turns(id)
        assertEquals(listOf("r-check"), turns[0].stageRuns)
        assertEquals("k-order", turns[1].parentRunKey)
        val shown = turns.map(ChatViewModel::fromTurn)
        assertEquals(listOf(0, 1), RunGroups.members(shown, 0))
    }
}
