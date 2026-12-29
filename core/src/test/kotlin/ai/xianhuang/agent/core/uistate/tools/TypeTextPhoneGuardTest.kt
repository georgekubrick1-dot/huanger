package ai.xianhuang.agent.core.uistate.tools

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.PageDialog
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.0.1 g2-B1:phone_type_text / web_type_text 执行时接 [ai.xianhuang.agent.core.action.PhoneFillGuard]。
 * 用户没给过的号不打进输入框(不调端口),给过的(原话、点中的选项、任务目标、之前几轮)照打;不是手机号的字不受影响。
 */
class TypeTextPhoneGuardTest {
    private fun call(text: String) = Part.ToolCall("c1", "phone_type_text", """{"text":"$text"}""")
    private fun words(vararg said: String) = UserUtterances().apply { said.forEach { add(it) } }

    @Test fun unvouchedPhoneIsNotTyped() = runTest {
        val s = FakeScreen()
        val r = toolDispatcher(s, utterances = words("淘宝上帮我找一款卖得最火的数据线")).execute(call("18512345028"))
        assertEquals("phone_not_from_user", r.content["error"]!!.jsonPrimitive.content)
        assertTrue("port must not be called: ${s.calls}", s.calls.none { it.startsWith("type") })
        // 带 +86、空格的写法一样拦
        val s2 = FakeScreen()
        toolDispatcher(s2, utterances = words("帮我登录淘宝")).execute(call("+86 185 1234 5028"))
        assertTrue(s2.calls.none { it.startsWith("type") })
    }

    @Test fun phoneTheUserGaveIsTyped() = runTest {
        val s = FakeScreen()
        val r = toolDispatcher(s, utterances = words("用 185-1234-5028 登录淘宝")).execute(call("18512345028"))
        assertNull(r.content["error"])
        assertEquals(listOf("type null null 18512345028"), s.calls)
        // 用户在卡上点中的选项也算
        val picked = FakeScreen()
        val w = words("帮我登录淘宝").apply { addChoice("用 18512345028") }
        toolDispatcher(picked, utterances = w).execute(call("18512345028"))
        assertEquals(listOf("type null null 18512345028"), picked.calls)
    }

    @Test fun goalAndPriorTurnsCount() = runTest {
        val spec = RunSpec(RunId("r"), "我的号是 18512345028,帮我登录淘宝", "t")
        val s = FakeScreen()
        toolDispatcher(s, utterances = words("继续"), runSpec = spec).execute(call("18512345028"))
        assertEquals(listOf("type null null 18512345028"), s.calls)
        // 之前几轮的原话和插话里给过的号也算
        val prior = RunSpec(
            RunId("r2"), "继续登录", "t",
            priorTurns = listOf(Turn("帮我买数据线", "ok", "succeeded", steers = listOf("用 +86 139 0000 1111 登"))),
        )
        val s2 = FakeScreen()
        toolDispatcher(s2, utterances = words("继续"), runSpec = prior).execute(call("13900001111"))
        assertEquals(listOf("type null null 13900001111"), s2.calls)
        // 子任务未传 utterances 但带真实 RunSpec 时,未授权号码照拦,转交的 userWords 照放
        val childSpec = RunSpec(RunId("c1"), "打开网页查物流", "t", userWords = listOf("手机号 13800138000"))
        val wChild = FakeWebPort()
        val dChild = toolDispatcher(FakeScreen(), web = wChild, runSpec = childSpec)
        assertEquals("phone_not_from_user", dChild.execute(Part.ToolCall("cw1", "web_type_text", """{"text":"18512345028"}""")).content["error"]!!.jsonPrimitive.content)
        assertNull(dChild.execute(Part.ToolCall("cw2", "web_type_text", """{"text":"13800138000"}""")).content["error"])
        assertEquals(listOf("type null 13800138000"), wChild.calls)
    }

    @Test fun coordinateTypingAndWebTypeTextAlsoGuardUnvouchedPhones() = runTest {
        val phone = FakeScreen()
        val dPhone = toolDispatcher(phone, utterances = words("帮我找数据线"))
        dPhone.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val xyBlocked = dPhone.execute(Part.ToolCall("c2", "phone_type_text", """{"x":500,"y":300,"text":"18512345028"}"""))
        assertEquals("phone_not_from_user", xyBlocked.content["error"]!!.jsonPrimitive.content)
        assertTrue(phone.calls.none { it.startsWith("type") })

        val web = FakeWebPort()
        val dWeb = toolDispatcher(FakeScreen(), web = web, utterances = words("打开淘宝网页看看"))
        val webBlocked = dWeb.execute(Part.ToolCall("w1", "web_type_text", """{"text":"18512345028"}"""))
        assertEquals("phone_not_from_user", webBlocked.content["error"]!!.jsonPrimitive.content)
        assertTrue(web.calls.none { it.startsWith("type") })

        dWeb.utterances!!.add("用 18512345028 登录")
        val webAllowed = dWeb.execute(Part.ToolCall("w2", "web_type_text", """{"text":"18512345028"}"""))
        assertNull(webAllowed.content["error"])
        assertEquals(listOf("type null 18512345028"), web.calls)
    }

    @Test fun webInteractPromptDialogGuardsUnvouchedPhones() = runTest {
        val web = FakeWebPort().apply { dialog = PageDialog(PageDialog.PROMPT, "请输入手机号") }
        val d = toolDispatcher(FakeScreen(), web = web, utterances = words("看看这个页面"))
        val blocked = d.execute(Part.ToolCall("d1", "web_interact", """{"action":"dialog","answer":"accept","text":"18512345028"}"""))
        assertEquals("phone_not_from_user", blocked.content["error"]!!.jsonPrimitive.content)
        assertTrue(web.calls.none { it.startsWith("dialog") })

        // dismiss 不拦;用户给过号码后 accept 放行
        assertNull(d.execute(Part.ToolCall("d2", "web_interact", """{"action":"dialog","answer":"dismiss"}""")).content["error"])
        web.dialog = PageDialog(PageDialog.PROMPT, "请输入手机号")
        d.utterances!!.add("填 18512345028")
        assertNull(d.execute(Part.ToolCall("d3", "web_interact", """{"action":"dialog","answer":"accept","text":"18512345028"}""")).content["error"])
        assertEquals(listOf("dialog false -", "dialog true 18512345028"), web.calls)
    }

    @Test fun otherTextAndUnwiredContextsAreUntouched() = runTest {
        val s = FakeScreen()
        toolDispatcher(s, utterances = words("搜一下数据线")).execute(call("数据线 快充"))
        toolDispatcher(s, utterances = words("搜一下数据线")).execute(call("订单号 18512345028"))
        // utterances 与 runSpec 均未接线的旧入口不拦
        toolDispatcher(s).execute(call("18512345028"))
        assertEquals(listOf("type null null 数据线 快充", "type null null 订单号 18512345028", "type null null 18512345028"), s.calls)
    }
}
