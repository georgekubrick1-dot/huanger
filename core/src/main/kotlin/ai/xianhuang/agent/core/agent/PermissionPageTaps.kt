package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.uistate.PermissionDialogs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 系统权限控制器的页面(「查看所有权限」ManagePermissionsActivity、副屏上的定位授权框)上,副屏注入的点按在一些机型上
 * 没有效果:系统把它当成点在焦点窗口外(handleTapOutsideFocusInsideSelf → setFocusedTask),页面不动
 * (0.6.14 荣耀 X60 GT RC2-4 / S7,run 20261113-055203-legb9p)。再点只会一路试到 no_progress 被守卫叫停。
 *
 * 换成 `input -d <display> tap` 兜底要走 shell 注入、同样经过这条判定,真机上没验证过,不可靠;
 * 所以改为:在权限控制器的页面上连着 [LIMIT] 次点了没效果,提醒一次模型交给用户亲手点,说清楚要点哪里、为什么。
 * 只数动作结果里明说 no_effect 的;中间有一次有效果、或换到别的 App 就重新数。
 */
internal class PermissionPageTaps {
    private var streak = 0
    private var nudged = false

    /** 记下一次动作的结果;该提醒(本任务只一次)时返回 true。[pkg] 是动作所在的 App。 */
    fun after(pkg: String?, content: JsonObject): Boolean {
        if (!PermissionDialogs.isDialogPackage(pkg) || effectKind(content) == null) { streak = 0; return false }
        streak = if (effectKind(content) == NO_EFFECT) streak + 1 else 0
        if (streak >= LIMIT && !nudged) { nudged = true; return true }
        return false
    }

    private fun effectKind(c: JsonObject): String? = ((c["effect"] as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull

    companion object {
        const val LIMIT = 2
        private const val NO_EFFECT = "no_effect"
    }
}
