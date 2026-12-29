package ai.xianhuang.agent.task

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TaskRun.execute 按阶段拆开:execute 只剩调度,各阶段是独立的挂起函数。
 * execute 整个放一个函数时状态机过大,R8 包上 ART 校验会拒(VerifyError,上游 c43a05c75)。这里按源码把住边界不被并回去。
 */
class TaskRunPhasesSourceTest {
    private val src by lazy {
        val p = "src/main/java/ai/xianhuang/agent/task/TaskRun.kt"
        (File(p).takeIf { it.exists() } ?: File("app/$p")).readText()
    }

    private fun body(start: String): String {
        val i = src.indexOf(start)
        assertTrue("missing $start", i >= 0)
        // 到下一个同级(4 空格缩进)声明为止
        val rest = src.substring(i + start.length)
        val end = Regex("\n    (private |internal |override |suspend |fun |val |var |/\\*\\*|@)").find(rest)?.range?.first ?: rest.length
        return start + rest.substring(0, end)
    }

    @Test fun executeOnlyDispatchesAndAlwaysCleansUp() {
        val exec = body("suspend fun execute(priorTurns: List<Turn>): TaskState {")
        val lines = exec.lines().filter { it.isNotBlank() }
        assertTrue("execute 只做调度,不该再长回去(现 ${lines.size} 行)", lines.size <= 15)
        assertTrue(exec.contains("frame.startLimits()"))
        // 收尾必须在 finally 里,取消、失败都走
        assertTrue(Regex("try \\{\\s*return frame.drive\\(\\)\\s*\\} finally \\{\\s*frame.cleanup\\(\\)").containsMatchIn(exec))
    }

    @Test fun everyPhaseIsItsOwnFunctionInOrder() {
        val drive = body("private suspend fun RunLocals.drive(): TaskState {")
        val order = listOf("prepareModels(", "wirePhone(", "openRecord(", "loadContext(", "prepareWeb(", "lendPage(", "buildSpec(",
            "wireChildren(", "comparisonHost(", "buildTools(", "buildAgent(", "wireTakeover(", "watchAgentState(", "agent.run(")
        val at = order.map { drive.indexOf(it) }
        order.zip(at).forEach { (n, i) -> assertTrue("drive 里缺 $n", i >= 0) }
        assertEquals("阶段顺序变了", at.sorted(), at)
        for (f in listOf("prepareModels", "wirePhone", "openRecord", "loadContext", "prepareWeb", "lendPage", "buildSpec", "wireChildren",
            "comparisonHost", "buildTools", "buildAgent", "wireTakeover", "watchAgentState", "cleanup", "moveTask", "moveBackToAgent")) {
            assertTrue("缺阶段 $f", Regex("private (suspend )?fun RunLocals\\.$f\\(").containsMatchIn(src))
        }
    }

    @Test fun noPhaseGrowsBackIntoAGiantStateMachine() {
        // 最大的一段是副屏比价;任何一段超过这个量级就该再拆
        val starts = Regex("\n    (private (suspend )?fun RunLocals\\.(\\w+)\\()").findAll(src).map { it.groupValues[3] to it.groupValues[1] }.toList()
        assertTrue(starts.size >= 16)
        starts.forEach { (name, head) ->
            val b = body(head)
            assertTrue("$name 有 ${b.lines().size} 行,太大", b.lines().size < 260)
        }
    }

    @Test fun cleanupKeepsReleasingEverything() {
        val c = body("private suspend fun RunLocals.cleanup() {")
        for (k in listOf("BoundedCleanup", "resources", "side", "approval", "liveFeed", "mcpEvents", "runStore", "mute", "watcher", "connection", "tally")) {
            assertTrue("收尾里缺 $k", c.contains(k))
        }
    }
}
