package ai.xianhuang.agent.about

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 应用商店精简包的「更新」:用 ACTION_VIEW 打开清单给的 [ReleaseInfo.openUrl](商店是 `market://details?id=…`,
 * 官网是下载页),打不开(没有应用商店接 market://)再打开 [ReleaseInfo.fallbackUrl]。
 * 只交给应用商店或浏览器,App 自己不下载、不安装(商店包没有安装权限和安装组件)。
 */
object StoreUpdate {
    /** 依次要打开的链接:open_url、fallback_url,最后官网;去重、去空。 */
    fun targets(r: ReleaseInfo): List<String> =
        listOfNotNull(r.openUrl, r.fallbackUrl, HuangerLinks.WEBSITE).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** 打开成功返回 true。 */
    fun open(context: Context, r: ReleaseInfo): Boolean = targets(r).any { url ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }
}
