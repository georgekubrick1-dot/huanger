package ai.xianhuang.agent.core.uistate

import java.util.concurrent.ConcurrentHashMap

/**
 * 按编号点时用控件自己的点击(ACTION_CLICK)还是在元素上落指(0.6.18 高德点不动)。
 *
 * 默认先发控件点击:不受遮挡、不怕坐标偏。但有的 App 的自绘控件(高德的路线、历史记录行、「查看未来用时」)
 * 在树里标着可点,收到 ACTION_CLICK 却什么也不做,同一处落指才有反应。某个 App 里控件点击一次之后界面
 * 毫无变化(或点击直接被拒),这一次运行里再按编号点这个 App,就改成在元素上落指。
 *
 * 只改之后怎么点,不补发这一下:控件点击没反应不证明 App 没收到(可能有看不见的副作用),
 * 补一下坐标点击可能重复提交。模型照常看到「没变化」,换法或再点时就走落指。
 */
class NodeClickPolicy {
    enum class Mode { NODE_ACTION, GESTURE }

    private val gestureApps: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** [hasClickableNode]:元素自己或祖先里有可点的控件;没有时本来就只能落指。 */
    fun choose(pkg: String?, hasClickableNode: Boolean): Mode =
        if (!hasClickableNode || (pkg != null && pkg in gestureApps)) Mode.GESTURE else Mode.NODE_ACTION

    /** 一次按编号点完:控件点击没让界面有任何变化([changed] 为 false,或动作被拒为 null)时记下这个 App。 */
    fun record(pkg: String?, mode: Mode?, changed: Boolean?) {
        if (pkg == null || mode != Mode.NODE_ACTION || changed == true) return
        gestureApps += pkg
    }

    fun prefersGesture(pkg: String): Boolean = pkg in gestureApps
}
