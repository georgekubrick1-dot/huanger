package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.tools.ShownInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行过程里「输入文字 · 搜索框 · 杨枝甘露」的输入内容(0.6.16):只有普通搜索框、文本框写,最多 12 个字;
 * 密码框、验证码框、支付密码这类敏感框永远不写(看 isPassword、名字、提示字、资源 ID)。
 */
class ShownInputRecordTest {
    private fun field(name: String = "", placeholder: String? = null, rid: String? = null, secret: Boolean = false) =
        UiElement("@e1", "input", name, 100, 100, listOf(0, 0, 10, 10), rid, true, true, false, secret = secret, placeholder = placeholder)

    /** 在一屏只有 [el] 的手机上往它里面输入 [text],返回记下的输入活动。 */
    private fun typeInto(el: UiElement, text: String, portSecret: Boolean = false): RunEvent.Activity {
        val fake = FakeScreen().apply { result = ActionResult.Ok(secret = portSecret) }
        val screen: ScreenPort = object : ScreenPort by fake {
            override suspend fun snapshot() = ScreenSnapshot("s1", "com.x", listOf(el), 1080, 2400)
        }
        val m = FakeModel(
            ModelReply(listOf(Part.ToolCall("a", "phone_observe", "{}")), StopReason.ToolUse, null),
            ModelReply(listOf(Part.ToolCall("b", "phone_type_text", """{"ref":"@e1","snapshotId":"s1","text":"$text"}""")), StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("x"),
        )
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(mediaId: Int, png: ByteArray) = Unit
        }
        kotlinx.coroutines.runBlocking { AgentLoop(m, toolDispatcher(screen, false), "BASE", sink = sink).run("g") }
        return events.filterIsInstance<RunEvent.Activity>().single { it.label == "phone_type_text" }
    }

    @Test fun searchBoxShowsWhatWasTyped() {
        val a = typeInto(field(placeholder = "搜索框"), "杨枝甘露")
        assertEquals("搜索框", a.subject)
        assertEquals("杨枝甘露", a.input)
    }

    @Test fun longTextIsCutAtTwelveChars() {
        val a = typeInto(field(name = "备注"), "少冰少糖不要珍珠多加椰果谢谢老板")
        assertEquals("少冰少糖不要珍珠多加椰果…", a.input)
    }

    @Test fun sensitiveFieldsNeverShowInput() {
        val cases = listOf(
            field(name = "密码", secret = true) to false,
            field(name = "账号") to true, // 端口说是密码框
            field(placeholder = "请输入验证码") to false,
            field(placeholder = "请输入支付密码") to false,
            field(name = "", rid = "et_password") to false,
            field(name = "", rid = "sms_code_input") to false,
            field(placeholder = "银行卡号") to false,
        )
        for ((el, portSecret) in cases) {
            val a = typeInto(el, "hunter2", portSecret)
            assertNull("$el", a.input)
            assertFalse("$el", a.toString().contains("hunter2"))
        }
    }

    @Test fun rules() {
        assertTrue(ShownInput.allowed(field(placeholder = "搜索商品")))
        assertFalse(ShownInput.allowed(field(placeholder = "输入 PIN")))
        assertFalse(ShownInput.allowed(field(name = "动态码")))
        assertFalse(ShownInput.allowed(null))
        assertNull(ShownInput.text("123456"))
        assertEquals("天气", ShownInput.text(" 天气 "))
        assertEquals("一二三四五六七八九十一二", ShownInput.clip("一二三四五六七八九十一二"))
    }
}
