package ai.xianhuang.agent.settings

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.AskFirstPrompt
import ai.xianhuang.agent.i18n.tr

/**
 * 先问用户关卡(ADR 0030)那张决策卡上的字(界面语言):标题、说明(哪个 App、哪个权限或开关、要删哪几条)和三个选项
 * 「允许这一次」「以后都允许〈具体类别〉」(系统授权框上是「允许晃儿智能授权」,0.7.2.2)「不允许」。
 * 进入结算不再问(ADR 0039 取代 0032);旧版存下的「以后都直接进入付款页」记录仍在设置页列出、可撤销。[label] 把包名换成 App 名。
 * 应用访问里设成「单个任务询问」的 App(ADR 0063)是另一种问法:问「这个任务里可以在 XX 里操作吗」,只有 [appAgree]、[appDecline] 两项。
 */
class AskFirstCard(private val label: (String) -> String = { it }) : AskFirstPrompt {
    override fun title(hit: AskFirst.Hit): String = when (hit.kind) {
        AskFirst.Kind.Permission -> tr(R.string.askfirst_title_permission, appName(hit), subjectName(hit))
        AskFirst.Kind.Toggle -> tr(R.string.askfirst_title_toggle, hit.subject)
        AskFirst.Kind.DeleteReminder -> tr(R.string.askfirst_title_delete)
        AskFirst.Kind.Payment -> tr(R.string.askfirst_title_payment, appName(hit), hit.subject)
        AskFirst.Kind.SendCode -> tr(R.string.askfirst_title_send_code, appName(hit), hit.subject)
        AskFirst.Kind.AppStep -> tr(R.string.askfirst_title_app_step, appName(hit))
        AskFirst.Kind.Login -> tr(R.string.askfirst_title_login, appName(hit), hit.subject)
        AskFirst.Kind.DataGrant -> tr(R.string.askfirst_title_data_grant, appName(hit), hit.subject)
        AskFirst.Kind.Call -> tr(R.string.askfirst_title_call, appName(hit), hit.subject)
        // 装 App 先问(0.7.3.5):标题写装哪个 App,读不出名字时说「一个 App」
        AskFirst.Kind.InstallApp -> ai.xianhuang.agent.core.action.InstallAsk.nameOf(hit)?.let { tr(R.string.askfirst_title_install, it) }
            ?: tr(R.string.askfirst_title_install_unknown)
        // 在跑的计时先问(0.7.3.8 回归 N3):哪个时钟 App
        AskFirst.Kind.RunningTimer -> tr(R.string.askfirst_title_running_timer, appName(hit))
        // 命令卸载先问(编辑桌面,ADR 0081):卸哪个 App(装着就写它的名字,读不出包名时说「一个 App」)
        // 清数据、停用同一类,标题各写各的
        AskFirst.Kind.UninstallApp -> tr(when {
            hit.category.startsWith(AskFirst.CLEAR_APP) -> R.string.askfirst_title_clear_app
            hit.category.startsWith(AskFirst.DISABLE_APP) -> R.string.askfirst_title_disable_app
            else -> R.string.askfirst_title_uninstall
        }, appName(hit))
    }

    override fun detail(hit: AskFirst.Hit): String = when (hit.kind) {
        AskFirst.Kind.Permission -> tr(R.string.askfirst_detail_permission, appName(hit), subjectName(hit))
        AskFirst.Kind.Toggle -> tr(R.string.askfirst_detail_toggle, hit.subject, where(hit.app))
        AskFirst.Kind.DeleteReminder ->
            if (hit.items.isEmpty()) tr(R.string.askfirst_detail_delete_unknown)
            else tr(R.string.askfirst_detail_delete, hit.items.take(MAX_ITEMS).joinToString("\n") { "· $it" } +
                (if (hit.items.size > MAX_ITEMS) "\n…" else ""))
        // 付款(XIAN-438):提交订单 / 付款 / 免密可能当场扣款;再次购买规格对不上时把上次和这次的规格列出来
        // 这次已经付过一笔又要付(0.7.1.2 问题 4):写明已付的那一笔,取不到金额就只说已经付过一笔
        AskFirst.Kind.Payment -> if (hit.category == AskFirst.PAYMENT_REPEAT) repeatDetail(hit) else tr(if (hit.category == AskFirst.PAYMENT_REORDER) R.string.askfirst_detail_payment_reorder else R.string.askfirst_detail_payment) +
            (if (hit.items.isEmpty()) "" else "\n" + hit.items.take(MAX_ITEMS).joinToString("\n") { "· $it" })
        // 发验证码(0.7.0.1 B1):号码已按前 3 后 4 打码
        AskFirst.Kind.SendCode -> tr(R.string.askfirst_detail_send_code) +
            (if (hit.items.isEmpty()) "" else "\n" + hit.items.take(MAX_ITEMS).joinToString("\n") { "· $it" })
        // 应用访问里设成单个任务询问的 App(ADR 0063):说明同意管到任务结束,原本就要先问的(付款等)照旧另外问
        AskFirst.Kind.AppStep -> tr(R.string.askfirst_detail_app_step, appName(hit))
        // 登录先问(0.7.1.2 S23):一键登录 / 本机号码登录时把屏上的号码(打码)列出来
        AskFirst.Kind.Login -> tr(R.string.askfirst_detail_login, appName(hit)) +
            (if (hit.items.isEmpty()) "" else "\n" + hit.items.take(MAX_ITEMS).joinToString("\n") { "· $it" })
        // 数据授权先问(0.7.2.2):把屏上要授权的那句话列出来
        AskFirst.Kind.DataGrant -> tr(R.string.askfirst_detail_data_grant, appName(hit)) +
            (if (hit.items.isEmpty()) "" else "\n" + hit.items.take(MAX_ITEMS).joinToString("\n") { "· $it" })
        // 电话先问(0.7.2.12):用户这次没明说要打电话
        AskFirst.Kind.Call -> tr(R.string.askfirst_detail_call, appName(hit))
        // 装 App 先问(0.7.3.5):在哪儿(商店、安装器、系统框所在的 App)点的哪个按钮
        AskFirst.Kind.InstallApp -> tr(R.string.askfirst_detail_install, appName(hit), hit.items.firstOrNull() ?: hit.subject)
        // 在跑的计时先问(0.7.3.8 回归 N3):还剩多久、不是这次设的、点了可能清掉
        AskFirst.Kind.RunningTimer -> tr(R.string.askfirst_detail_running_timer, appName(hit), hit.items.firstOrNull() ?: hit.subject)
        // 命令卸载先问:把那条命令原样列出来
        AskFirst.Kind.UninstallApp -> tr(when {
            hit.category.startsWith(AskFirst.CLEAR_APP) -> R.string.askfirst_detail_clear_app
            hit.category.startsWith(AskFirst.DISABLE_APP) -> R.string.askfirst_detail_disable_app
            else -> R.string.askfirst_detail_uninstall
        }, hit.items.firstOrNull() ?: hit.subject)
    }

    private fun repeatDetail(hit: AskFirst.Hit): String {
        val paid = hit.items.firstOrNull { it.startsWith(PAID_PREFIX) }?.removePrefix(PAID_PREFIX)?.trim()?.takeIf { it.isNotEmpty() }
        val rest = hit.items.filterNot { it.startsWith(PAID_PREFIX) }
        return (if (paid != null) tr(R.string.askfirst_detail_payment_repeat, paid) else tr(R.string.askfirst_detail_payment_repeat_unknown)) +
            (if (rest.isEmpty()) "" else "\n" + rest.take(MAX_ITEMS).joinToString("\n") { "· $it" })
    }

    override val once: String get() = tr(R.string.askfirst_once)
    override val deny: String get() = tr(R.string.askfirst_deny)
    override val payConfirm: String get() = tr(R.string.pay_card_confirm)
    override val payDeny: String get() = tr(R.string.pay_card_deny)
    // 单个任务询问(ADR 0063):和「允许这一次 / 不允许」、确认卡的「本次任务内都允许」都不同字
    override val appAgree: String get() = tr(R.string.askfirst_app_agree)
    override val appDecline: String get() = tr(R.string.askfirst_app_decline)
    // 应用访问里这一档的档名:拦下时原样写进给模型的说明,模型说到这一档照界面上的叫法(0.7.3.5)
    override val appTier: String get() = tr(R.string.appaccess_tier_step)

    override fun always(hit: AskFirst.Hit): String = when (hit.kind) {
        // 0.7.2.2:授权框上不再按类别记「以后都允许」,第二项是「允许晃儿智能授权」(选了重新打开总开关,见 AskFirstStore.smartGrantOn)
        AskFirst.Kind.Permission -> tr(R.string.askfirst_always_permission)
        AskFirst.Kind.Toggle -> tr(R.string.askfirst_always_toggle, toggleName(hit.category) ?: hit.subject)
        AskFirst.Kind.DeleteReminder -> tr(R.string.askfirst_always_delete)
        // 付款没有「以后都允许」(卡上不出这个选项)
        AskFirst.Kind.Payment, AskFirst.Kind.SendCode, AskFirst.Kind.Login, AskFirst.Kind.DataGrant, AskFirst.Kind.Call,
        AskFirst.Kind.InstallApp, AskFirst.Kind.RunningTimer, AskFirst.Kind.UninstallApp -> tr(R.string.askfirst_once)
        // 单个任务询问的卡上没有「以后都允许」(只有同意 / 不同意两项,卡上不出这个选项)
        AskFirst.Kind.AppStep -> tr(R.string.askfirst_app_agree)
    }

    private fun appName(hit: AskFirst.Hit): String =
        hit.app?.let { if ('.' in it && ' ' !in it) label(it) else it } ?: tr(R.string.askfirst_app_unknown)

    private fun subjectName(hit: AskFirst.Hit): String = permissionName(hit.category) ?: hit.subject

    private fun where(pkg: String?): String = when {
        pkg == null -> tr(R.string.askfirst_where_command)
        pkg in AskFirst.QS_PACKAGES -> tr(R.string.askfirst_where_qs)
        else -> tr(R.string.askfirst_where_settings)
    }

    companion object {
        /** 子任务没有卡片(问不到人),拦下时的说明照样要界面上的档名和选项原话:单独给它一份(见 [ai.xianhuang.agent.core.action.AppStepWords])。 */
        fun stepWords(): ai.xianhuang.agent.core.action.AppStepWords = ai.xianhuang.agent.core.action.AppStepWords(
            tr(R.string.appaccess_tier_step), tr(R.string.askfirst_app_agree), tr(R.string.askfirst_app_decline))

        const val MAX_ITEMS = 8
        /** [AskFirst.PAYMENT_REPEAT] 命中里已付那一笔的条目前缀(执行层写的「已付 ¥33.9」)。 */
        const val PAID_PREFIX = "已付 "

        private val PERMISSIONS = mapOf(
            "location" to R.string.askfirst_cat_location, "camera" to R.string.askfirst_cat_camera,
            "microphone" to R.string.askfirst_cat_microphone, "contacts" to R.string.askfirst_cat_contacts,
            "photos" to R.string.askfirst_cat_photos, "notifications" to R.string.askfirst_cat_notifications,
            "phone" to R.string.askfirst_cat_phone, "sms" to R.string.askfirst_cat_sms, "calendar" to R.string.askfirst_cat_calendar,
            "nearby" to R.string.askfirst_cat_nearby, "any" to R.string.askfirst_cat_any,
        )
        private val TOGGLES = mapOf(
            "location" to R.string.askfirst_cat_location, "bluetooth" to R.string.askfirst_cat_bluetooth,
            "wifi" to R.string.askfirst_cat_wifi, "nfc" to R.string.askfirst_cat_nfc, "airplane" to R.string.askfirst_cat_airplane,
            "mobile_data" to R.string.askfirst_cat_mobile_data, "hotspot" to R.string.askfirst_cat_hotspot,
            "notifications" to R.string.askfirst_cat_notifications, "accessibility" to R.string.askfirst_cat_accessibility,
            "overlay" to R.string.askfirst_cat_overlay, "default_app" to R.string.askfirst_cat_default_app,
            "install_unknown" to R.string.askfirst_cat_install_unknown, "battery" to R.string.askfirst_cat_battery,
            "developer" to R.string.askfirst_cat_developer, "permission" to R.string.askfirst_cat_permission,
        )

        /** `permission:<key>` 的权限名;不是这一类为 null。 */
        fun permissionName(category: String): String? =
            category.removePrefix("permission:").takeIf { category.startsWith("permission:") }?.let { PERMISSIONS[it]?.let(::tr) ?: it }

        /** `toggle:<key>` 的开关名(`toggle:label:<名字>` 直接用名字);不是这一类为 null。 */
        fun toggleName(category: String): String? {
            if (!category.startsWith("toggle:")) return null
            val key = category.removePrefix("toggle:")
            return if (key.startsWith("label:")) key.removePrefix("label:") else TOGGLES[key]?.let(::tr) ?: key
        }

        /** 设置页里一条「以后都允许」的名字。 */
        fun categoryName(category: String): String =
            permissionName(category)?.let { tr(R.string.askfirst_kind_permission, it) }
                ?: toggleName(category)?.let { tr(R.string.askfirst_kind_toggle, it) }
                ?: when (category) {
                    AskFirst.DELETE_REMINDER -> tr(R.string.askfirst_cat_delete_reminder)
                    // 验证卡上选的「以后都允许读短信」(0.7.1.2)
                    ai.xianhuang.agent.core.action.VerifyCode.SMS_READ -> tr(R.string.askfirst_cat_sms_read)
                    // 旧版(0.6.15–0.6.16.1)记下的进入结算授权:已不再起作用,列出来让用户能撤掉
                    AskFirst.CHECKOUT -> tr(R.string.askfirst_cat_checkout)
                    else -> category
                }
    }
}
