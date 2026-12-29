package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.5 荣耀回归 F-08:任务跑着时插进来的另一件事做完了,最终回答里却没有它的结果。
 * 收下回答前看一眼回答里提没提到那句话说的东西;几乎没提到才算没交代(只提醒一次,见 AgentLoopAnswerGuards)。
 */
class SteerReportTest {
    private val fileAsk = "在你的工作区里新建文件 hn-a.txt，写入三行：1、2、3；读出来给我看；把第二行改成 20；再跑一小段脚本算出三行数字的和；最后把这个文件删掉。每一步的结果都告诉我。"
    private val pagesAnswer = "七个页面的第一项分别是：WLAN——「WLAN」开关；蓝牙——「蓝牙」开关；显示和亮度——「浅色」；声音和振动——「响铃」；通知——「锁屏通知」；电池——「省电模式」；存储——「清理加速」。"

    @Test fun answerThatNeverMentionsTheMergedRequestOwesIt() {
        assertEquals(listOf(fileAsk), SteerReport.unreported(listOf(fileAsk), pagesAnswer))
    }

    @Test fun answerThatReportsItOwesNothing() {
        val both = pagesAnswer + "\n\n文件那件事:新建了 hn-a.txt,写入 1、2、3 三行;读出来是 1 2 3;第二行改成 20 后是 1 20 3;脚本算出三行数字的和是 24;最后把这个文件删掉了。"
        assertTrue(SteerReport.unreported(listOf(fileAsk), both).isEmpty())
    }

    /** 改的是同一件事的做法(备注、口味、多查一个城市):回答里自然带着,不提醒。 */
    @Test fun aChangeToTheSameTaskIsCoveredByItsAnswer() {
        assertTrue(SteerReport.unreported(listOf("备注少放辣，再加一份米饭"), "已下单:宫保鸡丁一份、加一份米饭,备注少放辣,预计 30 分钟送到。").isEmpty())
        assertTrue(SteerReport.unreported(listOf("顺便把明天上海的天气也查一下"), "北京明天晴,2 到 12 度;上海明天多云,8 到 15 度。").isEmpty())
    }

    /** 很短的话看不出是另一件事:不判。 */
    @Test fun shortInterjectionsAreNeverOwed() {
        assertTrue(SteerReport.unreported(listOf("快点", "好的继续", "ok"), pagesAnswer).isEmpty())
        assertTrue(SteerReport.unreported(emptyList(), pagesAnswer).isEmpty())
    }
}
