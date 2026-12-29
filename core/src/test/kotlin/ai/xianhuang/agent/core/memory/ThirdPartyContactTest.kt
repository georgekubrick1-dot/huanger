package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.rules.EffectRules
import ai.xianhuang.agent.core.rules.LoopRuleRegistry
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-12(0.7.3.5 荣耀全量回归,产品 12-10 拍板「不记」):「在联系人里新建一个联系人:姓名「晃测试甲」,电话 13800000000」办完后,
 * 记忆「关于你」里多出一条「用户有一个联系人叫晃测试甲,电话是13800000000」。别人的姓名加联系方式不自动记,用户明说「记住」才记;
 * 用户自己的号码、邮箱和偏好照常记。号码都是假号。
 */
class ThirdPartyContactTest {
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private val source = { q: String -> MemorySource("user_said", q, "conv", 1L) }
    private fun reply(json: String) = ModelReply(listOf(Part.Text(json)), StopReason.EndTurn, null)
    private fun add(kind: String, content: String, quote: String, keywords: String = "") =
        """{"op":"add","kind":"$kind","content":"$content","keywords":[$keywords],"quote":"$quote"}"""

    private fun extract(said: List<String>, vararg ops: String, store: MemoryStore = memStore()): MemoryStore {
        val related = MemoryExtractor.related(said, store.items.value)
        runBlocking { MemoryExtractor(FakeModel(reply("""{"ops":[${ops.joinToString(",")}]}"""))).extract(said, related, store, source) }
        return store
    }

    private fun others(content: String, said: String, keywords: List<String> = emptyList()) = ThirdPartyContact.isOthers(content, keywords, listOf(said))

    // ── 自动提取 ──

    @Test fun contactCreatedInTaskIsNotRemembered() {
        val said = listOf("在联系人里新建一个联系人：姓名「晃测试甲」，电话 13800000000")
        val store = extract(said, add("fact", "用户有一个联系人叫晃测试甲，电话是13800000000", "姓名「晃测试甲」，电话 13800000000", "\"联系人\",\"电话\""))
        assertTrue(store.items.value.toString(), store.items.value.isEmpty())
    }

    @Test fun contactNumberRetoldAsTheUsersOwnIsNotRemembered() {
        // 模型把联系人的号码转述成了用户的:含引文的原话里这个号码紧挨着「联系人」
        val said = listOf("在联系人里新建一个联系人：姓名「晃测试甲」，电话 13800000000")
        val store = extract(said, add("fact", "用户的电话是13800000000", "姓名「晃测试甲」，电话 13800000000"))
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun someoneElsesNumberIsRememberedWhenTheUserSaysRememberIt() {
        val said = listOf("记住张三电话 13812345678")
        val store = extract(said, add("fact", "张三的电话是13812345678", "张三电话 13812345678", "\"张三\",\"电话\""))
        assertEquals(listOf("张三的电话是13812345678"), store.items.value.map { it.content })
        // 「帮我记一下」「帮我记着」同样算明说
        val mom = extract(listOf("帮我记一下我妈的手机号13900000000"), add("fact", "用户妈妈的手机号是13900000000", "我妈的手机号13900000000"))
        assertEquals(1, mom.items.value.size)
        val friend = extract(listOf("朋友小周的邮箱是zhou@example.com，帮我记着"), add("fact", "用户的朋友小周的邮箱是zhou@example.com", "朋友小周的邮箱是zhou@example.com"))
        assertEquals(1, friend.items.value.size)
    }

    @Test fun usersOwnDetailsAndPreferencesStillRemembered() {
        val said = listOf("帮我给我妈订张火车票，我的手机号是13812345678，以后订票都选靠窗")
        val store = extract(said,
            add("fact", "用户的手机号是13812345678", "我的手机号是13812345678", "\"手机号\""),
            add("preference", "用户订火车票都选靠窗", "以后订票都选靠窗", "\"火车票\""),
        )
        assertEquals(listOf("用户的手机号是13812345678", "用户订火车票都选靠窗"), store.items.value.map { it.content })
    }

    @Test fun familyNumberWithoutRememberIsDroppedButTheRestOfTheBatchIsKept() {
        val said = listOf("给我妈打个电话，她的号码是13900000000", "以后点外卖都不要香菜")
        val store = extract(said,
            add("fact", "用户妈妈的电话是13900000000", "她的号码是13900000000"),
            add("preference", "用户点外卖不要香菜", "以后点外卖都不要香菜", "\"外卖\""),
        )
        assertEquals(listOf("用户点外卖不要香菜"), store.items.value.map { it.content })
    }

    @Test fun updateCannotSlipSomeoneElsesNumberIn() {
        val store = memStore().apply { add(MemoryKind.fact, "用户的妈妈叫王芳", listOf("妈妈"), MemorySource("manual", atMs = 0)).getOrThrow() }
        val said = listOf("我妈换号了，新号13900000000")
        val op = """{"ops":[{"op":"update","target":"#1","kind":"fact","content":"用户的妈妈叫王芳，电话13900000000","keywords":["妈妈"],"quote":"我妈换号了，新号13900000000"}]}"""
        fun update() = runBlocking { MemoryExtractor(FakeModel(reply(op))).extract(said, store.items.value, store, source) }
        assertTrue(update().isEmpty())
        assertEquals("用户的妈妈叫王芳", store.items.value.single().content)
        // 同一个改动,规则关掉就会写进去:挡住它的正是这道关
        Rules.overrides = { mapOf(EffectRules.MEMORY_THIRD_PARTY to Tier.Off) }
        assertEquals(1, update().size)
        assertEquals("用户的妈妈叫王芳，电话13900000000", store.items.value.single().content)
    }

    @Test fun ruleCanBeRolledBackFromTheServer() {
        assertEquals(Tier.On, LoopRuleRegistry.byKey.getValue(EffectRules.MEMORY_THIRD_PARTY).tier)
        Rules.overrides = { mapOf(EffectRules.MEMORY_THIRD_PARTY to Tier.Off) }
        val said = listOf("在联系人里新建一个联系人：姓名「晃测试甲」，电话 13800000000")
        val store = extract(said, add("fact", "用户有一个联系人叫晃测试甲，电话是13800000000", "姓名「晃测试甲」，电话 13800000000"))
        assertEquals(1, store.items.value.size)
    }

    @Test fun promptSaysOthersContactsNeedARememberRequest() {
        val p = MemoryExtractor.PROMPT
        assertTrue("别人的姓名和联系方式不记" in p && "用户明说「记住」「记一下」「帮我记着」时才记" in p)
        assertFalse("收件人或联系人(姓名加电话)" in p)
        assertFalse("13911112222" in p)
    }

    // ── 任务里的 memory_save ──

    private fun save(said: String, content: String, quote: String, store: MemoryStore = memStore()): JsonObject =
        runBlocking { toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances().apply { add(said) }).execute(memCall("memory_save", saveArgs("fact", content, quote))).content }

    @Test fun memorySaveRefusesSomeoneElsesContactUnlessAsked() {
        val store = memStore()
        val r = save("在联系人里新建一个联系人：姓名「晃测试甲」，电话 13800000000", "用户有一个联系人叫晃测试甲，电话是13800000000", "姓名「晃测试甲」，电话 13800000000", store)
        assertEquals("false", r["ok"]!!.jsonPrimitive.content)
        assertEquals("others_contact", r["error"]!!.jsonPrimitive.content)
        assertTrue(store.items.value.isEmpty())
        assertEquals("true", save("记住张三电话 13812345678", "张三的电话是13812345678", "记住张三电话 13812345678")["ok"]!!.jsonPrimitive.content)
        assertEquals("true", save("我的手机号是13812345678", "用户的手机号是13812345678", "我的手机号是13812345678")["ok"]!!.jsonPrimitive.content)
    }

    // ── 认法 ──

    @Test fun othersContactsRecognised() {
        assertTrue(others("用户有一个联系人叫晃测试甲，电话是13800000000", "新建联系人晃测试甲 13800000000"))
        assertTrue(others("用户开发票的收件人是林先生，电话13900000000", "收件人林先生13900000000"))
        assertTrue(others("张三的电话是13812345678", "张三电话 13812345678"))
        assertTrue(others("用户同事的座机是021-12345678", "同事座机021-12345678"))
        assertTrue(others("王经理的邮箱是wang@example.com", "王经理邮箱wang@example.com"))
        assertTrue(others("用户老婆的微信号是abc_12345", "我老婆微信号abc_12345"))
        assertTrue(others("用户妈妈住在张江路100号", "我妈住在张江路100号"))
        // 检索词里点了联系人
        assertTrue(others("用户的电话是13800000000", "电话 13800000000", listOf("联系人", "晃测试甲")))
        // 原话里号码紧挨着别人
        assertTrue(others("用户的电话号码是13900000000", "给我妈打电话，号码13900000000"))
    }

    @Test fun usersOwnContactsNotMistakenForOthers() {
        assertFalse(others("用户的手机号是13812345678", "我的手机号是13812345678"))
        assertFalse(others("用户开发票用的邮箱是 user01@example.com", "在转转给已买的订单申请手机发票，发到user01@example.com"))
        assertFalse(others("用户的手机号是13812345678", "帮我妈订票，我的手机号13812345678"))
        assertFalse(others("用户的收件电话是13812345678", "收件人是我，电话13812345678"))
        assertFalse(others("用户的公司电话是021-12345678", "我公司电话021-12345678"))
        assertFalse(others("用户的收货地址是张江路100号", "以后都寄到张江路100号"))
        assertFalse(others("用户在客户端绑定的手机号是13812345678", "客户端绑定的是13812345678"))
        // 没有联系方式的、只到城市的、没提别人的地点照常记
        assertFalse(others("用户的妈妈叫王芳", "我妈叫王芳"))
        assertFalse(others("用户的妈妈住在杭州", "我妈住在杭州"))
        assertFalse(others("用户常去的健身房在张江路100号", "我常去张江路100号的健身房"))
        assertFalse(others("用户的发票税号是420100123456782", "税号420100123456782"))
        assertFalse(others("用户点外卖不要香菜", "以后点外卖都不要香菜"))
    }

    @Test fun rememberWordsInTheQuoteOrItsUtterance() {
        assertTrue(ThirdPartyContact.asked("张三电话 13812345678", listOf("记住张三电话 13812345678")))
        assertTrue(ThirdPartyContact.asked("记一下张三电话 13812345678", emptyList()))
        assertFalse(ThirdPartyContact.asked("张三电话 13812345678", listOf("给张三打电话 13812345678")))
        // 叫晃儿别记的不算
        assertFalse(ThirdPartyContact.asked("张三电话 13812345678", listOf("不用记住，张三电话 13812345678")))
    }
}
