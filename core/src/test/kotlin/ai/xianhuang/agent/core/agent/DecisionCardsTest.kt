package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 决策卡四条去向的纯函数规则(0.6.17)。 */
class DecisionCardsTest {
    private val nav = DecisionCard("card-1", "起点就用当前定位，还是从别的地址出发？",
        listOf("就用当前定位", "从天源公馆1号楼出发", "从美丽豪酒店出发"), at = 0)
    private val food = DecisionCard("card-2", "你说的「那个饭店」是哪个？",
        listOf("缘汇餐厅（体育馆楼下）", "胡须有你花园·江景餐厅", "两个都算"), at = 0)

    // 第 1 条:和所有选项都不一致的新需求 / 补条件 → 作废
    @Test fun aNewRequestThatMatchesNoOptionVoidsTheCard() {
        val d = DecisionRules.suggest(nav, "我主要要看一下，就是大莲花到你说那个停车场的距离，还有还有那个饭店的距离。")
        assertEquals(CardAction.Void, d.action)
        assertEquals(CardAction.Void, DecisionRules.suggest(nav, "我看那三个位置的距离").action)
        assertEquals(CardAction.Void, DecisionRules.suggest(nav, "换成从公司出发，避开高速").action)
    }

    // 第 2 条:选了选项 → 生效
    @Test fun pickingAnOptionInWordsChoosesIt() {
        assertEquals(CardDisposition("card-1", CardAction.Choose, "就用当前定位"), DecisionRules.suggest(nav, "就用当前定位"))
        assertEquals("从美丽豪酒店出发", DecisionRules.suggest(nav, "第三个").choice)
        assertEquals("胡须有你花园·江景餐厅", DecisionRules.suggest(food, "胡须有你花园·江景餐厅吧").choice)
        assertEquals(CardAction.Choose, DecisionRules.suggest(food, "选第2个").action)
    }

    // 第 3 条:对选项有疑问 → 更新(作废原卡、新建一张)
    @Test fun askingAboutTheOptionsUpdatesTheCard() {
        assertEquals(CardAction.Update, DecisionRules.suggest(food, "这两家有什么区别？").action)
        assertEquals(CardAction.Update, DecisionRules.suggest(nav, "天源公馆是指哪里，没看懂").action)
    }

    // 第 4 条:聊别的、忘了 → 保持悬置
    @Test fun smallTalkKeepsTheCardPending() {
        assertEquals(CardAction.Keep, DecisionRules.suggest(nav, "今天好冷啊").action)
        assertEquals(CardAction.Keep, DecisionRules.suggest(nav, "嗯").action)
    }

    @Test fun remindersComeEveryTwoTurns() {
        val l = DecisionLedger()
        l.open("c", nav.question, nav.options, 0)
        assertFalse("not before the user spoke", DecisionRules.shouldRemind(l.pending!!))
        val turns = (1..5).map { l.userSpoke(); DecisionRules.shouldRemind(l.pending!!).also { r -> if (r) l.reminded("c") } }
        assertEquals(listOf(true, false, true, false, true), turns)
    }

    @Test fun statesAreFinalAndANewCardSupersedesThePendingOne() {
        val l = DecisionLedger()
        val seen = mutableListOf<String>()
        l.onChange { seen += "${it.id}:${it.state.wire}" }
        l.open("a", nav.question, nav.options, 0)
        l.open("b", food.question, food.options, 1)
        assertEquals(CardState.Superseded, l.all.first { it.id == "a" }.state)
        l.chosen("b", "两个都算")
        assertEquals(CardState.Chosen, l.all.first { it.id == "b" }.state)
        // 关上的卡不再变
        l.apply(CardDisposition("b", CardAction.Void))
        assertEquals(CardState.Chosen, l.all.first { it.id == "b" }.state)
        assertNull(l.pending)
        assertEquals(listOf("a:pending", "a:superseded", "b:pending", "b:chosen"), seen)
    }

    @Test fun markerIsParsedAndRemovedFromTheVisibleText() {
        val p = DecisionCardBlock.extract("""<decision_card id="card-1" action="void"/>好的，我先查三个地点的距离。""")
        assertEquals(listOf(CardDisposition("card-1", CardAction.Void)), p.dispositions)
        assertEquals("好的，我先查三个地点的距离。", p.text)
        val c = DecisionCardBlock.extract("""<decision_card id="card-2" action="choose" choice="两个都算"></decision_card>""")
        assertEquals("两个都算", c.dispositions.single().choice)
        assertTrue(DecisionCardBlock.extract("没有标记").dispositions.isEmpty())
        assertTrue("unknown action ignored", DecisionCardBlock.extract("""<decision_card id="x" action="maybe"/>""").dispositions.isEmpty())
    }

    @Test fun renderCarriesQuestionOptionsTimeAndHint() {
        val r = DecisionCardBlock.render(nav.copy(turnsPending = 1), "我看那三个位置的距离", { "16:48" }, remind = false)
        listOf("id: card-1", "asked_at: 16:48", "1. 就用当前定位", "3. 从美丽豪酒店出发", "rule_hint: void", "remind_this_turn: no").forEach {
            assertTrue(it, r.contains(it))
        }
    }
}
