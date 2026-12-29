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
 * 普通的点击、进下一页、返回不算;登录页同意协议的勾选框归登录先问,不算;叠在图表一类内容上的切换按钮(「放大」)不算([overlay]),
 * 排序、筛选的页签不算([filterTab])。
 * 纯判定,单测见 ReadOnlyToggleTest。
 */
object ReadOnlyToggle {
    /**
     * 只认开关、复选框:底栏、分段选项卡(RadioButton、可选中的 Tab)也是 checkable,点它们只是换页,不拦。
     * 按类名认,ViewSwitcher / TextSwitcher / ImageSwitcher 是轮换显示内容的容器,不是开关(0.7.3.7 G3,R4-11 d:
     * 百度地图首页搜索框「地点搜索」外面是 ViewSwitcher,只读题里点搜索框被当成拨开关拦了,32 次运行各 1 次)。
     */
    private val TOGGLE_ROLES = Regex("switch(?!er)|checkbox|toggle", RegexOption.IGNORE_CASE)
    private val SETTINGS_ROLES = Regex("switch(?!er)|checkbox|toggle|radio", RegexOption.IGNORE_CASE)
    private const val MAX_LABEL = 30
    /** 整行比开关高出这么多倍以上就不算点那一行(落在大容器、整页 WebView 上的点击不拦)。 */
    private const val ROW_FACTOR = 4

    /** [target] 落在 [screen] 上的一个开关时返回它的名字(没有名字为「开关」);不是为 null。 */
    fun hit(screen: ScreenSnapshot?, target: UiElement?): String? {
        val s = screen ?: return null
        val t = target ?: return null
        val settings = SettingToggle.isSettings(s.packageName)
        val roles = if (settings) SETTINGS_ROLES else TOGGLE_ROLES
        modeSwitch(t.name)?.let { return it }
        // GD-3:「已收藏」开关、「取消收藏」「取消关注」归为改数据，只读任务直接拒绝
        if (UserAsked.kindOf(t.name) == UserAsked.Kind.unfavorite || UserAsked.isCheckedFavoriteToggle(t, s)) {
            return t.name.trim().ifEmpty { "取消收藏" }.take(MAX_LABEL)
        }
        val own = roles.containsMatchIn(t.role)
        val inTree = t.bounds.size == 4 && s.windows.flatMap { w -> w.nodes.flatMap { checkablesUnder(it, t.bounds) } }.let { under ->
            under.size == 1 && (t.bounds[3] - t.bounds[1]) <= ROW_FACTOR * maxOf(1, under[0].bounds[3] - under[0].bounds[1])
        }
        if (!own && !inTree) return null
        if (own && overlay(t, s)) return null
        if (own && !settings && filterTab(t, s)) return null
        val label = t.name.trim()
        // 登录页「我已阅读并同意《协议》」的勾选框归登录先问(LoginAsk),这里不拦
        if (AGREEMENT.containsMatchIn(label) || s.elements.any { e -> AGREEMENT.containsMatchIn(e.name) && sameRow(e.bounds, t.bounds) }) return null
        return label.ifEmpty { "开关" }.take(MAX_LABEL)
    }

    private val SWITCH_OR_CHECK = Regex("switch(?!er)|checkbox", RegexOption.IGNORE_CASE)

    /**
     * 叠在一块内容上的切换按钮(ToggleButton 一类,开关、复选框不算):换个看法,不改数据(0.7.3.7 J §6-5:三星健康步数图表右下角的「放大」
     * 被当成开关拦下)。认法:落点在一块不可点、不可滚、有内容的块里,块比它高出 [ROW_FACTOR] 倍以上(不是设置里的一行),
     * 块里除了它没有别的可点控件(不是整页)。
     */
    private fun overlay(t: UiElement, s: ScreenSnapshot): Boolean {
        if (SWITCH_OR_CHECK.containsMatchIn(t.role) || t.bounds.size != 4) return false
        val h = maxOf(1, t.bounds[3] - t.bounds[1])
        return s.elements.any { c ->
            c !== t && !c.clickable && !c.scrollable && c.name.isNotBlank() && c.bounds.size == 4 && within(t.bounds, c.bounds) &&
                c.bounds[3] - c.bounds[1] > ROW_FACTOR * h &&
                s.elements.none { o -> o !== t && o !== c && o.clickable && o.bounds.size == 4 && within(o.bounds, c.bounds) }
        }
    }

    /**
     * 排序、筛选的页签(0.7.3.20:美团红包页「神券 / 最近获得 / 即将过期 / 折扣最大 / 面额最大」、飞猪「智能排序」都是网页里的 ToggleButton,
     * 点了只换列表的排法):名字里写着排序或筛选,或者在一条横着滚的矮条里、同一行还有两个以上同样的按钮。
     * 设置里的开关不会排在横着滚的条里;开关、复选框、系统设置不走这里,单独一个的「收藏」「开关」照拦。
     */
    private fun filterTab(t: UiElement, s: ScreenSnapshot): Boolean {
        if (SWITCH_OR_CHECK.containsMatchIn(t.role) || t.bounds.size != 4 || t.name.isBlank()) return false
        if (FILTER_NAME.containsMatchIn(t.name)) return true
        return s.elements.any { strip ->
            strip.scrollable && strip.bounds.size == 4 && strip.bounds[3] - strip.bounds[1] <= STRIP_MAX_HEIGHT && inStrip(t.bounds, strip.bounds) &&
                s.elements.count { it !== t && it.role == t.role && it.name.isNotBlank() && inStrip(it.bounds, strip.bounds) && sameRow(it.bounds, t.bounds) } >= 2
        }
    }

    private val FILTER_NAME = Regex("排序|筛选|篩選")
    /** 页签条最高多少(0–999)。 */
    private const val STRIP_MAX_HEIGHT = 80

    /** 上下落在条里、左右有一部分露在条里(横着滚的条两头的按钮常常只露半个)。 */
    private fun inStrip(b: List<Int>, strip: List<Int>) = b.size == 4 && b[1] >= strip[1] && b[3] <= strip[3] && b[2] > strip[0] && b[0] < strip[2]

    private fun within(a: List<Int>, b: List<Int>) = a[0] >= b[0] && a[1] >= b[1] && a[2] <= b[2] && a[3] <= b[3]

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
        val own = if (n.checkable && n.enabled && n.bounds.size == 4 && TOGGLE_ROLES.containsMatchIn(n.role)) {
            val cx = (n.bounds[0] + n.bounds[2]) / 2; val cy = (n.bounds[1] + n.bounds[3]) / 2
            if (cx in b[0]..b[2] && cy in b[1]..b[3]) listOf(n) else emptyList()
        } else emptyList()
        return own + n.children.flatMap { checkablesUnder(it, b) }
    }
}
