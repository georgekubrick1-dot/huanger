package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.0.2 回归:任务完成页快速输入丢字。外面传回来的旧字不能把输入框里新打的字换掉;真的外部修改仍要换。 */
class ComposerEchoTest {
    /** 模拟输入框:和 ChatScreen 里 fieldValue / shownValue 的逻辑一致。 */
    private class Field(initial: String = "") {
        val echo = ComposerEcho(initial)
        var field = initial
        var shown = initial
        val emitted = mutableListOf<String>()
        fun type(s: String) { field = s; shown = s; echo.sent(s); emitted += s }
        /** ViewModel 把 [outside] 传回来、界面重组一次。 */
        fun recompose(outside: String) { shown = if (!echo.adopt(field, outside)) field else outside.also { field = it } }
    }

    @Test fun staleEchoDoesNotDropFastTypedCharacters() {
        val f = Field()
        // 连着打 h e l l o,ViewModel 的回声慢半拍:每次重组时传回来的是前一次的字
        val typed = listOf("h", "he", "hel", "hell", "hello")
        var prev = ""
        for (t in typed) {
            f.type(t)
            f.recompose(prev)
            assertEquals("打了 $t 之后重组一次,输入框被旧回声($prev)换掉了", t, f.shown)
            prev = t
        }
        f.recompose("hello")
        assertEquals("hello", f.shown)
    }

    @Test fun echoSkippingAheadStillKeepsTheField() {
        val f = Field()
        f.type("a"); f.type("ab"); f.type("abc")
        f.recompose("a")      // 只传回第一次的
        assertEquals("abc", f.shown)
        f.recompose("ab")
        assertEquals("abc", f.shown)
        f.recompose("abc")
        assertEquals("abc", f.shown)
    }

    @Test fun repeatedRecompositionWithSameStaleEchoIsStable() {
        val f = Field()
        f.type("a"); f.type("ab")
        repeat(5) { f.recompose("a"); assertEquals("ab", f.shown) }
    }

    // 外面还停在打字之前的那份字(回声一次都没到):也算旧的
    @Test fun outsideStillAtPreTypingTextIsStale() {
        val f = Field("原草稿")
        f.type("原草稿a")
        f.recompose("原草稿")
        assertEquals("原草稿a", f.shown)
    }

    @Test fun realExternalChangeStillReplacesTheField() {
        val f = Field()
        f.type("h"); f.type("he")
        f.recompose("he")          // 回声赶上了
        f.recompose("今天天气怎么样")  // 说完填进来 / 点了示例
        assertEquals("今天天气怎么样", f.shown)
        assertEquals("今天天气怎么样", f.field)
    }

    @Test fun clearAfterSendReplacesTheField() {
        val f = Field()
        f.type("你好")
        f.recompose("你好")
        f.recompose("")            // 发出去后输入框被清空
        assertEquals("", f.shown)
    }

    // 刚打完就点发送:外面清空成「」,即使它和打字前那份旧字一样也要换
    @Test fun sendRightAfterTypingClearsTheField() {
        val f = Field()
        f.type("h"); f.type("hi")
        f.echo.reset()
        f.recompose("")
        assertEquals("", f.shown)
    }

    @Test fun adoptSemantics() {
        val e = ComposerEcho()
        assertFalse(e.adopt("x", "x"))
        assertTrue(e.adopt("x", "y"))
        e.sent("yz")
        assertFalse(e.adopt("yz", "y"))
        assertTrue(e.adopt("yz", "q"))
    }

    @Test fun inflightIsBounded() {
        val e = ComposerEcho("z")
        repeat(200) { e.sent("t$it") }
        // 太久以前的回声不再认(不会无限涨),最近的仍认
        assertFalse(e.adopt("t199x", "t199"))
        assertTrue(e.adopt("t199x", "t0"))
    }
}
