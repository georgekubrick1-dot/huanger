package ai.xianhuang.agent.task

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0732 修法 H3 续:单步停滞、请模型次数上限到了先要收尾轮(AgentLoop.requestCloseout),过宽限再停;
 * 总时长兜底照旧直接停(它本来就在循环自己的 60 分钟收尾之后)。按源码把住,不被改回直接 cancel()。
 */
class HostLimitCloseoutSourceTest {
    private val src by lazy {
        val p = "src/main/java/ai/xianhuang/agent/task/TaskRun.kt"
        (File(p).takeIf { it.exists() } ?: File("app/$p")).readText()
    }

    private fun block(marker: String): String {
        val i = src.indexOf(marker)
        assertTrue("missing $marker", i >= 0)
        return src.substring(i, src.indexOf("\n        }", i))
    }

    @Test fun stallAndCallLimitAskForCloseoutFirst() {
        val stall = block("stepStallHit = true")
        assertTrue(stall, "closeOutOrCancel(" in stall && "cancel()" !in stall.replace("closeOutOrCancel(", ""))
        val calls = block("callLimitHit = true")
        assertTrue(calls, "closeOutOrCancel(" in calls && "cancel()" !in calls.replace("closeOutOrCancel(", ""))
    }

    @Test fun closeoutFallsBackToCancelAfterGrace() {
        val fn = src.substring(src.indexOf("private suspend fun closeOutOrCancel("))
            .let { it.substring(0, it.indexOf("\n    }\n")) }
        assertTrue(fn, "requestCloseout(" in fn && "delay(CLOSEOUT_GRACE_MS)" in fn)
        assertTrue(fn, fn.trimEnd().endsWith("cancel()"))
        assertEquals(120_000L, CLOSEOUT_GRACE_MS)
    }
}
