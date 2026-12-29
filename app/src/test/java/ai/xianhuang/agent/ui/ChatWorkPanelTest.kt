package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.core.eta.EtaShown
import ai.xianhuang.agent.core.eta.EtaView
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 对话页改版:过程进顶部「工作进度」区,正文只留用户的话、给用户的话、问答与要你处理的卡片、结果。 */
class ChatWorkPanelTest {
    @get:Rule val texts = ChineseTexts()

    private val steps = List(32) { StepRow(it + 1, "点击", "", StepState.Ok) }

    private fun busy(status: ExchangeStatus = ExchangeStatus.Working) = Exchange(
        "比价买手机", steps, status, live = true, runId = null, startedAt = 1_000L, line = "正在比价",
        narrations = listOf("先去京东看一眼", "正在比价"), narrationTimes = listOf(10L, 40L),
        steers = listOf(SteerNote("s1", "顺便看看拼多多", SteerState.Joined, at = 20L)),
        interactions = listOf(Interaction("ask", "要哪一台?", listOf("vivo", "OPPO"), at = 30L)),
        replies = listOf(ai.xianhuang.agent.task.BodyReply("| 型号 | 价格 |\n|---|---|\n| vivo | 588 |", 25L)),
    )

    /** 正文里不出现途中说明;插话气泡、问答卡片、给用户的回复(表格)都还在,按时间排。 */
    @Test fun bodyHasNoNarration() {
        val body = WorkPanel.bodyEntries(busy(), busy().steers)
        assertTrue(body.none { it is TimelineEntry.Narration })
        assertEquals(listOf("Steer", "Reply", "Ask"), body.map { it::class.simpleName })
    }

    /** 等你回答的问答、确认卡片留在正文里。 */
    @Test fun questionsAndConfirmationsStayInTheBody() {
        val ex = busy(ExchangeStatus.NeedsInput("要哪一台?", listOf("vivo", "OPPO"))).copy(
            interactions = listOf(Interaction("ask", "要哪一台?", listOf("vivo", "OPPO"), at = 30L), Interaction("confirm", "付款 ¥588", at = 50L)),
        )
        val body = WorkPanel.bodyEntries(ex, ex.steers)
        assertEquals(2, body.count { it is TimelineEntry.Ask })
        assertTrue(WorkPanel.feed(ex).none { it is WorkPanel.Feed.Steer && "付款" in it.note.text })
    }

    /** 途中说明进顶部区,按时间正序(最新的在下);首行只写「正在处理 · 第 N 步」,此刻那句进展是列表最后一行(主色)。 */
    @Test fun narrationGoesToThePanel() {
        val feed = WorkPanel.feed(busy())
        assertEquals(listOf(null, "你说 · 已加入当前任务", null), feed.map { (it as? WorkPanel.Feed.Steer)?.note?.label })
        // 英文界面:插话那一行的「你说」也跟着界面语言,不留汉字(原来写死在代码里)
        val before = ai.xianhuang.agent.i18n.UiText.source
        ai.xianhuang.agent.i18n.UiText.source = ai.xianhuang.agent.i18n.ResFileTexts.english
        try {
            val label = WorkPanel.feed(busy()).firstNotNullOf { (it as? WorkPanel.Feed.Steer)?.note?.label }
            assertTrue(label, label.startsWith("You said") && !Regex("[\\u4e00-\\u9fff]").containsMatchIn(label))
        } finally {
            ai.xianhuang.agent.i18n.UiText.source = before
        }
        assertEquals("正在比价", (feed.last() as WorkPanel.Feed.Said).text)
        assertEquals("先去京东看一眼", (feed[0] as WorkPanel.Feed.Said).text)
        // 结束后进度行没了,最后那句也回到顶部区,排在最下面
        val done = busy(ExchangeStatus.Done("好了", null)).copy(line = "")
        assertEquals("正在比价", (WorkPanel.feed(done).last() as WorkPanel.Feed.Said).text)
    }

    /** 任务进行中(含等你处理、排队)显示且展开;收起那一行写进展和第几步。 */
    @Test fun panelShowsWhileRunning() {
        assertEquals(WorkPanel.Mode.Live, WorkPanel.mode(busy()))
        assertEquals(WorkPanel.Mode.Live, WorkPanel.mode(busy(ExchangeStatus.NeedsConfirmation("付款", "¥588", 1))))
        assertEquals(WorkPanel.Mode.Live, WorkPanel.mode(busy(ExchangeStatus.Queued("排队"))))
        assertEquals("正在比价 · 第 32 步", WorkPanel.summary(busy(), WorkPanel.Mode.Live))
        // 停下来等你:「已暂停」
        assertEquals("已暂停 · 第 32 步", WorkPanel.summary(busy(ExchangeStatus.Paused("等你", true)), WorkPanel.Mode.Live))
    }

    /** 结束后收成一行,数字和「运行过程」页同一口径(运行小结),接上点数;一直留着(0.6.9 修:原先 90 秒后消失,「查看过程」跟着没了)。 */
    @Test fun panelCollapsesToOneLineAndStays() {
        val ended = busy(ExchangeStatus.Done("好了", null)).copy(runId = "r1", endedAt = 100_000L, elapsedMs = 18_000L)
        assertEquals(WorkPanel.Mode.Ended, WorkPanel.mode(ended))
        val m = RunMetrics(runId = "r1", startedAtMs = 1, totalMs = 523_400L, steps = 51, shownSteps = 51, ended = true)
        assertEquals("做了 51 步 · 8 分 43 秒 · 64 点", WorkPanel.summary(ended, WorkPanel.Mode.Ended, m, "64 点"))
        // 还没读到小结:用界面跟到的
        assertEquals("做了 32 步 · 18 秒", WorkPanel.summary(ended, WorkPanel.Mode.Ended))
        // 不知道结束时刻的旧记录也留着,点开还能进「查看过程」
        assertEquals(WorkPanel.Mode.Ended, WorkPanel.mode(ended.copy(endedAt = 0L)))
    }

    /** 收起那一行先写任务名(历史记录里的话题名);进行中也写(XH1-002)。 */
    @Test fun endedLineLeadsWithTaskName() {
        val ended = busy(ExchangeStatus.Done("好了", null)).copy(runId = "r1", endedAt = 100_000L, elapsedMs = 18_000L)
        assertEquals("比价耳机 · 做了 32 步 · 18 秒", WorkPanel.summary(ended, WorkPanel.Mode.Ended, title = "比价耳机"))
        assertEquals("比价耳机 · 正在比价 · 第 32 步", WorkPanel.summary(busy(), WorkPanel.Mode.Live, title = "比价耳机"))
        assertEquals("正在比价 · 第 32 步", WorkPanel.summary(busy(), WorkPanel.Mode.Live))
        val stopped = Exchange("x", emptyList(), ExchangeStatus.Cancelled(), live = true, runId = "r", endedAt = 1L)
        assertEquals("比价耳机 · 已停止", WorkPanel.summary(stopped, WorkPanel.Mode.Ended, title = "比价耳机"))
        // 过程展开那一块的粗体首行(定稿「● 正在处理 · 第 4 步」):不带任务名、不写此刻进展(进展是下面列表的最后一行);
        // 停下来等你写「已暂停」;结束后只写结局,步数用时留在上面那一条
        assertEquals("正在处理 · 第 32 步", WorkPanel.processHead(busy(), WorkPanel.Mode.Live))
        assertEquals("已暂停 · 第 32 步", WorkPanel.processHead(busy(ExchangeStatus.Paused("等你", true)), WorkPanel.Mode.Live))
        assertEquals("已停止", WorkPanel.processHead(stopped, WorkPanel.Mode.Ended))
    }

    /** 每一轮的任务名取它所在话题:开始轮次不超过它的最后一个话题。 */
    @Test fun topicTitleFollowsTheRound() {
        val topics = listOf(
            ai.xianhuang.agent.chat.Topic(0, "比价耳机", 1L),
            ai.xianhuang.agent.chat.Topic(3, "  订周末酒店 ", 2L),
            ai.xianhuang.agent.chat.Topic(6, " ", 3L),
        )
        assertEquals("比价耳机", WorkPanel.topicTitle(topics, 0))
        assertEquals("比价耳机", WorkPanel.topicTitle(topics, 2))
        assertEquals("订周末酒店", WorkPanel.topicTitle(topics, 4))
        assertNull(WorkPanel.topicTitle(topics, 7))
        assertNull(WorkPanel.topicTitle(emptyList(), 0))
        assertNull(WorkPanel.topicTitle(listOf(ai.xianhuang.agent.chat.Topic(2, "晚了", 1L)), 1))
    }

    /** XH1-002:在跑的这一轮第一行带任务名:话题名优先,拿不到用这一轮原话前 12 个字;结束的只用话题名。 */
    @Test fun liveLineLeadsWithTaskName() {
        val topics = listOf(ai.xianhuang.agent.chat.Topic(0, "点咖啡", 1L), ai.xianhuang.agent.chat.Topic(2, "叫车比价", 2L))
        val live = Exchange("帮我叫一辆车去中山公园，比一下滴滴和高德哪个便宜", List(5) { StepRow(it + 1, "点击", "", StepState.Ok) },
            ExchangeStatus.Working, live = true, line = "点终点输入框")
        assertEquals("叫车比价", WorkPanel.headTitle(WorkPanel.Mode.Live, topics, 2, live.goal))
        assertEquals("叫车比价 · 点终点输入框 · 第 5 步",
            WorkPanel.summary(live, WorkPanel.Mode.Live, title = WorkPanel.headTitle(WorkPanel.Mode.Live, topics, 2, live.goal)))
        // 新话题名还没起好(话题判断在后台):用原话前 12 个字
        val head = WorkPanel.headTitle(WorkPanel.Mode.Live, listOf(ai.xianhuang.agent.chat.Topic(0, "点咖啡", 1L)).filter { it.start > 0 }, 2, live.goal)
        assertEquals("帮我叫一辆车去中山公园", head)
        assertEquals("帮我叫一辆车去中山公园 · 点终点输入框 · 第 5 步", WorkPanel.summary(live, WorkPanel.Mode.Live, title = head))
        // 历史话题没读到(null)也一样
        assertEquals("帮我叫一辆车去中山公园", WorkPanel.headTitle(WorkPanel.Mode.Live, null, 2, live.goal))
        // 已结束的只用话题名,不拿原话凑
        assertNull(WorkPanel.headTitle(WorkPanel.Mode.Ended, null, 2, live.goal))
        assertEquals("叫车比价", WorkPanel.headTitle(WorkPanel.Mode.Ended, topics, 3, live.goal))
        assertNull(WorkPanel.headTitle(null, topics, 2, live.goal))
    }

    @Test fun goalHeadIsPlainAndCutByCodePoint() {
        assertEquals("比价耳机", WorkPanel.goalHead("  比价耳机\n第二行"))
        assertEquals("😀😀😀😀😀😀😀😀😀😀😀😀", WorkPanel.goalHead("😀".repeat(20)))
        assertNull(WorkPanel.goalHead("   "))
        assertEquals("帮我订明天去上海的高铁票", WorkPanel.goalHead("帮我订明天去上海的高铁票，二等座"))
        assertEquals(12, WorkPanel.goalHead("一二三四五六七八九十甲乙丙丁")!!.length)
    }

    /** 新一轮开始时列表停在这一轮的用户消息:被顶出内容区上沿多少就往回滚多少。 */
    @Test fun newRoundScrollsToItsUserMessage() {
        assertTrue(WorkPanel.newRoundStarted(2, 3, lastActive = true))
        assertFalse("刚进页面", WorkPanel.newRoundStarted(-1, 3, lastActive = true))
        assertFalse("轮数没变", WorkPanel.newRoundStarted(3, 3, lastActive = true))
        assertFalse("新加的一轮已经结束(纯聊天秒回)", WorkPanel.newRoundStarted(2, 3, lastActive = false))
        assertEquals(-120, WorkPanel.roundStartShift(-120, 0))
        assertEquals(0, WorkPanel.roundStartShift(40, 0))
        assertEquals(0, WorkPanel.roundStartShift(null, 0))
    }

    /** 纯聊天(没步骤没记录)、没有轮次都不显示。 */
    @Test fun nothingToShow() {
        assertNull(WorkPanel.mode(null))
        val chat = Exchange("你好", emptyList(), ExchangeStatus.Done("你好呀", null), live = true, endedAt = 1_000L)
        assertNull(WorkPanel.mode(chat))
    }

    /** 停止、没办成的轮次没有步骤时收起那一行也有字。 */
    @Test fun endedWithoutStepsSaysHowItEnded() {
        val stopped = Exchange("x", emptyList(), ExchangeStatus.Cancelled(), live = true, runId = "r", endedAt = 1L)
        assertEquals("已停止", WorkPanel.summary(stopped, WorkPanel.Mode.Ended))
        val failed = stopped.copy(status = ExchangeStatus.Failed("网络断了"))
        assertEquals("没有完成", WorkPanel.summary(failed, WorkPanel.Mode.Ended))
        assertEquals("1.2 万 Token", WorkPanel.summary(stopped, WorkPanel.Mode.Ended, usage = "1.2 万 Token"))
    }

    /** 和 replybody 合起来:认作回复的那段在正文里全文(Reply),不再作为途中说明出现在顶部区;已回答的问答还在正文。 */
    @Test fun replyStaysInBodyAndIsNotRepeatedOnTop() {
        val table = "| 型号 | 价格 |\n|---|---|\n| vivo | 588 |"
        val ex = busy().copy(
            narrations = listOf("先去京东看一眼", table), narrationTimes = listOf(10L, 25L), line = "",
            interactions = listOf(Interaction("ask", "要哪一台?", listOf("vivo", "OPPO"), answer = "vivo", at = 30L)),
        )
        val body = WorkPanel.bodyEntries(ex, ex.steers)
        assertEquals(table, (body.single { it is TimelineEntry.Reply } as TimelineEntry.Reply).text)
        val ask = (body.single { it is TimelineEntry.Ask } as TimelineEntry.Ask).q
        assertEquals("你选了：vivo", ChatTimeline.answerLine(ask))
        assertTrue(AnswerSide.of(ask) is AnswerSide.Bubble)
        val said = WorkPanel.feed(ex).filterIsInstance<WorkPanel.Feed.Said>().map { it.text }
        assertEquals(listOf("先去京东看一眼"), said)
    }

    /** 历史各轮的过程从回答的长按菜单进:只认已结束、有运行记录的回答。 */
    @Test fun processEntryForPastAnswers() {
        val past = Exchange("a", emptyList(), ExchangeStatus.Done("好", null), live = false, runId = "run-a")
        val now = busy()
        val list = listOf(past, now)
        assertEquals("run-a", processRunOf(list, "r0"))
        assertNull("在跑的一轮从顶部区进", processRunOf(list, "r1"))
        assertNull("用户的话不算", processRunOf(list, "u0"))
        assertNull(processRunOf(list, "r9"))
        assertNull(processRunOf(listOf(past.copy(runId = null)), "r0"))
        assertFalse(ExchangeStatus.Done("x", null).active)
    }

    @Test
    fun pinnedPanelFollowsTheTopicScrolledIntoView() {
        // 各项 key 以「类型字母 + 轮次」开头
        assertEquals(3, WorkPanel.exchangeOf("u3"))
        assertEquals(12, WorkPanel.exchangeOf("q12-1"))
        assertEquals(0, WorkPanel.exchangeOf("t0-p1"))
        assertEquals(4, WorkPanel.exchangeOf("a4-abc"))
        assertNull(WorkPanel.exchangeOf("empty"))
        assertNull(WorkPanel.exchangeOf("relation-9"))
        assertNull(WorkPanel.exchangeOf("phone-setup"))
        assertNull(WorkPanel.exchangeOf(42))
        // 翻到第 2 轮话题:顶部换成第 2 轮
        assertEquals(2, WorkPanel.focusedIndex(listOf("r2", "f2", "u3"), lastIndex = 5, atTail = false))
        // 跟着底部:总是最新一轮
        assertEquals(5, WorkPanel.focusedIndex(listOf("r2", "u3"), lastIndex = 5, atTail = true))
        // 只露出不属于任何一轮的项:用最新一轮
        assertEquals(5, WorkPanel.focusedIndex(listOf("empty", "phone-setup"), lastIndex = 5, atTail = false))
        // 越界的轮次夹到范围内;没有对话
        assertEquals(5, WorkPanel.focusedIndex(listOf("u9"), lastIndex = 5, atTail = false))
        assertEquals(-1, WorkPanel.focusedIndex(listOf("u0"), lastIndex = -1, atTail = false))
    }

    /** 吊顶标题栏(定稿 5a96a255「34 步 · 15分 0秒  消耗 111 点」):收起、展开都只写步数 · 用时,不写任务名;用量单列。 */
    @Test fun stripHeadAndUsage() {
        val live = busy()
        assertEquals("32 步 · 15 分 0 秒", WorkPanel.stats(live, WorkPanel.Mode.Live, elapsedMs = 900_400L))
        assertEquals("32 步 · 15 分 0 秒", WorkPanel.stripHead(live, WorkPanel.Mode.Live, "32 步 · 15 分 0 秒"))
        // 步数用时都没有:写进展词,不留空行
        assertEquals("正在处理", WorkPanel.stripHead(live.copy(steps = emptyList()), WorkPanel.Mode.Live, null))
        // 结束了以运行小结为准
        val ended = live.copy(status = ExchangeStatus.Done("好了", null), endedAt = 2L)
        val m = RunMetrics(runId = "r1", startedAtMs = 1, totalMs = 523_400L, steps = 51, shownSteps = 51, ended = true)
        assertEquals("51 步 · 8 分 43 秒", WorkPanel.stats(ended, WorkPanel.Mode.Ended, m))
        assertEquals("消耗 111 点", WorkPanel.usageLabel("111 点"))
        assertNull(WorkPanel.usageLabel(null))
    }

    /** 在跑时有估算:步数、用时后面接估的总数;读屏那句只加步数,不带每秒变的时间;结束了回到原来的写法。 */
    @Test fun runningHeadCarriesTheEstimate() {
        val live = busy().copy(eta = EtaView(EtaShown(40, 1_200_000)))
        assertEquals("第 32 步/约 40 步 · 15 分 0 秒/约 20 分钟", WorkPanel.stripHeads(live, WorkPanel.Mode.Live, elapsedMs = 900_400L).first())
        assertEquals("正在比价 · 第 32 步，估计共 40 步", WorkPanel.summary(live, WorkPanel.Mode.Live))
        // 聊天、讲解不写估算;结束了只有原来那一种
        assertEquals(listOf("32 步 · 15 分 0 秒"), WorkPanel.stripHeads(busy(), WorkPanel.Mode.Live, elapsedMs = 900_400L))
        val ended = live.copy(status = ExchangeStatus.Done("好了", null), endedAt = 2L)
        val m = RunMetrics(runId = "r1", startedAtMs = 1, totalMs = 523_400L, steps = 51, shownSteps = 51, ended = true)
        assertEquals(listOf("51 步 · 8 分 43 秒"), WorkPanel.stripHeads(ended, WorkPanel.Mode.Ended, m))
        assertNull(WorkPanel.shownEta(ended, WorkPanel.Mode.Ended))
    }

    /** 吊顶内容区逐行:步骤用工具记下的短标题(没有才用模型的用意),和途中说明按时间排,最新的在最下面。 */
    @Test fun linesUseShortStepTitles() {
        val ex = Exchange(
            "充话费", listOf(
                StepRow(1, "看了支付宝", "", StepState.Ok, reason = "我先打开支付宝看看话费充值入口在哪里", at = 10L),
                StepRow(2, "", "", StepState.Ok, reason = "提交50元话费订单", at = 30L),
            ), ExchangeStatus.Working, live = true, startedAt = 1L,
            narrations = listOf("号码和50元面额都核对上了"), narrationTimes = listOf(20L),
        )
        val lines = WorkPanel.lines(ex)
        assertEquals(listOf("看了支付宝", "号码和50元面额都核对上了", "提交50元话费订单"), lines.map {
            when (it) {
                is WorkPanel.Line.Step -> WorkPanel.stepLabel(it.row)
                is WorkPanel.Line.Said -> it.text
                is WorkPanel.Line.Steer -> it.note.text
            }
        })
    }

    /** 头像下面:最后一轮结束了写结局(灰点),还在跑交给 ChatCopy.subtitle。 */
    @Test fun titleStatusAfterTheRoundEnds() {
        assertEquals("已完成" to ChatCopy.Tone.Done, WorkPanel.endedTitleStatus(busy(ExchangeStatus.Done("好", null))))
        assertEquals("已停止" to ChatCopy.Tone.Done, WorkPanel.endedTitleStatus(busy(ExchangeStatus.Cancelled())))
        assertNull(WorkPanel.endedTitleStatus(busy()))
        assertNull(WorkPanel.endedTitleStatus(null))
        // 决策卡上点了「暂停」的写「已暂停」,不写失败 / 已停止(0.7.1.2)
        assertEquals("已暂停" to ChatCopy.Tone.Done, WorkPanel.endedTitleStatus(busy(ExchangeStatus.Cancelled(paused = true))))
    }

    /** 断点续跑卡:写明停在第几步、等的是哪一问;重进对话从存下的一轮还原出同一问。 */
    @Test fun pausedRoundKeepsTheUnansweredQuestion() {
        val turn = ai.xianhuang.agent.core.agent.Turn("比价买手机", ai.xianhuang.agent.core.agent.Conversation.PAUSED_OUTCOME,
            ai.xianhuang.agent.core.agent.Conversation.PAUSED,
            interactions = listOf(Interaction("ask", "要哪一台?", listOf("vivo", "OPPO"), at = 30L)))
        val st = ChatViewModel.fromTurn(turn).status as ExchangeStatus.Cancelled
        assertTrue(st.paused)
        assertEquals("要哪一台?", st.question)
        assertFalse(st.active)
        val cp = PausedCheckpoint.of(busy(st).copy(live = false))!!
        assertEquals(32, cp.step)
        assertEquals("要哪一台?", cp.question)
        assertNull(PausedCheckpoint.of(busy(ExchangeStatus.Cancelled())))
    }

    @Test fun endedRoundRefillsRecentStepsFromRecord() {
        val ended = Exchange("x", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = "r", endedAt = 1L)
        assertTrue(WorkPanel.needsRecordedSteps(ended))
        assertFalse(WorkPanel.needsRecordedSteps(ended.copy(steps = listOf(StepRow(1, "点击", "", StepState.Ok)))))
        assertFalse(WorkPanel.needsRecordedSteps(busy()))
        assertFalse(WorkPanel.needsRecordedSteps(ended.copy(runId = null)))
        fun row(n: Int) = TimelineStep(n, "说$n", null, null, null, emptyList(), null, title = "做$n")
        val rows = WorkPanel.recordedRows(listOf(List(3) { row(it + 1) }, List(30) { row(it + 1) }), keep = 20)
        assertEquals(20, rows.size)
        assertEquals(33, rows.last().step)
        assertEquals("做30", rows.last().title)
        assertEquals("说30", rows.last().reason)
        assertTrue(WorkPanel.lines(ended.copy(steps = rows)).isNotEmpty())
        assertTrue(WorkPanel.recordedRows(emptyList()).isEmpty())
    }
}
