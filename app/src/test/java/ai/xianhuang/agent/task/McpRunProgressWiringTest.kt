package ai.xianhuang.agent.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 外部 MCP 的后台握手不是任务步骤;防止连接失败再次写进用户看到的任务进度(0.7.3.10,原意见 f962fa1f3)。 */
class McpRunProgressWiringTest {
    private fun connectionBlock(): String {
        val source = File("src/main/java/ai/xianhuang/agent/task/TaskRun.kt").readText()
        val start = source.indexOf("// 外部 MCP server 只在主任务接")
        val end = source.indexOf("return RunSpecParts(", start)
        assertTrue("MCP connection block not found", start >= 0 && end > start)
        return source.substring(start, end)
    }

    @Test fun backgroundMcpFailureDoesNotEnterRunningProgress() {
        val block = connectionBlock()
        assertTrue(block.contains("connectionsFor("))
        assertFalse(block.contains(".failures"))
        assertFalse(block.contains("publish("))
        assertFalse(block.contains("note ="))
        assertFalse(block.contains("mcp_servers_run_failed"))
    }

    @Test fun mcpFailureNoteIsNotPublishedAnywhereInTaskRun() {
        val source = File("src/main/java/ai/xianhuang/agent/task/TaskRun.kt").readText()
        assertFalse(source.contains("mcp_servers_run_failed"))
        assertFalse(source.contains("mcpConnections?.failures"))
    }
}
