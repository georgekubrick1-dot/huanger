package ai.xianhuang.agent.cap.phone.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import ai.xianhuang.agent.core.cap.phone.WheelMath
import ai.xianhuang.agent.core.uistate.ElementLocator
import ai.xianhuang.agent.core.uistate.ScrollFacts
import ai.xianhuang.agent.core.uistate.ScrollSpan
import ai.xianhuang.agent.core.uistate.TapAim
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.uistate.ambiguousFieldReadback
import ai.xianhuang.agent.core.uistate.normalize

/**
 * 读一次屏的结果。[hash] 覆盖所有可见节点(含标成「对无障碍不重要」的)的文字、类型、位置、勾选、
 * 输入焦点和光标/选区,用来判断界面变没变:点输入框只换了焦点也算变了。
 */
internal class ScreenRead(
    val entries: List<NodeEntry>,
    val hash: Long,
    val texts: List<String>,
    val passwordField: Boolean,
    val hasAppWindow: Boolean,
    val topPackage: String?,
    val windows: List<UiWindowTree> = emptyList(),
    /** 有应用窗口(不管根节点读不读得到)。 */
    val anyAppWindow: Boolean = hasAppWindow,
    /** 读屏时限到了(或取消了)没读全,见 [ReadBudget]。 */
    val cut: Boolean = false,
    /** 这次读了多少个节点(只进日志)。 */
    val nodes: Int = 0,
    /** 非交互只读可见文本(C-1):isVisibleToUser=true 但 bounds=[0,0,0,0]/<MIN_SIZE 的非密码可见文本。 */
    val readOnlyTexts: List<String> = emptyList(),
)

/** 从某块屏的窗口里读出元素列表、界面指纹和诊断用的文字。 */
internal object ScreenReader {
    private const val MIN_SIZE = 5
    private const val MAX_DEPTH = 80
    private const val AGGREGATE_MAX = 60
    private const val MAX_READ_ONLY_TEXTS = 120
    private const val MAX_READ_ONLY_CHARS = 3_000

    // 输入法与无障碍浮层不属于被操作的 App
    private val SKIPPED_TYPES = setOf(
        AccessibilityWindowInfo.TYPE_INPUT_METHOD,
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
        AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY,
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
    )

    /** 从上到下排好的、属于界面内容的窗口。 */
    fun contentWindows(windows: List<AccessibilityWindowInfo>): List<AccessibilityWindowInfo> {
        val sorted = windows.filter { it.type !in SKIPPED_TYPES }.sortedByDescending { it.layer }
        // 多窗口下 systemui 盖在 App 上的标题条/把手窗口不算界面内容(见 SystemUiDecor)
        val skip = SystemUiDecor.decorIndices(sorted.map {
            val root = if (it.type == AccessibilityWindowInfo.TYPE_APPLICATION) it.root else null
            SystemUiDecor.Win(root?.packageName?.toString(), it.type == AccessibilityWindowInfo.TYPE_APPLICATION, it.isFocused, root != null)
        })
        return if (skip.isEmpty()) sorted else sorted.filterIndexed { i, _ -> i !in skip }
    }

    /**
     * 别家盖在 App 上面的无障碍浮层(别的包的悬浮球;见 core 的 ScreenCover):读屏的窗口树不收这一类([SKIPPED_TYPES]),这里单列。
     * [own] 是闲晃自己的包名(自己的浮层不算)。
     */
    fun floatingCovers(windows: List<AccessibilityWindowInfo>, own: String, width: Int, height: Int): List<ai.xianhuang.agent.core.uistate.ScreenCover.Cover> =
        ai.xianhuang.agent.core.uistate.ScreenCover.covers(windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.map { w ->
            val r = android.graphics.Rect().also(w::getBoundsInScreen)
            ai.xianhuang.agent.core.uistate.ScreenCover.Win(true, r.left, r.top, r.right, r.bottom,
                runCatching { w.root?.packageName?.toString() }.getOrNull(), w.title?.toString())
        }, own, width, height)

    // 最上面的应用窗口可能是读不到内容的浮层(弹出菜单、输入框的选字浮窗等),跳过它们
    fun topPackage(windows: List<AccessibilityWindowInfo>): String? =
        contentWindows(windows).filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .firstNotNullOfOrNull { it.root?.packageName?.toString() }

    /** [budget]:最多读多久,到点停下、读到哪里算哪里(见 [ReadBudget]);编译期强制传参，严禁默认不限时。 */
    fun read(windows: List<AccessibilityWindowInfo>, width: Int, height: Int, budget: ReadBudget): ScreenRead {
        val content = contentWindows(windows)
        val entries = mutableListOf<NodeEntry>()
        val texts = mutableListOf<String>()
        val rawReadOnly = mutableListOf<PositionedReadOnly>()
        val seen = HashMap<String, Int>()
        var hash = FNV_OFFSET
        var password = false
        var lastLabel: String? = null
        val rect = Rect()
        val kids = ChildrenOnce(AccessibilityNodeInfo::childFast)
        // 可滚动区各在第几层:读完一起算谁被压着(见 ScrollSpan.behind)
        val path = ArrayList<TapAim.Step>()
        val layers = LinkedHashMap<Int, ScrollSpan.Layer>()

        fun visit(n: AccessibilityNodeInfo, depth: Int, inList: Boolean): List<UiTreeNode> {
            if (depth > MAX_DEPTH || budget.spent()) return emptyList()
            val visible = n.isVisibleToUser
            val editable = visible && canSetText(n)
            var ref: String? = null
            var clippedBounds = listOf(0, 0, 0, 0)
            if (visible) {
                n.getBoundsInScreen(rect)
                hash = mix(hash, n.className, n.text, n.contentDescription, rect.flattenToString(),
                    states(n))
                if (n.isPassword) password = true
                val own = if (n.isPassword) n.hintText?.toString()?.trim()?.ifEmpty { null } else ownLabel(n)
                own?.let(texts::add)
                clip(rect, width, height)
                clippedBounds = listOf(normalize(rect.left, width), normalize(rect.top, height),
                    normalize(rect.right, width), normalize(rect.bottom, height))
                val usable = rect.width() >= MIN_SIZE && rect.height() >= MIN_SIZE
                val interactive = n.isClickable || editable || n.isScrollable
                if (usable && (own != null || interactive)) {
                    val label = labelOf(n, own, budget, kids)
                    val role = roleOf(n)
                    val twin = seen.putIfAbsent("$role|$label|${rect.flattenToString()}", entries.size)
                    if (twin != null && n.isScrollable && layers[twin]?.sideways == true && !ScrollPick.sideways(n)) {
                        // 同名同框的两层只留一个编号:外层是左右翻页的容器、里层才是能上下滚的列表时(闲鱼首页的瀑布流),编号归里层
                        layers[twin] = ScrollSpan.Layer(path.toList(), entries[twin].element.bounds, sideways = false)
                        entries[twin] = NodeEntry(entries[twin].element, entries[twin].locator.copy(resourceId = n.viewIdResourceName), n)
                    }
                    if (twin == null) {
                        val id = "@e${entries.size + 1}"
                        ref = id
                        val rid = n.viewIdResourceName
                        val element = UiElement(
                            ref = id, role = role, name = label,
                            centerX = rect.centerX(), centerY = rect.centerY(),
                            bounds = listOf(
                                normalize(rect.left, width), normalize(rect.top, height),
                                normalize(rect.right, width), normalize(rect.bottom, height),
                            ),
                            // 输入框总带上资源 ID:回车前要靠它认出搜索框(名字常常只是推荐词)
                            resourceId = if (label.isEmpty() || editable) readableResourceId(rid) else null,
                            clickable = n.isClickable, editable = editable, scrollable = n.isScrollable,
                            hint = own != null && showingHint(n),
                            focused = n.isFocused,
                            secret = n.isPassword,
                            placeholder = if (editable) n.hintText?.toString()?.trim()?.ifEmpty { null } else null,
                            // 安卓的搜索框控件(SearchView 里的输入框)按类名认
                            searchField = editable && n.className?.toString()?.contains("Search", ignoreCase = true) == true,
                            states = uiStates(n),
                        )
                        val locator = ElementLocator(role, label, rid, rect.centerX(), rect.centerY(), lastLabel, element.hint, inList)
                        if (element.scrollable) layers[entries.size] = ScrollSpan.Layer(path.toList(), element.bounds, ScrollPick.sideways(n))
                        entries += NodeEntry(element, locator, n)
                        if (label.isNotEmpty()) lastLabel = label
                    }
                } else if (!n.isPassword && own != null) {
                    // C-1 + Wave 2-A: 可见但 bounds 为空或 <MIN_SIZE 的文本节点，保留空间位置用于行排序后进只读文本通道，绝不生成 [0,0,0,0] 点击目标
                    val positioned = clippedBounds.size == 4 && (clippedBounds[0] != 0 || clippedBounds[1] != 0 || clippedBounds[2] != 0 || clippedBounds[3] != 0)
                    rawReadOnly += PositionedReadOnly(
                        text = own,
                        top = if (positioned) clippedBounds[1] else -1,
                        left = if (positioned) clippedBounds[0] else -1,
                        order = rawReadOnly.size,
                    )
                }
            }
            val childrenInList = inList || isList(n)
            val children = buildList {
                for (i in 0 until n.childCount) {
                    if (budget.cut) break
                    kids.child(n, i)?.let {
                        path += TapAim.Step(it.drawingOrder, i)
                        addAll(visit(it, depth + 1, childrenInList))
                        path.removeAt(path.lastIndex)
                    }
                }
            }
            if (!visible) return children
            return listOf(UiTreeNode(
                role = roleOf(n), bounds = clippedBounds, ref = ref,
                text = n.text?.toString()?.takeUnless { n.isPassword || it.isBlank() },
                description = n.contentDescription?.toString()?.takeUnless { n.isPassword || it.isBlank() },
                hintText = n.hintText?.toString()?.takeUnless { it.isBlank() },
                resourceId = n.viewIdResourceName,
                clickable = n.isClickable, editable = editable, scrollable = n.isScrollable,
                checkable = n.isCheckable, checked = n.isChecked, selected = n.isSelected,
                enabled = n.isEnabled, focused = n.isFocused, secret = n.isPassword,
                wheel = !budget.cut && isWheel(n, kids),
                children = children,
            ))
        }

        val trees = content.mapIndexed { at, w ->
            val root = if (budget.cut) null else w.rootFast
            path.clear()
            path += TapAim.Step(w.layer, at)
            UiWindowTree(
                id = w.id,
                type = when (w.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
                    AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
                    else -> "other"
                },
                layer = w.layer, title = w.title?.toString(), packageName = root?.packageName?.toString(),
                active = w.isActive, focused = w.isFocused,
                nodes = root?.let { visit(it, 0, false) }.orEmpty(),
            )
        }
        val under = ScrollSpan.behind(layers.values.toList())
        layers.entries.forEachIndexed { i, (at, layer) ->
            entries[at] = entries[at].let { NodeEntry(it.element.copy(scroll = ScrollFacts(layer.sideways, i in under)), it.locator, it.node) }
        }
        val readOnly = filterReadOnlyTexts(orderReadOnlyTexts(rawReadOnly), entries.map { it.element.name })
        return ScreenRead(
            entries = entries,
            hash = hash,
            texts = texts,
            passwordField = password,
            hasAppWindow = content.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null },
            anyAppWindow = content.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION },
            topPackage = topPackage(windows),
            windows = trees,
            cut = budget.cut,
            nodes = budget.nodes,
            readOnlyTexts = readOnly,
        )
    }

    /** 带空间位置的只读文本候选(Wave 2-A): 小尺寸但有位置的角标/状态点按行带(top/16, left)保序，零尺寸节点保持树遍历序。 */
    internal data class PositionedReadOnly(val text: String, val top: Int, val left: Int, val order: Int)

    internal fun orderReadOnlyTexts(items: List<PositionedReadOnly>, rowBandSize: Int = 16): List<String> {
        if (items.size <= 1) return items.map { it.text }
        val positioned = items.filter { it.top >= 0 && it.left >= 0 }
        val unpositioned = items.filter { it.top < 0 || it.left < 0 }
        if (positioned.isEmpty()) return items.map { it.text }
        val orderedPositioned = positioned.sortedWith(
            compareBy<PositionedReadOnly> { it.top / rowBandSize }.thenBy { it.left }.thenBy { it.order },
        )
        return (orderedPositioned + unpositioned).map { it.text }
    }

    /** 过滤并去重非交互只读可见文本(C-1):去掉与可点击元素重复的文本、空白和重复模板词，并按上限裁切。 */
    internal fun filterReadOnlyTexts(
        candidates: List<String>,
        elementNames: Collection<String>,
        maxItems: Int = MAX_READ_ONLY_TEXTS,
        maxChars: Int = MAX_READ_ONLY_CHARS,
    ): List<String> {
        if (candidates.isEmpty()) return emptyList()
        val existing = elementNames.mapNotNull { it.replace('\n', ' ').replace('\r', ' ').trim().takeIf(String::isNotEmpty) }.toHashSet()
        val seen = LinkedHashSet<String>()
        var chars = 0
        for (raw in candidates) {
            if (seen.size >= maxItems) break
            val clean = raw.replace('\n', ' ').replace('\r', ' ').trim()
            if (clean.isEmpty() || clean in existing || clean in seen) continue
            val cost = clean.length + if (seen.isEmpty()) 0 else 1
            if (chars + cost > maxChars && seen.isNotEmpty()) break
            seen += if (clean.length > maxChars) clean.take(maxChars) else clean
            chars += cost
        }
        return seen.toList()
    }

    /** 单个节点当前的特征(不含上下文);节点不可见、太小或预算耗尽时为 null。 */
    fun locatorOf(n: AccessibilityNodeInfo, width: Int, height: Int, budget: ReadBudget): ElementLocator? {
        if (budget.spent() || !n.isVisibleToUser) return null
        val rect = Rect().also { n.getBoundsInScreen(it) }
        clip(rect, width, height)
        if (rect.width() < MIN_SIZE || rect.height() < MIN_SIZE) return null
        val own = ownLabel(n)
        val label = labelOf(n, own, budget)
        if (budget.cut) return null
        val inListFlag = inList(n, budget)
        if (budget.cut) return null
        return ElementLocator(
            roleOf(n), label, n.viewIdResourceName, rect.centerX(), rect.centerY(), null,
            hint = own != null && showingHint(n), inList = inListFlag,
        )
    }

    /**
     * 看上去是滚轮选择器:原版的数字滚轮控件,或能滚、里面是几项在正中竖着等距排开的短值(规则见 [WheelMath.looksLikeWheel],
     * 宁可漏认)。有一项读不出字就不算。
     */
    fun isWheel(n: AccessibilityNodeInfo, kids: ChildrenOnce<AccessibilityNodeInfo> = ChildrenOnce(AccessibilityNodeInfo::childFast)): Boolean {
        if (n.className?.toString()?.endsWith("NumberPicker") == true) return true
        if (!n.isScrollable || n.childCount !in 3..12) return false
        val box = Rect().also(n::getBoundsInScreen)
        val r = Rect()
        val items = mutableListOf<WheelMath.Item>()
        for (i in 0 until n.childCount) {
            val c = kids.child(n, i) ?: continue
            if (!c.isVisibleToUser) continue
            val label = ownLabel(c) ?: c.takeIf { it.childCount == 1 }?.let { kids.child(it, 0) }?.let(::ownLabel) ?: return false
            c.getBoundsInScreen(r)
            items += WheelMath.Item(label, r.centerX(), r.centerY())
        }
        return WheelMath.looksLikeWheel(items.sortedBy { it.centerY }, box.left, box.right)
    }

    /** 列表类容器:子项会复用,同一位置可能换成别的条目。 */
    private fun isList(n: AccessibilityNodeInfo): Boolean {
        if (n.collectionInfo != null) return true
        val cls = n.className?.toString() ?: return false
        return cls.endsWith("RecyclerView") || cls.endsWith("ListView") || cls.endsWith("GridView")
    }

    private fun inList(n: AccessibilityNodeInfo, budget: ReadBudget): Boolean {
        var p = n.parent
        var depth = 0
        while (p != null && depth++ < MAX_DEPTH) {
            if (budget.spent()) return false
            if (isList(p)) return true
            p = p.parent
        }
        return false
    }

    private fun clip(rect: Rect, width: Int, height: Int) {
        if (!rect.intersect(0, 0, width, height)) rect.setEmpty()
    }

    private fun roleOf(n: AccessibilityNodeInfo) = n.className?.toString()?.substringAfterLast('.')?.ifEmpty { null } ?: "View"

    private fun labelOf(
        n: AccessibilityNodeInfo, own: String?, budget: ReadBudget,
        kids: ChildrenOnce<AccessibilityNodeInfo> = ChildrenOnce(AccessibilityNodeInfo::childFast),
    ) = own ?: if (n.isClickable) descendantLabel(n, budget, kids) else ""

    /** 只算界面指纹,不建元素表(动作前后比对用);编译期强制传预算。 */
    fun hash(windows: List<AccessibilityWindowInfo>, budget: ReadBudget): Long {
        var hash = FNV_OFFSET
        val rect = Rect()
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_DEPTH || budget.spent()) return
            if (n.isVisibleToUser) {
                n.getBoundsInScreen(rect)
                hash = mix(hash, n.className, n.text, n.contentDescription, rect.flattenToString(),
                    states(n))
            }
            for (i in 0 until n.childCount) {
                if (budget.cut) return
                n.childFast(i)?.let { visit(it, depth + 1) }
            }
        }
        for (w in contentWindows(windows)) { if (budget.cut) break; w.rootFast?.let { visit(it, 0) } }
        return hash
    }

    /** 判动作效果用的控件状态(和 [hash] 看的同一批)。 */
    @Suppress("DEPRECATION")
    private fun uiStates(n: AccessibilityNodeInfo): Set<String> = buildSet {
        if (n.isChecked) add(UiStates.CHECKED)
        if (n.isSelected) add(UiStates.SELECTED)
        if (!n.isEnabled) add(UiStates.DISABLED)
    }

    // isChecked 在 API 36 起被三态的 checked 取代;minSdk 30 仍需用它
    @Suppress("DEPRECATION")
    private fun states(n: AccessibilityNodeInfo) =
        "${n.isChecked}${n.isSelected}${n.isEnabled}${n.isFocused}${n.textSelectionStart}:${n.textSelectionEnd}"

    /** 节点自己的名字:文字(提示语也算,输入框靠它说明用途),没有就用内容描述。 */
    fun ownLabel(n: AccessibilityNodeInfo): String? {
        val text = n.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) return text
        val desc = n.contentDescription?.toString()?.trim()
        if (!desc.isNullOrEmpty()) return desc
        return n.hintText?.toString()?.trim()?.ifEmpty { null }
    }

    /**
     * 节点上显示的是提示语:系统标了 showingHintText,或没有实际文字、名字来自提示语,
     * 或报出的文字就是提示语本身(有的输入框不设那个标记)。
     */
    private fun showingHint(n: AccessibilityNodeInfo): Boolean {
        if (n.isShowingHintText) return true
        val hint = n.hintText?.toString()?.trim()
        if (hint.isNullOrEmpty()) return false
        val text = n.text?.toString()?.trim()
        return if (text.isNullOrEmpty()) n.contentDescription.isNullOrBlank() else text == hint
    }

    /** 输入框正在显示的提示语;没在显示提示语时为 null。 */
    fun placeholderOf(n: AccessibilityNodeInfo): String? =
        if (showingHint(n)) n.text?.toString()?.trim()?.ifEmpty { null } ?: n.hintText?.toString()?.trim() else null

    /** Some accessibility providers expose the action without setting the editable flag. */
    fun canSetText(n: AccessibilityNodeInfo): Boolean =
        n.isEditable || n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }

    /**
     * 输入框里用户可见的实际文字;显示的是提示语时为空串,密码框读不出时为 null。
     * [placeholder] 是输入前看到的提示语:有的输入框打字后不再标「显示提示语」,却仍把它当文字报出来,这时也算空。
     * 但要输入的 [typing] 本身就等于提示语时,没标「显示提示语」的同样文字就当作已输入。
     * 读回呈「提示语 + 空白 + 目标文字」时无法分清标签和用户正文,返回 null,不删前缀也不触发重写。
     */
    fun fieldText(n: AccessibilityNodeInfo, placeholder: String? = null, typing: String? = null): String? {
        if (n.isPassword) return null
        if (n.isShowingHintText) return ""
        val text = n.text?.toString() ?: return ""
        val shown = text.trim()
        if (typing != null && shown == typing.trim()) return text
        if (showingHint(n) || (placeholder != null && shown == placeholder)) return ""
        if (ambiguousFieldReadback(shown, placeholder, typing)) return null
        return text
    }

    /** 没名字的可点容器用子节点的文字当名字;编译期强制传预算。 */
    private fun descendantLabel(n: AccessibilityNodeInfo, budget: ReadBudget, kids: ChildrenOnce<AccessibilityNodeInfo>): String {
        val parts = mutableListOf<String>()
        fun walk(c: AccessibilityNodeInfo, depth: Int) {
            if (depth > 6 || parts.joinToString(" ").length > AGGREGATE_MAX) return
            for (i in 0 until c.childCount) {
                if (budget.spent()) return
                val child = kids.child(c, i) ?: continue
                if (!child.isVisibleToUser) continue
                ownLabel(child)?.let { if (it !in parts) parts += it }
                walk(child, depth + 1)
            }
        }
        walk(n, 0)
        val joined = parts.joinToString(" ")
        return if (joined.length > AGGREGATE_MAX) joined.take(AGGREGATE_MAX) + "…" else joined
    }

    /** `com.x:id/cart_icon` → `cart_icon`;混淆过的短名认不出用途,不给。 */
    private fun readableResourceId(id: String?): String? {
        val short = id?.substringAfterLast('/') ?: return null
        return short.takeIf { Regex("^[A-Za-z0-9_]{4,}$").matches(it) && Regex("[A-Za-z]{3}").containsMatchIn(it) }
    }

    private const val FNV_OFFSET = -0x340d631b7bdddcdbL
    private const val FNV_PRIME = 0x100000001b3L

    private fun mix(h0: Long, vararg parts: Any?): Long {
        var h = h0
        for (p in parts) {
            val s = p?.toString() ?: "\u0000"
            for (c in s) h = (h xor c.code.toLong()) * FNV_PRIME
            h = (h xor 0x1f) * FNV_PRIME
        }
        return h
    }
}
