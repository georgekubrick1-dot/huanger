package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** 0.7.2.11:交出回答后判成没办成、只办了一部分的,卡片不再只当办完了(只改显示,不退回重做)。 */
class JudgedOutcomeLineTest {
    @get:Rule val texts = ChineseTexts()

    private fun line(result: String?, status: String = "succeeded") =
        (ChatViewModel.fromTurn(Turn("删闹钟", "删好了", status, result = result)).status as ExchangeStatus.Done).unverifiedLine

    @Test fun notDoneAndPartialAreShown() {
        assertEquals("回答交出了,但可能没办成", line("not_possible"))
        assertEquals("可能只办成了一部分", line("partial"))
        assertEquals("回答交出了,但可能没办成", line("not_possible", status = "unverified"))
    }

    @Test fun otherOutcomesKeepTheOldLine() {
        assertNull(line(null))
        assertNull(line("done"))
        assertNull(line("unknown"))
        assertEquals("办完了,但没能核实", line("unverified", status = "unverified"))
    }
}
