package ai.xianhuang.agent.about

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import java.net.URLEncoder

/** 闲晃对外的地址都在这里:官网、使用帮助、检查更新、反馈。换地址只改这一处。 */
object HuangerLinks {
    const val REPO = "https://xianhuang.ai"
    const val REPO_LABEL = "xianhuang.ai"
    /** 官网(关于页常驻一行;商店包更新的备用落点)。 */
    const val WEBSITE = "https://xianhuang.fun"
    const val WEBSITE_LABEL = "xianhuang.fun"
    const val README = "https://xianhuang.fun/support.html"
    const val RELEASES = "https://xianhuang.fun/huanger"
    const val NEW_ISSUE = "https://xianhuang.fun/support.html"
    /** 《闲晃 App 隐私政策》《闲晃 App 用户协议》(登录页与本机号码一键登录页)。
     *  应用商店精简包用自己的一套(只写商店包真有的功能、权限和组件)。 */
    val APP_PRIVACY: String = if (ai.xianhuang.agent.BuildConfig.STORE) "https://xianhuang.fun/app-privacy-store.html" else "https://xianhuang.fun/app-privacy.html"
    val APP_TERMS: String = if (ai.xianhuang.agent.BuildConfig.STORE) "https://xianhuang.fun/app-terms-store.html" else "https://xianhuang.fun/app-terms.html"
    /** App 的 ICP 备案号(服务备案号,应用商店要求 App 内展示),来自 app/build.gradle.kts 的 APP_ICP;关于页底部显示,空串不显示。 */
    val APP_ICP: String get() = ai.xianhuang.agent.BuildConfig.APP_ICP
    /** 旧的《路书分享授权说明》,0.7.1.2 起是跳转页(老版本 App 还会打开它);新代码用 [LUSHU_RULES]。 */
    const val LUSHU_CONSENT = "https://xianhuang.fun/lushu-consent.html"
    /**
     * 隐私政策第六部分「路书」:路书重新同意弹窗、开启自动发布确认框、设置页路书说明末尾的「了解更多」都开这里
     * (0.7.3.9 起短路线不再单独成节,不再开第(十一)节)。官网版、全功能商店版各开各的政策页(跟着 [APP_PRIVACY])。
     */
    val LUSHU_RULES: String = "$APP_PRIVACY#_28"
    /** 旧入口(`xianhuang.fun/huanger/v1`)版本清单给的安装包地址前缀;新入口给 `根地址/v1/huanger/download/`。 */
    const val LEGACY_DOWNLOAD = "https://xianhuang.fun/huanger/download/"
    /** 检查更新问晃儿网关的版本清单(格式同 GitHub Releases 的 latest)。 */
    val LATEST_RELEASE_API: String get() = ai.xianhuang.agent.account.HuangerAccount.base() + "/app/latest"
    /** 应用商店精简包的版本清单:多给 update_target / open_url / fallback_url,没有新版时回 `{}`。 */
    val STORE_LATEST_API: String get() = "$LATEST_RELEASE_API?channel=store"

    /** 反馈时预先填进问题模板的设备与版本信息。 */
    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val versionName: String,
        val build: String,
    )

    /** 预先填好的问题正文:机型、安卓版本、Huanger 版本三行,下面留空几段给用户写。 */
    fun issueBody(d: Device): String {
        val model = if (d.model.startsWith(d.manufacturer, ignoreCase = true)) d.model else "${d.manufacturer} ${d.model}"
        return buildString {
            append(tr(R.string.issue_body, model.trim(), d.androidRelease, d.sdk, d.versionName, d.build))
        }
    }

    /** 新建问题的地址,标题留空、正文预先填好;参数按 URL 编码(空格写成 %20)。 */
    fun issueUrl(d: Device): String = "$NEW_ISSUE?title=&body=${encode(issueBody(d))}"

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
