package ai.xianhuang.agent.core.uistate

/**
 * 按键（回车、确认键、空格）会落到哪个控件上：系统把按键交给焦点窗口里拿着焦点的那个节点。
 * 分栏、浮层的 App 一屏有好几个窗口，各自可能标着一个 focused，不能取「第一个」（联想设置左栏搜索框打字、
 * 右栏 WLAN 行拿着焦点，回车把 Wi‑Fi 关了，0.6.12）。
 *
 * - [Element]：认得出落在哪个元素上；[toggle] 它本身或里面有开关、勾选框（按一下就是改设置）。
 * - [Unclear]：好几个窗口都有焦点、又看不出哪个是焦点窗口，或焦点窗口里的焦点对不上元素表。
 * - [None]：屏上没有任何焦点。
 */
sealed interface KeyTarget {
    data class Element(val element: UiElement, val toggle: Boolean) : KeyTarget
    data object Unclear : KeyTarget
    data object None : KeyTarget
}

/** 见 [KeyTarget]。没有窗口层级（网页、测试端口）时按元素表里唯一的 focused 判。 */
fun keyTarget(s: ScreenSnapshot?): KeyTarget {
    s ?: return KeyTarget.None
    val byRef = s.elements.associateBy { it.ref }
    if (s.windows.isNotEmpty()) {
        val withFocus = s.windows.mapNotNull { w -> w.nodes.firstNotNullOfOrNull(::focusedNode)?.let { w to it } }
        if (withFocus.isEmpty()) return fallback(s)
        val pick = withFocus.filter { it.first.focused }.singleOrNull() ?: withFocus.singleOrNull() ?: return KeyTarget.Unclear
        val node = pick.second
        val element = node.ref?.let(byRef::get) ?: return KeyTarget.Unclear
        return KeyTarget.Element(element, toggle = !element.editable && hasToggle(node))
    }
    return fallback(s)
}

private fun fallback(s: ScreenSnapshot): KeyTarget {
    val focused = s.elements.filter { it.focused }
    return when (focused.size) {
        0 -> KeyTarget.None
        1 -> KeyTarget.Element(focused[0], toggle = !focused[0].editable && focused[0].role in TOGGLE_ROLES)
        else -> KeyTarget.Unclear
    }
}

private fun focusedNode(n: UiTreeNode): UiTreeNode? =
    if (n.focused) n else n.children.firstNotNullOfOrNull(::focusedNode)

private fun hasToggle(n: UiTreeNode): Boolean =
    n.checkable || n.role in TOGGLE_ROLES || n.children.any(::hasToggle)

private val TOGGLE_ROLES = setOf("Switch", "SwitchCompat", "SwitchMaterial", "CheckBox", "ToggleButton", "RadioButton", "CheckedTextView")
