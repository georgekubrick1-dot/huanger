package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.CyclePhaseKind
import ai.xianhuang.agent.core.agenda.CyclePredictionWindow
import ai.xianhuang.agent.core.agenda.CyclePrivacyMode
import ai.xianhuang.agent.core.agenda.InboxProposal
import ai.xianhuang.agent.core.agenda.ProposalChannel
import ai.xianhuang.agent.core.agenda.ProposalState
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperAgendaStoreTest {
    @Test fun persistsAndIsolatesDataAcrossAccountSwitches() {
        val dir = Files.createTempDirectory("super-agenda-test").toFile()
        try {
            val file = File(dir, SuperAgendaStore.FILE)
            val store = SuperAgendaStore(file, initialAccountId = "acc-alice")

            store.logPeriodStart(LocalDate.of(2026, 11, 1), note = "Alice record")
            store.setCyclePrivacy(CyclePrivacyMode.Discreet)
            store.mergeProposals(
                listOf(
                    InboxProposal(
                        id = "p1",
                        dedupKey = "n1@1000",
                        title = "明天下午产品评审",
                        channel = ProposalChannel.DingTalk,
                    ),
                ),
            )
            store.hideSystemEvent("sys:10:999")

            assertEquals(1, store.current().cycle.records.size)
            assertEquals(CyclePrivacyMode.Discreet, store.current().cycle.privacy)
            assertEquals(1, store.current().proposals.size)

            // 切换到账号 Bob:Alice 数据封存,Bob 看到干净初始态
            store.switchAccount("acc-bob")
            assertTrue(store.current().cycle.records.isEmpty())
            assertTrue(store.current().proposals.isEmpty())
            assertTrue(store.current().hiddenSystemEventKeys.isEmpty())
            assertEquals(CyclePrivacyMode.Full, store.current().cycle.privacy)

            store.saveExternalCycleSync(
                "美柚",
                listOf(CyclePredictionWindow("2026-12-01", "2026-12-05", CyclePhaseKind.PredictedPeriod)),
            )
            assertEquals("美柚", store.current().cycle.lastSyncedApp)

            // 切回 Alice:解封恢复 Alice 的生理记录、隐私设置、待确认提案与隐藏事件
            store.switchAccount("acc-alice")
            assertEquals(1, store.current().cycle.records.size)
            assertEquals("2026-11-01", store.current().cycle.records.single().startDate)
            assertEquals(CyclePrivacyMode.Discreet, store.current().cycle.privacy)
            assertEquals(1, store.current().proposals.size)
            assertTrue("sys:10:999" in store.current().hiddenSystemEventKeys)

            // 重启进程重新加载磁盘仍一致
            val reloaded = SuperAgendaStore(file, initialAccountId = "acc-alice")
            assertEquals(1, reloaded.current().cycle.records.size)
            assertEquals(1, reloaded.current().proposals.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun proposalStateTransitionRecordsHandledKeyAndPreventsReMerge() {
        val dir = Files.createTempDirectory("super-agenda-prop").toFile()
        try {
            val store = SuperAgendaStore(File(dir, SuperAgendaStore.FILE), initialAccountId = "u1")
            val proposal = InboxProposal(
                id = "p9",
                dedupKey = "k9@2000",
                title = "周三飞书对齐会",
                channel = ProposalChannel.Feishu,
            )
            store.mergeProposals(listOf(proposal))
            assertEquals(1, store.current().proposals.size)

            val resolved = store.markProposalState("p9", ProposalState.Accepted)
            assertNotNull(resolved)
            assertEquals(ProposalState.Accepted, resolved!!.state)
            assertTrue(store.current().proposals.isEmpty())
            assertTrue("k9@2000" in store.current().handledDedupKeys)

            // 同一 dedupKey 再次流入不会重新出现
            store.mergeProposals(listOf(proposal))
            assertTrue(store.current().proposals.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun periodStartMergesAdjacentWithinThreeDaysAndLogsPeriodEnd() {
        val dir = Files.createTempDirectory("super-agenda-cycle").toFile()
        try {
            val store = SuperAgendaStore(File(dir, SuperAgendaStore.FILE), initialAccountId = "u1")
            store.logPeriodStart(LocalDate.of(2026, 11, 10))
            store.logPeriodStart(LocalDate.of(2026, 11, 11))
            assertEquals(1, store.current().cycle.records.size)
            assertEquals("2026-11-11", store.current().cycle.records.single().startDate)

            store.logPeriodEnd(LocalDate.of(2026, 11, 15))
            assertEquals("2026-11-15", store.current().cycle.records.single().endDate)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun huangerOnboardingBubbleLoopCompletesOnlyAfterScheduleCreationFromAgendaFlow() {
        val dir = Files.createTempDirectory("super-agenda-bubble").toFile()
        try {
            val file = File(dir, SuperAgendaStore.FILE)
            val store = SuperAgendaStore(file, initialAccountId = "u1")

            assertFalse(store.current().huangerLoopCompleted)
            assertNull(store.current().huangerBubblePendingSinceMs)

            // 未从日程页点晃儿时直接创建日程,不触发日程页引导闭环收口
            assertFalse(store.onHuangerCreatedScheduleItem())
            assertFalse(store.current().huangerLoopCompleted)

            // 用户在日程页点击晃儿气泡/底部晃儿跳回对话页 -> 记录起点时刻
            store.markHuangerLoopStarted(nowMs = 1_000L)
            assertEquals(1_000L, store.current().huangerBubblePendingSinceMs)
            assertFalse(store.current().huangerLoopCompleted)

            // 本机收件箱 local-inbox 项不算晃儿对话创建
            val localOnly = listOf(
                AgendaItem(id = "i1", threadId = "local-inbox", title = "评审会", createdAtMs = 1_500L),
            )
            assertFalse(store.reconcileHuangerLoopWithAgenda(localOnly))
            assertFalse(store.current().huangerLoopCompleted)

            // 晃儿创建了一条日程/定时任务 -> 闭环永久完成并持久化
            assertTrue(store.onHuangerCreatedScheduleItem())
            assertTrue(store.current().huangerLoopCompleted)
            assertNull(store.current().huangerBubblePendingSinceMs)

            // 重启重新加载仍保持已完成,不再打扰;切换新账号则独立引导
            val reloaded = SuperAgendaStore(file, initialAccountId = "u1")
            assertTrue(reloaded.current().huangerLoopCompleted)

            reloaded.switchAccount("u2")
            assertFalse(reloaded.current().huangerLoopCompleted)
            reloaded.markHuangerLoopStarted(nowMs = 2_000L)
            val huangerItem = listOf(
                AgendaItem(id = "a1", threadId = "conv-99", title = "明早喝水", createdAtMs = 2_500L),
            )
            assertTrue(reloaded.reconcileHuangerLoopWithAgenda(huangerItem))
            assertTrue(reloaded.current().huangerLoopCompleted)
        } finally {
            dir.deleteRecursively()
        }
    }
}
