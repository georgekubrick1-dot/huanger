package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 生成时紧凑 UI 树序列化(0.7.3 Wave 2-A, 零 KV 前缀缓存失效):
 * 只在新观察进入对话历史前压缩表达，绝不改写任何历史消息；
 * - 折叠所有无信息纯布局包装层 (消除多层 {"children":[{"children":[...]}]} 套娃) 并去掉空子树占位 0 与空 children；
 * - 去掉已带可读文本且非输入框节点的冗长 resourceId，其余 resourceId 仅留 `/` 后短名；
 * - 去掉与 text 重复的 description 及埋点噪声 DevNames，省略纯容器/默认文本的冗余 role；
 * - 有窗口树时，elements 仅对树中已含详情的可操作节点发精简 ref+center，消除 elements 与 tree 双份重复；
 * - 完整保留每一个可操作 ref、bounds、text/description/hint、交互/控件状态与 C-1 readOnlyText。
 */
object UiTreeCompact {
    /** 紧凑模式下省略的纯布局/默认文本角色名；语义控件(Button/EditText/Switch/CheckBox/ImageView/RecyclerView 等)全部保留。 */
    private val OMITTED_ROLES = setOf(
        "View",
        "ViewGroup",
        "FrameLayout",
        "LinearLayout",
        "RelativeLayout",
        "LinearLayoutCompat",
        "ConstraintLayout",
        "TextView",
    )

    /** 压缩统计，便于单元测试直接断言真实字符/字节降幅。 */
    data class CompactionStats(val originalChars: Int, val compactChars: Int) {
        val savedChars: Int get() = (originalChars - compactChars).coerceAtLeast(0)
        val savedRatio: Double get() = if (originalChars <= 0) 0.0 else savedChars.toDouble() / originalChars.toDouble()
    }

    /** 将 [s.windows] 生成为紧凑 JSON 窗口数组(兼容 PhoneAutomationTools/ScreenDigest/HistoryPruner 的标准字段名)。 */
    fun windows(s: ScreenSnapshot, cards: List<CardMerge.Card> = emptyList()): JsonArray {
        val cardByBounds = if (cards.isEmpty()) emptyMap() else cards.associateBy { it.bounds }
        return buildJsonArray {
            for (w in s.windows) {
                val compacted = compactList(w.nodes, cardByBounds)
                if (compacted.isEmpty()) continue
                add(buildJsonObject {
                    put("id", w.id)
                    if (w.type != "application") put("type", w.type)
                    if (w.layer != 0) put("layer", w.layer)
                    w.title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
                    w.packageName?.takeIf { it.isNotBlank() }?.let { put("packageName", it) }
                    if (w.active) put("active", true)
                    if (w.focused) put("focused", true)
                    put("nodes", JsonArray(compacted))
                })
            }
        }
    }

    /**
     * 紧凑元素表: 当窗口树已包含节点详情([s.windows] 非空)时，仅保留可操作元素的精简 `{ref, center(, hint)}`
     * (不在树里的元素仍保留完整字段；若整屏无可操作元素，则保留全部有意义元素的精简条目)。
     * 无窗口树(网页等)时回退到 [ScreenJson.elements]。
     */
    fun elements(s: ScreenSnapshot, maxElements: Int): Pair<JsonArray, Int> {
        if (s.windows.isEmpty()) return ScreenJson.elements(s, maxElements, slim = false)
        val all = s.elements.filter { it.meaningful && DevNames.keep(it) }
        val treeRefs = collectTreeRefs(s.windows)
        val actionable = all.filter { isActionable(it) || it.ref !in treeRefs }
        val chosen = if (actionable.isNotEmpty()) actionable else all
        val arr = buildJsonArray {
            for (e in chosen.take(maxElements)) {
                val inTree = e.ref in treeRefs
                add(buildJsonObject {
                    put("ref", e.ref)
                    if (!inTree) {
                        put("role", e.role)
                        put("name", DevNames.shown(e.name))
                    }
                    put("center", buildJsonObject {
                        put("x", normalize(e.centerX, s.width))
                        put("y", normalize(e.centerY, s.height))
                    })
                    if (!inTree) e.resourceId?.let { put("resourceId", it) }
                    if (e.hint) put("hint", true)
                })
            }
        }
        return arr to (chosen.size - arr.size).coerceAtLeast(0)
    }

    /** 测量对同一快照 [s] 的 (elements + tree) 生成时压缩前后字符数。 */
    fun measure(s: ScreenSnapshot, maxElements: Int = MAX_ELEMENTS, cards: List<CardMerge.Card> = emptyList()): CompactionStats {
        val origEls = ScreenJson.elements(s, maxElements, slim = false).first.toString()
        val origTree = if (s.windows.isEmpty()) "" else UiTreeJson.windows(s).toString()
        val compEls = elements(s, maxElements).first.toString()
        val compTree = if (s.windows.isEmpty()) "" else windows(s, cards).toString()
        return CompactionStats(origEls.length + origTree.length, compEls.length + compTree.length)
    }

    private fun isActionable(e: UiElement): Boolean =
        e.clickable || e.editable || e.scrollable || e.secret || e.focused || e.states.isNotEmpty()

    private fun collectTreeRefs(windows: List<UiWindowTree>): Set<String> {
        val refs = HashSet<String>()
        fun walk(n: UiTreeNode) {
            n.ref?.let(refs::add)
            for (c in n.children) walk(c)
        }
        for (w in windows) for (n in w.nodes) walk(n)
        return refs
    }

    private fun compactList(nodes: List<UiTreeNode>, cardByBounds: Map<List<Int>, CardMerge.Card>): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        for (n in nodes) compactNode(n, cardByBounds, out)
        return out
    }

    private fun compactNode(
        n: UiTreeNode,
        cardByBounds: Map<List<Int>, CardMerge.Card>,
        out: MutableList<JsonObject>,
    ) {
        if (n.clickable && cardByBounds.isNotEmpty()) {
            cardByBounds[n.bounds]?.let { c ->
                out += buildJsonObject {
                    put("role", "card")
                    put("ref", c.ref)
                    put("text", c.title + " " + c.price)
                    if (n.bounds.size == 4) put("bounds", JsonArray(n.bounds.map(::JsonPrimitive)))
                    put("clickable", true)
                }
                return
            }
        }
        val kids = if (n.children.isEmpty()) emptyList() else compactList(n.children, cardByBounds)
        if (!UiTreeJson.informative(n)) {
            // 纯布局包装层:直接提升其有信息的子节点，彻底消除套娃包装和 0 占位
            out.addAll(kids)
            return
        }
        out += buildJsonObject {
            if (n.role !in OMITTED_ROLES) put("role", n.role)
            n.ref?.let { put("ref", it) }
            val text = n.text?.takeIf { it.isNotBlank() }
            text?.let { put("text", it) }
            val desc = n.description?.takeUnless { it.isBlank() || it == text || DevNames.matches(it) }
            desc?.let { put("description", it) }
            val hint = n.hintText?.takeUnless { it.isBlank() || it == text }
            hint?.let { put("hintText", it) }
            val hasLabel = text != null || desc != null || hint != null
            if (!hasLabel || n.editable) {
                shortResourceId(n.resourceId)?.let { put("resourceId", it) }
            }
            if (n.ref != null || hasLabel) {
                put("bounds", JsonArray(n.bounds.map(::JsonPrimitive)))
            }
            if (n.clickable) put("clickable", true)
            if (n.editable) put("editable", true)
            if (n.scrollable) put("scrollable", true)
            if (n.checkable) put("checked", n.checked)
            if (n.selected) put("selected", true)
            if (!n.enabled) put("enabled", false)
            if (n.focused) put("focused", true)
            if (n.secret) put("secret", true)
            if (n.wheel) put("wheel", true)
            if (kids.isNotEmpty()) put("children", JsonArray(kids))
        }
    }

    private fun shortResourceId(raw: String?): String? {
        val short = raw?.substringAfterLast('/')?.trim() ?: return null
        return short.takeIf { it.isNotEmpty() }
    }
}
