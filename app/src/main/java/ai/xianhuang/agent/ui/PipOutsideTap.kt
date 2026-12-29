package ai.xianhuang.agent.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.unit.IntSize

/**
 * 小窗放大时「点小窗外面的对话区就缩回小档」(单屏 [AgentPip] 和多屏 [ComparisonPips] 共用,纯函数部分便于测试)。
 * 点到的东西照常生效:压暗层只旁观手指(不消费、和底下的对话列表共享同一次触摸),链接、按钮、卡片照常点得到,滚动也照常。
 */
object PipOutsideTap {
    /**
     * 这一次点外面要不要缩:[expanded] 有放大的小窗;[handControl] 用户正在小窗里亲手操作(接管中)不缩;
     * [moving] 小窗正被拖着或在贴边弹簧途中不缩(免得拖到一半手指碰到外面就缩了)。
     */
    fun shouldCollapse(expanded: Boolean, handControl: Boolean, moving: Boolean): Boolean = expanded && !handControl && !moving

    /** 按下到抬起没超过触摸阈值才算「点」;滑动(滚对话列表)不算,不缩。 */
    fun isTap(down: Offset, up: Offset, slop: Float): Boolean = (up - down).getDistance() <= slop

    /**
     * 多屏:每块屏的大小档点外面之后变成什么样。放大(含拉满)的都缩回小档;正在接管的那块不动;
     * 有屏在拖动 / 弹簧途中时都不动([anyMoving])。
     */
    fun collapseAll(states: Map<Int, PipUi>, handControl: Map<Int, Boolean>, anyMoving: Boolean): Map<Int, PipUi> =
        if (anyMoving) states
        else states.mapValues { (id, s) -> if (shouldCollapse(s.expanded, handControl[id] == true, false)) s.copy(expanded = false, full = false) else s }
}

/**
 * 旁观「点一下」:不消费触摸,并和兄弟节点共享(盖在对话区上面也不挡住底下的链接、按钮、输入框、滚动)。
 * 抬起时没超过触摸阈值才调 [onTap]。
 */
internal fun Modifier.observeTap(onTap: () -> Unit): Modifier = this then ObserveTapElement(onTap)

private class ObserveTapElement(val onTap: () -> Unit) : ModifierNodeElement<ObserveTapNode>() {
    override fun create() = ObserveTapNode(onTap)
    override fun update(node: ObserveTapNode) { node.onTap = onTap }
    override fun equals(other: Any?) = other is ObserveTapElement && other.onTap === onTap
    override fun hashCode() = onTap.hashCode()
    override fun InspectorInfo.inspectableProperties() { name = "observeTap" }
}

private class ObserveTapNode(var onTap: () -> Unit) : Modifier.Node(), PointerInputModifierNode, CompositionLocalConsumerModifierNode {
    private var downId: PointerId? = null
    private var downAt = Offset.Zero
    private var moved = false

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Main) return
        val slop = currentValueOf(LocalViewConfiguration).touchSlop
        val change = pointerEvent.changes.firstOrNull() ?: return
        when (pointerEvent.type) {
            PointerEventType.Press -> if (downId == null && pointerEvent.changes.size == 1) {
                downId = change.id; downAt = change.position; moved = false
            } else { downId = null }
            PointerEventType.Move -> pointerEvent.changes.firstOrNull { it.id == downId }?.let {
                if (!PipOutsideTap.isTap(downAt, it.position, slop)) moved = true
            }
            PointerEventType.Release -> pointerEvent.changes.firstOrNull { it.id == downId }?.let {
                val tap = !moved && PipOutsideTap.isTap(downAt, it.position, slop)
                downId = null
                if (tap) onTap()
            }
        }
    }

    override fun onCancelPointerInput() { downId = null }

    override fun sharePointerInputWithSiblings(): Boolean = true
}
