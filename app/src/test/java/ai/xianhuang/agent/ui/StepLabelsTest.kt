package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.assembly.knownToolNames
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** 运行过程里一步「做了什么」的说法(吊顶、运行过程页共用):动作词 + 对象,不露出内部工具名、包名、编号、坐标。 */
class StepLabelsTest {
    @get:Rule val texts = ChineseTexts()

    private val labels = ToolLabels(knownTools())
    private val apps = mapOf("com.sankuai.meituan" to "美团", "com.autonavi.minimap" to "高德地图")
    private val appLabel = { p: String -> apps[p] ?: p }

    /** 后端业务工具清单(契约副本)里的工具名。 */
    private val bizTools: List<String> by lazy {
        val f = listOf("../core/src/test/resources/contracts/backend-tool-manifest.json", "core/src/test/resources/contracts/backend-tool-manifest.json")
            .map(::File).first { it.isFile }
        Json.parseToJsonElement(f.readText()).jsonObject.getValue("tools").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
    }

    /** 扫描全部已注册的工具(能力组 + 主循环的控制工具 + 后端业务工具):每个都有界面名,而且不是工具名本身。 */
    @Test fun everyRegisteredToolHasAReadableName() {
        val all = knownToolNames() + bizTools + listOf("biz_batch", "biz_show_cards")
        assertTrue(all.size > 100)
        val missing = all.filter { labels.name(it) == null }
        assertEquals("没有界面名的工具", emptyList<String>(), missing)
        for (t in all) {
            val shown = labels.step(t).text
            assertFalse("$t → $shown", shown.contains(t) || Regex("[a-z]+_[a-z_]+").containsMatchIn(shown))
        }
    }

    /** 10 种界面语言都有这些字,而且不是英文原样(除了英文自己)。 */
    @Test fun everyLanguageHasTheStepWords() {
        val names = ResFileTexts.english.strings.keys.filter { it.startsWith("step_kind_") || it.startsWith("biz_tool_") }
        assertTrue(names.size > 50)
        for (folder in listOf("values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")) {
            val t = ResFileTexts(folder, java.util.Locale.ROOT)
            for (n in names) assertNotNull("$folder/$n", t.strings[n])
        }
    }

    /** 账本里业务写操作的中文名(「没能确认:保存路线…」)和界面的工具名一致,不露 biz_route_save 这种内部名(0732 存储路线 bug)。 */
    @Test fun bizWriteNamesMatchStepLabels() {
        val zh = ResFileTexts("values-zh", java.util.Locale.ROOT)
        for ((tool, name) in ai.xianhuang.agent.core.cap.biz.BIZ_WRITE_NAMES) {
            assertEquals(tool, zh.strings["biz_tool_" + tool.removePrefix("biz_")], name)
        }
    }

    @Test fun mapping() {
        assertEquals("调用工具 · 保存路线", labels.step("biz_route_save").text)
        assertEquals("调用工具 · 算路程", labels.step("biz_transit").text)
        assertEquals("调用工具 · 展示推荐", labels.step("biz_show_cards").text)
        assertEquals("核对结果", labels.step("check_results").text)
        assertEquals("使用技能 · 本地路线", labels.step("skill_read", "本地路线").text)
        assertEquals("调用接口", labels.step("mcp_amap__search").text)
        assertEquals("打开应用 · 美团", labels.step("phone_launch_app", target = "com.sankuai.meituan", appLabel = appLabel).text)
        assertEquals("查看应用 · 高德地图", labels.step("phone_observe", target = "com.autonavi.minimap", appLabel = appLabel).text)
        assertEquals("看屏幕", labels.step("phone_observe").text)
        assertEquals("点击按钮 · 去结算", labels.step("phone_tap", "去结算", "com.sankuai.meituan", appLabel).text)
        assertEquals("点击按钮", labels.step("phone_tap", "@e12").text)
        assertEquals("点击按钮", labels.step("phone_tap", "120,560").text)
        assertEquals("输入文字", labels.step("phone_type_text").text)
        assertEquals("滑动屏幕", labels.step("phone_swipe").text)
        assertEquals("滑动屏幕", labels.step("phone_scroll").text)
        assertEquals("返回", labels.step("phone_back").text)
        assertEquals("思考与回复", labels.step(null).text)
        assertEquals("查看网页 · m.example.com", labels.step("web_observe", target = "网站 m.example.com").text)
        // 改名前的旧名照样认
        assertEquals("打开应用 · 美团", labels.step("launch_app", target = "com.sankuai.meituan", appLabel = appLabel).text)
        // 查不到的新工具:只写动作词,不露 id
        assertEquals("调用工具", labels.step("biz_brand_new_tool").text)
        assertEquals("调用工具", labels.label("totally_unknown_tool"))
        // 手机上查不到名字的包:用内置知识里的名字,仍查不到不写包名
        assertEquals("打开应用", labels.step("phone_launch_app", target = "com.nobody.knows").text)
    }

    /** 输入:普通框写框名和输入的字(活动里记的,最多 12 个字);没有输入内容(敏感框)只写框名。 */
    @Test fun typing() {
        assertEquals("输入文字 · 搜索框 · 杨枝甘露", labels.step("phone_type_text", "搜索框", "com.sankuai.meituan", appLabel, input = "杨枝甘露").text)
        assertEquals("输入文字 · 支付密码", labels.step("phone_type_text", "支付密码", "com.sankuai.meituan", appLabel).text)
        assertEquals("输入文字", labels.step("phone_type_text").text)
    }

    @Test fun english() {
        UiText.source = ResFileTexts.english
        assertEquals("Used tool · Save route", labels.step("biz_route_save").text)
        assertEquals("Tapped button · Pay", labels.step("phone_tap", "Pay").text)
    }
}
