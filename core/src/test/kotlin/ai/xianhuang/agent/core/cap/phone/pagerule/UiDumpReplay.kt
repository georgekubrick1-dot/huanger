package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 把真机 `uiautomator dump`(已打码,放在 `page-rules/pages/<app>/` 下的 xml)还原成读屏快照,用来在登录态的真页面上核对卡片和流的选择器。
 * 有字、有描述、可点或可输入的节点给编号(和读屏一样进元素表),树结构、资源名、类名原样保留。
 */
object UiDumpReplay {
    private val B = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")

    fun load(path: String, id: String = path): ScreenSnapshot {
        val xml = UiDumpReplay::class.java.getResourceAsStream("/page-rules/pages/$path.xml")!!.use { it.readBytes() }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.inputStream())
        val els = mutableListOf<UiElement>()
        var pkg: String? = null
        var n = 0
        fun conv(e: Element): UiTreeNode {
            pkg = pkg ?: e.getAttribute("package").takeIf { it.isNotEmpty() }
            val b = B.find(e.getAttribute("bounds"))?.groupValues?.drop(1)?.map(String::toInt) ?: listOf(0, 0, 0, 0)
            val role = e.getAttribute("class").substringAfterLast('.')
            val text = e.getAttribute("text").takeIf { it.isNotEmpty() }
            val desc = e.getAttribute("content-desc").takeIf { it.isNotEmpty() }
            val rid = e.getAttribute("resource-id").takeIf { it.isNotEmpty() }
            val click = e.getAttribute("clickable") == "true"
            val edit = role == "EditText"
            val ref = if (text != null || desc != null || click || edit) "@e${++n}" else null
            if (ref != null) els += UiElement(ref, role, text ?: desc ?: "", (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, rid, click, edit,
                e.getAttribute("scrollable") == "true")
            val kids = (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == "node" }.map(::conv)
            return UiTreeNode(role, b, ref, text = text, description = desc, resourceId = rid, clickable = click, editable = edit,
                scrollable = e.getAttribute("scrollable") == "true", selected = e.getAttribute("selected") == "true", children = kids)
        }
        val roots = (0 until doc.documentElement.childNodes.length).map { doc.documentElement.childNodes.item(it) }
            .filterIsInstance<Element>().map(::conv)
        return ScreenSnapshot(id, pkg, els, 1080, 2400, windows = listOf(UiWindowTree(1, "application", 0, null, pkg, true, true, roots)))
    }
}
