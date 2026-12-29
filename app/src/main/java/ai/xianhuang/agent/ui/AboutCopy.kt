package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.about.CheckStatus
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.about.UpdateState

/** 关于页的文字,以及「检查更新」一行、设置首页「关于 Huanger」一行、侧栏入口上的提示怎么显示。 */
object AboutCopy {
    val TITLE: String get() = tr(R.string.settings_about)
    /** 应用商店精简包只聊天:说是聊天伙伴,数据说明不提屏幕内容和截图。 */
    val TAGLINE: String get() = tr(if (ai.xianhuang.agent.BuildConfig.STORE) R.string.about_store_tagline else R.string.about_tagline)
    const val BETA = "Beta"

    val CHECK: String get() = tr(R.string.about_check)
    val CHECK_SUB: String get() = tr(R.string.about_check_sub)
    val CHECK_SUB_NEW: String get() = tr(R.string.about_check_sub_new)
    val UP_TO_DATE: String get() = tr(R.string.about_up_to_date)
    val UP_TO_DATE_TOAST: String get() = tr(R.string.about_up_to_date_toast)
    val OFFLINE: String get() = tr(R.string.about_offline)
    val OFFLINE_TOAST: String get() = tr(R.string.about_offline_toast)

    val FEEDBACK: String get() = tr(R.string.about_feedback)
    val FEEDBACK_SUB: String get() = tr(R.string.about_feedback_sub)
    val FEEDBACK_SHEET_SUB: String get() = tr(R.string.about_feedback_sheet_sub)
    val FEEDBACK_GITHUB: String get() = tr(R.string.about_feedback_github)
    val FEEDBACK_GITHUB_SUB: String get() = tr(R.string.about_feedback_github_sub)

    val DIAGNOSTICS: String get() = tr(R.string.diagnostics_copy)
    val DIAGNOSTICS_SUB: String get() = tr(R.string.diagnostics_copy_sub)
    val DIAGNOSTICS_TITLE: String get() = tr(R.string.diagnostics_title)
    val DIAGNOSTICS_NOTE: String get() = tr(R.string.diagnostics_note)
    val DIAGNOSTICS_COPY: String get() = tr(R.string.diagnostics_copy_button)
    val DIAGNOSTICS_SHARE: String get() = tr(R.string.diagnostics_share)
    val DIAGNOSTICS_COPIED: String get() = tr(R.string.diagnostics_copied)
    val DIAGNOSTICS_LOADING: String get() = tr(R.string.diagnostics_loading)

    val REPO: String get() = tr(R.string.about_repo)
    val REPO_SUB: String get() = tr(R.string.about_repo_sub, HuangerLinks.WEBSITE_LABEL)
    val GUIDE: String get() = tr(R.string.about_guide)
    val GUIDE_SUB: String get() = tr(R.string.about_guide_sub)
    /** 《隐私政策》《用户协议》两行:完整包、应用商店精简包的关于页都有(地址见 [HuangerLinks.APP_PRIVACY]、[HuangerLinks.APP_TERMS])。 */
    val PRIVACY: String get() = tr(R.string.about_privacy)
    val TERMS: String get() = tr(R.string.about_terms)

    val DATA_NOTE: String get() = tr(if (ai.xianhuang.agent.BuildConfig.STORE) R.string.about_store_data_note else R.string.about_data_note)
    val LICENSE_LINK: String get() = tr(R.string.about_license_link)
    val AUTHOR: String get() = tr(R.string.about_author)
    val LICENSE_TITLE: String get() = tr(R.string.about_license_title)
    val LICENSES: String get() = tr(R.string.about_licenses)
    val LICENSES_SUB: String get() = tr(R.string.about_licenses_sub)

    val UPDATE_DOWNLOAD: String get() = tr(R.string.about_update_download)
    val UPDATE_LATER: String get() = tr(R.string.about_update_later)
    val NO_BROWSER: String get() = tr(R.string.about_no_browser)

    fun version(versionName: String): String = tr(R.string.about_version, versionName)

    fun buildLabel(build: String): String = tr(R.string.about_build, build)

    fun available(version: String): String = tr(R.string.about_available, version)
    /** 过渡版里新包名的闲晃(版本号和自己一样):「新版闲晃待安装」。 */
    val MIGRATE_AVAILABLE: String get() = tr(R.string.about_migrate_available)
    fun availableFor(s: UpdateState): String = if (s.migrate) MIGRATE_AVAILABLE else available(s.update!!.version)
    fun updateTitle(version: String): String = tr(R.string.about_update_title, version)

    /** 「当前 0.1.0 Beta · 2026-11-05 发布」;不知道发布日期时只写当前版本。 */
    fun updateSub(current: String, beta: Boolean, date: String?): String =
        tr(R.string.about_current, current + if (beta) " $BETA" else "") + (date?.let { tr(R.string.about_released_on, it) } ?: "")

    /** 「检查更新」一行右边:正在查转圈,有新版写版本号带红点,查过一次写结果;从没查过什么都不写。 */
    data class CheckValue(val text: String?, val dot: Boolean = false, val spinner: Boolean = false, val highlight: Boolean = false)

    fun checkValue(s: UpdateState): CheckValue = when {
        s.status == CheckStatus.Checking -> CheckValue(null, spinner = true)
        s.update != null -> CheckValue(availableFor(s), dot = true, highlight = true)
        s.status == CheckStatus.Failed -> CheckValue(OFFLINE)
        s.latest != null -> CheckValue(UP_TO_DATE)
        // 查过、服务端说没有新版(304 或商店清单回 `{}`):照样写已是最新
        s.status == CheckStatus.Done -> CheckValue(UP_TO_DATE)
        else -> CheckValue(null)
    }

    /** 设置首页「关于 Huanger」一行右边:有新版写「x 可更新」带红点(过渡版写「新版闲晃待安装」),不然写当前版本号。 */
    fun settingsValue(updateVersion: String?, versionName: String, migrate: Boolean = false): CheckValue =
        if (updateVersion != null) CheckValue(if (migrate) MIGRATE_AVAILABLE else available(updateVersion), dot = true, highlight = true)
        else CheckValue(versionName.takeIf { it.isNotEmpty() })

    /** 侧栏「关于 Huanger」上的红点。 */
    fun drawerDot(s: UpdateState): Boolean = s.hasUpdate
}
