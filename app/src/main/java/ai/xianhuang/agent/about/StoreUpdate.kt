package ai.xianhuang.agent.about

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 应用商店包的「更新」:用 ACTION_VIEW 打开清单给的 [ReleaseInfo.openUrl](商店是 `market://details?id=…`,
 * 官网是下载页),打不开(没有应用商店接 market://)再打开 [ReleaseInfo.fallbackUrl]。
 * 只交给应用商店或浏览器,App 自己不下载、不安装(商店包没有安装权限和安装组件)。
 *
 * 审核期(store 档,[UpdateTarget.Store])只去应用商店:落点只认 `market://` 和不是官网的 https 商店网页,
 * 官网(xianhuang.fun、xianhuang.ai 及其子域)和任何 `.apk` 一律不开,服务端给错了也不开;都打不开就停在这儿。
 * 应用内升级开关打开后(web 档,[UpdateTarget.Web])才按服务端给的去官网,最后退到官网首页。
 */
object StoreUpdate {
    /** 依次要打开的链接:open_url、fallback_url(web 档最后加官网);去重、去空,store 档只留 [storeOnly] 的。 */
    fun targets(r: ReleaseInfo): List<String> {
        val web = r.target == UpdateTarget.Web
        val urls = listOfNotNull(r.openUrl, r.fallbackUrl) + if (web) listOf(HuangerLinks.WEBSITE) else emptyList()
        val clean = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return if (web) clean else clean.filter(::storeOnly)
    }

    /** 官网的域名(由官网、项目主页的地址取):审核期不往这儿跳。 */
    private val OFFICIAL_HOSTS: List<String> by lazy {
        listOf(HuangerLinks.WEBSITE, HuangerLinks.REPO).mapNotNull { runCatching { java.net.URI(it).host?.lowercase() }.getOrNull() }
    }

    /** 审核期能打开的落点:`market://`,或不是官网、不是安装包的 https 网页(应用商店的详情页)。 */
    fun storeOnly(url: String): Boolean {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        if (".apk" in url.lowercase()) return false
        return when (uri.scheme?.lowercase()) {
            "market" -> true
            "https" -> uri.host?.lowercase()?.let { h -> OFFICIAL_HOSTS.none { h == it || h.endsWith(".$it") } } == true
            else -> false
        }
    }

    /**
     * 对话页顶部要不要用显眼的卡片(而不是一行字)提醒:应用内升级开关打开(web 档)、这个版本用户还没点过「稍后」时。
     * 审核期(store 档)照旧一行字,只跳应用商店。
     */
    fun prominent(r: ReleaseInfo, dismissedVersion: String?): Boolean =
        r.target == UpdateTarget.Web && dismissedVersion?.let { AppVersion.compare(it, r.version) == 0 } != true

    /** 打开成功返回 true。 */
    fun open(context: Context, r: ReleaseInfo): Boolean = targets(r).any { url ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }
}
