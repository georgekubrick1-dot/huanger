package ai.xianhuang.agent.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallTranscriptTest {
    private fun transcript(maxLines: Int = 50, maxLength: Int = 200): CallTranscript {
        var t = 0L
        return CallTranscript(maxLines, maxLength) { ++t }
    }

    private fun CallTranscript.shown() = feed().map { (if (it.final) "" else "~") + it.role + ":" + it.text }

    @Test fun partialShowsGreyThenFinalReplacesIt() {
        val t = transcript()
        t.said("Hi, is now a good time?")
        t.partial("Yeah")
        t.partial("Yeah, sure, go")
        assertEquals(listOf("ai:Hi, is now a good time?", "~other:Yeah, sure, go"), t.shown())
        // 没定稿的不进通话记录
        assertEquals(1, t.lines().size)
        t.heard("Yeah, sure, go ahead.")
        assertEquals(listOf("ai:Hi, is now a good time?", "other:Yeah, sure, go ahead."), t.shown())
        assertEquals(2, t.lines().size)
    }

    @Test fun sentencesOfOneAiTurnJoinIntoOneLine() {
        val t = transcript()
        t.aiTurn(); t.said("Great."); t.said("First question: how long have you done this?")
        t.heard("Three years.")
        t.aiTurn(); t.said("好的。"); t.said("下一个问题。")
        assertEquals(
            listOf("ai:Great. First question: how long have you done this?", "other:Three years.", "ai:好的。下一个问题。"),
            t.shown(),
        )
    }

    @Test fun cancelledUtteranceLeavesNoTrace() {
        val t = transcript()
        t.said("Hello?")
        t.partial("uh")
        t.partial("")
        assertEquals(listOf("ai:Hello?"), t.shown())
    }

    @Test fun aiSpeakingWhileOtherIsMidSentenceKeepsPartialLast() {
        // 乱序:对方还在说(没定稿)时晃儿的一句先到 —— 定稿的行按到达顺序,正在说的那一句始终在最后
        val t = transcript()
        t.said("Okay.")
        t.partial("Sorry, can you")
        t.said("Next question.")
        assertEquals(listOf("ai:Okay. Next question.", "~other:Sorry, can you"), t.shown())
        t.heard("Sorry, can you repeat that?")
        t.said("Sure.")
        assertEquals(listOf("ai:Okay. Next question.", "other:Sorry, can you repeat that?", "ai:Sure."), t.shown())
    }

    @Test fun blankFinalIsNotRecordedAndClearsPartial() {
        val t = transcript()
        t.partial("mm")
        assertNull(t.heard("   "))
        assertEquals(emptyList<String>(), t.shown())
    }

    @Test fun linesAndLengthAreCapped() {
        val t = transcript(maxLines = 2, maxLength = 5)
        t.heard("abcdefgh"); t.heard("two"); t.heard("three")
        assertEquals(listOf("other:abcde", "other:two"), t.shown())
        t.partial("123456789")
        assertEquals("~other:12345", t.shown().last())
    }
}
