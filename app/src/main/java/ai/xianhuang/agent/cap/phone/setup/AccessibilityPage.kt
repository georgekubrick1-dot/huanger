package ai.xianhuang.agent.cap.phone.setup

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings

/**
 * 引导页「去打开无障碍」跳到哪一页。由 MainActivity.openFirst 逐个试,第一个真正打开的就用:
 * 1. 安卓 11 起先试本服务的无障碍详情页(带 [Intent.EXTRA_COMPONENT_NAME]),打开就直接是闲晃的开关;
 *    这页在原版设置里要 OPEN_ACCESSIBILITY_DETAILS_SETTINGS 权限,不少机型对普通 App 抛 SecurityException,那就换下一个。
 * 2. 无障碍设置,带原版高亮参数指向「已下载的应用」一组(HyperOS 上只在那一行闪一下细线,不认的手机停在页顶)。
 * 3. 无障碍设置本身。
 */
object AccessibilityPage {
    /** 一个候选页:[component] 是要直达的服务,[highlight] 是原版设置里要高亮的那一行的 key。 */
    data class Target(val action: String, val component: String? = null, val highlight: String? = null)

    /** 原版无障碍设置里「已下载的应用」一组的 key(HyperOS 沿用)。 */
    const val DOWNLOADED_CATEGORY_KEY = "user_installed_services_category"
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"
    private const val SDK_R = 30
    /** 原版是 @SystemApi,SDK 里看不到常量,按字符串写。 */
    const val ACTION_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

    /** [service] 是本服务 ComponentName.flattenToString()。 */
    fun targets(sdk: Int, service: String): List<Target> = buildList {
        if (sdk >= SDK_R) add(Target(ACTION_DETAILS, component = service))
        add(Target(Settings.ACTION_ACCESSIBILITY_SETTINGS, highlight = DOWNLOADED_CATEGORY_KEY))
        add(Target(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun intents(sdk: Int, service: ComponentName): List<Intent> = targets(sdk, service.flattenToString()).map { t ->
        Intent(t.action).apply {
            t.component?.let { putExtra(Intent.EXTRA_COMPONENT_NAME, it) }
            t.highlight?.let { key ->
                putExtra(EXTRA_FRAGMENT_ARG_KEY, key)
                putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, key) })
            }
        }
    }
}

/**
 * 被「受限制的设置」拦住时去哪儿放开。小米 HyperOS:无障碍里闲晃是灰的(「由受限设置控制」),
 * 要在本 App 的「权限管理」页点右上角 ⋮ →「允许应用获取权限」。先直达这一页(安全中心导出的 APP_PERM_EDITOR),
 * 打不开再退回系统「应用信息」页。别的手机只开应用信息页(原版在那一页右上角菜单里允许受限制的设置)。
 */
object AppPermissionPage {
    data class Target(val action: String, val pkg: String? = null, val data: String? = null, val extraPackage: String? = null)

    const val MIUI_PERM_EDITOR = "miui.intent.action.APP_PERM_EDITOR"
    const val MIUI_SECURITY_CENTER = "com.miui.securitycenter"
    const val EXTRA_PKGNAME = "extra_pkgname"

    fun targets(xiaomi: Boolean, ourPackage: String): List<Target> = buildList {
        if (xiaomi) add(Target(MIUI_PERM_EDITOR, pkg = MIUI_SECURITY_CENTER, extraPackage = ourPackage))
        add(Target(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, data = "package:$ourPackage"))
    }

    fun intents(xiaomi: Boolean, ourPackage: String): List<Intent> = targets(xiaomi, ourPackage).map { t ->
        Intent(t.action).apply {
            t.pkg?.let { setPackage(it) }
            t.data?.let { data = android.net.Uri.parse(it) }
            t.extraPackage?.let { putExtra(EXTRA_PKGNAME, it) }
        }
    }
}
