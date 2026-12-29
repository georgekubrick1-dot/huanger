package ai.xianhuang.agent.eval

import android.app.UiAutomation
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 评测采页用:不等 idle 直接把当前活动窗口的无障碍树写成 uiautomator 格式的 xml。
 * 外卖首页这类一直有动画的页面,`uiautomator dump` 会报 could not get idle state,用这个代替。
 * `am instrument -w -e class ai.xianhuang.agent.eval.TreeDumpTest -e treeOut /sdcard/x.xml <测试包>/androidx.test.runner.AndroidJUnitRunner`
 */
@RunWith(AndroidJUnit4::class)
class TreeDumpTest {
    @Test
    fun dump() {
        val out = InstrumentationRegistry.getArguments().getString("treeOut")
        assumeTrue(out != null)
        val ui = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        var root: AccessibilityNodeInfo? = null
        repeat(20) { if (root == null) { root = ui.rootInActiveWindow; if (root == null) Thread.sleep(150) } }
        val sb = StringBuilder("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">")
        root?.let { node(it, 0, sb) }
        sb.append("</hierarchy>")
        File(out!!).writeText(sb.toString())
    }

    private fun esc(s: CharSequence?) = (s ?: "").toString()
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("\n", "&#10;")

    private fun node(n: AccessibilityNodeInfo, index: Int, sb: StringBuilder) {
        val r = android.graphics.Rect(); n.getBoundsInScreen(r)
        sb.append("<node index=\"").append(index).append("\" text=\"").append(esc(n.text))
            .append("\" resource-id=\"").append(esc(n.viewIdResourceName))
            .append("\" class=\"").append(esc(n.className))
            .append("\" package=\"").append(esc(n.packageName))
            .append("\" content-desc=\"").append(esc(n.contentDescription))
            .append("\" checkable=\"").append(n.isCheckable).append("\" checked=\"").append(n.isChecked)
            .append("\" clickable=\"").append(n.isClickable).append("\" enabled=\"").append(n.isEnabled)
            .append("\" focusable=\"").append(n.isFocusable).append("\" focused=\"").append(n.isFocused)
            .append("\" scrollable=\"").append(n.isScrollable).append("\" long-clickable=\"").append(n.isLongClickable)
            .append("\" password=\"").append(n.isPassword).append("\" selected=\"").append(n.isSelected)
            .append("\" visible-to-user=\"").append(n.isVisibleToUser)
            .append("\" hint=\"").append(esc(n.hintText))
            .append("\" bounds=\"[").append(r.left).append(',').append(r.top).append("][").append(r.right).append(',').append(r.bottom).append("]\">")
        for (i in 0 until n.childCount) n.getChild(i)?.let { node(it, i, sb) }
        sb.append("</node>")
    }
}
