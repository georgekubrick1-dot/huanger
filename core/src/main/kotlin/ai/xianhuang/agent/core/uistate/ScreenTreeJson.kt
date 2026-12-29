package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 评测落盘用:一次读屏的完整树(`run/screens/NNNN.tree.json`,0.7.1.0 engine2)。规则线程据此离线核对卡片和选择器,
 * 不用再上机 dump。只在评测模式写(宿主决定),密码框的字不写。
 */
object ScreenTreeJson {
    fun encode(s: ScreenSnapshot, seq: Int, atMs: Long, page: String? = null): JsonObject = buildJsonObject {
        put("seq", seq); put("atMs", atMs)
        put("snapshotId", s.snapshotId); put("package", s.packageName)
        put("width", s.width); put("height", s.height)
        s.unreadableApp?.let { put("unreadableApp", it) }
        if (s.accessibilityBlind) put("accessibilityBlind", true)
        if (s.accessibilityLost) put("accessibilityLost", true)
        if (s.windowPending) put("windowPending", true)
        page?.let { put("page", it) }
        put("elements", JsonArray(s.elements.map { e ->
            buildJsonObject {
                put("ref", e.ref); put("role", e.role); put("name", if (e.secret) "" else e.name)
                put("bounds", JsonArray(e.bounds.map(::JsonPrimitive))); e.resourceId?.let { put("id", it) }
                if (e.clickable) put("clickable", true); if (e.editable) put("editable", true); if (e.scrollable) put("scrollable", true)
            }
        }))
        put("windows", JsonArray(s.windows.map { w ->
            buildJsonObject {
                put("id", w.id); put("type", w.type); put("layer", w.layer); w.title?.let { put("title", it) }
                put("package", w.packageName); put("active", w.active); put("focused", w.focused)
                put("nodes", JsonArray(w.nodes.map(::node)))
            }
        }))
    }

    private fun node(n: UiTreeNode): JsonObject = buildJsonObject {
        put("role", n.role); put("bounds", JsonArray(n.bounds.map(::JsonPrimitive)))
        n.ref?.let { put("ref", it) }
        if (!n.secret) { n.text?.let { put("text", it) }; n.description?.let { put("desc", it) } }
        n.hintText?.let { put("hint", it) }; n.resourceId?.let { put("id", it) }
        if (n.clickable) put("clickable", true); if (n.editable) put("editable", true); if (n.scrollable) put("scrollable", true)
        if (n.checked) put("checked", true); if (n.selected) put("selected", true); if (!n.enabled) put("enabled", false)
        if (n.focused) put("focused", true)
        if (n.children.isNotEmpty()) put("children", JsonArray(n.children.map(::node)))
    }
}
