package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 端口读屏到了时限没读全([ScreenSnapshot.readCut],抖音视频播放页上 App 主线程忙、整树遍历要 15–20 秒,vivo 11-24 G5 dy-1):
 * 读到的那部分不算够用的树(读屏上文字补),读到空也不再读一次(再读一样慢),读屏结果里如实标出 readCut。
 */
class ReadCutTest {
    private fun rows(n: Int) = (1..n).map { i ->
        UiElement("@e$i", "TextView", "第${i}行", 0, 0, listOf(50, 100 + i * 60, 950, 150 + i * 60), null, true, false, false)
    }

    private class CutScreen(private val elements: List<UiElement>, private val cut: Boolean) : ScreenPort by FakeScreen() {
        var snapshots = 0
        override suspend fun snapshot(): ScreenSnapshot {
            val n = ++snapshots
            return ScreenSnapshot("s$n", "com.ss.android.ugc.aweme", elements, 1080, 2400, readCut = cut)
        }
        override suspend fun peek() = snapshot()
    }

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun cutTreeIsNeverAdequateEvenWhenRich() {
        val s = ScreenSnapshot("p", "com.ss.android.ugc.aweme", rows(30), 1080, 2400, readCut = true)
        assertEquals(TreeCheck(TreeQuality.Partial, TreeAdequacy.READ_CUT), TreeAdequacy.ofTree(s))
        // 同样的树读全了照旧够用
        assertEquals(TreeQuality.Adequate, TreeAdequacy.ofTree(s.copy(readCut = false)).quality)
    }

    @Test fun emptyCutTreeIsUnusableWithReason() {
        val s = ScreenSnapshot("p", "com.ss.android.ugc.aweme", emptyList(), 1080, 2400, readCut = true)
        assertEquals(TreeCheck(TreeQuality.Unusable, TreeAdequacy.READ_CUT), TreeAdequacy.ofTree(s))
    }

    @Test fun emptyCutReadIsNotRetried() = runTest {
        val screen = CutScreen(emptyList(), cut = true)
        val r = toolDispatcher(screen).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        assertEquals(1, screen.snapshots)
        assertEquals("unusable", r.content.s("treeQuality"))
        assertEquals("true", r.content.s("readCut"))
    }

    @Test fun cutReadIsMarkedAndTreatedAsPartial() = runTest {
        val screen = CutScreen(rows(30), cut = true)
        val r = toolDispatcher(screen).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        assertEquals("true", r.content.s("readCut"))
        assertEquals("partial", r.content.s("treeQuality"))
        assertTrue(r.content.s("hint").orEmpty().isNotBlank())
    }

    @Test fun fullReadCarriesNoCutMark() = runTest {
        val screen = CutScreen(rows(30), cut = false)
        val r = toolDispatcher(screen).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        assertNull(r.content.s("readCut"))
        assertNull(r.content.s("treeQuality"))
    }
}
