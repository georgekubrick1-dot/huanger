package ai.xianhuang.agent.core.uistate

/**
 * 从一屏的可交互元素里认出「返回」控件,给返回键注入没被 App 收到时的降级用。
 *
 * 识别顺序(越靠前越可信):名字精确命中返回词 → 资源 id 末段是返回控件的常见名 → 名字包含返回词 → 左上角无名字的图标型控件。
 * 认不到就返回 null,让调用方不去硬点——不在这里盲目点。
 */
object BackAffordance {
    private val EXACT = setOf(
        "返回", "后退", "回退", "返回键", "向上导航", "转到上一层级",
        "back", "navigate up", "previous",
        "←", "↩", "‹", "＜",
    )
    // 不含 "back":它的子串会误伤 feedback/backup/background
    private val CONTAINS = listOf("返回", "后退", "回退", "向上导航", "转到上一层级", "previous", "navigate up")
    // 名字带返回词、但去的不是上一页:「返回首页」「返回顶部」点了会跳到别处或只滚动
    private val NOT_BACK = listOf("首页", "顶部", "主页", "top", "home")
    private val ICON_ROLES = setOf("ImageButton", "AppCompatImageButton", "ImageView", "AppCompatImageView", "Image")
    // 返回控件资源 id 的末段(去掉包名和 /id/ 前缀),精确匹配;移植上游 Mika cd578ebc1
    private val RESOURCE_SEGMENTS = setOf("back", "navigate_up", "arrow_back", "btn_back", "toolbar_back", "action_bar_up")

    fun find(elements: List<UiElement>, screenWidth: Int, screenHeight: Int): UiElement? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val clickable = elements.filter { it.clickable && !it.editable }
        clickable.firstOrNull { isExact(it.name) }?.let { return it }
        // 资源 id 认出来的,名字也不能是「返回首页/顶部」这类
        clickable.firstOrNull { isBackResource(it.resourceId) && NOT_BACK.none { w -> it.name.lowercase().contains(w) } }?.let { return it }
        clickable.firstOrNull { isBackLike(it.name) }?.let { return it }
        return clickable.firstOrNull { it.name.isBlank() && isTopLeftIcon(it, screenWidth, screenHeight) }
    }

    private fun isExact(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isNotEmpty() && n in EXACT
    }

    private fun isBackLike(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isNotEmpty() && CONTAINS.any { n.contains(it) } && NOT_BACK.none { n.contains(it) }
    }

    private fun isBackResource(id: String?): Boolean =
        id != null && id.substringAfterLast('/').lowercase() in RESOURCE_SEGMENTS

    private fun isTopLeftIcon(e: UiElement, screenWidth: Int, screenHeight: Int): Boolean =
        e.role in ICON_ROLES &&
            e.centerX <= screenWidth * TOP_LEFT_X &&
            e.centerY <= screenHeight * TOP_LEFT_Y

    private const val TOP_LEFT_X = 0.2
    private const val TOP_LEFT_Y = 0.15
}
