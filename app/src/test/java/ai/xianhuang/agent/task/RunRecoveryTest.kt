package ai.xianhuang.agent.task

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunRecords
import ai.xianhuang.agent.core.run.Channel
import ai.xianhuang.agent.core.run.ChannelInputSink
import ai.xianhuang.agent.core.run.ChannelPeer
import ai.xianhuang.agent.core.run.Delivery
import ai.xianhuang.agent.core.run.DeliveryRecord
import ai.xianhuang.agent.core.run.DeliveryState
import ai.xianhuang.agent.core.run.MemoryRunStore
import ai.xianhuang.agent.core.run.Outbox
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunPhase
import ai.xianhuang.agent.core.run.SendOutcome
import ai.xianhuang.agent.core.run.StoredRun
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RunRecoveryTest {
    @get:Rule val texts = ChineseTexts()

    @get:Rule val tmp = TemporaryFolder()

    private class RecordingChannel : Channel {
        val sent = mutableListOf<Delivery>()
        override val id = LocalChannel.ID
        override val confirms = true
        override fun start(sink: ChannelInputSink) = AutoCloseable { }
        override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome { sent += delivery; return SendOutcome.Delivered }
    }

    private object NoTriggers : TriggerOutcomes {
        override fun interrupted(key: String, reason: String) {}
        override fun delivered(key: String) {}
        override fun actionFailed(key: String, reason: String) {}
    }

    private inner class Rig(val scope: TestScope, records: RunRecords? = null) {
        val store = MemoryRunStore()
        val channel = RecordingChannel()
        val outbox = Outbox()
        val conversations = ConversationStore(tmp.newFolder())
        val recovery = RunRecovery(store, outbox, channel, NoTriggers, conversations, scope, records)
    }

    private fun run(id: String, phase: RunPhase = RunPhase.Running) = StoredRun(RunId(id), "thread-$id", "目标 $id", phase)

    // 中断时对话里补上落盘的已确认进度,通知仍只给短原因
    @Test fun interruptionIncludesPersistedProgressButNotificationStaysShort() = runTest(UnconfinedTestDispatcher()) {
        val events = listOf(
            RunEvent.Activity(1, 1, "act", "phone_calendar_bulk_insert", "日历"),
            RunEvent.Criteria(2, listOf("36 条日程都已保存"), emptyList(),
                progress = RunEvent.Progress("已加日程", 12, 36, "第 12 条")),
        )
        val records = object : RunRecords {
            override suspend fun summary(runId: String) = null
            override suspend fun events(runId: String) = events
        }
        val rig = Rig(this, records)
        rig.store.save(run("a").copy(recordId = "detail-a"))

        rig.recovery.recover()

        val outcome = rig.conversations.turns("thread-a").single().outcome
        assertEquals("任务中断了，可以重新发起。", outcome.lineSequence().first())
        assertTrue(outcome, "已确认进度:已加日程 · 12/36 · 第 12 条" in outcome)
        assertTrue((rig.channel.sent.single() as Delivery.Notice).text.length < 100)
    }

    // 补的那一轮记详细记录的编号(「查看过程」打得开);通知仍按中断提示的编号去重;记录没开起来的退回中断编号
    @Test fun interruptedTurnPointsAtItsRunRecord() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a").copy(recordId = "20261108-191325-0ucj2d"))
        rig.store.save(run("b"))

        rig.recovery.recover()

        assertEquals(listOf("20261108-191325-0ucj2d"), rig.conversations.turns("thread-a").map { it.runId })
        assertEquals(listOf("interrupted:b"), rig.conversations.turns("thread-b").map { it.runId })
        assertEquals(setOf("interrupted:a", "interrupted:b"), rig.channel.sent.map { it.id }.toSet())
    }

    // 升级前已经按旧编号补过的一轮,升级后不再补第二遍
    @Test fun turnWrittenWithOldIdIsNotWrittenAgain() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a", RunPhase.Interrupted).copy(recordId = "20261108-191325-0ucj2d"))
        rig.conversations.append("thread-a", Turn("目标 a", "任务中断了", "failed", runId = "interrupted:a"))

        rig.recovery.settleInterrupted()

        assertEquals(listOf("interrupted:a"), rig.conversations.turns("thread-a").map { it.runId })
    }

    // 进程被杀后 App 一启动(没有任何服务)就标中断并告知
    @Test fun appStartMarksUnfinishedRunsInterruptedAndTellsUser() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a"))
        rig.store.save(run("done", RunPhase.Ended))

        val interrupted = rig.recovery.recover()

        assertEquals(listOf(RunId("a")), interrupted.map { it.id })
        assertEquals(RunPhase.Interrupted, rig.store.get(RunId("a"))?.phase)
        assertEquals(RunPhase.Ended, rig.store.get(RunId("done"))?.phase)
        assertEquals(listOf("interrupted:a"), rig.channel.sent.map { it.id })
    }

    // App 启动和任务服务启动都触发:只告知一次,服务那次什么都不做
    @Test fun secondTriggerDoesNothing() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a"))

        rig.recovery.recover()
        // 之后又开了新运行,服务随后启动再调一次
        rig.store.save(run("b", RunPhase.Preparing))
        val second = rig.recovery.recover()

        assertTrue(second.isEmpty())
        assertEquals(RunPhase.Preparing, rig.store.get(RunId("b"))?.phase)
        assertEquals(listOf("interrupted:a"), rig.channel.sent.map { it.id })
    }

    // 回复已存没送达的:补送一次,再被触发也不会重复送
    @Test fun redeliversSavedReplyOnlyOnce() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a", RunPhase.Finishing).copy(reply = "结果", deliveryId = "d1"))

        rig.recovery.recover()
        rig.recovery.recover()

        assertEquals(listOf("d1"), rig.channel.sent.map { it.id })
        assertEquals(RunPhase.Ended, rig.store.get(RunId("a"))?.phase)
    }

    // 此刻在跑的运行不能被当成中断
    @Test fun liveRunsAreNotInterrupted() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("live"))
        rig.store.save(run("dead"))

        val interrupted = rig.recovery.recover(live = setOf(RunId("live")))

        assertEquals(listOf(RunId("dead")), interrupted.map { it.id })
        assertEquals(RunPhase.Running, rig.store.get(RunId("live"))?.phase)
        assertEquals(listOf("interrupted:dead"), rig.channel.sent.map { it.id })
    }

    // 任务服务被销毁时标了中断(进程还在):当场告知一次,之后再扫(下次启动)也不重复
    @Test fun runInterruptedByServiceDestroyIsToldExactlyOnce() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a"))
        rig.store.interruptUnfinished()

        rig.recovery.settleInterrupted()
        rig.recovery.settleInterrupted()
        rig.recovery.recover()

        assertEquals(listOf("interrupted:a"), rig.channel.sent.map { it.id })
        assertEquals(RunPhase.Interrupted, rig.store.get(RunId("a"))?.phase)
    }

    // 早就告知过的中断运行不再提示
    @Test fun alreadyToldRunIsNotToldAgain() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("old", RunPhase.Interrupted))
        rig.outbox.deliver(rig.channel, ChannelPeer(LocalChannel.ID, "phone-owner", "thread-old"),
            Delivery.Notice("interrupted:old", "thread-old", "旧提示"))
        rig.channel.sent.clear()

        rig.recovery.settleInterrupted()

        assertTrue(rig.channel.sent.isEmpty())
        assertTrue(rig.conversations.turns("thread-old").isEmpty())
    }

    // 中断写进对话记录,和失败的轮次同一套状态
    @Test fun interruptionIsWrittenIntoConversation() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a"))
        rig.store.interruptUnfinished()

        rig.recovery.settleInterrupted()
        rig.recovery.settleInterrupted()

        val turns = rig.conversations.turns("thread-a")
        assertEquals(1, turns.size)
        assertEquals("failed", turns.single().status)
        assertEquals("目标 a", turns.single().userText)
        assertEquals("任务中断了，可以重新发起。", turns.single().outcome)
    }

    // 0.6.8 起:用户发出这一轮时先存了进行中的轮;进程被杀后重启把它改成中断,原话、插话、来回都在,只有一轮
    @Test fun runningTurnBecomesInterruptedInsteadOfSecondTurn() = runTest(UnconfinedTestDispatcher()) {
        val events = listOf(RunEvent.Criteria(2, listOf("36 条日程都已保存"), emptyList(), progress = RunEvent.Progress("已加日程", 12, 36, "第 12 条")))
        val records = object : RunRecords {
            override suspend fun summary(runId: String) = null
            override suspend fun events(runId: String) = events
        }
        val rig = Rig(this, records)
        rig.conversations.append("thread-a", Turn("上一件", "好了", "succeeded", runId = "r0"))
        rig.store.save(run("a").copy(recordId = "20261108-191325-0ucj2d"))
        val ask = ai.xianhuang.agent.core.agent.Interaction("ask", "几点?", listOf("9 点"), answer = "9 点", at = 1, answeredAt = 2)
        rig.conversations.startTurn("thread-a", Turn("目标 a", "", "running", runKey = "a", at = 100))
        rig.conversations.updateRunning("thread-a", "a") { it.copy(runId = "20261108-191325-0ucj2d", steers = listOf("顺便加备注"), interactions = listOf(ask)) }
        // 进行中的轮不进上文和界面
        assertEquals(listOf("上一件"), rig.conversations.turns("thread-a").map { it.userText })

        rig.recovery.recover()
        rig.recovery.settleInterrupted()

        val turns = rig.conversations.turns("thread-a", includeRunning = true)
        assertEquals(listOf("上一件", "目标 a"), turns.map { it.userText })
        val t = turns.last()
        assertEquals("failed", t.status)
        assertEquals("20261108-191325-0ucj2d", t.runId)
        assertEquals("a", t.runKey)
        assertEquals(listOf("顺便加备注"), t.steers)
        assertEquals(listOf(ask), t.interactions)
        assertEquals(100L, t.at)
        assertTrue(t.endedAt > 0)
        assertTrue(t.outcome, t.outcome.startsWith("任务中断了，可以重新发起。") && "已加日程 · 12/36" in t.outcome)
        assertEquals(listOf("interrupted:a"), rig.channel.sent.map { it.id })
    }

    // 记录还没开起来就被杀:那条进行中的轮也改成中断,编号退回中断提示的编号
    @Test fun runningTurnWithoutRecordFallsBackToNoticeId() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("b"))
        rig.conversations.startTurn("thread-b", Turn("目标 b", "", "running", runKey = "b"))

        rig.recovery.recover()

        assertEquals(listOf("interrupted:b" to "failed"), rig.conversations.turns("thread-b", includeRunning = true).map { it.runId to it.status })
    }

    // 已经按旧编号补过一轮、又留着一条进行中的轮(不该有,兜底):去掉进行中的那条,只留一轮
    @Test fun leftoverRunningTurnIsDroppedWhenAlreadyWritten() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a", RunPhase.Interrupted).copy(recordId = "20261108-191325-0ucj2d"))
        rig.conversations.append("thread-a", Turn("目标 a", "任务中断了", "failed", runId = "20261108-191325-0ucj2d"))
        rig.conversations.startTurn("thread-a", Turn("目标 a", "", "running", runKey = "a"))

        rig.recovery.settleInterrupted()

        assertEquals(listOf("failed"), rig.conversations.turns("thread-a", includeRunning = true).map { it.status })
    }

    // 回复已存的运行:那一轮收尾时就写成结局了;还留着进行中的那条时按中断收掉,不留看不见的轮
    @Test fun runningTurnClosedWhenReplyWasSaved() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a", RunPhase.Finishing).copy(reply = "结果", deliveryId = "d1"))
        rig.conversations.startTurn("thread-a", Turn("目标 a", "", "running", runKey = "a"))

        rig.recovery.recover()

        assertEquals(listOf("failed"), rig.conversations.turns("thread-a", includeRunning = true).map { it.status })
    }

    // 送达账本只留最近几条有结果的记录:还没了结的运行善后时要查的回执不能被裁掉,否则重启后把结果不明的旧结果再发一遍
    @Test fun trimmedOutboxDoesNotMakeAnUncertainResultSendAgain() = runTest(UnconfinedTestDispatcher()) {
        val dir = tmp.newFolder()
        val runsFile = dir.resolve("runs.json")
        val outboxFile = dir.resolve("outbox.json")
        val conversations = ConversationStore(dir.resolve("conversations"))
        val peer = ChannelPeer(LocalChannel.ID, "phone-owner", "thread-a")
        val result = Delivery.Result("result:a", peer.threadId, "付款已完成")
        // 结果发到一半进程被杀
        FileRunStateStore(runsFile).save(run("a", RunPhase.Finishing).copy(reply = result.text, deliveryId = result.id))
        FileOutboxStore(outboxFile, maxEnded = 2).save(DeliveryRecord(peer, result, DeliveryState.Attempting))
        val channel = RecordingChannel()
        fun outboxStore() = FileOutboxStore(outboxFile, maxEnded = 2, kept = { RunRecovery.receiptsToKeep(FileRunStateStore(runsFile).all()) })
        fun restart(scope: TestScope) = RunRecovery(FileRunStateStore(runsFile), Outbox(outboxStore()), channel, NoTriggers, conversations, scope)

        // 第一次善后:结果不明,不重发,只发提示
        restart(this).recover()
        assertEquals(listOf("uncertain:result:a"), channel.sent.map { it.id })

        // 之后别的任务送出两条,账本只留两条有结果的记录
        val later = outboxStore()
        later.save(DeliveryRecord(peer, Delivery.Notice("later-1", "thread-b", "一"), DeliveryState.Delivered))
        later.save(DeliveryRecord(peer, Delivery.Notice("later-2", "thread-b", "二"), DeliveryState.Delivered))

        channel.sent.clear()
        restart(this).recover()
        assertEquals(emptyList<Delivery>(), channel.sent)
    }

    // 没有回复的旧运行:中断提示被裁掉后,不再发第二条「运行中断」
    @Test fun trimmedOutboxDoesNotTellAnInterruptedRunTwice() = runTest(UnconfinedTestDispatcher()) {
        val dir = tmp.newFolder()
        val runsFile = dir.resolve("runs.json")
        val outboxFile = dir.resolve("outbox.json")
        val conversations = ConversationStore(dir.resolve("conversations"))
        val peer = ChannelPeer(LocalChannel.ID, "phone-owner", "thread-b")
        FileRunStateStore(runsFile).save(run("b"))
        val channel = RecordingChannel()
        fun outboxStore() = FileOutboxStore(outboxFile, maxEnded = 1, kept = { RunRecovery.receiptsToKeep(FileRunStateStore(runsFile).all()) })
        fun restart(scope: TestScope) = RunRecovery(FileRunStateStore(runsFile), Outbox(outboxStore()), channel, NoTriggers, conversations, scope)

        restart(this).recover()
        assertEquals(listOf("interrupted:b"), channel.sent.map { it.id })

        outboxStore().save(DeliveryRecord(peer, Delivery.Notice("later", "thread-c", "一"), DeliveryState.Delivered))

        channel.sent.clear()
        restart(this).recover()
        assertEquals(emptyList<Delivery>(), channel.sent)
    }

    // 运行创建后对话被删过(代次加一),进程重启后经 RunRecovery 补写中断交代:过期运行不把已删的对话写回来
    @Test fun interruptedRunDoesNotReviveAConversationDeletedBeforeRestart() = runTest(UnconfinedTestDispatcher()) {
        val dir = tmp.newFolder()
        val thread = "thread-a"
        val first = ConversationStore(dir)
        first.append(thread, Turn("查天气", "晴", "succeeded"))
        first.startTurn(thread, Turn("查天气", "", ai.xianhuang.agent.core.agent.Conversation.RUNNING, runKey = "a"))
        first.delete(thread)
        val store = MemoryRunStore()
        // 删前的运行:账本里记的是删前的代次(旧的运行记录没有这一项,按 0 算)
        store.save(run("a").copy(goal = "查天气"))
        assertEquals(0L, store.get(RunId("a"))?.epoch)

        // 进程重启:恢复用新打开的 ConversationStore,只认盘上的代次,没有进程内墓碑
        val restarted = ConversationStore(dir)
        val channel = RecordingChannel()
        RunRecovery(store, Outbox(), channel, NoTriggers, restarted, this).recover()

        assertTrue(restarted.turns(thread, includeRunning = true).isEmpty())
        assertTrue(restarted.list().isEmpty())
        assertTrue(ConversationStore(dir).list().isEmpty())
        // 中断照常告知
        assertEquals(listOf("interrupted:a"), channel.sent.map { it.id })
    }

    /** 通知里的目标按单元截到 40 个:切点落在 emoji 中间时退一格,不以半个代理结尾。 */
    @Test fun theNotifiedGoalIsNotCutInsideAnEmoji() = runTest(UnconfinedTestDispatcher()) {
        val rig = Rig(this)
        rig.store.save(run("a").copy(goal = "字".repeat(39) + "🎉还有"))

        rig.recovery.recover()

        val text = (rig.channel.sent.single() as Delivery.Notice).text
        assertTrue(text, text.startsWith("字".repeat(39)))
        assertTrue(text, text.none { it.isSurrogate() })
    }
}
