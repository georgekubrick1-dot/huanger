package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TL-1 打字兜底单测:
 * 1. 等焦点上限 <= 1.5s;
 * 2. 安全矩阵: 密码框(isPassword / secret)、支付页(收银台 / 支付密码 / 防截屏支付 App / 数字密码键盘)严禁走剪贴板;
 *    普通搜索框 / 浏览器地址栏允许剪贴板兜底;
 * 3. QQ 浏览器地址栏等假输入框识别;
 * 4. type_text 失败(no_focus / not_editable / point_not_typed)时在返回消息与字段里写清下一步该点哪。
 */
class TypingFallbackTest {
    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "TextView",
        clickable: Boolean = true,
        editable: Boolean = false,
        focused: Boolean = false,
        secret: Boolean = false,
        searchField: Boolean = false,
        placeholder: String? = null,
        resourceId: String? = null,
    ) = UiElement(
        ref = ref,
        role = role,
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = resourceId,
        clickable = clickable,
        editable = editable,
        scrollable = false,
        focused = focused,
        secret = secret,
        placeholder = placeholder,
        searchField = searchField,
    )

    @Test fun focusWaitCapIsAtMost1500Ms() {
        assertTrue(TypingFallback.FOCUS_WAIT_MAX_MS in 1L..1_500L)
    }

    @Test fun clipboardBlockedOnPasswordFieldsAndPaymentPages() {
        // 1) 密码框直接禁止
        assertEquals("password_field", TypingFallback.clipboardBlockedReason(isPasswordField = true))
        val secretScreen = ScreenSnapshot(
            "s1", "com.tencent.mm",
            listOf(el("@e1", "请输入密码", listOf(100, 400, 900, 480), role = "EditText", editable = true, secret = true)),
            1080, 2400,
        )
        assertEquals("password_field", TypingFallback.clipboardBlockedReason(screen = secretScreen))

        // 2) 收银台 / 支付页禁止走剪贴板
        val payScreen = ScreenSnapshot(
            "s2", "com.sankuai.meituan",
            listOf(
                el("@e1", "收银台", listOf(40, 80, 300, 140), clickable = false),
                el("@e2", "实付 ¥38.50", listOf(40, 220, 400, 280), clickable = false),
                el("@e3", "确认付款", listOf(100, 860, 900, 940), role = "Button"),
            ),
            1080, 2400,
        )
        assertEquals("payment_page", TypingFallback.clipboardBlockedReason(screen = payScreen))

        // 3) 防截屏支付 App(如支付宝)禁止走剪贴板
        assertEquals(
            "payment_page",
            TypingFallback.clipboardBlockedReason(isProtected = true, packageName = "com.eg.android.AlipayGphone"),
        )

        // 4) 同屏有支付语境 + 6个以上数字键盘按键禁止走剪贴板
        val keypad = (0..9).map { d ->
            el("@k$d", "$d", listOf(100 + (d % 3) * 200, 1400 + (d / 3) * 120, 260 + (d % 3) * 200, 1500 + (d / 3) * 120), role = "Button")
        }
        val keypadPayScreen = ScreenSnapshot(
            "s3", "com.tencent.mm",
            listOf(el("@e0", "微信支付 ¥12.00", listOf(100, 400, 900, 480), clickable = false)) + keypad,
            1080, 2400,
        )
        assertEquals("payment_page", TypingFallback.clipboardBlockedReason(screen = keypadPayScreen))

        // 反例: 普通 QQ 浏览器搜索/地址栏页允许剪贴板兜底
        val mttScreen = ScreenSnapshot(
            "s4", "com.tencent.mtt",
            listOf(
                el("@e1", "搜索或输入网址", listOf(80, 90, 840, 150), resourceId = "com.tencent.mtt:id/search_bar"),
                el("@e2", "热门新闻", listOf(80, 260, 900, 340), clickable = false),
            ),
            1080, 2400,
        )
        assertNull(TypingFallback.clipboardBlockedReason(screen = mttScreen))
    }

    @Test fun qqBrowserAddressBarRecognisedAsInputBar() {
        assertTrue(TypingFallback.looksLikeInputBar("搜索或输入网址", null, "com.tencent.mtt:id/url_bar", "android.widget.Button"))
        assertTrue(TypingFallback.looksLikeInputBar("输入网址", null, null, "android.widget.TextView"))
        assertTrue(TypingFallback.looksLikeInputBar("", null, "com.tencent.mtt:id/search_bar", "android.widget.FrameLayout"))
        assertFalse(TypingFallback.looksLikeInputBar("取消", null, "com.tencent.mtt:id/btn_cancel", "android.widget.Button"))
        assertFalse(TypingFallback.looksLikeInputBar("搜索", null, "com.tencent.mtt:id/btn_submit", "android.widget.Button"))
        // R6-4: 含「全网搜索榜」的天气展示条绝不能被认成输入框
        assertFalse(TypingFallback.looksLikeInputBar("10摄氏度，武汉，晴，全网搜索榜", null, null, "android.widget.TextView"))
    }

    @Test fun typeTextFailureTellsNextBoxToTap() = runTest {
        // R6-4: centerX/centerY 是像素(239, 226 @ 1080x2400)，返回给模型的提示和 nextTapX/Y 必须是 0–999 坐标(221, 94)，
        // 且跳过含「全网搜索榜」的天气展示条
        val weatherBanner = UiElement(
            ref = "@e36", role = "TextView", name = "10摄氏度，武汉，晴，全网搜索榜",
            centerX = 200, centerY = 180, bounds = listOf(40, 60, 400, 100),
            resourceId = null, clickable = true, editable = false, scrollable = false,
        )
        val urlBar = UiElement(
            ref = "@e2", role = "TextView", name = "搜索或输入网址",
            centerX = 239, centerY = 226, bounds = listOf(80, 70, 840, 120),
            resourceId = "com.tencent.mtt:id/url_bar", clickable = true, editable = false, scrollable = false, searchField = true,
        )
        val mttScreen = ScreenSnapshot(
            "s_mtt", "com.tencent.mtt",
            listOf(
                el("@e1", "首页", listOf(40, 920, 200, 980)),
                weatherBanner,
                urlBar,
            ),
            1080, 2400,
        )
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = mttScreen
            override suspend fun peek() = mttScreen
            override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult =
                ActionResult.Failed("no_focus")
            override suspend fun typeText(ref: String?, snapshotId: String?, text: String, replace: Boolean): ActionResult =
                ActionResult.Failed("no_focus")
        }
        val tools = toolDispatcher(port)
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val res = tools.execute(Part.ToolCall("t1", "phone_type_text", """{"text":"天气"}"""), ActionPass()).content
        assertEquals("false", res["ok"]?.jsonPrimitive?.content)
        assertEquals("no_focus", res["error"]?.jsonPrimitive?.content)
        assertEquals("@e2", res["nextTapRef"]?.jsonPrimitive?.content)
        assertEquals("221", res["nextTapX"]?.jsonPrimitive?.content)
        assertEquals("94", res["nextTapY"]?.jsonPrimitive?.content)
        val msg = res["message"]?.jsonPrimitive?.content.orEmpty()
        assertTrue("失败提示必须写清 0–999 坐标(221, 94), got=$msg", msg.contains("@e2") && msg.contains("搜索或输入网址") && msg.contains("221, 94"))
    }

    @Test fun typeTextFailureWithoutVisibleBoxAdvisesObserve() = runTest {
        val blankMenu = ScreenSnapshot(
            "s_menu", "com.tencent.mtt",
            listOf(el("@e1", "书签", listOf(40, 200, 300, 260)), el("@e2", "历史", listOf(340, 200, 600, 260))),
            1080, 2400,
        )
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = blankMenu
            override suspend fun peek() = blankMenu
            override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult =
                ActionResult.Failed("no_focus")
            override suspend fun typeText(ref: String?, snapshotId: String?, text: String, replace: Boolean): ActionResult =
                ActionResult.Failed("no_focus")
        }
        val tools = toolDispatcher(port)
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val res = tools.execute(Part.ToolCall("t1", "phone_type_text", """{"text":"天气"}"""), ActionPass()).content
        assertNull(res["nextTapRef"])
        val msg = res["message"]?.jsonPrimitive?.content.orEmpty()
        assertNotNull(msg)
        assertTrue("无可见输入框时也必须给出明确下一步指引, got=$msg", msg.contains("Next step:") && msg.contains("phone_observe"))
    }

    @Test fun weatherAndNewsSearchBoxesAreInputBars() {
        // 0.7.3.7 第十节:排除词去掉「天气、新闻、热榜」,「搜天气」「搜索新闻」这类真搜索框认得出
        assertTrue(TypingFallback.looksLikeInputBar("搜索天气、城市", null, null, "android.widget.TextView"))
        assertTrue(TypingFallback.looksLikeInputBar("搜索新闻", null, null, "android.widget.TextView"))
        assertTrue(TypingFallback.looksLikeInputBar("搜索热榜话题", null, null, "android.widget.TextView"))
        // 展示条照旧不认(必拦不退):温度、榜单名
        assertFalse(TypingFallback.looksLikeInputBar("10摄氏度，武汉，晴，全网搜索榜", null, null, "android.widget.TextView"))
        assertFalse(TypingFallback.looksLikeInputBar("微博热搜榜 搜索", null, null, "android.widget.TextView"))
        assertFalse(TypingFallback.looksLikeInputBar("晴 12℃ 搜索", null, null, "android.widget.TextView"))
    }
}
