package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 一次就读到空树时要再读一次(窗口刚切走、正在重绘、无障碍还没吐出节点都会让这一屏暂时是空的);
 * 两次都空才判不可用。窗口读不到是持续状态,不重试。移植 Mika #810 + #816。
 */
class BlankReadRetryTest {
    /** [blankFirst]:第一次读是空树,之后正常;[blankAlways]:一直空树;[unreadable] 非空:窗口读不到。 */
    private class FlickerScreen(
        private val blankFirst: Boolean,
        private val blankAlways: Boolean = false,
        private val unreadable: String? = null,
    ) : ScreenPort by FakeScreen() {
        var snapshots = 0
        override suspend fun snapshot(): ScreenSnapshot {
            val n = ++snapshots
            val empty = blankAlways || (blankFirst && n == 1)
            val els = if (empty) emptyList() else (1..8).map { i ->
                UiElement("@e$i", "TextView", "第${i}行", 0, 0, listOf(50, 100 + i * 60, 950, 150 + i * 60), null, true, false, false)
            }
            return ScreenSnapshot("s$n", "com.example", els, 1080, 2400, unreadableApp = unreadable)
        }
        override suspend fun peek() = snapshot()
    }

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun blankReadIsRetriedOnceAndThenTrusted() = runTest {
        val s = FlickerScreen(blankFirst = true)
        val r = toolDispatcher(s).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        assertEquals(2, s.snapshots)
        assertNull(r.content.s("treeQuality"))
        assertNull(r.content.s("imageReason"))
    }

    @Test fun stillBlankAfterRetryIsUnusable() = runTest {
        val s = FlickerScreen(blankFirst = true, blankAlways = true)
        val r = toolDispatcher(s).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        assertEquals(2, s.snapshots)
        assertEquals("unusable", r.content.s("treeQuality"))
    }

    @Test fun readableFirstReadIsNotReadTwice() = runTest {
        val s = FlickerScreen(blankFirst = false)
        toolDispatcher(s).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        assertEquals(1, s.snapshots)
    }

    @Test fun unreadableWindowIsNotRetried() = runTest {
        val s = FlickerScreen(blankFirst = true, unreadable = "com.example.slow")
        toolDispatcher(s).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        assertEquals(1, s.snapshots)
    }
}
