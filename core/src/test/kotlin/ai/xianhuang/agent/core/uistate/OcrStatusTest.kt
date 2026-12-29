package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.core.vision.says
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 树不够用、屏上文字也读不到时,读屏结果要说为什么(ocr),提示要指向看图找。 */
class OcrStatusTest {
    private class Screen(
        val ocr: suspend () -> List<VisibleTextLine>?,
        val changing: Boolean = false,
        val unreadableApp: String? = null,
        val blind: Boolean = false,
        val lost: Boolean = false,
        val pending: Boolean = false,
    ) : ScreenPort by FakeScreen() {
        // 一个没名字的节点:App 自己画界面
        override suspend fun snapshot() = ScreenSnapshot("p1", "com.example", emptyList(), 1080, 2400,
            changedDuringRead = changing, unreadableApp = unreadableApp, accessibilityBlind = blind, accessibilityLost = lost, windowPending = pending)
        override suspend fun peek() = snapshot()
        override suspend fun readVisibleText() = ocr()
        override suspend fun screenshotPng(): ByteArray = JvmTestImageOps.encode(108, 240) { _, _ -> 128 }
    }

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    private suspend fun observe(screen: ScreenPort, vision: Boolean = false) =
        toolDispatcher(screen, vision = if (vision) VisionService(says(), JvmTestImageOps) else null)
            .executeRead(Part.ToolCall("o", "phone_observe", "{}")).content

    @Test fun emptyOcrIsReportedWithFindVisuallyAdvice() = runTest {
        val r = observe(Screen({ emptyList() }), vision = true)
        assertEquals("unusable", r.s("treeQuality"))
        assertEquals("empty", r.s("ocr"))
        assertEquals(Feedback.format("tree_poor.no_text.visual", "ocr" to "empty"), r.s("hint"))
        // 没配看图模型时不提看图工具
        val plain = observe(Screen({ emptyList() }))
        assertEquals(Feedback.format("tree_poor.no_text", "ocr" to "empty"), plain.s("hint"))
    }

    @Test fun unreadableWindowStillLeadsToVisualFallback() = runTest {
        val r = observe(Screen({ emptyList() }, unreadableApp = "com.example"), vision = true)
        assertEquals("false", r.s("readable"))
        assertEquals("unusable", r.s("treeQuality"))
        val visual = Feedback.format("tree_poor.no_text.visual", "ocr" to "empty")
        assertEquals(Feedback.format("unreadable_window.fallback", "app" to "com.example", "fallback" to visual), r.s("hint"))
        assertTrue(r.s("hint")!!.contains("launching it again does not help"))
        assertFalse(r.s("hint")!!.contains("press back"))
    }

    /**
     * 无障碍在哪块屏上都读不到窗口(0.7.2.1 Redmi Note 13R 13r-t1-zfb-bill-q0-X1-092843):说成闲晃的无障碍连接出了问题,
     * 不说成 App 的窗口受保护,不引到按截图坐标点、也不叫用户代点;截图上认得出字时也一样(那一场 OCR 认出了「我的」,点了 4 次全被拦)。
     */
    @Test fun aBlindAccessibilityConnectionIsNamedAsSuchAndNeverLeadsToTappingByPosition() = runTest {
        val expected = Feedback.format("unreadable_window.accessibility", "app" to "com.eg.android.AlipayGphone")
        val noText = observe(Screen({ emptyList() }, unreadableApp = "com.eg.android.AlipayGphone", blind = true), vision = true)
        val withText = observe(Screen({ listOf(VisibleTextLine("我的", listOf(900, 2300, 1000, 2360))) }, unreadableApp = "com.eg.android.AlipayGphone", blind = true), vision = true)
        for (r in listOf(noText, withText)) {
            assertEquals("false", r.s("readable"))
            assertEquals(expected, r.s("hint"))
        }
        assertTrue(expected, "accessibility" in expected && "not a protected" in expected && "tapping by screenshot position" in expected && "does not make the page readable" in expected)
        assertTrue(expected, "the user tapping inside the app" in expected && "This is not a protected or special page" in expected)
        assertFalse(expected, "phone_find_visually" in expected || "secure, splash" in expected || "hand_to_user" in expected)
        // 读得到窗口、只是这个 App 的窗口读不到时,原来的说明一个字不变
        val plain = observe(Screen({ emptyList() }, unreadableApp = "com.example"), vision = true)
        assertFalse(plain.s("hint")!!.contains("accessibility connection"))
    }

    /**
     * 0.7.2.4 Redmi Note 13R:端口自愈过(刷新服务配置、重启服务)仍读不到时,明确说无障碍断了、马上停,
     * 不再叫模型等十秒再读(那几场模型照提示反复读了十几次,最后才说)。
     */
    @Test fun aLostAccessibilityConnectionTellsTheModelToStopNow() = runTest {
        val app = "com.mi.health"
        val expected = Feedback.format("unreadable_window.accessibility_lost", "app" to app)
        val r = observe(Screen({ emptyList() }, unreadableApp = app, blind = true, lost = true), vision = true)
        assertEquals("false", r.s("readable"))
        assertEquals(expected, r.s("hint"))
        assertTrue(expected, "dropped" in expected && "this task cannot be done now" in expected && "did not block or protect its page" in expected && "already tried to reconnect" in expected)
        assertFalse(expected, "phone_wait" in expected || "hand_to_user" in expected || "phone_find_visually" in expected)
        // 只标 lost 不标 blind(读得到窗口)时不说断了
        val notBlind = observe(Screen({ emptyList() }, unreadableApp = app, lost = true), vision = true)
        assertFalse(notBlind.s("hint")!!.contains("dropped"))
    }

    /**
     * 0.7.3.20 vivo 抖音换页、冷启动:只有晃儿的屏空着,端口等过仍空。连接是好的,只说再看一次,不说连接坏了、也不说这件事做不成;
     * 自愈失败过的照旧说断了。
     */
    @Test fun aPageWhoseWindowIsNotUpYetIsNotCalledABrokenConnection() = runTest {
        val app = "com.ss.android.ugc.aweme"
        val r = observe(Screen({ emptyList() }, unreadableApp = app, blind = true, pending = true), vision = true)
        assertEquals("false", r.s("readable"))
        assertEquals(Feedback.format("unreadable_window.pending", "app" to app), r.s("hint"))
        for (word in listOf("accessibility", "not working", "cannot be done", "phone_wait", "settings")) assertFalse(word, word in r.s("hint")!!)
        assertTrue("observe once more" in r.s("hint")!!)
        val lost = observe(Screen({ emptyList() }, unreadableApp = app, blind = true, lost = true, pending = true), vision = true)
        assertEquals(Feedback.format("unreadable_window.accessibility_lost", "app" to app), lost.s("hint"))
    }

    @Test fun eachReasonForNoTextIsNamed() = runTest {
        assertEquals("unavailable", observe(Screen({ null })).s("ocr"))
        assertEquals("failed", observe(Screen({ throw IllegalStateException("recognizer") })).s("ocr"))
        assertEquals("illegible", observe(Screen({ listOf(VisibleTextLine("・・・", listOf(0, 0, 100, 40))) })).s("ocr"))
        assertEquals("timeout", observe(Screen({ delay(60_000); emptyList() })).s("ocr"))
    }

    @Test fun textIsReadEvenWhenTheTreeChangedDuringTheRead() = runTest {
        val r = observe(Screen({ listOf(VisibleTextLine("明天见", listOf(200, 150, 500, 190))) }, changing = true))
        assertEquals(listOf("明天见"), r["visibleText"]!!.jsonArray.map { (it as JsonObject).s("text") })
        assertFalse("ocr" in r)
        assertTrue(r.s("hint")!!.startsWith(Feedback["tree_poor"]))
    }
}
