package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.lushu.CardRun
import ai.xianhuang.agent.core.lushu.LushuCard
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.4 87baab8d:点了路书卡片「用这个」,三分类把卡片原话判成讨论,模型要动手时被 intent.discuss_block 拦下、
 * 不带工具重问,结果只回了一段文字反问就收尾,没出决策卡也没往下做。按卡片执行时不按讨论拦;
 * 卡片要问的值带上默认值,问的时候走 ask_user(决策卡)。
 */
class CardRunIntentTest {
    /** 和现场同形:两段都是读(美团、小红书),要问的「轻食主菜」带默认值、没有选项。 */
    private val card = LushuCard.parse("""
        {"cardVersion":1,"shareId":"rs_test","origin":"official","outcome":"achieved","createdAt":1,
         "title":"美团选高分轻食配小红书控卡指南",
         "utterance":"减脂期午饭想点〈轻食主菜〉，先在美团外卖挑附近高分店看起送和配送费，再去小红书查同款热量搭配与酱汁避坑",
         "trigger":{"kind":"now"},
         "steps":[
          {"n":1,"app":{"package":"com.sankuai.meituan","name":"美团"},"kind":"read","goal":"查美团外卖附近高分〈轻食主菜〉店铺的评分、起送价和配送费","inputs":["ask:lightMeal"],"outputs":[],"money":"none"},
          {"n":2,"app":{"package":"com.xingin.xhs","name":"小红书"},"kind":"read","goal":"查小红书〈轻食主菜〉控卡搭配笔记与高热量酱汁避坑要点","inputs":["ask:lightMeal"],"outputs":[],"money":"none"}
         ],
         "asks":[{"key":"lightMeal","label":"轻食主菜","type":"text","source":"ask","when":"always","default":"鸡胸肉沙拉","options":[]}],
         "money":"none"}
    """.trimIndent())!!

    private fun call(name: String) = ModelReply(listOf(Part.ToolCall("c-$name", name, "{}")), StopReason.ToolUse, null)

    @Test fun cardRunIsNotBlockedAsDiscussion() = runTest {
        val main = FakeModel(call("phone_list_apps"), *Array(8) { answerReply("看完了") })
        val gate = FakeModel(*Array(4) { answerReply("DISCUSS") })
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", intentJudge = gate,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val end = loop.run(RunSpec(RunId("r"), CardRun.goal(card), "t", card = card), RunInbox())
        assertTrue("$end ${events.filterIsInstance<RunEvent.State>().map { it.name + "=" + it.detail.take(60) }}", end is TaskState.Succeeded)
        val states = events.filterIsInstance<RunEvent.State>()
        assertTrue(states.any { it.name == "intent_gate" && it.detail == "Discuss" })
        assertTrue(states.any { it.name == "intent_card" && it.detail == "Discuss->Read" })
        // 模型要的工具照常执行,没有不带工具重问
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().any { it.tool == "phone_list_apps" })
        assertTrue(main.offeredTools.all { it.isNotEmpty() })
        assertTrue(states.none { it.name == "rule_stats" && "intent.discuss_block" in it.detail })
    }

    @Test fun cardIntentFollowsStepKinds() {
        assertEquals(IntentGate.Intent.Read, CardRun.intent(card))
        val write = card.copy(steps = card.steps.mapIndexed { i, s -> if (i == 1) s.copy(kind = "write") else s })
        assertEquals(IntentGate.Intent.Act, CardRun.intent(write))
        val money = card.copy(steps = card.steps.mapIndexed { i, s -> if (i == 0) s.copy(money = "order") else s })
        assertEquals(IntentGate.Intent.Act, CardRun.intent(money))
    }

    @Test fun contextOffersTheDefaultAndPointsToTheDecisionCard() {
        val t = CardRun.context(card)
        assertTrue(t, "- 轻食主菜 [lightMeal, text] (suggested: 鸡胸肉沙拉)" in t)
        assertTrue(t, "〈…〉 marks one of these values" in t)
        assertTrue(t, "ask_user shows the user a decision card" in t)
    }
}
