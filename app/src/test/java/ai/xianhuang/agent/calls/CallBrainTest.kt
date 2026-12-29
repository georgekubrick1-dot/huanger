package ai.xianhuang.agent.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 电话里念什么:结束记号和括号里的说明不念;还在生成时没闭合的括号先不念。 */
class CallBrainTest {
    @Test fun endMarkIsRecognisedAndNeverSpoken() {
        assertTrue(CallBrain.ends("好的，谢谢您，再见。[结束通话]"))
        assertTrue(CallBrain.ends("再见。【结束通话】"))
        assertFalse(CallBrain.ends("那我们结束通话前再确认一件事"))
        assertEquals("好的，谢谢您，再见。", CallBrain.speakable("好的，谢谢您，再见。[结束通话]", done = true))
    }

    @Test fun bracketedNotesAreDropped() {
        assertEquals("请问两周内能到岗吗？", CallBrain.speakable("（停顿）请问两周内能到岗吗？", done = true))
    }

    @Test fun unclosedBracketWaitsWhileStreaming() {
        assertEquals("再见。", CallBrain.speakable("再见。[结束", done = false))
        assertEquals("再见。", CallBrain.speakable("再见。[结束通话]", done = false))
    }

    @Test fun englishEndMarkIsRecognisedAndNeverSpoken() {
        assertTrue(CallBrain.ends("Thanks for your time. Goodbye. [END CALL]"))
        assertTrue(CallBrain.ends("Bye now. [end call]"))
        assertFalse(CallBrain.ends("Before we end the call, one more question."))
        assertEquals("Thanks for your time. Goodbye.", CallBrain.speakable("Thanks for your time. Goodbye. [END CALL]", done = true).trim())
        assertEquals("Goodbye.", CallBrain.speakable("Goodbye. [END", done = false).trim())
    }
}
