package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.core.agent.Turn
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.1:上报后对话有新内容仍只提示「本机已上报过此对话」(用户 11-19 打车对话,74 步,0.7.0.3)。
 * 0.7.0.3 的指纹只看轮数和最后一轮的 runKey/runId/status/stageRuns 数/endedAt/liveKey,同一个运行里新增的步数不算进展。
 */
class ReportAgainReproTest {
    private val data = mutableMapOf<String, String>()
    private fun journal() = DeveloperReportJournal({ data[it] }, { key, value -> data[key] = value })
    private val run = "20261119-162600-abcdef"

    private fun reportAt(j: DeveloperReportJournal, progress: String, id: String = "dr-1") {
        assertNull(j.begin("a", "c", progress))
        j.confirm("a", "c", DevReport(id, "c", false, null))
    }

    /** 0.7.0.3 的指纹原样(用来说明根因:同一个运行里多了几十步,旧指纹一个字都不变)。 */
    private fun legacy0703(turns: List<Turn>, liveKey: String?): String {
        val last = turns.lastOrNull()
        return listOf(turns.size.toString(), last?.runKey.orEmpty(), last?.runId.orEmpty(), last?.status.orEmpty(),
            last?.stageRuns?.size?.toString().orEmpty(), last?.endedAt?.toString().orEmpty(), liveKey.orEmpty()).joinToString("|")
    }

    /** 根因复现:上报时任务在跑(轮询等司机接单),之后同一个运行里步数从 10 涨到 60,旧指纹判 Same。 */
    @Test fun rootCauseOldFingerprintIgnoresStepsInSameRun() {
        val atReport = listOf(Turn("打车", "", "running", runId = run, runKey = "k1", narrations = List(10) { "等待司机接单" }))
        val later = listOf(atReport[0].copy(narrations = List(60) { "等待司机接单" }))
        assertEquals(legacy0703(atReport, "k1"), legacy0703(later, "k1"))
        val j = journal()
        reportAt(j, legacy0703(atReport, "k1"))
        assertEquals(ReportAgain.Same, j.again("a", "c", legacy0703(later, "k1")))
    }

    /** 修后:上报时任务在跑,之后同一个运行里多了步数(运行记录变大),算新进展。 */
    @Test fun runningTaskGainsStepsInSameRun() {
        val t = Turn("打车", "", "running", runId = run, runKey = "k1")
        val j = journal()
        reportAt(j, ReportProgress.of(listOf(t), "k1", recordBytes = 10_000))
        // 只有运行记录变大(模型每一步都追加事件),对话文件一字未改
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", ReportProgress.of(listOf(t), "k1", recordBytes = 60_000)))
        // 过程说明多了几条
        assertEquals(ReportAgain.NewProgress, j.again("a", "c",
            ReportProgress.of(listOf(t.copy(narrations = listOf("等待司机接单"))), "k1", recordBytes = 10_000)))
        // 没变就仍是 Same
        assertEquals(ReportAgain.Same, j.again("a", "c", ReportProgress.of(listOf(t), "k1", recordBytes = 10_000)))
    }

    /** 上报时有进行中任务键,结束后键为空、轮变成结束:算新进展(不会卡在 Same)。 */
    @Test fun liveKeyAtReportThenFinished() {
        val running = Turn("打车", "", "running", runId = run, runKey = "k1")
        val j = journal()
        reportAt(j, ReportProgress.of(listOf(running), "k1", 100))
        val done = running.copy(status = "succeeded", outcome = "已叫到车", endedAt = 5)
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", ReportProgress.of(listOf(done), null, 100)))
    }

    /** 上报后新增一轮。 */
    @Test fun newTurnAfterReport() {
        val t1 = Turn("打车", "ok", "succeeded", runId = run, runKey = "k1", endedAt = 1)
        val j = journal()
        reportAt(j, ReportProgress.of(listOf(t1), null, 100))
        val t2 = Turn("多少钱", "6 元", "succeeded", runId = "20261119-163000-abcdef", runKey = "k2", endedAt = 2)
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", ReportProgress.of(listOf(t1, t2), null, 200)))
        assertNull(j.begin("a", "c", ReportProgress.of(listOf(t1, t2), null, 200)))
        assertNull(j.confirmed("a", "c"))
        assertEquals("dr-1", j.latest("a", "c")?.reportId)
    }

    /** 跟进的阶段运行只记在最早那一轮上:它不是最后一轮时,新增阶段也算新进展(0.7.0.3 看不到)。 */
    @Test fun followupStageOnEarlierTurn() {
        val t1 = Turn("打车", "ok", "succeeded", runId = run, runKey = "k1", endedAt = 1)
        val t2 = Turn("多少钱", "6 元", "succeeded", runId = "20261119-163000-abcdef", runKey = "k2", endedAt = 2)
        val j = journal()
        reportAt(j, ReportProgress.of(listOf(t1, t2), null))
        val later = listOf(t1.copy(stageRuns = listOf("20261119-163300-zzzzzz")), t2)
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", ReportProgress.of(later, null)))
        assertEquals(legacy0703(listOf(t1, t2), null), legacy0703(later, null))
    }

    /** 一轮里多了一次和用户的来回(问答、接手)也算新进展。 */
    @Test fun newInteractionInSameTurn() {
        val t = Turn("打车", "", "running", runId = run, runKey = "k1")
        val j = journal()
        reportAt(j, ReportProgress.of(listOf(t), "k1"))
        val later = t.copy(interactions = listOf(Interaction("ask", "选哪个车型?", listOf("快车", "特惠"), "特惠")))
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", ReportProgress.of(listOf(later), "k1")))
    }

    /** 旧版(0.7.0.3 之前)记录没有指纹:Unknown,允许再报,换新 clientKey、旧的归档。 */
    @Test fun legacyRecordWithoutFingerprint() {
        val j = journal()
        val old = j.clientKey("a", "c")
        j.confirm("a", "c", DevReport("dr-old", "c", true, null))
        val p = ReportProgress.of(listOf(Turn("hi", "ok", "succeeded", runKey = "k1")), null)
        assertEquals(ReportAgain.Unknown, j.again("a", "c", p))
        assertNull(j.begin("a", "c", p))
        assertNotEquals(old, j.clientKey("a", "c"))
        assertEquals("dr-old", j.latest("a", "c")?.reportId)
    }

    /** 0.7.0.3 记下的旧格式指纹:升到 v2 后一定不同,判新进展(最多多给一次再报,不会卡死)。 */
    @Test fun fingerprintFrom0703IsNotSameAfterUpgrade() {
        val turns = listOf(Turn("hi", "ok", "succeeded", runKey = "k1", endedAt = 1))
        val j = journal()
        reportAt(j, legacy0703(turns, null))
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", ReportProgress.of(turns, null)))
    }

    /** 没有新内容但用户确认「再报一次」:作为新的一条,换新 clientKey、清回执,旧的归档进 history,之后可重试。 */
    @Test fun forcedReportWithoutNewProgress() {
        val p = ReportProgress.of(listOf(Turn("hi", "ok", "succeeded", runKey = "k1", endedAt = 1)), null, 100)
        val j = journal()
        assertNull(j.begin("a", "c", p))
        val k1 = j.clientKey("a", "c")
        j.saveReceipt("a", "c", "r1")
        j.confirm("a", "c", DevReport("dr-1", "c", false, "r1"))
        assertEquals(ReportAgain.Same, j.again("a", "c", p))
        // 不强制:原样返回旧结果
        assertEquals("dr-1", j.begin("a", "c", p)?.reportId)
        assertEquals(k1, j.clientKey("a", "c"))
        // 强制:新的一条
        assertNull(j.begin("a", "c", p, force = true))
        val k2 = j.clientKey("a", "c")
        assertNotEquals(k1, k2)
        assertNull(j.receipt("a", "c"))
        assertNull(j.confirmed("a", "c"))
        assertEquals("dr-1", j.latest("a", "c")?.reportId)
        val history = Json.parseToJsonElement(data.values.single()).jsonObject["history"]!!.jsonArray
        assertEquals("dr-1", history.single().jsonObject["reportId"]!!.jsonPrimitive.content)
        // 中途失败后重试:界面看到的是 NewProgress(不再拦),沿用同一新键
        assertEquals(ReportAgain.NewProgress, j.again("a", "c", p))
        assertNull(j.begin("a", "c", p, force = true))
        assertEquals(k2, j.clientKey("a", "c"))
        j.confirm("a", "c", DevReport("dr-2", "c", false, null))
        assertEquals("dr-2", j.latest("a", "c")?.reportId)
        assertEquals(ReportAgain.Same, j.again("a", "c", p))
    }

    /** 运行记录大小按真实文件算,只认合法记录编号,同一编号不重复计。 */
    @Test fun recordBytesReadsEventFiles() {
        val dir = Files.createTempDirectory("runs").toFile()
        try {
            File(dir, run).mkdirs()
            val events = File(dir, "$run/events.jsonl")
            events.writeText("{\"type\":\"step\"}\n")
            val before = ReportProgress.recordBytes(dir, listOf(run, run, "../etc", "missing-id"))
            assertEquals(events.length(), before)
            events.appendText("{\"type\":\"step\"}\n")
            assertTrue(ReportProgress.recordBytes(dir, listOf(run)) > before)
        } finally { dir.deleteRecursively() }
    }

    /** 改名、置顶、路书分享这类不算进展:指纹不变。 */
    @Test fun shareStateIsNotProgress() {
        val t = Turn("hi", "ok", "succeeded", runId = run, runKey = "k1", endedAt = 1)
        assertEquals(ReportProgress.of(listOf(t), null, 5), ReportProgress.of(listOf(t.copy(shareState = "shared", shareId = "s")), null, 5))
    }
}
