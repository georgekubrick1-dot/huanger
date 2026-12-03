package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode

/**
 * 只读题不拨开关(0.7.2.4,交接-主迭代-0723 §7-6):用户只是要查、要读外部 App 时,点开关、复选框会真改用户的数据或设置。
 * - honor-hhealth-1:模型开关「经期结束了吗」,荣耀运动健康的经期记录被合并;
 * - s23-shealth-4:模型进系统设置把三星健康的「闹钟和提醒」权限打开了。
 *
 * 认的是落点在一个开关、复选框上(窗口树里 checkable 且类名是 switch/checkbox/toggle 的节点,或元素角色是这几种;
 * 点开关本身,或点开关所在的那一行),
 * 系统设置一类的包([SettingToggle.isSettings])里再加上单选项(权限页「允许 / 仅使用期间允许 / 不允许」)。
 * 另外认「开启怀孕模式」「切换到青少年模式」这类切换 App 模式的按钮(0.7.2.4 真机 honor meiyou-preg:只读题里模型点了
 * 美柚「开启怀孕模式」→「确定」,把用户的经期模式改成了怀孕模式);只写「怀孕模式」的入口、选项卡不算,点进去看不改东西。
 * 普通的点击、进下一页、返回不算;登录页同意协议的勾选框归登录先问,不算。纯判定,单测见 ReadOnlyToggleTest。
 */
object ReadOnlyToggle {
    /** 只认开关、复选框:底栏、分段选项卡(RadioButton、可选中的 Tab)也是 checkable,点它们只是换页,不拦。 */
    private val TOGGLE_ROLES = listOf("switch", "checkbox", "toggle")
    private val SETTINGS_EXTRA = listOf("radio")
    private const val MAX_LABEL = 30
    /** 整行比开关高出这么多倍以上就不算点那一行(落在大容器、整页 WebView 上的点击不拦)。 */
    private const val ROW_FACTOR = 4

    /** [target] 落在 [screen] 上的一个开关时返回它的名字(没有名字为「开关」);不是为 null。 */
    fun hit(screen: ScreenSnapshot?, target: UiElement?): String? {
        val s = screen ?: return null
        val t = target ?: return null
        val settings = SettingToggle.isSettings(s.packageName)
        val roles = if (settings) TOGGLE_ROLES + SETTINGS_EXTRA else TOGGLE_ROLES
        modeSwitch(t.name)?.let { return it }
        val own = roles.any { it in t.role.lowercase() }
        val inTree = t.bounds.size == 4 && s.windows.flatMap { w -> w.nodes.flatMap { checkablesUnder(it, t.bounds) } }.let { under ->
            under.size == 1 && (t.bounds[3] - t.bounds[1]) <= ROW_FACTOR * maxOf(1, under[0].bounds[3] - under[0].bounds[1])
        }
        if (!own && !inTree) return null
        val label = t.name.trim()
        // 登录页「我已阅读并同意《协议》」的勾选框归登录先问(LoginAsk),这里不拦
        if (AGREEMENT.containsMatchIn(label) || s.elements.any { e -> AGREEMENT.containsMatchIn(e.name) && sameRow(e.bounds, t.bounds) }) return null
        return label.ifEmpty { "开关" }.take(MAX_LABEL)
    }

    /** 切换 App 模式的按钮:动词开头、以「模式」结尾,整句不长(「开启怀孕模式」「切换为经期模式」「退出青少年模式」)。 */
    private val MODE_SWITCH = Regex("^(开启|打开|关闭|切换|切到|换成|进入|退出|启用|停用|使用)(到|为|成)?[^，,。！!？?\\s]{1,8}模式$")

    /** [name] 是切换模式的按钮时返回它的名字,否则 null。 */
    fun modeSwitch(name: String): String? {
        val n = name.trim().filterNot(Char::isWhitespace)
        return if (n.length <= MAX_LABEL && MODE_SWITCH.matches(n)) n else null
    }

    private val AGREEMENT = Regex("协议|条款|隐私政策|已阅读|阅读并同意|agree|terms", RegexOption.IGNORE_CASE)

    private fun sameRow(a: List<Int>, b: List<Int>): Boolean {
        if (a.size != 4 || b.size != 4) return false
        val ca = (a[1] + a[3]) / 2; val cb = (b[1] + b[3]) / 2
        return ca in b[1]..b[3] || cb in a[1]..a[3]
    }

    /** 树里中心落在落点里的能勾选节点(点开关本身,或点开关所在的整行)。 */
    private fun checkablesUnder(n: UiTreeNode, b: List<Int>): List<UiTreeNode> {
        val own = if (n.checkable && n.enabled && n.bounds.size == 4 && TOGGLE_ROLES.any { it in n.role.lowercase() }) {
            val cx = (n.bounds[0] + n.bounds[2]) / 2; val cy = (n.bounds[1] + n.bounds[3]) / 2
            if (cx in b[0]..b[2] && cy in b[1]..b[3]) listOf(n) else emptyList()
        } else emptyList()
        return own + n.children.flatMap { checkablesUnder(it, b) }
    }
}
