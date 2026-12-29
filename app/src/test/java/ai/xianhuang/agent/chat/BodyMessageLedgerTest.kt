package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BodyMessageLedgerTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun message(id: String, at: Long = 10, seq: Long = 1, author: String = "assistant") =
        BodyMessage(id, at, seq, "c", "producer-not-record-directory", "progress", "text-$id", author)

    @Test fun firstPublicationWinsAcrossReplayAndReopen() {
        val file = File(tmp.newFolder(), "c.body")
        val ledger = BodyMessageLedger(file)
        val original = message("one")
        assertTrue(ledger.append(listOf(original)))
        assertFalse(ledger.append(listOf(original.copy(text = "changed", atMs = 100))))
        assertEquals(listOf(original), BodyMessageLedger(file).read())
    }

    @Test fun hiddenBothAuthorsDoNotResurrectFromReplayOrRestore() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        store.append("c", Turn("原始任务", "结果", "succeeded", runKey = "run"))
        store.appendBody("c", listOf(message("assistant"), message("user", author = "user")))
        val backup = store.sidecars("c")
        store.hideBody("c", "assistant")
        store.hideBody("c", "user")
        store.appendBody("c", listOf(message("assistant"), message("user", author = "user")))
        store.importSidecars("c", backup, replace = true)
        assertFalse(ConversationStore(dir).bodyMessages("c").any { it.eventId in setOf("assistant", "user") })
        assertEquals("原始任务", store.turns("c").single().userText)
        assertEquals("结果", store.turns("c").single().outcome)
    }

    @Test fun lateAndSameTimeMessagesHaveStableOrder() {
        val file = File(tmp.newFolder(), "c.body")
        val ledger = BodyMessageLedger(file)
        ledger.append(listOf(message("z", 20, 2), message("b", 20, 1)))
        ledger.append(listOf(message("late", 5), message("a", 20, 1)))
        assertEquals(listOf("late", "a", "b", "z"), BodyMessageLedger(file).read().map { it.eventId })
    }

    @Test fun concurrentInstancesNeverLoseMessagesOrTombstones() {
        val file = File(tmp.newFolder(), "c.body")
        val pool = Executors.newFixedThreadPool(6)
        val tasks = (0 until 100).map { i -> pool.submit {
            val ledger = BodyMessageLedger(file)
            ledger.append(listOf(message("$i", seq = i.toLong())))
            if (i % 2 == 0) ledger.hide("$i")
        } }
        tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(50, BodyMessageLedger(file).read().size)
        assertTrue(BodyMessageLedger(file).read().all { it.eventId.toInt() % 2 == 1 })
    }

    @Test fun conversationIsolationAndDeletionLifecycle() {
        var account: String? = "alice"
        val dir = tmp.newFolder()
        val store = ConversationStore(dir) { account }
        store.append("c", Turn("task", "", "running", runKey = "run"))
        store.publishBody(RunEvent.BodyMessage(5, "one", 1, "c", "run", "progress", "published"))
        account = "bob"
        assertTrue(store.bodyMessages("c").isEmpty())
        assertFalse(store.hideBody("c", "one"))
        assertFalse(store.appendBody("c", listOf(message("foreign"))))
        account = "alice"
        store.delete("c")
        assertFalse(File(dir, "c.body").exists())
        assertFalse(store.appendBody("c", listOf(message("late"))))
    }

    @Test fun bodyModeMarkerPreventsLegacyTerminalRaceEvenAfterDeletingEveryMessage() {
        val store = ConversationStore(tmp.newFolder())
        store.startTurn("c", Turn("task", "", "running", runKey = "producer", at = 1))
        store.beginBodyRun("c", "producer")
        store.finishTurn("c", "producer", Turn("task", "result", "succeeded", runKey = "producer", at = 1, endedAt = 9))
        assertEquals(listOf("task"), store.bodyMessages("c").map { it.text })
        store.publishBody(RunEvent.BodyMessage(9, "result", 1, "c", "producer", "result", "result"))
        store.hideBody("c", "result")
        assertEquals(listOf("task"), store.bodyMessages("c").map { it.text })
    }

    @Test fun modernRunningUserMessagesSurviveCompletionAndHide() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val turn = Turn("task", "", "running", runKey = "run", at = 1,
            interactions = listOf(
                ai.xianhuang.agent.core.agent.Interaction("steer", answer = "补充原话", at = 2),
                ai.xianhuang.agent.core.agent.Interaction("ask", "先看什么", answer = "配送时间", at = 3, answeredAt = 4)))
        store.startTurn("c", turn)
        store.beginBodyRun("c", "run")
        assertEquals(listOf("task", "补充原话", "配送时间"), store.bodyMessages("c").map { it.text })
        store.hideBody("c", "run:answer-0")
        store.finishTurn("c", "run", turn.copy(status = "succeeded", outcome = "done", endedAt = 9))
        assertEquals(listOf("task", "补充原话"), ConversationStore(dir).bodyMessages("c").map { it.text })
        assertEquals("配送时间", store.turns("c").single().interactions.last().answer)
    }

    @Test fun recordedEventsRebuildWithoutDuplicateOrTombstoneResurrection() {
        val dir = tmp.newFolder()
        val event = RunEvent.BodyMessage(3, "fixed", 1, "c", "producer", "progress", "已发布")
        val files = tmp.newFolder()
        fun runs() = ai.xianhuang.agent.record.RunStore(files, { null }, 30, { 1000L }, { it })
        val handle = runs().open("task")
        handle.event(event)
        handle.close()
        val recordDirectory = handle.runId
        assertNotEquals("producer", recordDirectory)
        val reader: (String) -> List<RunEvent> = { recordId ->
            assertEquals(recordDirectory, recordId)
            runs().events(recordId)
        }
        val store = ConversationStore(dir, readRunEvents = reader)
        store.append("c", Turn("task", "done", "succeeded", runKey = "producer", runId = recordDirectory, at = 1))
        assertEquals(1, store.bodyMessages("c").count { it.eventId == "fixed" })
        assertEquals(1, ConversationStore(dir, readRunEvents = reader).bodyMessages("c").count { it.eventId == "fixed" })
        store.hideBody("c", "fixed")
        assertFalse(ConversationStore(dir, readRunEvents = reader).bodyMessages("c").any { it.eventId == "fixed" })
    }

    /**
     * XH2-012:定时提醒那一轮存下触发时刻和「定时」标记,按触发时刻排在用户打车那一轮之后,不冒充用户气泡。
     * 0.6.15 合并按用户定的 C6 方案 A 改断言:原来断言灰字系统行(AUTHOR_SCHEDULED),现在和定时任务一样是「晃儿帮你主动跟进」胶囊(FOLLOWUP_AUTHOR)。
     */
    @Test fun scheduledTurnIsSystemLineAtTriggerTime() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        store.append("c", Turn("打车去接豆豆", "车已经在路上了", "succeeded", runKey = "taxi", at = 10, endedAt = 40,
            interactions = listOf(ai.xianhuang.agent.core.agent.Interaction("ask", "是否需要现在打车?", answer = "现在打车", at = 20, answeredAt = 30))))
        store.append("c", Turn("提醒出门上车", "该出门了", "succeeded", runId = "reminder:k", at = 100, endedAt = 100, scheduled = true, systemNote = "按计划：该出门了"))
        // 没记跟进说明的定时轮(合并前的开发包写下的)也是胶囊,用原话当说明
        store.append("c", Turn("喝水", "喝水了", "succeeded", runId = "reminder:w", at = 200, endedAt = 200, scheduled = true))
        val reopened = ConversationStore(dir)
        assertEquals(listOf(false, true, true), reopened.turns("c").map { it.scheduled })
        val body = reopened.bodyMessages("c")
        assertEquals(listOf("打车去接豆豆", "现在打车", "车已经在路上了", "按计划：该出门了", "该出门了", "喝水", "喝水了"), body.map { it.text })
        assertEquals(FOLLOWUP_AUTHOR, body.first { it.text == "按计划：该出门了" }.author)
        assertEquals(FOLLOWUP_AUTHOR, body.first { it.text == "喝水" }.author)
        assertTrue(body.none { it.author == "user" && (it.text == "提醒出门上车" || it.text == "喝水") })
    }

    @Test fun legacyFallbackIdentityIgnoresChangedOutcome() {
        val original = Turn("task", "first", "succeeded", at = 1)
        val before = legacyBodyMessages("c", original, false)
        val after = legacyBodyMessages("c", original.copy(outcome = "corrected"), false)
        assertEquals(before.map { it.eventId }, after.map { it.eventId })
    }

    @Test fun completedLegacyMigrationDoesNotRepeatOrFreezeStreaming() {
        val store = ConversationStore(tmp.newFolder())
        store.startTurn("c", Turn("task", "", "running", runKey = "run", at = 1))
        assertEquals(listOf("task"), store.bodyMessages("c").map { it.text })
        store.finishTurn("c", "run", Turn("task", "result", "succeeded", runKey = "run", at = 1, endedAt = 9,
            replies = listOf("reply"), replyTimes = listOf(4)))
        val first = store.bodyMessages("c")
        assertEquals(listOf("task", "reply", "result"), first.map { it.text })
        assertEquals(first, store.bodyMessages("c"))
        store.hideBody("c", "run:reply-0")
        assertFalse(store.bodyMessages("c").any { it.text == "reply" })
    }

    /** 晃儿替用户发起的一轮:开头那条是弱化的跟进行,不是用户气泡,也不带内部指令原文。 */
    @Test fun followupTurnShowsTheNoteNotTheInternalPrompt() {
        val turn = ai.xianhuang.agent.core.agent.Turn("Look-only follow-up of the 黄焖鸡 order", "骑手快到了", "succeeded",
            runKey = "k", at = 10, endedAt = 20, systemNote = "查看「黄焖鸡」的外卖进度")
        val first = legacyBodyMessages("c", turn, false).first()
        assertEquals(FOLLOWUP_AUTHOR, first.author)
        assertEquals("查看「黄焖鸡」的外卖进度", first.text)
        assertTrue(legacyBodyMessages("c", turn, false).none { "Look-only" in it.text })
        val user = legacyBodyMessages("c", turn.copy(systemNote = null), false).first()
        assertEquals("user", user.author)
    }
}
