package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectorFieldNoteTest {
    private fun note(problem: String?, hint: String) = fieldProblemNote(
        problem = problem,
        formatHint = hint,
        requiredText = "必填",
        optionText = "选一个",
        formatText = "格式不对，请完整粘贴 Key",
        formatWithHint = { "格式不对，正确格式：$it" },
    )

    @Test fun noProblemGivesNull() = assertNull(note(null, "32 位"))

    @Test fun requiredAndOption() {
        assertEquals("必填", note("required", "32 位"))
        assertEquals("选一个", note("option", "32 位"))
    }

    @Test fun formatProblemCarriesFieldHint() =
        assertEquals("格式不对，正确格式：32 位小写十六进制", note("format", " 32 位小写十六进制 "))

    @Test fun formatProblemWithoutHintFallsBack() =
        assertEquals("格式不对，请完整粘贴 Key", note("format", "  "))
}
