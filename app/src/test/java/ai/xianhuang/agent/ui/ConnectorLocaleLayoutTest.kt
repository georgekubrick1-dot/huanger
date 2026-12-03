package ai.xianhuang.agent.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.7.1 英文界面截字(r5-chat 27-en-mcp-filter):
 * - 「国内 / 国际 / Third-party MCP」三枚胶囊放在会折行的 FlowRow 里,不再挤在一行把最后一枚截掉半个字母;
 * - 卡片名称和标签走 [NameWithTags]:标签放不下整体折行,名称不再被 weight 挤到窄列里断在单词中间。
 * 真实排版(11 种语言、320dp 窄屏)见 androidTest ConnectorChipLocaleTest。
 */
class ConnectorLocaleLayoutTest {
    private val apps = File("src/main/java/ai/xianhuang/agent/ui/ConnectedAppsScreen.kt").readText()

    private fun body(start: String, end: String): String {
        val i = apps.indexOf(start)
        assertTrue("找不到 $start", i >= 0)
        val j = apps.indexOf(end, i + start.length)
        return if (j < 0) apps.substring(i) else apps.substring(i, j)
    }

    @Test fun scopeChipsWrapInsteadOfClipping() {
        val picker = body("private fun AppPickerPage(", "\n@Composable")
        val chipsAt = picker.indexOf("connectors-scope-chips")
        assertTrue(picker, chipsAt > 0)
        // 包着三枚胶囊的是 FlowRow,不是一行的 Row
        val head = picker.substring(0, chipsAt)
        assertTrue(head, head.contains("FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp)"))
        assertFalse(head, Regex("""(?<!Flow)Row\(Modifier\.fillMaxWidth\(\)\.padding\(top = 10\.dp\)""").containsMatchIn(head))
        assertTrue(picker.contains("connectors-filter-third-party"))
    }

    @Test fun everyConnectorNameGoesThroughNameWithTags() {
        // 名称旁边带标签的地方都不再用 weight(1f, fill = false) 把名称挤窄
        assertFalse(apps.lines().any { "c.displayName(chinese)" in it && "weight(1f, fill = false)" in it })
        assertTrue(Regex("NameWithTags\\(c\\.displayName\\(chinese\\)").findAll(apps).count() >= 4)
        val fn = body("internal fun NameWithTags(", "\n}")
        assertTrue(fn, "FlowRow(" in fn)
        assertTrue(fn, "LineBreak.Heading" in fn)
        assertFalse(fn, "maxLines" in fn)
    }
}
