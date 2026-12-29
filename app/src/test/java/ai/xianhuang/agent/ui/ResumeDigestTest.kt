package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 「从断点继续」那条消息下面的摘要:做过什么、断在哪儿、为什么(0.7.3.21)。只显示,发出去的话照旧只有原话。 */
class ResumeDigestTest {
    private val prefix = "从断点继续："
    private val before = UiText.source
    @Before fun texts() { UiText.source = ResFileTexts.english }
    @After fun restore() { UiText.source = before }

    private val goal = "去淘宝闪购点常点的牛肉粿条"
    private fun row(n: Int, title: String, said: String = "") = StepRow(n, title, "", StepState.Ok, said)
    private fun ex(status: ExchangeStatus, steps: List<StepRow> = emptyList(), g: String = goal, run: String? = "r1", start: Long = 100, end: Long = 200) =
        Exchange(g, steps, status, live = false, runId = run, lastStep = steps.maxOfOrNull { it.step } ?: 0, startedAt = start, endedAt = end)
    private val five = listOf(row(1, "打开 App · 淘宝"), row(2, "点击按钮 · 闪购"), row(3, "输入文字 · 牛肉粿条"), row(4, "点击按钮 · 搜索"), row(5, "点击按钮 · 加入购物车"))

    @Test fun saysWhatWasDoneWhereItBrokeAndWhy() {
        val d = ResumeDigest.of(ex(ExchangeStatus.Failed("网络断了，连不上。请稍后再试。\n已经停下,停止前做了这些:"), five))
        assertEquals(listOf("点击按钮 · 闪购", "输入文字 · 牛肉粿条", "点击按钮 · 搜索"), d.done)
        assertTrue(d.more)
        assertEquals(5, d.step)
        assertEquals("点击按钮 · 加入购物车", d.at)
        assertEquals("网络断了，连不上。", d.why)
    }

    @Test fun sameToolStepsAreToldApartByTheirPurpose() {
        val t = "操作手机 · 系统命令"
        val d = ResumeDigest.of(ex(ExchangeStatus.Cancelled(), listOf(row(1, t, "看开机时长"), row(2, t, "看存储空间"), row(3, t, "看内存"))))
        assertEquals(listOf("看开机时长", "看存储空间"), d.done)
        assertEquals("看内存", d.at)
        assertFalse(d.more)
        assertNull(d.why)
    }

    /** 真机 12-28:重开对话后从运行记录读,用意在调用参数里,不能又都写成「操作手机 · 系统命令」。 */
    @Test fun recordedStepsKeepThePurposeWrittenInTheCall() {
        fun reply(n: Int, text: String, args: String) = RunEvent.ModelReply(n * 10L, n, text, "phone_system_command", args, null, null, null)
        fun act(n: Int) = RunEvent.Activity(atMs = n * 10L + 1, step = n, kind = "act", label = "phone_system_command", effect = "dispatched")
        val rows = ChatViewModel.digestRows(listOf(
            reply(1, "我会把这几条命令一条一条地运行", """{"command":"uptime","reason":"看开机时长"}"""), act(1),
            reply(2, "", """{"command":"df","reason":"看存储空间"}"""), act(2),
            reply(3, "看内存", """{"command":"free"}"""), act(3),
        ))
        val d = ResumeDigest.of(ex(ExchangeStatus.Cancelled(), rows))
        assertEquals(listOf("看开机时长", "看存储空间"), d.done)
        assertEquals("看内存", d.at)
        assertEquals(3, d.step)
    }

    @Test fun summaryNeverGoesIntoTheSentText() {
        val e = ex(ExchangeStatus.Cancelled(), listOf(row(1, "点击按钮 · 去结算", "必须用免密支付直接扣款")))
        assertEquals(prefix + goal, ResumeRequest.text(e) { prefix + it })
    }

    @Test fun nothingDoneAndPausedQuestion() {
        val d = ResumeDigest.of(ex(ExchangeStatus.Failed("Network is down. Retry later")))
        assertTrue(d.done.isEmpty()); assertNull(d.at); assertEquals("Network is down.", d.why)
        assertEquals("选哪家？", ResumeDigest.of(ex(ExchangeStatus.Cancelled(paused = true, question = "选哪家？\nA 店"), five)).asked)
    }

    @Test fun chainTakesTheSameTaskBeforeThisMessageOnly() {
        val other = ex(ExchangeStatus.Cancelled(), five, g = "查天气", run = "r0", start = 1, end = 50)
        val a = ex(ExchangeStatus.Cancelled(), five)
        val b = ex(ExchangeStatus.Failed("断网了"), g = prefix + goal, run = "r2", start = 300, end = 400)
        val self = ex(ExchangeStatus.Cancelled(), five, g = prefix + goal, run = "r3", start = 500, end = 600)
        val all = listOf(other, a, b, self)
        assertEquals(listOf(a), ResumeDigest.chain(prefix + goal, 300, "r2", all, prefix))
        val c = ResumeDigest.chain(prefix + goal, 500, "r3", all, prefix)
        assertEquals(listOf(a, b), c)
        // 续的那一次一开始就断网:仍说得出更早那轮做到哪儿,原因写最近一次的
        val d = ResumeDigest.of(c)
        assertEquals(5, d.step); assertEquals("断网了", d.why)
        // 普通的一句话、还在跑的这一轮都不算
        assertTrue(ResumeDigest.chain(goal, 500, "r3", all, prefix).isEmpty())
        val live = ex(ExchangeStatus.Working, five, g = prefix + goal, run = null, start = 299, end = 0)
        assertEquals(listOf(a), ResumeDigest.chain(prefix + goal, 300, "r2", listOf(a, live), prefix))
    }

    @Test fun longTextIsCutWithoutBreakingEmoji() {
        assertEquals("😀".repeat(80) + "…", ResumeDigest.of(ex(ExchangeStatus.Failed("😀".repeat(200)))).why)
    }

    private fun said(t: String, new: Boolean) = ai.xianhuang.agent.core.agent.Interaction("steer", answer = t, at = 1,
        messageId = t, state = ai.xianhuang.agent.core.agent.Conversation.STEER_NEW.takeIf { new })
    private val us = "把us 1x的热点建一个组，大于1x的热点建一个组"
    private val cn = "设置中国大陆的app访问控制不走vpn"

    /** 真机 12-28(9f678d83):前一件做完后中途换成另一件、断在后一件,续跑两次都只写开头那句。 */
    @Test fun resumeNamesTheTaskThatWasActuallyInterrupted() {
        val first = ex(ExchangeStatus.Done("已设置", null), g = "设置fazhiplus.com所有连接都走直连flclash", run = "r0", start = 1, end = 50)
        val a = ex(ExchangeStatus.Failed("任务中断了"), five, g = us).copy(interactions = listOf(said(cn, new = true),
            ai.xianhuang.agent.core.agent.Interaction("ask", question = "还要继续核对吗？", options = listOf("继续核对"), answer = "继续核对", at = 2)))
        val b = ex(ExchangeStatus.Failed("断网了"), g = prefix + us, run = "r2", start = 300, end = 400)
        val asks = ResumeAsks.of(listOf(a, b), prefix)
        assertEquals(ResumeAsks(cn, listOf(us), emptyList()), asks)
        val all = listOf(first, a, b)
        assertNull(ResumeAsks.title(all, 0, prefix))
        for (i in 1..2) assertEquals(WorkPanel.goalHead(cn, 18), ResumeAsks.title(all, i, prefix))
        // 展开的工作进度里「你说」那一行同一个写法
        val g = WorkPanel.group(all, 2, topicStarts = listOf(0), resumePrefix = prefix)!!
        assertEquals(prefix + cn, g.shown.steers.first { it.id == "turn-goal-2" }.text)
        // 发出去的话不变:两轮照旧认得出是同一件事,要求由 core 带给模型
        assertEquals(prefix + us, ResumeRequest.text(b) { prefix + it })
    }

    @Test fun laterWordsThatAreNotAnotherTaskAreListedNotPromoted() {
        val a = ex(ExchangeStatus.Cancelled(), five).copy(interactions = listOf(said("备注果条少一点", new = false)))
        assertEquals(ResumeAsks(goal, emptyList(), listOf("备注果条少一点")), ResumeAsks.of(listOf(a), prefix))
        assertNull("没换事、也不是续跑:照旧用话题名", ResumeAsks.title(listOf(a), 0, prefix))
        val b = a.copy(interactions = listOf(said("查明天天气", true), said("改成后天", false)))
        assertEquals(ResumeAsks("查明天天气", listOf(goal), listOf("改成后天")), ResumeAsks.of(listOf(b), prefix))
    }
}
