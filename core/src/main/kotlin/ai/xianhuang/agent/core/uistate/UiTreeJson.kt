package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 给模型看的手机窗口层级;省去空字段和默认状态。路径(窗口 + 子节点序号,如 `w7/0/2`)保持不变:
 * - 整棵子树都没有内容(没有编号、文字、说明、提示、可交互或状态标记)的,写成占位 `0`,只占一个序号;
 * - 自己没有内容、下面有内容的包装层只写 `children`(不写 role、resourceId)。
 * 改签实测窗口树因此少一半(1580 → 830 token/屏)。
 */
object UiTreeJson {
    fun windows(s: ScreenSnapshot): JsonArray = buildJsonArray {
        for (w in s.windows) add(buildJsonObject {
            put("id", w.id)
            put("type", w.type)
            put("layer", w.layer)
            w.title?.let { put("title", it) }
            w.packageName?.let { put("packageName", it) }
            if (w.active) put("active", true)
            if (w.focused) put("focused", true)
            put("nodes", JsonArray(w.nodes.map(::node)))
        })
    }

    private fun node(n: UiTreeNode): JsonElement {
        if (!hasContent(n)) return EMPTY
        val own = if (informative(n)) shallow(n) else emptyMap()
        return JsonObject(own + (if (n.children.isEmpty()) emptyMap() else mapOf("children" to JsonArray(n.children.map(::node)))))
    }

    /** 没有内容的子树的占位:保住后面兄弟节点的序号。 */
    private val EMPTY = JsonPrimitive(0)

    /** 这个节点自己有给模型的东西。 */
    internal fun informative(n: UiTreeNode): Boolean =
        n.ref != null || n.text != null || n.description?.takeUnless(DevNames::matches) != null || n.hintText != null ||
            n.clickable || n.editable || n.scrollable || n.checkable || n.selected || !n.enabled || n.focused || n.secret || n.wheel

    /** 它或它下面有给模型的东西。 */
    private fun hasContent(n: UiTreeNode): Boolean = informative(n) || n.children.any(::hasContent)

    private fun shallow(n: UiTreeNode): JsonObject = buildJsonObject {
        put("role", n.role)
        n.ref?.let { put("ref", it) }
        n.text?.let { put("text", it) }
        val description = n.description?.takeUnless(DevNames::matches)
        description?.let { put("description", it) }
        n.hintText?.let { put("hintText", it) }
        n.resourceId?.let { put("resourceId", it) }
        // 纯布局容器(没有编号、文字、说明)的 bounds 对模型没用,只占 token;有内容的节点留着,按位置排文字要用
        if (n.ref != null || n.text != null || description != null || n.hintText != null) put("bounds", JsonArray(n.bounds.map(::JsonPrimitive)))
        if (n.clickable) put("clickable", true)
        if (n.editable) put("editable", true)
        if (n.scrollable) put("scrollable", true)
        if (n.checkable) put("checked", n.checked)
        if (n.selected) put("selected", true)
        if (!n.enabled) put("enabled", false)
        if (n.focused) put("focused", true)
        if (n.secret) put("secret", true)
        if (n.wheel) put("wheel", true)
    }

    /** 路径按窗口和子节点序号定位;同一路径的属性变化只发该节点,新增节点发完整子树。 */
    fun changes(before: ScreenSnapshot, current: ScreenSnapshot): JsonObject {
        val old = index(before.windows)
        val now = index(current.windows)
        val updated = buildJsonArray {
            for ((path, n) in now) {
                val previous = old[path]
                if (previous == null && parent(path) in now && parent(path) !in old) continue // 新父节点已经带上完整子树
                if (previous == null || shallow(previous) != shallow(n)) add(buildJsonObject {
                    put("path", path)
                    put("node", if (previous == null) node(n) else shallow(n))
                })
            }
        }
        val gone = old.keys.filterTo(LinkedHashSet()) { it !in now }
        val removed = buildJsonArray { for (path in gone) if (parent(path) !in gone) add(JsonPrimitive(path)) }
        return buildJsonObject {
            put("updated", updated)
            put("removed", removed)
        }
    }

    fun sameWindows(a: ScreenSnapshot, b: ScreenSnapshot): Boolean =
        a.windows.map { listOf(it.id, it.type, it.layer, it.title, it.packageName, it.active, it.focused) } ==
            b.windows.map { listOf(it.id, it.type, it.layer, it.title, it.packageName, it.active, it.focused) }

    private fun index(windows: List<UiWindowTree>): LinkedHashMap<String, UiTreeNode> = LinkedHashMap<String, UiTreeNode>().also { out ->
        fun walk(prefix: String, nodes: List<UiTreeNode>) {
            nodes.forEachIndexed { i, node ->
                val path = "$prefix/$i"
                out[path] = node
                walk(path, node.children)
            }
        }
        windows.forEach { walk("w${it.id}", it.nodes) }
    }

    private fun parent(path: String): String = path.substringBeforeLast('/', "")
}
