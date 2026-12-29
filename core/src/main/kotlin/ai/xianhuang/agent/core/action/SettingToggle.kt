package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import ai.xianhuang.agent.core.uistate.UiTreeNode
import kotlinx.serialization.Serializable

/**
 * 系统设置里的开关:点下去会真实改变设备状态(定位、蓝牙、广告追踪、权限……),不像普通 App 里的点击只是在界面间走。
 *
 * 只认两样同时成立的:前台是系统设置一类的包([SETTINGS_PACKAGES],或包名以 `.settings` 结尾),
 * 且这一下落在一个能勾选的控件上(开关、复选框;点开关本身,或点它所在的那一行)。普通 App 里的点击、
 * 设置里点进下一页、点返回都不算。
 *
 * 用在两处:照别人分享的路书做时,拨开关之前先问用户(见 [ActionExecutor]);记路线时记下开关前后的状态
 * ([ai.xianhuang.agent.core.record.RunEvent.ActionTarget.setting]),分享前给达成判定核对开关最后是不是用户要的那样。
 */
object SettingToggle {
    /** 系统设置一类的包:原生设置、谷歌服务里的广告/定位设置、各家手机管家里的权限开关。 */
    val SETTINGS_PACKAGES = setOf(
        "com.android.settings", "com.google.android.gms", "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.miui.securitycenter", "com.coloros.safecenter", "com.oplus.safecenter", "com.huawei.systemmanager", "com.hihonor.systemmanager",
        "com.vivo.permissionmanager", "com.iqoo.secure", "com.samsung.android.lool", "com.zui.safecenter", "com.lenovo.safecenter",
    )

    /** 能勾选的控件类名里常见的字样(无障碍读不到窗口树时按元素表认)。 */
    private val TOGGLE_ROLES = listOf("switch", "checkbox", "toggle", "compoundbutton", "checkedtextview")
    /** 开关自己的名字常常只是状态,不当设置的名字。 */
    private val STATE_WORDS = Regex("^(开|关|开启|关闭|已开启|已关闭|打开|on|off)$", RegexOption.IGNORE_CASE)
    private const val MAX_LABEL = 40

    /**
     * 一次运行里每个设置开关最后的样子(按 [ai.xianhuang.agent.core.record.RunEvent.ActionTarget.setting] 记下的先后,同一个开关取最后一次):
     * 名字 → 一开始的状态、最后的状态(动作后读不出为 null)。
     */
    fun finalStates(changes: List<SettingChange>): List<SettingChange> =
        changes.groupBy { it.packageName to it.label }.values.map { list -> list.first().copy(after = list.last().after) }

    /** 是不是系统设置一类的包。 */
    fun isSettings(packageName: String?): Boolean =
        packageName != null && (packageName in SETTINGS_PACKAGES || packageName.endsWith(".settings"))

    /** 一处开关:设置的名字([label],那一行的文字)、此刻勾没勾上;读不出为 null。 */
    @Serializable
    data class Hit(val label: String, val checked: Boolean, val packageName: String) {
        /** 拨一下之后应该是的样子。 */
        val turnsOn: Boolean get() = !checked
    }

    /**
     * [target] 落在 [screen] 上的一个开关时返回它(拨之前的状态);不是设置类的包、落点不在开关上、认不出时为 null。
     */
    fun find(screen: ScreenSnapshot?, target: UiElement?): Hit? {
        val s = screen ?: return null
        if (!isSettings(s.packageName)) return null
        val t = target ?: return null
        if (t.bounds.size != 4) return null
        val toggle = toggles(s).firstOrNull { (b, _) -> overlaps(t.bounds, b) } ?: return null
        val label = label(s, t, toggle.first) ?: return null
        return Hit(label, toggle.second, s.packageName!!)
    }

    /** 同一屏(或动作后的一屏)上名为 [label] 的那一行开关此刻勾没勾上;找不到为 null。 */
    fun stateOf(screen: ScreenSnapshot?, label: String): Boolean? {
        val s = screen ?: return null
        val row = s.elements.firstOrNull { it.name.trim().take(MAX_LABEL) == label && it.bounds.size == 4 } ?: return null
        return toggles(s).firstOrNull { (b, _) -> sameRow(row.bounds, b) }?.second
    }

    /** 这一屏上能勾选的控件:位置和勾没勾上。窗口树里有就用树(最准),没有按元素表的角色认。 */
    private fun toggles(s: ScreenSnapshot): List<Pair<List<Int>, Boolean>> {
        val fromTree = s.windows.flatMap { w -> w.nodes.flatMap(::checkables) }
        if (fromTree.isNotEmpty()) return fromTree
        return s.elements.filter { e -> e.bounds.size == 4 && TOGGLE_ROLES.any { it in e.role.lowercase() } }
            .map { it.bounds to (UiStates.CHECKED in it.states) }
    }

    private fun checkables(n: UiTreeNode): List<Pair<List<Int>, Boolean>> {
        val own = if (n.checkable && n.bounds.size == 4 && n.enabled) listOf(n.bounds to n.checked) else emptyList()
        return own + n.children.flatMap(::checkables)
    }

    /**
     * 设置的名字:点的元素自己的名字(不是「开 / 关」这种状态字);没有就取和开关同一行、开关左边最近的一段文字。
     */
    private fun label(s: ScreenSnapshot, target: UiElement, toggle: List<Int>): String? {
        target.name.trim().takeIf { it.isNotEmpty() && !STATE_WORDS.matches(it) }?.let { return it.take(MAX_LABEL) }
        return rowLabel(s, toggle)
    }

    private fun rowLabel(s: ScreenSnapshot, toggle: List<Int>): String? {
        return s.elements.asSequence()
            .filter { e -> e.bounds.size == 4 && e.name.isNotBlank() && !STATE_WORDS.matches(e.name.trim()) && sameRow(e.bounds, toggle) && e.bounds[0] < toggle[0] }
            .maxByOrNull { it.bounds[0] }?.name?.trim()?.take(MAX_LABEL)
    }

    private fun overlaps(a: List<Int>, b: List<Int>): Boolean {
        if (b.size != 4) return false
        fun cx(r: List<Int>) = (r[0] + r[2]) / 2
        fun cy(r: List<Int>) = (r[1] + r[3]) / 2
        // 点开关本身(开关在点的元素里),或点那一行(点的元素中心落在开关那一行里、开关就在这一行)
        val inside = cx(b) in a[0]..a[2] && cy(b) in a[1]..a[3]
        val onIt = cx(a) in b[0]..b[2] && cy(a) in b[1]..b[3]
        return inside || onIt
    }

    private fun sameRow(a: List<Int>, b: List<Int>): Boolean {
        if (a.size != 4 || b.size != 4) return false
        val ca = (a[1] + a[3]) / 2; val cb = (b[1] + b[3]) / 2
        return ca in b[1]..b[3] || cb in a[1]..a[3]
    }
}

/**
 * 照别人分享的路书做时拨系统开关之前问用户一句(见 [ActionExecutor])。[active] 为 false 时不问(没用别人的路书、评测);
 * [ask] 问用户同不同意拨这一个开关,没人回答、问不到人为 null。
 */
interface SettingConfirm {
    fun active(): Boolean
    suspend fun ask(hit: SettingToggle.Hit): Boolean?
}

/**
 * 拨开关前那张卡片上的字(界面语言,由 App 给):问话([text])和两个按钮([yes] 同意拨、[no] 不拨)。
 */
interface SettingPrompt {
    fun text(hit: SettingToggle.Hit): String
    val yes: String
    val no: String
}

/**
 * 运行记录里一次拨开关:哪个包里的哪个设置([label]),拨之前勾没勾上([before]),动作之后读到的样子([after],读不出为 null)。
 * 只记设置的名字和开关状态,不记别的屏上内容。
 */
@Serializable
data class SettingChange(val label: String, val packageName: String, val before: Boolean, val after: Boolean? = null) {
    /** 给达成判定看的一行:「限制广告追踪: off -> on」;读不出写 unknown。 */
    fun line(): String = "「$label」: ${state(before)} -> ${after?.let(::state) ?: "unknown"}"

    private fun state(on: Boolean) = if (on) "on" else "off"
}
