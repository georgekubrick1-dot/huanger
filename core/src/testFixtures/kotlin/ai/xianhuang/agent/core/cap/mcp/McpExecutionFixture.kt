package ai.xianhuang.agent.core.cap.mcp

import ai.xianhuang.agent.core.action.*
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.*

/** Cross-module mechanism fixture. Uses the public production executor, never constructs ActionPass. */
suspend fun executeMcpFixture(connections: List<McpConnection>, args: String, tool: String = "search"): ToolExecution {
    val screen = object : ScreenPort {
        override suspend fun snapshot() = ScreenSnapshot("fixture", null, emptyList(), 1, 1, hasWindow = false)
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = error("unexpected phone input")
        override suspend fun tapXY(x: Int, y: Int): ActionResult = error("unexpected phone input")
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult = error("unexpected phone input")
        override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult = error("unexpected phone input")
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = error("unexpected phone input")
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = error("unexpected phone input")
        override suspend fun back(): ActionResult = error("unexpected phone input")
        override suspend fun pressKey(keyCode: Int): ActionResult = error("unexpected phone input")
        override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = error("unexpected phone input")
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps(): List<Pair<String, String>> = emptyList()
    }
    val tools = toolDispatcher(screen, mcpServers = connections)
    val name = tools.definitions().single { it.name.endsWith("__$tool") }.name
    val recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) = Unit })
    val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
    return executor.run(Part.ToolCall("fixture", name, args), Origin.Model(1)).execution()
}
