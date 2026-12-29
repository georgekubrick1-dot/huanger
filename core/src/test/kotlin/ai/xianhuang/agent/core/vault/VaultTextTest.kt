package ai.xianhuang.agent.core.vault

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.MemoryPersistence
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.SensitiveFilter
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.19 密码箱文本条目(ADR 0047):种类与校验、SensitiveFilter 六类、事前拦截(ask_user 改出密码箱卡片)、
 * 事后兜底(记忆转存密码箱只留引用)、聊天输入框只在用户明确要求发送时填并先核对收件人。测试里的号码都是校验位凑好的假号。
 */
class VaultTextTest {
    private val id = "11010519491231002X"
    private val card = "4111111111111111"

    @Test fun kindsValidateAndMask() {
        assertTrue(VaultKind.IdNumber.valid(id.toCharArray()))
        assertFalse(VaultKind.IdNumber.valid("110105194912310021".toCharArray()))
        assertTrue(VaultKind.CardNumber.valid(card.toCharArray()))
        assertFalse(VaultKind.CardNumber.valid("4111111111111112".toCharArray()))
        assertTrue(VaultKind.Digits.valid("975318".toCharArray()))
        assertFalse(VaultKind.Digits.valid("97a318".toCharArray()))
        assertTrue(VaultKind.Password.valid("Hunter2!x".toCharArray()))
        assertFalse(VaultKind.ApiKey.valid("sk a".toCharArray()))
        assertEquals("•••• 002X", VaultKind.IdNumber.mask(id.toCharArray()))
        assertEquals("•••• 1111", VaultKind.CardNumber.mask(card.toCharArray()))
        assertFalse(VaultKind.Password.mask("Hunter2!x".toCharArray()).contains("x"))
        assertTrue(VaultKind.ApiKey.mask("sk-abcdefgh12345678".toCharArray()).startsWith("sk-"))
    }

    @Test fun sensitiveFilterSplitsOtpAndCvvAndKeepsHit() {
        assertEquals("password", SensitiveFilter.category("支付密码是123456"))
        assertEquals("otp", SensitiveFilter.category("验证码 482193"))
        assertEquals("otp", SensitiveFilter.category("otp 552211"))
        assertEquals("cvv", SensitiveFilter.category("信用卡 CVV 是 1234"))
        assertEquals("id_number", SensitiveFilter.category("我的身份证 $id"))
        assertEquals("card_number", SensitiveFilter.category("卡号 4111 1111 1111 1111，安全码 123"))
        assertNull(SensitiveFilter.category("我手机号 13800138000"))
        // hit() 对外不变:命中与否一致
        for (t in listOf("验证码 482193", "信用卡 CVV 是 1234", "支付密码是123456", "我的身份证 $id")) assertTrue(SensitiveFilter.hit(t) != null)
        // 卡号和安全码同一句:只把卡号列为可存
        val found = SensitiveFilter.find("卡号 4111 1111 1111 1111，安全码 123")
        assertEquals(listOf("card_number"), found.filter { it.category in SensitiveFilter.VAULTABLE }.map { it.category })
        assertEquals(card, found.first { it.category == "card_number" }.value)
        assertEquals(id, SensitiveFilter.find("身份证号 $id").single { it.category == "id_number" }.value)
        assertEquals("hunter2!", SensitiveFilter.find("my password is hunter2!").single().value)
        assertEquals("sk-a1B2c3D4e5F6g7H8i9J0k1L2", SensitiveFilter.find("key 是 sk-a1B2c3D4e5F6g7H8i9J0k1L2").single { it.category == "api_key" }.value)
        assertFalse(SensitiveFilter.find("x").toString().contains("hunter"))
    }

    @Test fun offersOnlyVaultableAndRemembersHandled() {
        val conv = "c-" + System.nanoTime()
        assertTrue(VaultIntake.offers("验证码 482193 记一下", conv).isEmpty())
        val o = VaultIntake.offers("我身份证号 $id，帮我记住", conv).single()
        assertEquals(VaultKind.IdNumber, o.kind); assertEquals("身份证", o.name)
        assertFalse(o.toString().contains("002X"))
        VaultIntake.handled(o)
        assertTrue(VaultIntake.offers("我身份证号 $id", conv).isEmpty())
        // 别的对话照常问
        assertEquals(1, VaultIntake.offers("我身份证号 $id", "$conv-2").size)
        val ref = VaultIntake.memoryReference(VaultKind.IdNumber, "身份证")
        assertTrue(ref.contains("见密码箱『身份证』")); assertNull(SensitiveFilter.hit(ref))
    }

    @Test fun sayingAValueIsNotNeededIsNotAskingForIt() {
        // 0.7.3.20 Fold7:问的是账单地址
        assertNull(VaultIntake.asksFor("若接受续费，请提供付款方式对应的账单地址（国家、省市、街道门牌、邮编），可以填中国地址；不用发卡号。也可以回复「先不买」。"))
        for (q in listOf("账单地址填哪里？密码不用告诉我。", "请勿把银行卡号发到聊天里，选哪种付款方式？", "Which address should I use? No need to send the card number."))
            assertNull(q, VaultIntake.asksFor(q))
        // 同一问里别的小句确实在要,照样认
        assertEquals(VaultKind.Password, VaultIntake.asksFor("不用发卡号，请告诉我登录密码"))
        assertEquals(VaultKind.CardNumber, VaultIntake.asksFor("不需要登录，请提供银行卡号"))
        assertEquals(VaultKind.IdNumber, VaultIntake.asksFor("如果不用本人，请提供身份证号"))
    }

    @Test fun asksForDetectsRequestsButNotCodes() {
        assertEquals(VaultKind.IdNumber, VaultIntake.asksFor("请告诉我你的身份证号码"))
        assertEquals(VaultKind.CardNumber, VaultIntake.asksFor("银行卡号是多少？"))
        assertEquals(VaultKind.Password, VaultIntake.asksFor("12306 的登录密码是什么？"))
        assertEquals(VaultKind.ApiKey, VaultIntake.asksFor("Please provide your API key"))
        assertNull(VaultIntake.asksFor("短信验证码是多少？"))
        assertNull(VaultIntake.asksFor("要存进密码箱吗？"))
        assertNull(VaultIntake.asksFor("用哪张银行卡付款？"))
        val field = UiElement("1", "EditText", "", 0, 0, listOf(0, 0, 10, 10), "id/cert_no", false, true, false, placeholder = "请输入证件号码")
        assertEquals(VaultKind.IdNumber, VaultIntake.fieldKind(field))
        assertEquals(VaultKind.Password, VaultIntake.fieldKind(field.copy(placeholder = "请输入", resourceId = null, secret = true)))
        assertNull(VaultIntake.fieldKind(field.copy(placeholder = "短信验证码", resourceId = null)))
    }

    @Test fun chatFieldsNeedAnExplicitSendRequest() {
        val wx = VaultFillTarget("com.tencent.mm", password = false, hints = listOf("发消息"))
        assertEquals(VaultFillTargets.Verdict.Chat, VaultFillTargets.check(VaultKind.IdNumber, wx))
        // 密码只填密码框;聊天 App 的登录密码框照常
        assertEquals(VaultFillTargets.Verdict.Refuse("vault_no_field"), VaultFillTargets.check(VaultKind.Digits, wx))
        assertEquals(VaultFillTargets.Verdict.Fill, VaultFillTargets.check(VaultKind.Password, wx.copy(password = true)))
        // 别的 App 里看着像聊天输入框的也算
        assertEquals(VaultFillTargets.Verdict.Chat, VaultFillTargets.check(VaultKind.CardNumber, VaultFillTarget("com.shop", false, listOf("id/chat_input"))))
        assertEquals(VaultFillTargets.Verdict.Fill, VaultFillTargets.check(VaultKind.IdNumber, VaultFillTarget("com.MobileTicket", false, listOf("证件号码"))))
        assertTrue(VaultFillTargets.check(VaultKind.IdNumber, VaultFillTarget("xianhuang.mobile", true)) is VaultFillTargets.Verdict.Refuse)
        assertTrue(VaultFillTargets.askedToSend(VaultKind.IdNumber, "身份证", listOf("把我的身份证号发给张三")))
        assertTrue(VaultFillTargets.askedToSend(VaultKind.CardNumber, "银行卡", listOf("把银行卡号告诉老婆")))
        assertFalse(VaultFillTargets.askedToSend(VaultKind.IdNumber, "身份证", listOf("帮我订明天去上海的票")))
        assertFalse(VaultFillTargets.askedToSend(VaultKind.Digits, "支付密码", listOf("把支付密码发给张三")))
    }

    @Test fun recipientReadFromTheChatPage() {
        fun e(name: String, y: Int, editable: Boolean = false) = UiElement(name, "TextView", name, 100, y, listOf(0, y - 10, 200, y + 10), null, false, editable, false)
        val r = VaultChatRecipient.read(listOf(e("返回", 50), e("张三(备注:老张)", 60), e("对方正在输入…", 90),
            e("李四:你好", 900), e("张三:身份证发我一下", 1000), e("", 1900, editable = true)), 2000)
        assertEquals("张三(备注:老张)", r.title)
        assertTrue(r.details.contains("对方正在输入…"))
        assertEquals(listOf("李四:你好", "张三:身份证发我一下"), r.recent)
        assertTrue(VaultRecipient("家庭群(5)").group)
    }

    // ---------- 工具层 ----------

    private class Port(var kinds: Map<String, VaultKind> = emptyMap(), var saveAs: VaultSave = VaultSave.Saved(false)) : VaultPort {
        val saved = mutableListOf<VaultSaveRequest>()
        val prefilled = mutableListOf<String>()
        val asked = mutableListOf<VaultUseRequest>()
        override suspend fun entries() = kinds.keys.toList()
        override suspend fun kinds() = kinds
        override suspend fun save(request: VaultSaveRequest): VaultSave {
            saved += request
            request.prefill?.withChars { prefilled += String(it) }
            if (saveAs is VaultSave.Saved) kinds = kinds + (request.entry to request.kind)
            return saveAs
        }
        override suspend fun unlock(request: VaultUseRequest): VaultUnlock { asked += request; return VaultUnlock.Granted(SecretText(id.toCharArray())) }
        companion object { const val id = "11010519491231002X" }
    }

    private class ChatScreen(val target: VaultFillTarget) : ScreenPort by FakeScreen() {
        var typed: String? = null
        override suspend fun fillSecret(ref: String?, snapshotId: String?, plain: Boolean, unlock: suspend (VaultFillTarget) -> SecretText?): ActionResult {
            val s = unlock(target) ?: return ActionResult.Failed("not_authorized")
            typed = s.withChars { String(it) }
            return ActionResult.Ok(changed = true, hint = "field", secret = true)
        }
    }

    private fun spec(origin: RunOrigin = RunOrigin.Ui) = RunSpec(RunId("r"), "t", "t", provenance = RunProvenance(origin, Attendance.Present))

    private fun memory() = MemoryStore(object : MemoryPersistence {
        var items = emptyList<MemoryItem>()
        override fun load() = items
        override fun save(items: List<MemoryItem>) { this.items = items }
    }, clock = { 1L }, ids = { "m" + System.nanoTime() })

    @Test fun chatBoxFilledOnlyWhenTheUserAskedToSendAndShowsTheRecipient() = runBlocking {
        val wx = VaultFillTarget("com.tencent.mm", false, listOf("发消息"), recipient = VaultRecipient("张三"))
        for ((said, filled) in listOf("把我的身份证号发给张三" to true, "帮我看看张三发了什么" to false)) {
            val port = Port(mapOf("身份证" to VaultKind.IdNumber))
            val screen = ChatScreen(wx)
            val u = UserUtterances().apply { add(said) }
            val r = toolDispatcher(screen, runSpec = spec(), vault = port, utterances = u)
                .execute(Part.ToolCall("c", "phone_vault_fill", """{"entry":"身份证","reason":"发给张三"}"""), ActionPass())
            if (filled) {
                assertEquals(JsonPrimitive(true), r.content["filled"])
                assertEquals("张三", port.asked.single().recipient?.title)
                assertFalse(r.content.toString().contains("002X"))
            } else {
                assertEquals(JsonPrimitive("vault_chat_field"), r.content["error"])
                assertTrue(port.asked.isEmpty()); assertNull(screen.typed)
            }
        }
    }

    @Test fun askUserForAnIdNumberOpensTheVaultCardInstead() = runBlocking {
        val port = Port()
        val d = toolDispatcher(FakeScreen(), runSpec = spec(), vault = port)
        val r = d.execute(Part.ToolCall("c", "ask_user", """{"prompt":"请告诉我你的身份证号码"}"""), ActionPass())
        assertEquals(JsonPrimitive(true), r.content["vault"])
        assertEquals(VaultKind.IdNumber, port.saved.single().kind)
        assertNull(port.saved.single().prefill)
        // 存过了:不再出卡片,直接告诉模型用哪一项
        val again = d.execute(Part.ToolCall("c2", "ask_user", """{"prompt":"身份证号是多少？"}"""), ActionPass())
        assertEquals(JsonPrimitive("身份证"), again.content["entry"])
        assertEquals(1, port.saved.size)
        // 不是用户当面的任务:照常问
        val bg = toolDispatcher(FakeScreen(), runSpec = spec(RunOrigin.Trigger), vault = Port())
            .execute(Part.ToolCall("c3", "ask_user", """{"prompt":"请告诉我你的身份证号码"}"""), ActionPass())
        assertNull(bg.content["vault"])
    }

    @Test fun memorySaveOfAnIdNumberGoesToTheVaultAndKeepsOnlyAReference() = runBlocking {
        val said = "我身份证号 $id，帮我记住"
        val port = Port()
        val mem = memory()
        val u = UserUtterances().apply { add(said) }
        val r = toolDispatcher(FakeScreen(), runSpec = spec(), vault = port, memory = mem, utterances = u)
            .execute(Part.ToolCall("c", "memory_save", """{"kind":"fact","content":"用户的身份证号是 $id","quote":"$said"}"""), ActionPass())
        assertEquals(JsonPrimitive(true), r.content["vault"])
        assertEquals(listOf(id), port.prefilled)
        val item = mem.items.value.single()
        assertTrue(item.content.contains("见密码箱『身份证』"))
        assertFalse(mem.items.value.toString().contains(id))
        assertFalse(r.content.toString().contains(id))
        // 用户点不存:什么也不记
        val port2 = Port(saveAs = VaultSave.Declined)
        val mem2 = memory()
        val r2 = toolDispatcher(FakeScreen(), runSpec = spec(), vault = port2, memory = mem2, utterances = UserUtterances().apply { add("卡号 $card 记一下") })
            .execute(Part.ToolCall("c", "memory_save", """{"kind":"fact","content":"用户的卡号是 $card","quote":"卡号 $card 记一下"}"""), ActionPass())
        assertEquals(JsonPrimitive("vault_declined"), r2.content["error"])
        assertTrue(mem2.items.value.isEmpty())
        // 验证码:不出卡片,照旧 sensitive
        val port3 = Port()
        val r3 = toolDispatcher(FakeScreen(), runSpec = spec(), vault = port3, memory = memory(), utterances = UserUtterances().apply { add("验证码 482193 记一下") })
            .execute(Part.ToolCall("c", "memory_save", """{"kind":"fact","content":"验证码 482193","quote":"验证码 482193 记一下"}"""), ActionPass())
        assertEquals(JsonPrimitive("sensitive"), r3.content["error"])
        assertTrue(port3.saved.isEmpty())
    }

    @Test fun vaultSaveTakesAType() = runBlocking {
        val port = Port()
        toolDispatcher(FakeScreen(), runSpec = spec(), vault = port)
            .execute(Part.ToolCall("c", "vault_save", """{"entry":"银行卡","type":"card_number"}"""), ActionPass())
        assertEquals(VaultKind.CardNumber, port.saved.single().kind)
    }
}
