package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.replay.RouteStep

/**
 * 路线为什么不能分享(分类)。[code] 和后端 lushu-rules 的拒收原因对得上的那几类同名(如 `blind_taps`);
 * [sentence] 是这一类给用户看的一句大白话,[app] 是 App 的显示名(没有时写「这个 App」)。
 * 具体原因(哪一步、哪种个人信息)仍用各处已有的拒绝原因,这里只负责分类和兜底的那句话。
 */
enum class ShareBlock(val code: String) {
    /**
     * 大部分步骤只能按画面位置点(游戏、Unity、画布类 App 读不到按钮)。0.6.9 时这类路线不分享;0.7.0 起照常分享
     * (提炼不出视觉路书时只带坐标,预览里提示别人可能点不准),本机不再判出这一类。保留它只为认老记录
     * (`Turn.shareBlock`)和还没升级的服务端回的 `blind_taps`。见 [BlindSteps]。
     */
    BlindTaps("blind_taps"),
    /** 带着个人信息(号码、证件、原话里的人名、这次的参数),去不干净。 */
    Personal("sensitive"),
    /**
     * 界面上一步实际操作都没有,不是路书。码沿用 `too_short`(老记录里存的就是它)。0.7.2.7–0.7.3.8 时它表示「步骤太少,
     * 暂不能发布成路书」;0.7.3.9 起不设步数门槛,结果卡片不再显示老记录里的这句(见 LushuShareUi 的 ShareRowView)。
     */
    NoUiStep("too_short"),
    /** 步骤、参数或用到的 App 太多,路线太大。 */
    TooLarge("too_large"),
    /** 这次说的话、参数和记下的路线对不上。 */
    Mismatch("mismatch"),
    /** 有认不出来的步骤、参数、链接或包名。 */
    Unreadable("format"),
    /** 拨的系统开关最后和目标相反。 */
    SettingWrong("setting_wrong"),
    /** 改的不是点名的那一项,或者调过了头。 */
    WrongTarget("wrong_target"),
    /** 这条路线最近对不上,已停用。 */
    Disabled("disabled"),
    /** 任务名里的 App 和实际用的对不上。 */
    WrongApp("wrong_app");

    fun sentence(app: String?): String {
        val a = app?.trim()?.takeIf { it.isNotEmpty() } ?: "这个 App"
        return when (this) {
            BlindTaps -> "${app?.trim()?.takeIf { it.isNotEmpty() }.orEmpty()}这类游戏画面里的按钮,晃儿还没能记清楚,这次的路线先不分享。"
            Personal -> "这条路线里带着个人信息,没法完全去掉,所以不分享。"
            NoUiStep -> "这次没在 App 里点击或输入,没有能分享的路线。"
            TooLarge -> "这条路线太长了(步骤或用到的 App 太多),所以不分享。"
            Mismatch -> "这次说的话和记下的路线对不上,所以不分享。"
            Unreadable -> "这条路线里有晃儿认不出的步骤,别人照着走不了,所以不分享。"
            SettingWrong -> "这次拨的系统开关最后和你要的相反,照着走会把别人的开关也拨反,所以不分享。"
            WrongTarget -> "这次改的不是你点名的那一项,或者调过了头,照着走会把别人带偏,所以不分享。"
            Disabled -> "这条路线最近对不上,已经停用,所以不分享。"
            WrongApp -> "任务名里的 App 和这次实际用的${a}对不上,所以不分享。"
        }
    }

    companion object {
        fun ofCode(code: String?): ShareBlock? = entries.firstOrNull { it.code == code }
    }
}

/**
 * 只能按画面位置点的步骤(「盲点」):游戏用 Unity / 自绘画面,无障碍树里只有一个整屏的 SurfaceView(名字多是「Game view」),
 * 读不到按钮;晃儿只能看截图按坐标点。这样的路线换一台手机(分辨率、布局、版本不同)就可能点不准。
 *
 * 一步算盲点:是点击(工具名以 `_tap` 结尾),而且
 * - 点的控件是画面类 View([CANVAS_ROLES]),或覆盖了几乎整屏([FULL_SCREEN_AREA]),或认不出(没有 target;
 *   或 bounds 不是 4 个数、控件也没有名字);
 * - 前后两屏都没有可读的文字(锚点 texts 都空)。有文字的页面(普通 App 的整屏容器)不算,换手机还能认出在哪儿。
 *
 * 整条路线里盲点**超过全部步骤的三分之二**([mostlyBlind])算「盲点为主」。分母是全部步骤(含打开 App、滑动、输入),
 * 与后端 lushu-rules 的 `mostlyBlind` 同一口径(逐条对照这里写)。盲点为主不拦分享,只决定:
 * 分享时预览里提示别人参考时可能点不准([ShareDraft.blindOnly]),
 * 以及签名里给没被视觉说明覆盖的盲点步加九宫格([LushuRules.signature])。
 *
 * 为什么不是「过半」:线上正常的路线里也有少量盲点(小米天气 5 次点击里 3 次、联想浏览器 8 次里 3 次:点地图、网页画布),
 * 只按点击算过半会把小米天气误拦;游戏是几乎全部(金铲铲之战 25/25)。三分之二在两者之间留足余量。
 */
object BlindSteps {
    /** 画面类 View 的角色(无障碍里的类名或其末段)。 */
    val CANVAS_ROLES = setOf("surfaceview", "textureview", "glsurfaceview")
    /** 控件面积占整屏(0–999 归一化)至少这么多算「整屏」。 */
    const val FULL_SCREEN_AREA = 0.9

    fun isTap(tool: String): Boolean = tool.endsWith("_tap") || tool == "tap"

    fun blind(tool: String, role: String?, name: String?, bounds: List<Int>?, before: List<String>, after: List<String>, hasTarget: Boolean): Boolean {
        if (!isTap(tool)) return false
        if (before.any { it.isNotBlank() } || after.any { it.isNotBlank() }) return false
        return blindTarget(role, name, bounds, hasTarget)
    }

    /** 点的控件认不出(不看前后屏文字):没有 target、画面类 View、几乎整屏,或 bounds 不是 4 个数且没有名字。 */
    fun blindTarget(role: String?, name: String?, bounds: List<Int>?, hasTarget: Boolean): Boolean {
        if (!hasTarget) return true
        val r = role?.trim()?.substringAfterLast('.')?.lowercase()
        if (r != null && r in CANVAS_ROLES) return true
        if (bounds == null || bounds.size != 4) return name.isNullOrBlank()
        val w = (bounds[2] - bounds[0]).coerceAtLeast(0).toDouble()
        val h = (bounds[3] - bounds[1]).coerceAtLeast(0).toDouble()
        return w * h >= FULL_SCREEN_AREA * SCREEN * SCREEN
    }

    fun blind(s: RouteStep): Boolean = blind(s.tool, s.target?.role, s.target?.name, s.target?.bounds, s.before.texts, s.after.texts, s.target != null)

    /** 盲点超过全部步骤的三分之二(只用于本机提示;上传后由服务器重新判断)。 */
    fun mostlyBlind(steps: List<RouteStep>): Boolean = over(steps.count(::blind), steps.size)

    /** [blind] 个盲点、共 [total] 步:超过三分之二。 */
    fun over(blind: Int, total: Int): Boolean = total > 0 && blind * 3 > total * 2

    private const val SCREEN = 999.0
}
