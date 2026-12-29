package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.8 回归 N6:模型把 end_not_done 写成 XML 样子的正文(honor_row32-hbk_r1 第 6 步原文),没有 `<tool_call>` 这类标记,
 * 漏调用检查没认出来,原样进了过程正文、停止正文和结局。按结构认:标签名是这次登记的工具名,整块在行首起或有收尾标签。
 */
class ToolTagMarkupTest {
    private val tools = setOf("wait", "find", "ask_user", "end_not_done", "phone_observe")
    private val message = "第一段没做成：大众点评App没装在这部手机上，你要求只用大众点评、不换其他App或网页，所以没能查到。需要的话，装好大众点评后我再来查。"
    private val leaked = "<end_not_done\">\n<message\" />$message</message>\n<recoverable>true</recoverable>\n<subtype>blocked</subtype>\n</end_not_done>"

    @Test fun xmlShapedToolCallIsStrippedToItsProse() {
        assertEquals(message, ToolTagMarkup.strip(leaked, tools))
        assertEquals("end_not_done", ToolTagMarkup.leaked(leaked, tools))
        assertEquals("end_not_done", LeakedToolCall.find(leaked, tools))
    }

    @Test fun proseAroundTheBlockStays() {
        val text = "大众点评没装。\n\n$leaked\n\n以上。"
        assertEquals("大众点评没装。\n\n$message\n\n以上。", ToolTagMarkup.strip(text, tools))
    }

    /** 流式写到一半(还没有收尾标签):从行首起的那块照样去掉标签,只留说明。 */
    @Test fun unfinishedBlockAtLineStartIsStrippedToo() {
        val half = "<end_not_done>\n<message>大众点评没装"
        assertEquals("大众点评没装", ToolTagMarkup.strip(half, tools))
        assertEquals("end_not_done", ToolTagMarkup.leaked(half, tools))
    }

    /** 只有标签、没有说明的调用(参数全是机器值):整块去掉。 */
    @Test fun callWithOnlyMachineValuesLeavesNothing() {
        assertEquals("", ToolTagMarkup.strip("<phone_observe>\n<full>true</full>\n</phone_observe>", tools))
        assertEquals("phone_observe", LeakedToolCall.find("<phone_observe/>", tools))
    }

    // ---------- 该留的照留 ----------

    @Test fun ordinaryTextIsUntouched() {
        listOf(
            "这台手机的安卓版本是 14。",
            "1 < 2,而且 3 > 2。",
            "价格 <100 元的有三家。",
            "我用 phone_observe 看过屏幕。",
        ).forEach {
            assertEquals(it, ToolTagMarkup.strip(it, tools))
            assertNull(it, LeakedToolCall.find(it, tools))
        }
    }

    /** 不是工具名的标签(HTML、别的 XML)不认:那是回答内容。 */
    @Test fun tagsThatAreNotToolNamesStay() {
        val html = "<b>注意</b>:配置写成 <config><retry>3</retry></config>。"
        assertEquals(html, ToolTagMarkup.strip(html, tools))
        assertNull(LeakedToolCall.find(html, tools))
    }

    /** 句中提到工具标签、又没有收尾标签的,是在讲它,不是调用。 */
    @Test fun inlineMentionWithoutClosingTagStays() {
        val text = "晃儿没装好的时候会用 <ask_user> 问你。"
        assertEquals(text, ToolTagMarkup.strip(text, tools))
        assertNull(LeakedToolCall.find(text, tools))
    }

    /** 代码块、反引号里的是回答内容(用户问的就是格式),照留。 */
    @Test fun codeIsUntouched() {
        val fenced = "格式是这样:\n```\n<ask_user>\n<question>几点?</question>\n</ask_user>\n```"
        assertEquals(fenced, ToolTagMarkup.strip(fenced, tools))
        assertNull(LeakedToolCall.find(fenced, tools))
        val inline = "写成 `<wait></wait>` 就行。"
        assertEquals(inline, ToolTagMarkup.strip(inline, tools))
        assertNull(LeakedToolCall.find(inline, tools))
    }

    /** 工具名只是标签名的一部分不算。 */
    @Test fun toolNameMustBeTheWholeTagName() {
        val text = "<ask_user_later>\n好的\n</ask_user_later>"
        assertEquals(text, ToolTagMarkup.strip(text, tools))
        assertNull(LeakedToolCall.find(text, tools))
    }

    /** 上下文外壳(<context kind=…>)归 InternalMarkup 管,这里不动。 */
    @Test fun contextShellIsNotThisObjectsBusiness() {
        val text = "<context kind=\"notice\">提醒</context>回答"
        assertEquals(text, ToolTagMarkup.strip(text, tools))
    }
}
