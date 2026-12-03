package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 决策卡「先选再交」:提交时发出的那一句(见 [DecisionAnswer])。 */
class DecisionAnswerTest {
    private val withNote: (String, String) -> String = { a, n -> "$a\n备注：$n" }

    @Test fun nothingPickedOrWrittenCannotSubmit() {
        assertNull(DecisionAnswer.reply(null, "", "", withNote))
        assertNull(DecisionAnswer.reply(null, "  ", "只有备注", withNote))
    }

    @Test fun pickedOptionIsSentAsAnOptionAnswer() {
        assertEquals(DecisionAnswer.Reply("先暂停", free = false), DecisionAnswer.reply("先暂停", "", "", withNote))
    }

    @Test fun freeAnswerWinsAndGoesThroughTheFreeChannel() {
        assertEquals(DecisionAnswer.Reply("等我确认预算", free = true), DecisionAnswer.reply("先暂停", " 等我确认预算 ", "", withNote))
    }

    @Test fun noteIsAppendedToTheAnswer() {
        assertEquals(DecisionAnswer.Reply("先暂停\n备注：预算没批", free = false), DecisionAnswer.reply("先暂停", "", " 预算没批 ", withNote))
    }

    @Test fun optionTextSplitsIntoNameAndDetail() {
        assertEquals("先暂停" to "暂停 Harness。", DecisionAnswer.split("先暂停\n暂停 Harness。"))
        assertEquals("latte" to null, DecisionAnswer.split("latte"))
    }
}
