package ai.xianhuang.agent.core.uistate

/**
 * App 开发者写进无障碍说明的埋点/调试名(携程:`id_train_head_container#20261107…#/pages/…`、
 * `TCAtrainFirst_…_exposure`),对模型没有信息量。改签任务回放里一页有 452 个,占元素约 12.6%。
 * 只按形状认,不按 App 认;认错的代价只是少一个名字(元素本身、编号、位置都在)。
 */
object DevNames {
    private val PATTERNS = listOf(
        Regex("^id_[a-z0-9_]+(#.*)?$"),
        Regex("^TCA\\w+$"),
        Regex("^[A-Za-z0-9_]+_exposure$"),
    )

    fun matches(name: String?): Boolean {
        val n = name?.trim().orEmpty()
        return n.isNotEmpty() && ' ' !in n && PATTERNS.any { it.matches(n) }
    }

    /** 给模型看的名字:埋点名换成空。 */
    fun shown(name: String): String = if (matches(name)) "" else name

    /** 埋点名换成空后还有没有信息量;没有就不进元素列表。 */
    fun keep(e: UiElement): Boolean = !matches(e.name) || e.clickable || e.editable || e.scrollable
}
