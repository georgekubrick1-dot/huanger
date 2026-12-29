package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.MAX_READ_CHARS
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-1 + C-15 回归测试:
 * 1. isVisibleToUser=true 但 bounds:[0,0,0,0] / <5px 的只读文本节点必须进入 screenText() / observationText() / phone_observe 只读通道，
 *    且绝不生成可点击的 tap ref (elements)。
 * 2. 重复 chrome/模板词去重，且密集 elements 不会把只读文本或本机 OCR 挤出 6,000 字上限。
 */
class ReadOnlyTextAndOcrQuotaTest {
    private fun clickable(ref: String, name: String) = UiElement(
        ref = ref, role = "Button", name = name,
        centerX = 540, centerY = 120, bounds = listOf(100, 100, 900, 200),
        resourceId = null, clickable = true, editable = false, scrollable = false,
    )

    @Test fun zeroBoundsVisibleNodesAppearInScreenTextAndObservationTextWithoutBecomingTapRefs() = runTest {
        val navBar = clickable("@e1", "返回")
        val zeroBoundsNode = UiTreeNode(
            role = "TextView",
            bounds = listOf(0, 0, 0, 0),
            ref = null,
            text = "下次经期预计 12月18日",
            description = null,
            hintText = null,
            resourceId = null,
            clickable = false,
            editable = false,
            scrollable = false,
            checkable = false,
            checked = false,
            selected = false,
            enabled = true,
            focused = false,
            secret = false,
            children = listOf(
                UiTreeNode(
                    role = "TextView",
                    bounds = listOf(0, 0, 2, 2),
                    ref = null,
                    text = null,
                    description = "周期长度 28 天",
                    hintText = null,
                    resourceId = null,
                    clickable = false,
                    editable = false,
                    scrollable = false,
                    checkable = false,
                    checked = false,
                    selected = false,
                    enabled = true,
                    focused = false,
                    secret = false,
                ),
            ),
        )
        val snap = ScreenSnapshot(
            snapshotId = "snap-zero-bounds",
            packageName = "com.hihonor.health",
            elements = listOf(navBar),
            width = 1080,
            height = 2400,
            windows = listOf(
                UiWindowTree(
                    id = 1, type = "application", layer = 0, title = "运动健康",
                    packageName = "com.hihonor.health", active = true, focused = true,
                    nodes = listOf(zeroBoundsNode),
                ),
            ),
            readOnlyTexts = listOf("下次经期预计 12月18日", "总计 ¥128.50"),
        )

        // 1. 绝不生成 [0,0,0,0] 伪点击 ref
        val (jsonEls, _) = ScreenJson.elements(snap, MAX_ELEMENTS)
        assertEquals(1, jsonEls.size)
        assertEquals("@e1", jsonEls[0].jsonObject["ref"]!!.jsonPrimitive.content)
        assertEquals("返回", jsonEls[0].jsonObject["name"]!!.jsonPrimitive.content)

        // 2. screenText() 和 observationText() 均完整保留零尺寸可见文本，且去重
        val st = screenText(snap)
        assertTrue("screenText must include readOnlyTexts", "下次经期预计 12月18日" in st)
        assertTrue("screenText must include readOnlyTexts value", "总计 ¥128.50" in st)
        assertTrue("screenText must include [0,0,2,2] window node description", "周期长度 28 天" in st)
        assertEquals(1, Regex("下次经期预计 12月18日").findAll(st).count())

        val ot = observationText(snap, emptyList())
        assertEquals(st, ot)

        // 3. phone_observe 输出 readOnlyText 通道，同时 elements 中只有可点击的 @e1
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = snap
            override suspend fun peek(): ScreenSnapshot = snap
        }
        val dispatcher = toolDispatcher(port)
        val exec = dispatcher.execute(Part.ToolCall("c1", "phone_observe", "{}"))
        assertEquals(1, exec.content["elements"]!!.jsonArray.size)
        val ro = exec.content["readOnlyText"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("下次经期预计 12月18日", "总计 ¥128.50", "周期长度 28 天"), ro)
        assertTrue(exec.observations.single().text.contains("下次经期预计 12月18日"))
        assertTrue(exec.observations.single().text.contains("总计 ¥128.50"))
    }

    @Test fun passwordZeroBoundsNodeIsNeverExposedInReadOnlyTexts() {
        val secretNode = UiTreeNode(
            role = "EditText",
            bounds = listOf(0, 0, 0, 0),
            ref = null,
            text = "SuperSecret123",
            description = "SecretDesc",
            hintText = null,
            resourceId = null,
            clickable = false,
            editable = true,
            scrollable = false,
            checkable = false,
            checked = false,
            selected = false,
            enabled = true,
            focused = false,
            secret = true,
        )
        val snap = ScreenSnapshot(
            snapshotId = "snap-secret",
            packageName = "com.eg.android.AlipayGphone",
            elements = listOf(clickable("@e1", "确认")),
            width = 1080,
            height = 2400,
            windows = listOf(
                UiWindowTree(1, "application", 0, "支付", "com.eg.android.AlipayGphone", true, true, listOf(secretNode)),
            ),
        )
        val st = screenText(snap)
        assertFalse("SuperSecret123" in st)
        assertFalse("SecretDesc" in st)
    }

    @Test fun denseElementsDoNotStarveReadOnlyTextOrOcrPastMaxReadChars() {
        val dense = (1..250).map { i -> clickable("@e$i", "列表项-$i-${"内容".repeat(16)}") }
        val snap = ScreenSnapshot(
            snapshotId = "snap-dense",
            packageName = "ctrip.android.view",
            elements = dense,
            width = 1080,
            height = 2400,
            readOnlyTexts = listOf("携程最低价 ¥399 含双早"),
        )

        val st = screenText(snap)
        assertTrue("screenText must stay within MAX_READ_CHARS", st.length <= MAX_READ_CHARS)
        assertTrue("readOnlyText must survive dense elements truncation", "携程最低价 ¥399 含双早" in st)

        val ocr = listOf(
            VisibleTextLine("OCR重要结果: 房型大床房 ¥399", listOf(100, 200, 900, 260)),
            VisibleTextLine("OCR重要结果: 房型大床房 ¥399", listOf(100, 200, 900, 260)),
        )
        val ot = observationText(snap, ocr)
        assertTrue("observationText must stay within MAX_READ_CHARS", ot.length <= MAX_READ_CHARS)
        assertTrue("OCR header must survive 6,000-char cap", "屏幕可见文字(OCR):" in ot)
        assertTrue("OCR text must survive 6,000-char cap", "OCR重要结果: 房型大床房 ¥399" in ot)
        assertEquals(1, Regex("OCR重要结果: 房型大床房 ¥399").findAll(ot).count())
    }
}
