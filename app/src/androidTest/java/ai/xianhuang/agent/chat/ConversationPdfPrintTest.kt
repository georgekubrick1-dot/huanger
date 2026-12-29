package ai.xianhuang.agent.chat

import ai.xianhuang.agent.ui.MainActivity
import android.print.PrintManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/** 移植自上游 Mika 58c031215 的 ExportPdfTest。 */
class ConversationPdfPrintTest {
    /** 对话正文排好版后交给系统打印:系统里出现这次的打印任务(用户在打印界面另存为 PDF)。 */
    @Test fun renderedConversationBecomesASystemPrintJob() {
        val html = ConversationPdf.html("明天天气",
            listOf(BodyMessage("a", 1_000, 0, "c1", "r1", "answer", "明天有雨", author = "assistant")),
            ConversationPdf.Labels("我", "晃儿") { "导出于 $it" }, now = 2_000)
        val jobName = "xianhuang-export-test-${System.nanoTime()}"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var manager: PrintManager? = null
            scenario.onActivity { activity ->
                manager = activity.getSystemService(PrintManager::class.java)
                ConversationPdf.print(activity, html, jobName)
            }
            val deadline = System.currentTimeMillis() + 15_000
            var found = false
            while (!found && System.currentTimeMillis() < deadline) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { found = manager!!.printJobs.any { it.info.label == jobName } }
                if (!found) Thread.sleep(200)
            }
            assertTrue("系统里应当有这次的打印任务", found)
            scenario.onActivity { manager!!.printJobs.filter { it.info.label == jobName }.forEach { it.cancel() } }
        }
    }
}
