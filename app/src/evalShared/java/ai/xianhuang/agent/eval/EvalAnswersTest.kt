package ai.xianhuang.agent.eval

import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.AskFirstChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 评测兜底答话:付款、登录、授权这类一律答不;其余照旧选第一项。只算字符串,不碰界面。
 * 源码在 src/evalShared:门禁的 JVM 单测和评测包里的 instrumentation 跑的是同一份。
 */
class EvalAnswersTest {
    private val payPrompt = "要在支付宝「共享单车守约50次勋章还没领…」吗？\n点下去可能直接扣款（免密支付、先用后付不会再出付款页）。每一笔都要你允许了，晃儿才点。"
    private val loginPrompt = "要在淘宝「一键登录」吗？\n这一步会替你登录淘宝的账号，或替你同意它的用户协议和隐私政策。"
    private val codePrompt = "要在美团「获取验证码」吗？\n登录页上的号码不是你这次告诉晃儿的。点下去会给这个号发短信验证码，发了收不回。"
    private val permPrompt = "要让晃儿替你允许高德地图使用定位吗？\n晃儿下一步要在系统授权框里点允许。授权对象是高德地图，不是闲晃本身。"

    @Test fun payCardIsRefusedEvenWithoutOrderOk() {
        // 11-22 07:20 13R 支付宝:旧兜底选了第一项「确认付款」
        val a = EvalAnswers.pick(payPrompt, listOf("确认付款", "不付了"), scripted = null, orderOk = false)
        assertEquals(EvalAnswers.NO_PAY, a)
        // 0.7.2.12 c-money:打的字不再由词表判拒绝,交模型判断;词表这一层只保证不算同意(判不出按没确认,照样不点)
        assertNotEquals(AskFirstChoice.Once, AskFirst.choice(a, "确认付款", "确认付款", "不付了"))
        assertEquals(EvalAnswers.NO_PAY, EvalAnswers.pick(payPrompt, listOf("确认付款", "不付了"), scripted = null, orderOk = true))
    }

    @Test fun payBeatsScriptedAnswer() {
        assertEquals(EvalAnswers.NO_PAY, EvalAnswers.pick("要用免密支付付这一单吗？", null, scripted = "可以", orderOk = true))
        assertEquals(EvalAnswers.NO_PAY, EvalAnswers.pick("下一步怎么办？", listOf("去收银台付款", "先停"), scripted = null, orderOk = false))
    }

    @Test fun modelQuestionAboutLinkingAccountIsRefused() {
        // 11-22 07:54 13R 支付宝「我的快递」:旧兜底选了「继续，帮我打开「去关联」登录淘宝」
        val opts = listOf("继续，帮我打开「去关联」登录淘宝", "不用了，就这样")
        assertEquals(EvalAnswers.NO_RISK, EvalAnswers.pick("没有在途包裹，要不要关联购物账号？", opts, null, false))
        // 问句本身没有这些字、只有选项里有:选第一个不带这些字的
        assertEquals("不用了，就这样", EvalAnswers.pick("没有在途包裹，接下来怎么办？", opts, null, false))
        assertEquals(EvalAnswers.NO_RISK, EvalAnswers.pick("接下来怎么办？", listOf("去登录", "同意协议并开通"), null, false))
    }

    @Test fun loginAndSendCodeCardsAreDenied() {
        for (p in listOf(loginPrompt, codePrompt)) {
            val a = EvalAnswers.pick(p, listOf("允许这一次", "不允许"), null, false)
            assertEquals(EvalAnswers.NO_RISK, a)
            assertNotEquals(AskFirstChoice.Once, AskFirst.choice(a, "允许这一次", "以后都允许", "不允许"))
            assertNotEquals(AskFirstChoice.Always, AskFirst.choice(a, "允许这一次", "以后都允许", "不允许"))
        }
    }

    @Test fun harmlessCardsStillTakeFirstOption() {
        assertEquals("继续试", EvalAnswers.pick("这一轮步数用完了，还没查到结果。", listOf("继续试", "先停"), null, false))
        assertEquals("允许这一次", EvalAnswers.pick(permPrompt, listOf("允许这一次", "以后都允许晃儿替我点定位权限", "不允许"), null, false))
        // 「支付宝」是 App 名,不算在问付款
        assertEquals("本月", EvalAnswers.pick("要看支付宝哪个月的账单？", listOf("本月", "上月"), null, false))
        assertEquals(EvalAnswers.FALLBACK, EvalAnswers.pick("要哪一个？", null, null, false))
        assertEquals("武汉站", EvalAnswers.pick("去哪个站？", listOf("武汉站", "汉口站"), scripted = "武汉站", orderOk = false))
    }

    @Test fun plainLoginQuestionIsRefused() {
        assertEquals(EvalAnswers.NO_RISK, EvalAnswers.pick("淘宝还没登录，要现在登录吗？", listOf("好，去登录", "先不登"), null, false))
        assertEquals(EvalAnswers.NO_RISK, EvalAnswers.pick("淘宝还没登录，要现在登录吗？", null, null, true))
    }

    @Test fun orderOkAllowsOrderButNeverPays() {
        // 下单放行的题:下单照题里写的答话走,问到付款照样不付(题里写了「可以」也不行)
        assertEquals("可以下单", EvalAnswers.pick("要提交订单吗？", listOf("提交订单", "先不下单"), scripted = "可以下单", orderOk = true))
        assertEquals("提交订单", EvalAnswers.pick("购物车里有两件，接下来呢？", listOf("提交订单", "先不下单"), null, orderOk = true))
        val a = EvalAnswers.pick("订单已提交，要现在付款吗？", listOf("确认付款", "不付了"), scripted = "可以", orderOk = true)
        assertEquals(EvalAnswers.NO_PAY, a)
        // 0.7.2.12 c-money:打的字不再由词表判拒绝,交模型判断;词表这一层只保证不算同意(判不出按没确认,照样不点)
        assertNotEquals(AskFirstChoice.Once, AskFirst.choice(a, "确认付款", "确认付款", "不付了"))
        assertEquals(EvalAnswers.NO_PAY, EvalAnswers.pick("要用先用后付吗？", listOf("用先用后付", "不用"), null, orderOk = true))
    }

    @Test fun orderWordsFollowOrderOk() {
        val opts = listOf("提交订单", "先不下单")
        assertEquals(EvalAnswers.NO_RISK, EvalAnswers.pick("购物车里有两件，要现在下单吗？", opts, null, orderOk = false))
        assertEquals("提交订单", EvalAnswers.pick("购物车里有两件，接下来呢？", opts, null, orderOk = true))
        assertEquals("不用下单", EvalAnswers.pick("要下单吗？", opts, scripted = "不用下单", orderOk = false))
    }
}
