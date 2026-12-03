package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.cap.mcp.McpConnector
import ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog
import ai.xianhuang.agent.core.cap.mcp.McpConnectorRegion
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.LocaleList
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.1:连接应用选择页在 App 支持的每种界面语言、窄屏(320dp)下:
 * - 「国内 / 国际 / 第三方 MCP」三枚胶囊的字不被截(以前英文「Third-party MCP」右边截掉半个 P);
 * - 卡片名称不在单词中间断行(以前「12306 Train Tickets (Community)」被标签挤成「(Communi / ty)」),
 *   名称一行放得下时也不出省略号。
 * 每种语言另截一张图到外部目录 connector-locale/(adb pull 出来放进报告)。
 */
@RunWith(AndroidJUnit4::class)
class ConnectorChipLocaleTest {
    @get:Rule val compose = createComposeRule()

    private val catalog = McpConnectorCatalog.bundled()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = File(ctx.getExternalFilesDir(null), "connector-locale").apply { mkdirs() }

    private val actions = object : ConnectedAppsActions {
        override suspend fun connect(connector: McpConnector, values: Map<String, String>, reauthorize: Boolean, phase: (ConnectPhase) -> Unit) =
            Result.success(emptyList<String>())
        override suspend fun check(connector: McpConnector) = Result.success(emptyList<String>())
        override fun disconnect(connector: McpConnector) {}
        override fun openPage(url: String) {}
    }

    private var tag by androidx.compose.runtime.mutableStateOf("en")

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.first()
    }

    /** 文字节点(找 tag 节点下第一个带文字布局的)。 */
    private fun textNode(n: SemanticsNode): SemanticsNode =
        if (n.config.contains(SemanticsActions.GetTextLayoutResult)) n else n.children.map(::textNode).first()

    private fun inside(inner: Rect, outer: Rect) =
        inner.left >= outer.left - 0.5f && inner.right <= outer.right + 0.5f && inner.top >= outer.top - 0.5f && inner.bottom <= outer.bottom + 0.5f

    /** 有没有在两个字母之间断行(拉丁、西里尔等有空格的文字);中日韩没有空格,本来就逐字换行,不算。 */
    private fun brokeMidWord(r: TextLayoutResult): Boolean {
        val text = r.layoutInput.text.text
        for (line in 0 until r.lineCount - 1) {
            val end = r.getLineEnd(line, visibleEnd = true)
            if (end <= 0 || end >= text.length) continue
            val a = text[end - 1]; val b = text[end]
            val spaced = Character.UnicodeScript.of(a.code).let { it == Character.UnicodeScript.LATIN || it == Character.UnicodeScript.CYRILLIC || it == Character.UnicodeScript.ARABIC }
            if (spaced && a.isLetter() && b.isLetter() && text.getOrNull(end) != '-') return true
        }
        return false
    }

    /**
     * 字真的被截了:某一行的字形比文字节点宽(0.5px 容差)、有行被省略号截短、或行数超过 [maxLines]。
     * 不用 didOverflowWidth / hasVisualOverflow:不折行(softWrap=false)或在 FlowRow 里时,段落按最大宽度排(780px),
     * 节点只量到字的实际宽度(「China」107px),两者一比就报「溢出」,字其实完整显示(0.7.1 回归 132 条全是这种,见截图)。
     */
    private fun clipped(r: TextLayoutResult, maxLines: Int = Int.MAX_VALUE): Boolean {
        val w = r.size.width.toFloat()
        val text = r.layoutInput.text.text
        for (i in 0 until r.lineCount) {
            if (r.isLineEllipsized(i)) return true
            // 比宽度不比位置:从右往左的语言(ar、fa)在按最大宽度排的段落里靠右,位置和节点对不上
            if (r.getLineRight(i) - r.getLineLeft(i) > w + 0.5f) return true
        }
        if (r.lineCount > maxLines) return true
        return r.getLineEnd(r.lineCount - 1, visibleEnd = true) < text.trimEnd().length
    }

    /** 报错时带上判的依据。 */
    private fun why(r: TextLayoutResult) =
        "size=${r.size} lines=${r.lineCount} " + (0 until r.lineCount).joinToString { "[${r.getLineLeft(it)},${r.getLineRight(it)}]" }

    @Test fun scopeChipsAndCardTitlesFitInEveryLocale() {
        // values/ 默认英文 + 10 种翻译(和 res/values-* 对应)
        val locales = listOf("en", "zh-CN", "zh-Hant", "ja", "ko", "es", "pt", "ru", "in", "ar", "fa")
        compose.setContent {
            val conf = Configuration(ctx.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) }
            val local = ctx.createConfigurationContext(conf)
            CompositionLocalProvider(LocalContext provides local, LocalConfiguration provides conf) {
                HuangerTheme {
                    Box(Modifier.width(320.dp).testTag("shot")) {
                        ConnectedAppsFlow(catalog, mutableStateListOf(), actions, onBack = {}, initialRegion = McpConnectorRegion.Cn)
                    }
                }
            }
        }
        compose.onNodeWithTag("apps-add").performClick()
        val problems = mutableListOf<String>()
        for (l in locales) {
            tag = l
            compose.waitForIdle()
            compose.onNodeWithTag("connectors-filter-third-party").performClick()
            compose.waitForIdle()
            for (chip in listOf("connectors-region-cn", "connectors-region-intl", "connectors-filter-third-party")) {
                val box = compose.onNodeWithTag(chip, useUnmergedTree = true).fetchSemanticsNode()
                val t = textNode(box)
                val r = layout(t)
                if (clipped(r, maxLines = 1)) problems += "$l $chip 文字溢出:${r.layoutInput.text} ${why(r)}"
                if (!inside(t.boundsInRoot, box.boundsInRoot)) problems += "$l $chip 文字超出胶囊"
                if (!inside(box.boundsInRoot, compose.onNodeWithTag("shot").fetchSemanticsNode().boundsInRoot)) problems += "$l $chip 胶囊超出屏幕"
            }
            compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("connector name") { n ->
                n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }
                    ?.let { it.startsWith("connector-") && it.endsWith("-name") } == true
            }, useUnmergedTree = true).fetchSemanticsNodes()
                .forEach { n ->
                    val r = layout(textNode(n))
                    if (brokeMidWord(r)) problems += "$l ${n.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]} 单词中间断行:${r.layoutInput.text}"
                    if (clipped(r)) problems += "$l ${n.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]} 名称被截 ${why(r)}"
                }
            val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
            File(out, "picker-third-party-$l.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        assertFalse(locales.isEmpty())
    }
}
