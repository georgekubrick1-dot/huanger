package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.min

/**
 * 编号过期后换成的新参数([args] 里的 ref、snapshotId 指此刻那一屏)和对上的控件。
 * [renamed]:还是那个控件,只是它自己换了字(轮播的搜索词、输入框里的内容)。
 */
internal class Rebound(val args: JsonObject, val element: UiElement, val renamed: Boolean)

/**
 * 编号过期的动作在此刻重读的一屏上找同一个控件(0.7.3.20;单步和一批里的步子共用,见 `agent/RefRetry`)。
 * 找到后按新编号从头走一遍执行入口:判定、审批看的都是此刻那一屏和它此刻的名字,所以这里不另分付款、提交。
 * 找不到、不止一个就照旧过期,由模型重新读屏。
 *
 * 12-24、12-25 两天 94 次单步过期里,三成多是搜索框:页面一动没动,只是框里的预置词自己换了一个
 * (闲鱼、TapTap、高德首页),或地址栏里的字变了(Chrome),名字对不上就过期,重读一屏又换了词,有的连着两次都点不到。
 */
internal object RefRebind {
    class Hit(val element: UiElement, val renamed: Boolean)

    /**
     * [target] 是 [before] 那一屏里的控件,在 [now] 里找它。[fromLastSeen]:[before] 就是模型最近看到的那一屏,
     * 之后它没做过别的动作——名字换了只能是控件自己换的,不是动作改的(「关注」点过变「已关注」)。
     */
    fun find(target: UiElement, before: ScreenSnapshot, now: ScreenSnapshot, fromLastSeen: Boolean): Hit? {
        if (before.packageName != now.packageName) return null
        same(target, now.elements)?.let { return Hit(it, renamed = false) }
        return if (fromLastSeen) renamed(target, before, now)?.let { Hit(it, renamed = true) } else null
    }

    /** 同类型同名(有资源 ID 的先连资源 ID 一起比)、而且只有这一个的那个控件。 */
    fun same(target: UiElement, candidates: List<UiElement>): UiElement? {
        fun like(e: UiElement) = e.role == target.role && e.name == target.name
        if (!target.resourceId.isNullOrBlank()) candidates.filter { it.resourceId == target.resourceId && like(it) }.singleOrNull()?.let { return it }
        return if (target.name.isBlank()) null else candidates.filter(::like).singleOrNull()
    }

    /**
     * 名字换了、控件没换:类型和资源 ID 相同,前后两屏里都只有这一个,位置没动。
     * 输入框里的字是内容,不是它是谁,同一行上还在就算;别的控件还要页面整体没动([stationary]),
     * 而且不在一小条能滑的区域里(轮播图、横滑条换了一张就是换了一样东西)。
     */
    private fun renamed(target: UiElement, before: ScreenSnapshot, now: ScreenSnapshot): UiElement? {
        val id = target.resourceId?.takeIf { it.isNotBlank() } ?: return sameFrame(target, before, now)
        fun like(e: UiElement) = e.resourceId == id && e.role == target.role && e.editable == target.editable
        if (before.elements.count(::like) != 1) return null
        val e = now.elements.filter(::like).singleOrNull() ?: return null
        val spot = min(now.width, now.height) * SAME_SPOT_SHIFT
        if (abs(e.centerY - target.centerY) > spot) return null
        if (target.editable) return e
        if (abs(e.centerX - target.centerX) > spot && abs(left(e, now) - left(target, before)) > spot) return null
        if (inStrip(target, before)) return null
        return e.takeIf { stationary(places(before), places(now), spot) }
    }

    /**
     * 没有资源 ID 的控件(0.7.3.21:闲鱼的搜索词、转转没名字的搜索框):类型、能点能输都相同,四条边都还在原处,
     * 前后两屏在那里都只有这一个,页面整体没动,也不在横滑的一小条里。差一条都照旧算过期。
     */
    private fun sameFrame(target: UiElement, before: ScreenSnapshot, now: ScreenSnapshot): UiElement? {
        if (target.bounds.size != 4 || inStrip(target, before)) return null
        fun like(e: UiElement) = e.resourceId.isNullOrBlank() && e.role == target.role && e.clickable == target.clickable &&
            e.editable == target.editable && e.bounds.size == 4 && e.bounds.indices.all { abs(e.bounds[it] - target.bounds[it]) <= SAME_EDGE }
        if (before.elements.count(::like) != 1) return null
        val e = now.elements.filter(::like).singleOrNull() ?: return null
        return e.takeIf { stationary(places(before), places(now), min(now.width, now.height) * SAME_SPOT_SHIFT) }
    }

    /** 在一小条能滑的区域里(轮播图、横滑条):换了一张就是换了一样东西。 */
    private fun inStrip(target: UiElement, s: ScreenSnapshot) =
        s.elements.any { it !== target && it.scrollable && target.centerWithin(it.bounds) && it.bounds[3] - it.bounds[1] < HALF_SCREEN }

    /** 左边沿的像素横坐标;没有框按中心算。 */
    private fun left(e: UiElement, s: ScreenSnapshot): Double = if (e.bounds.size == 4) e.bounds[0] * s.width / 999.0 else e.centerX.toDouble()

    private fun places(s: ScreenSnapshot) = s.elements.map { ElementLocator(it.role, it.name, it.resourceId, it.centerX, it.centerY, null) }

    /** 高不到半屏的滚动区域算「一小条」(千分位)。 */
    private const val HALF_SCREEN = 500
    /** 同一条边前后最多差这么多(千分位)。 */
    private const val SAME_EDGE = 6
}
