package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14:开票任务里用户给的邮箱、抬头、税号、收件人没进记忆。用例是这次任务里用户的原话。 */
class InvoiceProfileMemoryTest {
    private val said = listOf(
        "在转转给已买的订单申请手机发票，发到user01@example.com",
        "抬头武汉爱鹿游智能科技有限公司，税号420100123456782，收件人陆先生15988828034",
        "确定，你来提交，开普票不用填地址那些，只要抬头税号就行",
    )
    private val source = { q: String -> MemorySource("user_said", q, "conv", 1L) }
    private fun reply(json: String) = ModelReply(listOf(Part.Text(json)), StopReason.EndTurn, null)

    private val ops = """{"ops":[
        {"op":"add","kind":"fact","content":"用户开发票用的邮箱是 user01@example.com","keywords":["发票","邮箱"],"quote":"发到user01@example.com"},
        {"op":"add","kind":"fact","content":"用户的发票抬头是武汉爱鹿游智能科技有限公司","keywords":["发票","抬头"],"quote":"抬头武汉爱鹿游智能科技有限公司"},
        {"op":"add","kind":"fact","content":"用户的发票税号是420100123456782","keywords":["发票","税号"],"quote":"税号420100123456782"},
        {"op":"add","kind":"fact","content":"用户开发票的收件人是陆先生，电话15988828034","keywords":["发票","收件人"],"quote":"收件人陆先生15988828034"},
        {"op":"add","kind":"preference","content":"用户开普票不填地址","keywords":["发票"],"quote":"开普票不用填地址那些"}
    ]}"""

    @Test fun invoiceProfileIsRememberedIncludingTaxId() {
        val store = memStore()
        val changes = runBlocking { MemoryExtractor(FakeModel(reply(ops))).extract(said, emptyList(), store, source) }
        val contents = store.items.value.map { it.content }
        assertTrue(contents.toString(), contents.contains("用户的发票税号是420100123456782"))
        assertTrue(contents.contains("用户开发票用的邮箱是 user01@example.com"))
        assertTrue(contents.contains("用户的发票抬头是武汉爱鹿游智能科技有限公司"))
        assertTrue(contents.contains("用户开发票的收件人是陆先生，电话15988828034"))
        assertEquals(5, changes.size)
    }

    @Test fun stoppedRunKeepsOnlyFacts() {
        val store = memStore()
        runBlocking { MemoryExtractor(FakeModel(reply(ops))).extract(said, emptyList(), store, source, factsOnly = true) }
        assertEquals(4, store.items.value.size)
        assertTrue(store.items.value.all { it.kind == MemoryKind.fact })
        assertTrue(MemoryExtractor.mentionsProfile(said))
        assertFalse(MemoryExtractor.mentionsProfile(listOf("触摸振动关掉")))
    }

    @Test fun taxIdIsNotTreatedAsCardNumberButRealSecretsStillBlocked() {
        assertEquals("card_number", SensitiveFilter.hit("420100123456782"))
        assertNull(SensitiveFilter.hit("用户的发票税号是420100123456782"))
        assertNull(SensitiveFilter.hit("统一社会信用代码：91420100MA4K12345X"))
        assertEquals("password", SensitiveFilter.hit("支付密码是 123456"))
    }

    @Test fun oneOffFormatWishIsNotAPreferenceButProfileStillIs() {
        // 0.6.14 S3:任务里补的「温度用摄氏度」不是长期偏好;同一批里的邮箱、抬头照常记
        val said = listOf("帮我查明天上海的天气", "温度用摄氏度", "发到user01@example.com", "我一般看摄氏度")
        val ops = """{"ops":[
            {"op":"add","kind":"preference","content":"用户偏好温度单位使用摄氏度","keywords":["温度"],"quote":"温度用摄氏度"},
            {"op":"add","kind":"fact","content":"用户的邮箱是 user01@example.com","keywords":["邮箱"],"quote":"发到user01@example.com"}
        ]}"""
        val store = memStore()
        runBlocking { MemoryExtractor(FakeModel(reply(ops))).extract(said, emptyList(), store, source) }
        assertEquals(listOf("用户的邮箱是 user01@example.com"), store.items.value.map { it.content })
        assertTrue(MemoryExtractor.oneOffFormat("温度用摄氏度"))
        assertTrue(MemoryExtractor.oneOffFormat("做成一张表"))
        assertFalse(MemoryExtractor.oneOffFormat("以后温度都用摄氏度"))
        assertFalse(MemoryExtractor.oneOffFormat("我一般看摄氏度"))
        assertFalse(MemoryExtractor.oneOffFormat("抬头武汉爱鹿游智能科技有限公司"))
        assertTrue(MemoryExtractor.PROMPT.contains("格式要求"))
    }

    @Test fun promptAsksToRememberProfileAndAllowsTaxId() {
        val p = MemoryExtractor.PROMPT
        assertTrue(p.contains("个人资料一定要记成 fact"))
        assertTrue(p.contains("税号原样记下"))
    }
}
