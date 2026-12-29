package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Test
import androidx.compose.ui.graphics.luminance

class ChatTimelineTest {
    @get:Rule val texts = ChineseTexts()
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test fun mergesNarrationsSteersAndQuestionsByTime() {
        val ex = Exchange(
            "订机票", emptyList(), ExchangeStatus.Working, live = true,
            narrations = listOf("先看看携程", "找到三班"), narrationTimes = listOf(100, 400),
            steers = listOf(SteerNote("s1", "要靠窗", SteerState.Joined, at = 300)),
            interactions = listOf(Interaction("ask", "几号走?", answer = "周五", at = 200), Interaction("steer", answer = "要靠窗", at = 300)),
        )
        val order = ChatTimeline.entries(ex).map {
            when (it) {
                is TimelineEntry.Narration -> it.text
                is TimelineEntry.Steer -> it.note.text
                is TimelineEntry.Ask -> it.q.question
                is TimelineEntry.Reply -> it.text
            }
        }
        assertEquals(listOf("先看看携程", "几号走?", "要靠窗", "找到三班"), order)
    }

    @Test fun oldRecordsWithoutTimesKeepTheirOrder() {
        val ex = Exchange("x", emptyList(), ExchangeStatus.Working, live = false, narrations = listOf("a", "b"),
            steers = listOf(SteerNote("s", "c", SteerState.Joined, at = 0)))
        assertEquals(3, ChatTimeline.entries(ex).size)
        assertEquals("a", (ChatTimeline.entries(ex).first() as TimelineEntry.Narration).text)
    }

    @Test fun wechatStyleLabels() {
        val now = ms(2026, 11, 5, 14, 0)
        assertEquals("13:05", ChatTime.label(ms(2026, 11, 5, 13, 5), now, zone))
        assertEquals("昨天 22:10", ChatTime.label(ms(2026, 11, 4, 22, 10), now, zone))
        assertEquals("星期一 09:00", ChatTime.label(ms(2026, 11, 2, 9, 0), now, zone))
        assertEquals("10月1日 08:30", ChatTime.label(ms(2026, 10, 1, 8, 30), now, zone))
        assertEquals("2025年12月31日 23:59", ChatTime.label(ms(2025, 12, 31, 23, 59), now, zone))
    }

    @Test fun labelOnlyAfterFiveMinuteGap() {
        assertTrue(ChatTime.needsLabel(0, 1000))
        assertFalse(ChatTime.needsLabel(1000, 1000 + 4 * 60_000))
        assertTrue(ChatTime.needsLabel(1000, 1000 + 5 * 60_000))
        assertFalse(ChatTime.needsLabel(1000, 0))
    }

    /** 顶部区只收插话去向和途中说明;问答是正文里的卡片,不在顶部重复。 */
    @Test fun workFeedHasSteersButNotQuestions() {
        val ex = Exchange("x", emptyList(), ExchangeStatus.Working, live = true,
            steers = listOf(SteerNote("s", "顺便买咖啡", SteerState.Joined, at = 2)),
            interactions = listOf(Interaction("confirm", "付款 ¥30", at = 1)))
        val feed = WorkPanel.feed(ex)
        assertEquals(1, feed.size)
        assertTrue((feed.single() as WorkPanel.Feed.Steer).note.label.startsWith("你说"))
    }

    @Test fun typedReplyWhileWaitingFormsOneQaPair() {
        val ex = Exchange("x", emptyList(), ExchangeStatus.Working, live = true,
            steers = listOf(SteerNote("s", "要靠窗的", SteerState.Joined, at = 5, asAnswer = true)),
            interactions = listOf(Interaction("ask", "选哪个座位?", answer = "要靠窗的", at = 1)))
        val entries = ChatTimeline.entries(ex)
        assertEquals("自己打的回答不再单独显示成插话", 1, entries.size)
        assertTrue("当回答用的话不在顶部当插话", WorkPanel.feed(ex).isEmpty())
    }

    /** 插话问了问题:晃儿的完整回答作为正文条目排在插话下面、追问上面,全文不截。 */
    @Test fun replyToAnInterjectionShowsInTheBodyInFull() {
        val answer = "转转没有 C 级这个叫法,成色筛选只有 99新、95新、9成新。\n\n你问的低档更接近 **9 成新**:外壳有明显划痕。"
        val ex = Exchange("转转买二手机", emptyList(), ExchangeStatus.Working, live = true,
            narrations = listOf("我到转转上看一眼官方成色说明"), narrationTimes = listOf(20),
            steers = listOf(SteerNote("s", "转转C级是会有什么样的瑕疵?", SteerState.Joined, at = 10)),
            interactions = listOf(Interaction("steer", answer = "转转C级是会有什么样的瑕疵?", at = 10),
                Interaction("ask", "先定买哪档成色?", listOf("95新", "9成新"), at = 31)),
            replies = listOf(ai.xianhuang.agent.task.BodyReply(answer, 30)))
        val entries = ChatTimeline.entries(ex)
        assertEquals(listOf("Steer", "Narration", "Reply", "Ask"), entries.map { it::class.simpleName })
        assertEquals(answer, (entries[2] as TimelineEntry.Reply).text)
        assertTrue("顶部区里不重复回答", WorkPanel.feed(ex).none { it is WorkPanel.Feed.Said && answer in it.text })
    }

    /** XH2-002:正在等回答的那一问只留底部能点的卡,正文里不画;回答后再画问答对。 */
    @Test fun pendingAskIsOnlyTheBottomCard() {
        val ask = Interaction("ask", "豆豆几点放学?", listOf("16:00", "16:30"), at = 2)
        val waiting = Exchange("接孩子", emptyList(), ExchangeStatus.NeedsInput("豆豆几点放学?", listOf("16:00", "16:30")), live = true,
            interactions = listOf(Interaction("ask", "从哪出发?", listOf("家"), answer = "家", at = 1), ask))
        val asks = ChatTimeline.entries(waiting).filterIsInstance<TimelineEntry.Ask>()
        assertEquals("答过的照画,等回答的不画", listOf("从哪出发?"), asks.map { it.q.question })
        // 回答以后:状态回到 Working,问答对出现在正文
        val answered = waiting.copy(status = ExchangeStatus.Working, interactions = listOf(waiting.interactions[0], ask.copy(answer = "16:30")))
        assertEquals(listOf("从哪出发?", "豆豆几点放学?"), ChatTimeline.entries(answered).filterIsInstance<TimelineEntry.Ask>().map { it.q.question })
        // 状态已不是等回答(比如被取消了)但问题没答:照画,不能凭空消失
        val cancelled = waiting.copy(status = ExchangeStatus.Working)
        assertEquals(2, ChatTimeline.entries(cancelled).filterIsInstance<TimelineEntry.Ask>().size)
    }

    @Test fun pendingConfirmAndTakeoverAreOnlyTheBottomCard() {
        val confirm = Interaction("confirm", "付款 · ¥30", listOf("同意这一次", "不同意"), at = 1)
        val c = Exchange("买咖啡", emptyList(), ExchangeStatus.NeedsConfirmation("要你同意:付款", "¥30", 7), live = true, interactions = listOf(confirm))
        assertTrue(ChatTimeline.entries(c).none { it is TimelineEntry.Ask })
        assertEquals(1, ChatTimeline.entries(c.copy(status = ExchangeStatus.Working, interactions = listOf(confirm.copy(answer = "同意这一次"))))
            .count { it is TimelineEntry.Ask })

        val takeover = Interaction("takeover", "请输入支付密码", listOf("我来操作", "已完成，交回", "跳过"), at = 1)
        val t = Exchange("叫车", emptyList(), ExchangeStatus.NeedsTakeover("payment", "请输入支付密码"), live = true, interactions = listOf(takeover))
        assertTrue(ChatTimeline.entries(t).none { it is TimelineEntry.Ask })
        // 点了「我来操作」:底部接管卡还在(接手中,「已完成，交回」= 处理好了),正文里不再另画一张已处理的卡
        val handed = t.copy(interactions = listOf(takeover.copy(answer = "我来操作")))
        assertTrue(ChatTimeline.entries(handed).none { it is TimelineEntry.Ask })
        // 交回之后任务不再停在接管上:这次来回作为已处理的接管卡留在正文里
        assertEquals(1, ChatTimeline.entries(handed.copy(status = ExchangeStatus.Working, interactions = listOf(takeover.copy(answer = "已完成，交回"))))
            .count { it is TimelineEntry.Ask })
        // 状态和最后一问对不上(等确认时最后一条是没答的提问):不藏
        val mismatch = c.copy(interactions = listOf(Interaction("ask", "几杯?", at = 1)))
        assertEquals(1, ChatTimeline.entries(mismatch).count { it is TimelineEntry.Ask })
        // 插话在最后也不影响认出等回答的那一问
        val steerAfter = t.copy(interactions = listOf(takeover, Interaction("steer", answer = "快点", at = 2)))
        assertTrue(ChatTimeline.entries(steerAfter).none { it is TimelineEntry.Ask })
    }

    /** 点了给的选项:正文里写明「你选了」,自己打的回答原样。 */
    @Test fun pickedOptionIsSpelledOut() {
        assertEquals("你选了：9成新", ChatTimeline.answerLine(Interaction("ask", "要哪档?", listOf("95新", "9成新"), answer = "9成新")))
        assertEquals("便宜点的", ChatTimeline.answerLine(Interaction("ask", "要哪档?", listOf("95新", "9成新"), answer = "便宜点的")))
        // 确认卡的回答照卡上那一项的字写(0.7.3.5,真机 F-04:卡上选「拒绝」,气泡写的是「不同意」);记下的回答没变,只在显示时换
        val confirm = { answer: String -> ChatTimeline.answerLine(Interaction("confirm", "付款", listOf("同意这一次", "不同意"), answer = answer)) }
        assertEquals("允许这一次", confirm("同意这一次"))
        assertEquals("拒绝", confirm("不同意"))
        assertEquals("本次任务内都允许", confirm("本次任务内都允许"))
        assertEquals("先别删", confirm("先别删"))
        // 模型自己的选项卡里正好有「不同意」这一项:不是确认卡,照旧写「你选了」
        assertEquals("你选了：不同意", ChatTimeline.answerLine(Interaction("ask", "同意吗?", listOf("同意", "不同意"), answer = "不同意")))
        assertEquals(null, ChatTimeline.answerLine(Interaction("ask", "要哪档?", listOf("95新"))))
    }

    /** 重进对话:如实停下的(P1,有停法)照样是没有完成,但标成不弹恢复卡;别的失败照旧弹。 */
    @Test fun honestStopFromTheRecordHidesTheRecoveryCard() {
        val blocked = ChatViewModel.fromTurn(ai.xianhuang.agent.core.agent.Turn("查大众点评", "没装大众点评", "failed", stop = "segment_failed"))
        assertEquals(ExchangeStatus.Failed("没装大众点评", honestStop = true), blocked.status)
        val plain = ChatViewModel.fromTurn(ai.xianhuang.agent.core.agent.Turn("订票", "没票了", "failed"))
        assertEquals(ExchangeStatus.Failed("没票了", honestStop = false), plain.status)
    }

    /** 重进对话:存下的回复还原到正文。 */
    @Test fun savedRepliesComeBackInTheBody() {
        val t = ai.xianhuang.agent.core.agent.Turn("买二手机", "好了", "succeeded", replies = listOf("完整回答"), replyTimes = listOf(5L))
        val ex = ChatViewModel.fromTurn(t)
        assertEquals(listOf(ai.xianhuang.agent.task.BodyReply("完整回答", 5L)), ex.replies)
        assertTrue(ChatTimeline.entries(ex).any { it is TimelineEntry.Reply && it.text == "完整回答" })
    }

    /** 给用户的回复不进进度行和途中说明(在正文另有全文)。 */
    @Test fun replyStateDoesNotBecomeAProgressNote() {
        val ex = Exchange("x", emptyList(), ExchangeStatus.Working, live = true)
        val r = ChatViewModel.reduce(ex, ai.xianhuang.agent.core.agent.TaskState.Running(3, "长回答", "ask_user", narration = "长回答", reply = true))
        assertTrue(r.narrations.isEmpty())
        assertEquals("", r.line)
        val p = ChatViewModel.reduce(ex, ai.xianhuang.agent.core.agent.TaskState.Running(3, "去看看", "tap", narration = "去看看"))
        assertEquals(listOf("去看看"), p.narrations)
    }

    /** 提问时才提上来的那段(先记成了途中说明)只在正文里作为回复出现一次。 */
    @Test fun pulledUpReplyIsNotShownTwice() {
        val table = "| # | 型号 | 到手价 |\n|---|---|---|\n| 1 | 荣耀 X50i | ¥588 |"
        val ex = Exchange("买测试机", emptyList(), ExchangeStatus.Working, live = true,
            narrations = listOf("我去购物车看看", table), narrationTimes = listOf(1, 2),
            interactions = listOf(Interaction("ask", "这个组合行不行?", listOf("就这样", "换一台"), at = 4)),
            replies = listOf(ai.xianhuang.agent.task.BodyReply(table, 3)))
        val entries = ChatTimeline.entries(ex)
        assertEquals(listOf("Narration", "Reply", "Ask"), entries.map { it::class.simpleName })
        assertEquals(table, (entries[1] as TimelineEntry.Reply).text)
    }

    /** 回答过的提问:右边和底部输入栏发的消息一样是用户气泡(点选项的写「你选了」);没回答才是淡色占位。 */
    @Test fun answeredQuestionUsesTheUserBubble() {
        assertEquals(AnswerSide.Bubble("你选了：就这样"), AnswerSide.of(Interaction("ask", "行不行?", listOf("就这样", "换一台"), answer = "就这样")))
        assertEquals(AnswerSide.Bubble("把红米换成荣耀"), AnswerSide.of(Interaction("ask", "行不行?", listOf("就这样", "换一台"), answer = "把红米换成荣耀")))
        assertEquals(AnswerSide.Waiting, AnswerSide.of(Interaction("ask", "行不行?", listOf("就这样"))))
        assertEquals(AnswerSide.Waiting, AnswerSide.of(Interaction("ask", "行不行?", answer = "  ")))
    }

    /** 用户气泡的主色底和 onAccent 字在浅色、深色模式下都拉得开(回答气泡和普通消息同一套颜色)。 */
    @Test fun userBubbleColorsReadableInBothModes() {
        for (c in listOf(ai.xianhuang.agent.ui.theme.LightColors, ai.xianhuang.agent.ui.theme.DarkColors)) {
            val hi = maxOf(c.accent.luminance(), c.onAccent.luminance()) + 0.05f
            val lo = minOf(c.accent.luminance(), c.onAccent.luminance()) + 0.05f
            assertTrue("dark=${c.isDark} 对比度 ${hi / lo}", hi / lo >= 2.5f)
            assertTrue("气泡底不是淡色", c.accent.alpha == 1f)
        }
    }
}
