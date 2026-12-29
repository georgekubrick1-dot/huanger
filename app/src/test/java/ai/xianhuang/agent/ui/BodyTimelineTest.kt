package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.BodyMessage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ai.xianhuang.agent.i18n.ChineseTexts

class BodyTimelineTest {
    @get:Rule val texts = ChineseTexts()
    private fun message(id: String, at: Long, sequence: Long = 1) = BodyMessage(id, at, sequence, "c", "producer", "progress", id)
    @Test fun lateMessagesSortAcrossTurnsNotAtTail() {
        val exchanges = listOf(
            Exchange("one", emptyList(), ExchangeStatus.Done("result", null), false, startedAt = 1, endedAt = 30),
            Exchange("two", emptyList(), ExchangeStatus.Working, true, startedAt = 40),
        )
        val rows = bodyRows(listOf(message("later", 50), message("late-arrival", 20)), exchanges)
        assertEquals(listOf("late-arrival", "later"), rows.mapNotNull { it.message?.eventId })
        assertEquals("late-arrival", rows.first().message?.eventId)
        assertEquals(1, rows.last().exchangeIndex)
    }
    @Test fun completionAndProcessCollapseDoNotChangePublishedBody() {
        val working = Exchange("task", emptyList(), ExchangeStatus.Working, true)
        val messages = listOf(message("one", 1), message("two", 2))
        val before = bodyRows(messages, listOf(working)).mapNotNull { it.message }
        val done = working.copy(status = ExchangeStatus.Done("result", null), narrations = emptyList(), replies = emptyList())
        assertEquals(before, bodyRows(messages, listOf(done)).mapNotNull { it.message })
    }
    @Test fun sameTimeOrderingAndReplayRemainStable() {
        val messages = listOf(message("z", 1, 2), message("b", 1), message("a", 1))
        assertEquals(listOf("a", "b", "z"), bodyRows(messages + messages, emptyList()).map { it.message!!.eventId })
    }

    /** 0.6.13 实测:「晃儿问你」卡挂在一轮末尾,用户在卡上选的那句(按回答时刻发布)排到了卡片上面。 */
    @Test fun answeredAskCardSitsBeforeTheUsersChoice() {
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "想吃点什么?", listOf("牛肉类", "随便"), answer = "随便", at = 20, answeredAt = 30)
        val messages = listOf(
            message("goal", 10).copy(author = "user"),
            message("choice", 30).copy(author = "user"),
            message("received", 30, sequence = 2),
            message("later", 50),
        )
        fun order(ex: Exchange) = bodyRows(messages, listOf(ex)).map { r ->
            r.message?.eventId ?: r.interaction?.let { "card$it" } ?: "tail"
        }
        val running = Exchange("帮我点个外卖", emptyList(), ExchangeStatus.Working, true, startedAt = 10, interactions = listOf(ask))
        assertEquals(listOf("goal", "card0", "choice", "received", "later", "tail"), order(running))
        val done = running.copy(status = ExchangeStatus.Done("外卖点好了", null), live = false, endedAt = 60)
        assertEquals(listOf("goal", "card0", "choice", "received", "later", "tail"), order(done))
        // 迁移来的用户回答序号比回声大(30000+),同一毫秒仍排在回声前面
        val migrated = messages.map { if (it.eventId == "choice") it.copy(sequence = 30_000) else it }
        assertEquals(listOf("goal", "card0", "choice", "received", "later", "tail"),
            bodyRows(migrated, listOf(done)).map { r -> r.message?.eventId ?: r.interaction?.let { "card$it" } ?: "tail" })
    }

    @Test fun waitingAskHasItsOwnRowAndOldAsksUseTurnStart() {
        val open = ai.xianhuang.agent.core.agent.Interaction("ask", "几号走?", at = 20)
        val waiting = Exchange("订票", emptyList(), ExchangeStatus.NeedsInput("几号走?", null), true, startedAt = 10, interactions = listOf(open))
        // 还在等回答的那一问也单独成行(能点的卡就画在这一行),不挂在一轮末尾
        assertEquals(listOf(0), bodyRows(emptyList(), listOf(waiting)).mapNotNull { it.interaction })
        assertTrue(StatusCardPlace.inRow(waiting))
        val legacy = Exchange("订票", emptyList(), ExchangeStatus.Done("好", null), false, startedAt = 10, endedAt = 40,
            interactions = listOf(open.copy(at = 0, answer = "周五")))
        val rows = bodyRows(listOf(message("goal", 10).copy(author = "user")), listOf(legacy))
        assertEquals(listOf("goal", "card", "tail"), rows.map { if (it.message != null) "goal" else if (it.interaction != null) "card" else "tail" })
    }

    private fun batch(index: Int, at: Long) = ai.xianhuang.agent.ui.biz.CardBatchItem(index, at, "biz_show_cards",
        listOf(ai.xianhuang.agent.ui.biz.CardItem("shop", "s$index", "店$index")))
    private fun cards(r: BodyRow) = if (r.cards.isEmpty()) "" else r.cards.joinToString(",", "[", "]") { "${it.index}" }
    private fun label(r: BodyRow) = when {
        r.message != null -> r.message.eventId + cards(r)
        r.interaction != null -> "q${r.interaction}"
        r.tail -> "tail${r.exchangeIndex}" + cards(r)
        else -> "b${r.exchangeIndex}-${r.cards.single().index}"
    }

    private fun marked(index: Int, at: Long, n: Int) = batch(index, at).let { b -> b.copy(cards = b.cards.map { it.copy(extra = mapOf("marker" to "$n")) }) }

    /** 卡片放进写了它的占位的那段话(同一个气泡),不在气泡外单独一行;回答变长(新消息)不会把卡挪走。 */
    @Test fun cardBatchesGoIntoTheReplyThatCitesThem() {
        val running = Exchange("找家店", emptyList(), ExchangeStatus.Working, true, startedAt = 10)
        val messages = listOf(message("goal", 10).copy(author = "user"), message("note", 15), message("answer", 40).copy(text = "推荐：\n[card:1]\n[card:2]"))
        val batches = listOf(listOf(marked(0, 20, 1), marked(1, 30, 2)))
        assertEquals(listOf("goal", "note", "answer[0,1]", "tail0"), bodyRows(messages, listOf(running), batches).map(::label))
        val longer = bodyRows(messages + message("more", 60), listOf(running), batches)
        assertEquals(listOf("goal", "note", "answer[0,1]", "more", "tail0"), longer.map(::label))
        val done = running.copy(status = ExchangeStatus.Done("好", null), live = false, endedAt = 70)
        assertEquals(listOf("goal", "note", "answer[0,1]", "tail0"), bodyRows(messages, listOf(done), batches).map(::label))
    }

    /** 没写占位(模型漏写、旧记录):还在跑时放进正在写的回答;结束后放进出卡后晃儿的最后一段话(最终回答),用户的话不当气泡。 */
    @Test fun uncitedBatchesWaitForTheFinalReply() {
        val running = Exchange("找家店", emptyList(), ExchangeStatus.Working, true, startedAt = 10)
        val messages = listOf(message("goal", 10).copy(author = "user"), message("note", 25), message("steer", 30).copy(author = "user"), message("answer", 40))
        val batches = listOf(listOf(batch(0, 20), batch(1, 20)))
        assertEquals(listOf("goal", "note", "steer", "answer", "tail0[0,1]"), bodyRows(messages, listOf(running), batches).map(::label))
        val done = running.copy(status = ExchangeStatus.Done("好", null), live = false, endedAt = 70)
        assertEquals(listOf("goal", "note", "steer", "answer[0,1]", "tail0"), bodyRows(messages, listOf(done), batches).map(::label))
    }

    /** 还在跑、出卡后还没有晃儿的话:放进正在写的回答(这一轮剩下的部分),不单独成行。 */
    @Test fun runningTurnWithoutLaterReplyKeepsCardsInTheDraft() {
        val running = Exchange("找家店", emptyList(), ExchangeStatus.Working, true, startedAt = 10)
        val rows = bodyRows(listOf(message("goal", 10).copy(author = "user"), message("note", 15)), listOf(running), listOf(listOf(batch(0, 20))))
        assertEquals(listOf("goal", "note", "tail0[0]"), rows.map(::label))
    }

    /** 同一时刻出的卡放进同一时刻的那段话;提问卡照旧在正文之后。 */
    @Test fun sameTimeCardsJoinTheSameTimeReply() {
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "几位?", answer = "两位", at = 20, answeredAt = 25)
        val done = Exchange("订位", emptyList(), ExchangeStatus.Done("好", null), false, startedAt = 10, endedAt = 20, interactions = listOf(ask))
        val rows = bodyRows(listOf(message("m", 20)), listOf(done), listOf(listOf(batch(1, 20), batch(0, 20))))
        assertEquals(listOf("m[0,1]", "q0", "tail0"), rows.map(::label))
    }

    /** 旧记录:没有时刻的按那一轮开始算;后面没有晃儿的话、这一轮又结束了才自己成一个气泡;不串到下一轮的话里。 */
    @Test fun oldBatchesStayInTheirOwnTurn() {
        val one = Exchange("一", emptyList(), ExchangeStatus.Done("好", null), false, startedAt = 10, endedAt = 30)
        val two = Exchange("二", emptyList(), ExchangeStatus.Done("好", null), false, startedAt = 40, endedAt = 60)
        val messages = listOf(message("goal1", 10).copy(author = "user"), message("goal2", 40).copy(author = "user"), message("reply2", 55))
        val rows = bodyRows(messages, listOf(one, two), listOf(listOf(batch(0, 0)), listOf(batch(0, 50))))
        assertEquals(listOf("goal1", "b0-0", "tail0", "goal2", "reply2[0]", "tail1"), rows.map(::label))
        // 同一运行编号的话即使排在下一轮开始之后也算这一轮的
        val own = bodyRows(messages, listOf(one.copy(runId = "producer"), two), listOf(listOf(batch(0, 0)), emptyList()))
        assertEquals("reply2[0]", own.single { it.cards.isNotEmpty() }.let(::label))
        // 没有卡片(没有业务能力)时和以前一样
        assertTrue(bodyRows(messages, listOf(one, two)).none { it.cards.isNotEmpty() })
    }

    /** XH2-012:打车会话。提问卡片按它提出的时刻排,定时提醒按触发时刻排在最后,不跑到最前面。 */
    @Test fun taxiConversationOrdersAskAndScheduledReminderByTime() {
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "是否需要现在打车?", listOf("现在打车", "稍后"), answer = "现在打车", at = 20, answeredAt = 30)
        val exchanges = listOf(
            Exchange("打车去接豆豆", emptyList(), ExchangeStatus.Done("车已经在路上了", null), false, startedAt = 10, endedAt = 40, interactions = listOf(ask)),
            Exchange("提醒出门上车", emptyList(), ExchangeStatus.Done("该出门了", null), false, startedAt = 100, endedAt = 100),
        )
        val body = listOf(
            message("user", 10).copy(author = "user", text = "打车去接豆豆"),
            message("answer", 30).copy(author = "user", text = "现在打车"),
            message("result", 40).copy(text = "车已经在路上了"),
            message("scheduled", 100, -1).copy(author = ai.xianhuang.agent.chat.FOLLOWUP_AUTHOR, text = "提醒出门上车"),
            message("reminder", 100, 40000).copy(text = "该出门了"),
        )
        val rows = bodyRows(body, exchanges)
        val order = rows.mapNotNull { r -> r.message?.text ?: r.interaction?.let { exchanges[r.exchangeIndex!!].interactions[it].question } }
        assertEquals(listOf("打车去接豆豆", "是否需要现在打车?", "现在打车", "车已经在路上了", "提醒出门上车", "该出门了"), order)
        // 这一轮其余的卡片(来源、文件……)仍在这一轮结束处
        val card = rows.indexOfFirst { it.exchangeIndex == 0 && it.interaction == null }
        assertEquals("车已经在路上了", rows[card - 1].message?.text)
    }

    /** 0.6.15 合并:卡片规则(a5901ca33)起等回答的那一问也按提出时刻单独成行;原先断言它不进正文(那时画在底部)。 */
    @Test fun pendingAskHasTimedRowAndUntimedAskKeepsTurnPosition() {
        val pending = ai.xianhuang.agent.core.agent.Interaction("ask", "现在打车吗?", at = 20)
        val waiting = Exchange("打车", emptyList(), ExchangeStatus.NeedsInput("现在打车吗?", null), true, startedAt = 10, interactions = listOf(pending))
        val live = bodyRows(listOf(message("goal", 10).copy(author = "user"), message("m", 30)), listOf(waiting))
        assertEquals(listOf("goal", "q0", "m", "tail0"), live.map(::label))
        val old = Exchange("旧", emptyList(), ExchangeStatus.Done("好", null), false, startedAt = 1, endedAt = 5,
            interactions = listOf(ai.xianhuang.agent.core.agent.Interaction("ask", "旧问题", answer = "嗯")))
        val rows = bodyRows(listOf(message("later", 6)), listOf(old))
        assertEquals(listOf(0 to 0, 0 to null), rows.filter { it.message == null }.map { it.exchangeIndex to it.interaction })
        assertEquals("later", rows.last().message?.eventId)
    }

    /**
     * 定时到点那一行的说明(原 XH2-012 的灰字行「15:55 定时提醒：…」)。0.6.15 合并按用户定的 C6 方案 A 改成「晃儿帮你主动跟进」胶囊,
     * 说明和定时任务一样用 [ai.xianhuang.agent.ui.biz.ScheduleGroups.systemNote]:提醒写提醒原文,只取第一行。
     */
    @Test fun scheduledReminderNoteIsFollowupCopy() {
        assertEquals("按计划：该出门了", ai.xianhuang.agent.ui.biz.ScheduleGroups.systemNote("t1:100", "提醒出门上车", reminder = "该出门了\n细节"))
        assertEquals("按计划：提醒出门上车", ai.xianhuang.agent.ui.biz.ScheduleGroups.systemNote(null, "提醒出门上车\n细节"))
    }

    /**
     * 0.6.15 合并 XH2-012 与卡片位置固定:提问卡按提出时刻、业务卡片放进写了占位的那段话、定时到点的跟进胶囊按触发时刻,三者同时成立;
     * 跟进胶囊不是晃儿的话,不收卡片(出卡后只剩它时卡片自己成一个气泡,不挂到提醒行上)。
     */
    @Test fun askCardsBatchesAndScheduledLineAllKeepTheirTimes() {
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "几位?", answer = "两位", at = 20, answeredAt = 25)
        val one = Exchange("订位", emptyList(), ExchangeStatus.Done("好", null), false, startedAt = 10, endedAt = 50, interactions = listOf(ask))
        val two = Exchange("提醒出门", emptyList(), ExchangeStatus.Done("该出门了", null), false, startedAt = 100, endedAt = 100)
        val messages = listOf(
            message("goal", 10).copy(author = "user"),
            message("choice", 25).copy(author = "user"),
            message("answer", 40).copy(text = "订好了：\n[card:1]"),
            message("sched", 100, -1).copy(author = ai.xianhuang.agent.chat.FOLLOWUP_AUTHOR, text = "提醒出门"),
            message("reminder", 100, 40_000).copy(text = "该出门了"),
        )
        val rows = bodyRows(messages, listOf(one, two), listOf(listOf(marked(0, 30, 1))))
        assertEquals(listOf("goal", "q0", "choice", "answer[0]", "tail0", "sched", "reminder", "tail1"), rows.map(::label))
        // 卡片后只剩跟进胶囊(没有晃儿的话):卡片自己成一个气泡,不挂到胶囊上
        val onlySched = listOf(message("goal", 10).copy(author = "user"), message("sched", 40, -1).copy(author = ai.xianhuang.agent.chat.FOLLOWUP_AUTHOR, text = "提醒"))
        val alone = bodyRows(onlySched, listOf(one.copy(interactions = emptyList())), listOf(listOf(batch(0, 30))))
        assertEquals(listOf("goal", "b0-0", "sched", "tail0"), alone.map(::label))
    }

    private fun order(messages: List<BodyMessage>, ex: Exchange) = bodyRows(messages, listOf(ex)).map { r ->
        r.message?.eventId ?: r.interaction?.let { "card$it" } ?: "tail"
    }

    /**
     * 卡片只是对话流里的一行:发出后位置不变。发卡 → 再来 3 条消息 → 卡的下标不变;在卡上回答后、任务结束后下标仍不变。
     * 提问、花钱确认、接管三种卡都一样。
     */
    @Test fun aCardKeepsItsRowWhileMessagesArriveAndAfterItIsAnswered() {
        val goal = message("goal", 10).copy(author = "user")
        val before = message("said", 15)
        for ((kind, status) in listOf(
            "ask" to ExchangeStatus.NeedsInput("要哪个?", listOf("大的", "小的")),
            "confirm" to ExchangeStatus.NeedsConfirmation("要你同意：付款", "¥36", 7),
            "takeover" to ExchangeStatus.NeedsTakeover("login", "请登录"),
        )) {
            val card = ai.xianhuang.agent.core.agent.Interaction(kind, "要哪个?", listOf("大的", "小的"), at = 20)
            val waiting = Exchange("买牙膏", emptyList(), status, true, startedAt = 10, interactions = listOf(card))
            val first = order(listOf(goal, before), waiting)
            assertEquals(kind, listOf("goal", "said", "card0", "tail"), first)
            val index = first.indexOf("card0")
            // 再来 3 条消息(用户插的话、晃儿的回应):都排在卡下面,卡的下标不变
            val more = listOf(goal, before, message("m1", 30).copy(author = "user"), message("m2", 40), message("m3", 50).copy(author = "user"))
            val withSteers = waiting.copy(interactions = listOf(card, ai.xianhuang.agent.core.agent.Interaction("steer", answer = "顺便看看", at = 30)))
            assertEquals(kind, listOf("goal", "said", "card0", "m1", "m2", "m3", "tail"), order(more, withSteers))
            assertEquals(kind, index, order(more, withSteers).indexOf("card0"))
            // 回答后(任务接着跑)、任务结束后:还是那一行
            val answered = withSteers.copy(status = ExchangeStatus.Working, interactions = listOf(card.copy(answer = "小的", answeredAt = 60), withSteers.interactions[1]))
            val later = more + message("choice", 60).copy(author = "user") + message("result", 70)
            assertEquals(kind, index, order(later, answered).indexOf("card0"))
            val done = answered.copy(status = ExchangeStatus.Done("好了", null), live = false, endedAt = 80)
            assertEquals(kind, index, order(later, done).indexOf("card0"))
            // 没回答任务就停了:也还在原处
            val stopped = withSteers.copy(status = ExchangeStatus.Cancelled(), live = false, endedAt = 80)
            assertEquals(kind, index, order(more, stopped).indexOf("card0"))
        }
    }

    /** 等你的那张卡由谁画:有记下的来回时画在它那一行;来回还没跟上时才画在一轮末尾(兜底)。有了结果就不再是「等你的」。 */
    @Test fun theWaitingCardIsDrawnInItsRowOnlyWhileTheRequestIsStillOpen() {
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "要哪个?", listOf("大的", "小的"), at = 20)
        val waiting = Exchange("买牙膏", emptyList(), ExchangeStatus.NeedsInput("要哪个?", listOf("大的", "小的")), true, interactions = listOf(ask))
        assertEquals(0, ChatTimeline.pendingIndex(waiting))
        // 来回还没记上
        assertFalse(StatusCardPlace.inRow(waiting.copy(interactions = emptyList())))
        // 无关的话(插话)进来、提问还挂着:卡照样有效
        val steered = waiting.copy(interactions = listOf(ask, ai.xianhuang.agent.core.agent.Interaction("steer", answer = "顺便看看飞行模式", at = 30)))
        assertEquals(0, ChatTimeline.pendingIndex(steered))
        // 在输入框里回答了(执行层把这一问记成已答):不再等
        assertEquals(-1, ChatTimeline.pendingIndex(waiting.copy(interactions = listOf(ask.copy(answer = "要中号的")))))
        // 任务被停掉、换掉、超时结束:不再等
        assertEquals(-1, ChatTimeline.pendingIndex(waiting.copy(status = ExchangeStatus.Cancelled())))
        assertEquals(-1, ChatTimeline.pendingIndex(waiting.copy(status = ExchangeStatus.Working)))
        assertEquals(-1, ChatTimeline.pendingIndex(waiting.copy(status = ExchangeStatus.Failed("超时"))))
        // 进程重启、云同步回来的一轮不是进行中的状态:不再等
        assertEquals(-1, ChatTimeline.pendingIndex(waiting.copy(status = ExchangeStatus.Done("好了", null), live = false)))
        assertEquals(-1, ChatTimeline.pendingIndex(waiting.copy(status = ExchangeStatus.Elsewhere("在另一台设备上运行"), live = false)))
    }

    /**
     * 0.6.15 合并:卡片规则 + 提问卡按时刻排(C5) + 业务卡片进写了占位的那段话 + 正文保留,同时成立。
     * 发卡后来 3 条消息、回答、结束:提问卡下标不变;业务卡片一直在引用它的回答里;已发布的正文不变。
     */
    @Test fun cardRulesAskTimesBatchesAndBodyKeepAllHold() {
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "要哪家?", listOf("甲", "乙"), at = 20)
        val status = ExchangeStatus.NeedsInput("要哪家?", listOf("甲", "乙"))
        val running = Exchange("找家店", emptyList(), status, true, startedAt = 10, interactions = listOf(ask))
        val batches = listOf(listOf(marked(0, 12, 1)))
        val first = listOf(message("goal", 10).copy(author = "user"), message("answer", 15).copy(text = "有两家：\n[card:1]"))
        assertEquals(listOf("goal", "answer[0]", "q0", "tail0"), bodyRows(first, listOf(running), batches).map(::label))
        val more = first + listOf(message("m1", 30).copy(author = "user"), message("m2", 40), message("m3", 50).copy(author = "user"))
        val steer = ai.xianhuang.agent.core.agent.Interaction("steer", answer = "顺便看看", at = 30)
        val steered = running.copy(interactions = listOf(ask, steer))
        assertEquals(listOf("goal", "answer[0]", "q0", "m1", "m2", "m3", "tail0"), bodyRows(more, listOf(steered), batches).map(::label))
        val answered = steered.copy(status = ExchangeStatus.Working, interactions = listOf(ask.copy(answer = "乙", answeredAt = 60), steer))
        val later = more + message("choice", 60).copy(author = "user") + message("result", 70)
        val done = answered.copy(status = ExchangeStatus.Done("好了", null), live = false, endedAt = 80)
        for (ex in listOf(answered, done)) {
            val rows = bodyRows(later, listOf(ex), batches)
            assertEquals(2, rows.map(::label).indexOf("q0"))
            assertEquals("answer[0]", label(rows[1]))
            assertEquals(later.sortedWith(BodyMessage.ORDER).map { it.eventId }, rows.mapNotNull { it.message?.eventId })
        }
    }
}
