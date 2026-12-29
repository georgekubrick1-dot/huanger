package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LeakedToolCallTest {
    // 和真实工具列表一样,把 wait、find 这种也是常用词的工具名排在前面
    private val tools = listOf("wait", "find", "ask_user", "web_read_page", "phone_observe")

    /** XML 写法的调用,服务端没解析,原样成了正文。 */
    @Test fun xmlStyleCallIsFound() {
        val text = "<tool_call>\n<function=ask_user>\n<parameter=question>\n想先确认一下:是要开户,还是了解集合竞价?\n</parameter>\n</function>\n</tool_call>"
        assertEquals("ask_user", LeakedToolCall.find(text, tools))
    }

    @Test fun jsonStyleCallIsFound() {
        val text = "<tool_call>\n{\"name\": \"web_read_page\", \"arguments\": {}}\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    @Test fun otherMarkersAreFound() {
        assertEquals("phone_observe", LeakedToolCall.find("[TOOL_CALLS][{\"name\": \"phone_observe\", \"arguments\": {}}]", tools))
        assertEquals("phone_observe", LeakedToolCall.find("<｜tool▁calls▁begin｜><｜tool▁call▁begin｜>function<｜tool▁sep｜>phone_observe", tools))
    }

    /** 用户问的就是这些格式:回答里提到标记,但没提到这次的任何工具,是正常回答。 */
    @Test fun markupWithoutAKnownToolIsNotALeak() {
        assertNull(LeakedToolCall.find("有的模型写工具调用时用 `<tool_call>` 包起来,里面是 `<function=名字>`。", tools))
    }

    /** 回答里提到工具名(例如说明做过什么),没有调用标记,也不算。 */
    @Test fun toolNameWithoutMarkupIsNotALeak() {
        assertNull(LeakedToolCall.find("我用 phone_observe 看过屏幕,安卓版本是 14。", tools))
    }

    /** 标记前面的话里出现和工具同名的常用词(wait、find)不算:报的是标记后面真正被调用的那个工具。 */
    @Test fun toolNameIsTakenAfterTheMarker() {
        val text = "Wait, let me find the page first.\n<tool_call>\n<function=web_read_page>\n</function>\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    /** 工具名只是别的词的一部分时不算提到了这个工具。 */
    @Test fun toolNameMustBeAWholeWord() {
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"ask_user_later\"}</tool_call>", tools))
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"my_ask_user\"}</tool_call>", tools))
    }

    /** 末尾宣布马上要动手:中英文常见说法都认出来,返回那一句。 */
    @Test fun announcedActionIsFound() {
        listOf(
            "刚才那下没反应,我再点一下。" to "刚才那下没反应,我再点一下",
            "设置页已经打开了。我来点开「关于手机」…" to "我来点开「关于手机」",
            "好的,我先往下滑看看" to "好的,我先往下滑看看",
            "没找到入口,让我返回上一页" to "没找到入口,让我返回上一页",
            "The button did not respond. Let me tap it again." to "Let me tap it again",
            "I'll open the settings page now:" to "I'll open the settings page now",
            // 0.7.3.11:「接下来会 / 将 / 要 / 打算 / 准备」这类说法;「为了」里的「了」不是做完的意思(虚构例子,结构同线上那句)
            "三家店都凑不齐这套文具。为了一次配齐,我接下来会直接搜索文具套装店,再选定店铺。" to "为了一次配齐,我接下来会直接搜索文具套装店,再选定店铺",
            "这家缺两支笔。接下来我要打开另一家店看看" to "接下来我要打开另一家店看看",
            "购物车里还差一件,下一步我将搜索同款" to "购物车里还差一件,下一步我将搜索同款",
            "我打算先搜索套装,再逐件核对" to "我打算先搜索套装,再逐件核对",
            "页面没加载出来,我准备重新打开一次" to "页面没加载出来,我准备重新打开一次",
            "晃儿接下来会继续查看剩下的两件" to "晃儿接下来会继续查看剩下的两件",
            // 句子里别处有「了、过」,宣布的动作本身还没做
            "第一件加好了,我再点开第二件" to "第一件加好了,我再点开第二件",
            "通过店铺首页没找到,我先搜索一下" to "通过店铺首页没找到,我先搜索一下",
            // 0.7.3.20:「你」在另一小句里,这一轮照样是要动手
            "你稍等,我先看看订单" to "你稍等,我先看看订单",
        ).forEach { (text, said) -> assertEquals(text, said, LeakedToolCall.announced(text)) }
    }

    /** 正常的最终回答、问句、提议、说做过的事、宣布不在最后一句:都不算。 */
    @Test fun ordinaryAnswersAreNotAnnounced() {
        listOf(
            "这台手机的安卓版本是 14,是在关于手机页面上看到的。",
            "我已经点了发送,消息已发出。",
            "我刚才点开了设置,蓝牙是开着的。",
            "需要的话我可以帮你点开设置吗?",
            "要不要我再搜一下别的店?",
            "如果还想看评论,我再点开详情页。",
            "我再点一下试试。结果还是打不开,这个页面要登录才能看,我没法继续。",
            "I've opened the page and the price is 399 dollars.",
            "Do you want me to open it again?",
            "",
            "你可以在设置里点开「关于手机」查看版本。",
            // 0.7.3.11:宣布的那个动作已经做了(动词后紧跟「了、过」)是总结,不是宣布
            "我就选了第一个。",
            "为了一次配齐,我已经搜了文具套装店,选定了「晨光旗舰店」。",
            "我接下来搜索了另外两家店,都没有这套文具。",
            "我先搜过一遍,没有找到这本书",
            "我再试了一次,还是打不开",
            // 泛泛的承诺、教用户怎么做:不是这一轮要动手
            "到货前我会继续关注物流。",
            "订单已经生成,接下来点击「确认支付」就能付款。",
            "接下来你打开淘宝的购物车就能看到这 3 件。",
            // 0.7.3.20:等用户开口之后的事是提议(前两句是 vivo-dy-17-s3r30a3、pld-didi-4-s3r30a2 原话)
            "要看这些细节得进各家团购详情，你说一声我再点进去看。",
            "还没叫车，报价页就留在这儿，你说叫我再点。",
            "价格先看到这里，您定下来我再打开付款页",
        ).forEach { assertNull(it, LeakedToolCall.announced(it)) }
    }

    /** 请用户开口之后才做的,中间隔着逗号也不是这一轮要做的(密码箱卡被取消后,同一句答复连发了三遍)。 */
    @Test fun waitingForTheUserAcrossACommaIsNotAnAnnouncement() {
        for (s in listOf("等你需要时告诉我，我再打开卡片，由你亲自输入密码。", "想好了说一声，我再点提交。", "等你确认，我再提交。", "要换的话跟我说，我来重新搜索。"))
            assertNull(s, LeakedToolCall.announced(s))
        // 前面说的是已经发生的事、或根本没请用户开口:照旧算
        for (s in listOf("你已经告诉我地址了，我来搜索一下。", "页面加载好了，我再点一下提交。", "价格都看到了，我先返回上一页。"))
            assertNotNull(s, LeakedToolCall.announced(s))
    }
}
