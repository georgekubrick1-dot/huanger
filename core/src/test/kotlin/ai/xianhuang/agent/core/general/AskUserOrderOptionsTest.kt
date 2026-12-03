package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** XH2-013 b2:用户只让比价、加购物车,追问的选项里不给「直接拼单下单」。 */
class AskUserOrderOptionsTest {
    private fun options(said: String, opts: String): List<String>? = runBlocking {
        val tools = toolDispatcher(FakeScreen(), utterances = UserUtterances().apply { add(said) })
        val r = tools.execute(Part.ToolCall("c", "ask_user", """{"prompt":"拼多多没有购物车,怎么处理?","options":$opts}"""), ActionPass())
        (r.outcome as? Outcome.Input)?.options
    }

    @Test fun dropsOrderingChoicesWhenTheUserDidNotAskToBuy() {
        assertEquals(listOf("改成收藏", "这家先不加"),
            options("在拼多多和淘宝比一下抽纸,各挑几件加到购物车", """["改成收藏","这家先不加","拼多多也直接拼单下单"]"""))
    }

    @Test fun keepsThemWhenTheUserAskedToBuy() {
        assertEquals(listOf("改成收藏", "直接下单"), options("帮我在拼多多买抽纸", """["改成收藏","直接下单"]"""))
    }

    /** e2e6 a3:「去看看结算页实付」只是看金额,不是下单,不能被当成下单选项拒掉。 */
    @Test fun lookingAtTheCheckoutTotalIsNotOrdering() {
        assertEquals(listOf("去看看结算页实付", "不用了，就按详情页价格"),
            options("帮我在拼多多和淘宝比一下抽纸的价格，只比价不用加购", """["去看看结算页实付","不用了，就按详情页价格"]"""))
    }
}
