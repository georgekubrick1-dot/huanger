package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/**
 * 0.7.2.11:交出回答后判成没办成、只办了一部分的,卡片不再只当办完了(只改显示,不退回重做)。
 * 0732 修法 E1:默认非办成一律「未确认,建议看一眼」;紧急回退(Legacy)保持 0.7.2.11 的写法。
 */
class JudgedOutcomeLineTest {
    @get:Rule val texts = ChineseTexts()

    @After fun reset() { VerdictView.mode = VerdictMode.Unconfirmed }

    private fun line(result: String?, status: String = "succeeded") =
        (ChatViewModel.fromTurn(Turn("删闹钟", "删好了", status, result = result)).status as ExchangeStatus.Done).unverifiedLine

    @Test fun defaultShowsUnconfirmed() {
        assertEquals("未确认，建议看一眼", line("not_possible"))
        assertEquals("未确认，建议看一眼", line("partial"))
        assertEquals("未确认，建议看一眼", line("unknown"))
        assertEquals("未确认，建议看一眼", line("unverified", status = "unverified"))
        assertNull(line(null))
        assertNull(line("done"))
    }

    @Test fun legacyKeepsTheOldLines() {
        VerdictView.mode = VerdictMode.Legacy
        assertEquals("回答交出了,但可能没办成", line("not_possible"))
        assertEquals("可能只办成了一部分", line("partial"))
        assertEquals("回答交出了,但可能没办成", line("not_possible", status = "unverified"))
        assertNull(line(null))
        assertNull(line("done"))
        assertNull(line("unknown"))
        assertEquals("办完了,但没能核实", line("unverified", status = "unverified"))
    }
}
