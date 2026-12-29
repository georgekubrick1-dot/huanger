package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSummary
import ai.xianhuang.agent.core.remote.RemoteTask
import ai.xianhuang.agent.core.remote.RunExportLookup
import ai.xianhuang.agent.core.remote.RunRecordExport
import ai.xianhuang.agent.record.RunStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RemoteRunExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2"
    private val runId = "20261130-120000-abc123"
    private val conversation = "mcp-11111111-1111-1111-1111-111111111111"

    private val index = object : RemoteRunIndex {
        val tasks = LinkedHashMap<String, RemoteTask>()
        val runs = LinkedHashMap<String, String>()
        override fun task(id: String) = tasks[id]
        override fun rememberedRunId(taskId: String) = runs[taskId]
        override fun taskForRun(runId: String) = runs.entries.firstOrNull { it.value == runId }?.key?.let { tasks[it] }
    }

    private val files by lazy { tmp.root.resolve("files") }
    private val export by lazy { RemoteRunExport(index) { RunStore(files, { null }, 30, { 1L }, { it }) } }

    private fun writeRun() {
        val dir = File(files, "runs/$runId").apply { mkdirs() }
        File(dir, "run.json").writeText(RunEvent.json.encodeToString(RunSummary.serializer(),
            RunSummary(runId, "goal", startedAtMs = 1, origin = "mcp")))
        File(dir, "events.jsonl").writeText(listOf(
            RunEvent.TaskStarted(1, "goal", "m", origin = "mcp"),
            RunEvent.Observed(2, 1, "screen $key"),
            RunEvent.State(3, "playway_learn", "skipped:slot_mismatch"),
        ).joinToString("\n") { RunEvent.encode(it) } + "\n")
        File(dir, "screens").mkdirs(); File(dir, "screens/0001.jpg").writeText("SCREENBYTES")
    }

    @Test fun taskAndRunIdBothResolveAndAreRedacted() {
        writeRun()
        index.tasks["t1"] = RemoteTask("t1", conversation, "goal", 1, null)
        index.runs["t1"] = runId
        val byTask = (export.load("t1") as RunExportLookup.Found).record
        val byRun = (export.load(runId) as RunExportLookup.Found).record
        assertEquals(runId, byTask.runId); assertEquals("t1", byRun.taskId)
        val text = RunRecordExport.of(byTask).json.toString()
        assertFalse(text.contains(key)); assertFalse(text.contains("SCREENBYTES"))
        assertTrue(text.contains("skipped:slot_mismatch"))
    }

    @Test fun phoneRunsAndUnknownIdsAreNotExported() {
        writeRun()
        assertEquals(RunExportLookup.Missing, export.load(runId))
        assertEquals(RunExportLookup.Missing, export.load("nope"))
        assertEquals(RunExportLookup.Missing, export.load(" "))
    }

    @Test fun taskWithoutRecordIsPartialAndPrunedRecordIsGone() {
        index.tasks["t1"] = RemoteTask("t1", conversation, "goal", 1, null)
        assertNull((export.load("t1") as RunExportLookup.Found).record.runId)
        index.runs["t1"] = runId
        assertEquals(RunExportLookup.Gone("t1", runId), export.load("t1"))
    }

    @Test fun runIdsPersistAndIgnoreBadIds() {
        val f = File(tmp.root, "remote-task-runs.json")
        RemoteRunIds(f, keep = 2).apply { put("a", runId); put("b", "not-a-run"); put("c", "20261130-120001-bbbbbb"); put("d", "20261130-120002-cccccc") }
        val again = RemoteRunIds(f, keep = 2)
        assertNull(again.runOf("a")); assertNull(again.runOf("b"))
        assertEquals("20261130-120001-bbbbbb", again.runOf("c"))
        assertEquals("d", again.taskOf("20261130-120002-cccccc"))
    }
}
