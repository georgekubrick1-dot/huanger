package ai.xianhuang.agent.cap.phone.a11y

import android.view.accessibility.AccessibilityNodeInfo

/**
 * 一块可滚动区是不是只能左右滚(读屏时记进 [ai.xianhuang.agent.core.uistate.ScrollFacts])。
 *
 * 不带编号的上下滚动原来取控件树里第一个可滚动的:很多页面顶上是横着的条(日期、频道、筛选),让它「往前滚」是往右滑,列表一动不动。
 * 0.7.3.19 农场 vivo-ume-5:航旅纵横航班列表页第一个是日期条,phone_find 找「12:0」「13:」滚了 15 次和 12 次、
 * 花了 149 秒和 124 秒,滚的全是日期;闲鱼首页第一个是频道条。
 */
internal object ScrollPick {
    /** 报的滚动动作只有左右,或是横向滚动条、翻页容器,或列表只有一行、好几列。都看不出来的当能上下滚。 */
    fun sideways(n: AccessibilityNodeInfo): Boolean {
        val actions = n.actionList.map { it.id }
        val grid = n.collectionInfo
        return sideways(
            className = n.className?.toString().orEmpty(),
            upDown = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id in actions || AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id in actions,
            leftRight = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id in actions || AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id in actions,
            rows = grid?.rowCount, columns = grid?.columnCount,
        )
    }

    fun sideways(className: String, upDown: Boolean, leftRight: Boolean, rows: Int?, columns: Int?): Boolean = when {
        upDown -> false
        leftRight -> true
        className.endsWith("HorizontalScrollView") || className.endsWith("ViewPager") -> true
        rows != null && columns != null -> rows == 1 && columns > 1
        else -> false
    }
}
