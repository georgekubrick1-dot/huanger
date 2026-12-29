package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.ui.ExchangeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 0.7.2.12 newuser-flow (3b44a347d, 决策 4A) 回归单测:
 * 1. 用户在询问卡上选了拒绝(「这次不用」「取消」等)时,结果卡片不再误写「可能没办成」(judgedOf 返回 null);
 * 2. 未拒绝的失败/部分完成与 F3/E doubtful=true 降级规则保持不变。
 */
class NewUserFlowTest {
    // 「不开，别用它」按卡上的字认,字从界面文字里取;不装上时只有排在别的测试后面跑才过
    @get:Rule val zhTexts = ChineseTexts()

    @Test fun declinedInquiryHidesNotDoneAndPartialBadge() {
        val declined = Turn(
            userText = "帮我查外卖",
            outcome = "好的，这次不使用手机操作。",
            status = "succeeded",
            result = ExchangeStatus.Done.JUDGED_NOT_DONE,
            interactions = listOf(
                Interaction(
                    kind = "ask",
                    question = "是否开通手机操作",
                    options = listOf("去开通手机操作", "这次不用"),
                    answer = "这次不用",
                ),
            ),
        )
        assertTrue(ExchangeStatus.Done.declinedByUser(declined))
        assertNull(ExchangeStatus.Done.judgedOf(declined))

        val declinedPartial = declined.copy(result = ExchangeStatus.Done.JUDGED_PARTIAL)
        assertNull(ExchangeStatus.Done.judgedOf(declinedPartial))

        // 正常未拒绝的轮次保留 judged 标记
        val accepted = declined.copy(
            interactions = listOf(
                Interaction(
                    kind = "ask",
                    question = "是否开通手机操作",
                    options = listOf("去开通手机操作", "这次不用"),
                    answer = "去开通手机操作",
                ),
            ),
        )
        assertFalse(ExchangeStatus.Done.declinedByUser(accepted))
        assertEquals(ExchangeStatus.Done.JUDGED_NOT_DONE, ExchangeStatus.Done.judgedOf(accepted))

        // 0.7.3.5(真机 F-01):应用访问禁用卡上选「不开，别用它」也是用户自己的决定,不写「未确认，建议看一眼」;选「开启权限」的照旧
        val blocked = { answer: String ->
            declined.copy(interactions = listOf(Interaction(kind = "ask", question = "「设置」在应用访问里被禁用了，晃儿不能读取或操作它。",
                options = listOf("开启权限", "不开，别用它"), answer = answer)))
        }
        assertTrue(ExchangeStatus.Done.declinedByUser(blocked("不开，别用它")))
        assertNull(ExchangeStatus.Done.judgedOf(blocked("不开，别用它")))
        assertFalse(ExchangeStatus.Done.declinedByUser(blocked("开启权限")))
        assertEquals(ExchangeStatus.Done.JUDGED_NOT_DONE, ExchangeStatus.Done.judgedOf(blocked("开启权限")))

        // F3/E B6 doubtful=true 仍将 done 降级为 unverified
        val doubtfulDone = declined.copy(result = "done", interactions = emptyList())
        assertEquals("unverified", ExchangeStatus.Done.judgedOf(doubtfulDone, doubtful = true))
    }
}
