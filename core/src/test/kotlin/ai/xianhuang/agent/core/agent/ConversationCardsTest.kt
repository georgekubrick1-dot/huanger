package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.17:prior_turns 里要有上一轮出过的卡(问题、选项、答案或「未回答」)。
 * 数据按 小明 2026-11-14 大莲花那一轮的 conversation.json 结构(脱敏、问题文字缩短)。
 */
class ConversationCardsTest {
    private fun text(turns: List<Turn>, maxTokens: Int = 2_500) =
        (Conversation.context(turns, maxTokens = maxTokens)!!.parts.single() as Part.Text).text

    private val navQ = "高德已定位到「我的位置」，到旭辉大厦停车场的驾车方案：方案1 36分钟／8.2公里。起点就用当前定位，还是从别的地址出发？"
    private val navO = listOf("就用当前定位", "从天源公馆1号楼出发", "从美丽豪酒店出发")
    private val foodQ = "大莲花到旭辉大厦停车场这段已经查好：步行约15分钟／1.1公里。你说的「那个饭店」是哪个？"
    private val foodO = listOf("缘汇餐厅（体育馆楼下）", "胡须有你花园·江景餐厅", "两个都算")
    private val dist = "我主要要看一下，就是大莲花到你说那个停车场的距离，还有还有那个饭店的距离。"

    private val lotus = Turn(
        "用高德地图导航看一下。", "等你回答或接手超过时限没有回应,任务已结束", "failed",
        steers = listOf(dist, dist, "我看那三个位置的距离"),
        interactions = listOf(
            Interaction("ask", navQ, navO, at = 1),
            Interaction("steer", answer = dist, at = 2),
            Interaction("steer", answer = dist, at = 3),
            Interaction("steer", answer = "我看那三个位置的距离", at = 4),
            Interaction("ask", navQ, navO, at = 5),
            Interaction("ask", foodQ, foodO, at = 6),
        ),
    )

    @Test fun unansweredCardsOfTheLastTurnReachTheNextTurn() {
        val t = text(listOf(Turn("晚上7点钟在大莲花去听演唱会…", "停旭辉大厦停车场…", "succeeded"), lotus))
        assertTrue(t, "cards Huanger showed in this turn" in t)
        navO.plus(foodO).forEach { assertTrue(it, it in t) }
        assertEquals("both cards unanswered", 2, Regex("NOT answered").findAll(t).count())
        // 同一张导航卡弹了两次,只留一次
        assertEquals(1, Regex("从美丽豪酒店出发").findAll(t).count())
        // 插话不重复成卡
        assertFalse("steer 「" in t)
    }

    @Test fun answeredAndClosedCardsSayWhatHappened() {
        val t = text(listOf(Turn("导航去停车场", "已开始导航", "succeeded", interactions = listOf(
            Interaction("ask", navQ, navO, answer = "就用当前定位", at = 1, cardId = "card-1", state = "chosen"),
            Interaction("ask", foodQ, foodO, at = 2, cardId = "card-2", state = "voided"),
            Interaction("confirm", "确认支付 32 元？", listOf("同意", "不要"), answer = "同意", at = 3),
            Interaction("takeover", "请你登录", at = 4),
        ))))
        assertTrue(t, "user answered 「就用当前定位」" in t)
        assertTrue(t, "card voided" in t)
        assertTrue(t, "confirm 「确认支付 32 元？」" in t && "user answered 「同意」" in t)
        assertFalse("takeover is not a card", "请你登录" in t)
    }

    @Test fun cardsRespectTheTokenBudget() {
        val many = (1..5).map { i ->
            lotus.copy(userText = "问题$i", interactions = (1..6).map { Interaction("ask", "长问题$i-$it" + "很长".repeat(200), List(8) { o -> "选项$o" + "长".repeat(50) }, at = it.toLong()) })
        }
        val t = text(many)
        assertTrue(TokenEstimate.of(t) <= 2_500)
        assertTrue("latest turn kept", "问题5" in t)
        assertTrue("earlier cards counted", "(+3 earlier)" in t)
        assertTrue(TokenEstimate.of(text(many, maxTokens = 300)) <= 300)
    }
}
