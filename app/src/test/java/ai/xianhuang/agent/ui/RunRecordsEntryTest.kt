package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.record.RunSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 设置主页有「运行记录」入口(0.7.0.3):点进去是列表,点一条看运行过程。 */
class RunRecordsEntryTest {
    private val settings get() = File("src/main/java/ai/xianhuang/agent/ui/SettingsScreen.kt").readText()

    @Test fun settingsHomeHasARunRecordsRowThatOpensTheRunRecordsPage() {
        val home = settings.substringAfter("fun SettingsContent(")
        assertTrue(home.contains("stringResource(R.string.dev_run_log), stringResource(R.string.safety_log_line), onClick = onOpenRunRecords"))
        assertTrue(settings.contains("onOpenRunRecords = { page = SettingsPage.RunRecords }"))
        assertTrue(settings.contains("SettingsPage.RunRecords -> RunRecordsScreen(onBack = toHome, onOpenRun = onOpenRun)"))
        assertEquals(SettingsPage.Home, SettingsPage.RunRecords.parent())
        assertTrue(File("src/main/java/ai/xianhuang/agent/ui/MainActivity.kt").readText().contains("onOpenRun = { runId = it; nav.push(Route.Run) }"))
    }

    @Test fun rowTitleIsTheSameWordAsSafetyCenter() {
        val zh = File("src/main/res/values-zh/strings_developer.xml").readText()
        assertTrue(zh.contains("""<string name="dev_run_log">运行记录</string>"""))
    }

    @Test fun listCopy() {
        val s = RunSummary(id = "20261119-101010-abcdef", goal = "\n  帮我订一张明天去上海的高铁票  \n第二行", startedAtMs = 1_795_000_000_000L)
        assertEquals("帮我订一张明天去上海的高铁票", RunRecordsCopy.title(s))
        assertEquals(RunRecordsCopy.NO_GOAL, RunRecordsCopy.title(s.copy(goal = "  ")))
        assertEquals(41, RunRecordsCopy.title(s.copy(goal = "字".repeat(60))).length)
    }
}
