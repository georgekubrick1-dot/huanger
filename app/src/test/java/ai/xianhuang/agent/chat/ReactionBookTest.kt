package ai.xianhuang.agent.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 晃儿点的表情:落盘、重开读回、同一句不重挑、开关、删对话。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReactionBookTest {
    @get:Rule val tmp = TemporaryFolder()

    private val picks = mutableListOf<String>()

    private fun TestScope.book(dir: File, on: Boolean = true, pick: suspend (String, String) -> String = { _, t -> picks += t; if ("外卖" in t) "😋" else "🫡" }) =
        ReactionBook(dir, backgroundScope, pick, initiallyEnabled = on)

    @Test fun savesToDiskAndReadsBackAfterRestart() = runTest {
        val dir = tmp.newFolder()
        val b = book(dir)
        b.react("c1", "  帮我点外卖 ")
        runCurrent()
        assertEquals(mapOf("帮我点外卖" to "😋"), b.all.value["c1"])
        assertTrue(File(dir, "c1.json").isFile)

        val again = book(dir)
        assertNull(again.all.value["c1"])
        again.ensure("c1")
        runCurrent()
        assertEquals("😋", again.all.value["c1"]?.get("帮我点外卖"))
    }

    @Test fun sameWordsAreNotPickedTwice() = runTest {
        val gate = CompletableDeferred<String>()
        val b = book(tmp.newFolder()) { _, t -> picks += t; gate.await() }
        b.react("c1", "好的")
        b.react("c1", "好的 ")      // 挑着的时候又来一遍
        runCurrent()
        gate.complete("👌")
        runCurrent()
        b.react("c1", "好的")       // 挑好之后又来一遍
        runCurrent()
        assertEquals(listOf("好的"), picks)
        assertEquals("👌", b.all.value["c1"]?.get("好的"))
        // 别的对话里同一句照样挑
        b.react("c2", "好的")
        runCurrent()
        assertEquals(2, picks.size)
    }

    @Test fun blankAndDisabledAreSkipped() = runTest {
        val b = book(tmp.newFolder(), on = false)
        b.react("c1", "订机票")
        runCurrent()
        assertTrue(picks.isEmpty())
        b.setEnabled(true)
        b.react("c1", "   ")
        runCurrent()
        assertTrue(picks.isEmpty())
        b.react("c1", "订机票")
        runCurrent()
        assertEquals(listOf("订机票"), picks)
        assertTrue(b.enabled.value)
    }

    @Test fun forgetDropsMemoryFileAndLatePicks() = runTest {
        val dir = tmp.newFolder()
        val gate = CompletableDeferred<String>()
        val b = book(dir) { _, t -> if (t == "慢的") gate.await() else "🫡" }
        b.react("c1", "快的")
        runCurrent()
        assertTrue(File(dir, "c1.json").isFile)
        b.react("c1", "慢的")
        runCurrent()
        b.forget("c1")
        runCurrent()
        gate.complete("🎉")
        runCurrent()
        assertNull(b.all.value["c1"])
        assertFalse(File(dir, "c1.json").exists())
    }

    @Test fun oddConversationIdsStayInsideTheDirectory() = runTest {
        val dir = tmp.newFolder()
        val b = book(dir)
        b.react("../x/y", "你好")
        runCurrent()
        assertEquals(listOf(".._x_y.json"), dir.list()!!.toList())
    }
}
