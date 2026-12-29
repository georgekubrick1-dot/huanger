package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 C2(TL-3):浏览器 App 可以直接打开普通网页;安装包、应用商店、付款收银台、本机和局域网地址照旧不开,
 * 别的 App 开网页照旧只认参考资料里列出的链接。
 */
class BrowserOpenLinkTest {
    @Test fun browsersOpenOrdinaryWebPages() {
        for (pkg in listOf("com.tencent.mtt", "com.UCMobile", "com.android.chrome")) {
            for (uri in listOf("https://www.zhihu.com/question/123", "http://news.example.cn/a.html", "https://www.baidu.com/s?wd=天气")) {
                assertTrue("$pkg $uri", OpenLink.browserPage(uri, pkg))
            }
        }
    }

    /** 必拦不退:越界的地址、非浏览器的 App、没写 App 的都不放。 */
    @Test fun boundariesStayClosed() {
        for (uri in listOf(
            "https://dl.example.com/app-release.apk", "https://example.com/a.apk?from=web",
            "https://play.google.com/store/apps/details?id=com.example", "https://app.mi.com/details?id=com.example",
            "https://mclient.alipay.com/cashier/mobilepay.htm?x=1", "https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=1",
            "https://shop.example.com/checkout?order=1", "https://m.example.com/pay/confirm",
            "http://192.168.1.1/", "http://10.0.0.2:8080/admin", "http://localhost/", "http://127.0.0.1/", "http://router.local/",
            "intent://x#Intent;package=com.x;end", "file:///sdcard/a.html", "javascript:alert(1)",
        )) assertFalse(uri, OpenLink.browserPage(uri, "com.tencent.mtt"))
        assertFalse(OpenLink.browserPage("https://www.zhihu.com/question/123", "com.taobao.taobao"))
        assertFalse(OpenLink.browserPage("https://www.zhihu.com/question/123", null))
    }

    private class Phone : ScreenPort by FakeScreen() {
        val opened = mutableListOf<String>()
        override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult { opened += "$packageName $uri"; return ActionResult.Ok(changed = true) }
    }

    @Test fun throughTheTool() = runTest {
        val phone = Phone()
        val d = toolDispatcher(phone)
        val ok = d.execute(Part.ToolCall("c1", "phone_open_link", """{"uri":"https://www.zhihu.com/question/123","package":"com.tencent.mtt"}"""))
        assertEquals("true", ok.content["ok"]!!.jsonPrimitive.content)
        assertEquals(listOf("com.tencent.mtt https://www.zhihu.com/question/123"), phone.opened)

        val apk = d.execute(Part.ToolCall("c2", "phone_open_link", """{"uri":"https://dl.example.com/app.apk","package":"com.tencent.mtt"}"""))
        assertEquals("invalid_link", apk.content["error"]!!.jsonPrimitive.content)
        assertEquals(Feedback["link_browser_refused"], apk.content["message"]!!.jsonPrimitive.content)

        val other = d.execute(Part.ToolCall("c3", "phone_open_link", """{"uri":"https://www.zhihu.com/question/123","package":"com.taobao.taobao"}"""))
        assertEquals("invalid_link", other.content["error"]!!.jsonPrimitive.content)
        assertEquals(Feedback["link_not_listed"], other.content["message"]!!.jsonPrimitive.content)
        assertEquals(1, phone.opened.size)
    }
}
