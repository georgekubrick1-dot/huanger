package ai.xianhuang.agent.core.access

/** 应用分类仅用于整理列表,不决定执行权限。名字按界面语言放在 app 侧资源里(values/strings_appaccess.xml)。 */
enum class AppCategory {
    Finance, Social, Game, Shopping, Productivity, Media, Other, Unknown;
}

data class AppClassification(val category: AppCategory, val reason: String = "", val manual: Boolean = false)

/**
 * 一个 App 的三档(0.7.1 安全设置呈现;0.7.3.4 改名、改中间档规则,ADR 0063):
 * - [Off] 禁止访问(原「不碰」,就是更早的「禁用」;名单 [AppAccessState.blocked]):不读、不操作;
 * - [StepConfirm] 单个任务询问(原「每一步都确认」;名单 [AppAccessState.stepConfirm]):一个任务里第一次要在它里面点、输入时
 *   问用户一次,同意后到任务结束不再问,下个任务重新问;不再每一步都问。枚举名和存盘键 `stepConfirm` 是旧名,沿用不迁移;
 * - [Normal] 授权访问(原「照常」):不为这个 App 另外问,原本就要先问的敏感操作(付款等)照旧先问。
 * 没有记录的 App 是授权访问(默认不授权的新用户见 [AppAccessState.defaultDeny])。
 */
enum class AppTier { Off, StepConfirm, Normal;

    /** 从 [this] 改成 [to] 是放宽(管得更松):要先看风险说明。 */
    fun loosens(to: AppTier): Boolean = to.ordinal > ordinal
}

/**
 * 建议的档位(只是建议,不自动套用;用户在应用访问页点了「按建议设置」才写进名单):
 * 金融类(支付、银行、券商)建议禁止访问,微信建议单个任务询问,其余授权访问。
 */
object AppTierAdvice {
    /** 建议单个任务询问的 App(聊天里一发就收不回)。 */
    val STEP_CONFIRM = setOf("com.tencent.mm")

    fun suggested(packageName: String, category: AppCategory?): AppTier = when {
        category == AppCategory.Finance -> AppTier.Off
        packageName in STEP_CONFIRM -> AppTier.StepConfirm
        else -> AppTier.Normal
    }
}

data class AppAccessState(
    val blocked: Set<String> = emptySet(),
    val shareAllowed: Set<String> = emptySet(),
    val classifications: Map<String, AppClassification> = emptyMap(),
    val available: Boolean = true,
    val revision: Long = 0,
    /** 单个任务询问的 App(见 [AppTier.StepConfirm];属性名是旧名);和 [blocked] 不重叠。 */
    val stepConfirm: Set<String> = emptySet(),
    /**
     * 默认不授权(0.7.2.7):新开通手机操作的用户,所有 App 默认没授权,用副屏打开一个还没授权的 App 先弹卡问;
     * 老用户(升级前就开通过手机操作)为 false,照旧「没有记录的 App 是授权访问」。在安全中心点「全部允许」就关掉它。
     */
    val defaultDeny: Boolean = false,
    /** [defaultDeny] 时用户授权过的 App(授权访问或单个任务询问);和 [blocked] 不重叠。 */
    val allowed: Set<String> = emptySet(),
) {
    fun tier(packageName: String): AppTier = when {
        packageName in blocked -> AppTier.Off
        packageName in stepConfirm -> AppTier.StepConfirm
        defaultDeny && packageName !in allowed -> AppTier.Off
        else -> AppTier.Normal
    }

    /** 默认不授权时这个 App 还没授权过(不在禁用名单里,只是还没问过)。 */
    fun notYetAllowed(packageName: String): Boolean =
        defaultDeny && packageName !in allowed && packageName !in blocked && packageName !in stepConfirm

    /**
     * 按目标打开(App、分享、指定了 App 的链接)时的判定:除了禁用名单,默认不授权时还没授权的也挡下(报 [AppAccessDenied.NOT_ALLOWED],
     * 执行器据此弹授权卡)。读屏、在屏上的动作只看禁用名单([denial]),不因为输入法、系统界面这类没授权过的窗口挡住。
     */
    fun openDenial(packageName: String?): AppAccessDenied? = denial(packageName)
        ?: packageName?.takeIf { it.isNotBlank() && notYetAllowed(it) }?.let { AppAccessDenied(AppAccessDenied.NOT_ALLOWED, it) }

    fun denial(packageName: String?): AppAccessDenied? = when {
        !available -> AppAccessDenied("app_access_unavailable", null)
        packageName.isNullOrBlank() && blocked.isNotEmpty() -> AppAccessDenied("app_access_unverified", null)
        packageName in blocked -> AppAccessDenied("app_blocked", packageName)
        else -> null
    }

    fun canShare(packageName: String): Boolean = available && (packageName !in blocked || packageName in shareAllowed)
}

/** 每次读取最新状态,不在任务开始时冻结权限。 */
fun interface AppAccessPolicy {
    fun current(): AppAccessState

    companion object {
        val ALLOW = AppAccessPolicy { AppAccessState() }
    }
}

class AppAccessDenied(val code: String, val packageName: String?) : RuntimeException(
    when (code) {
        "app_blocked" ->
            "Application $packageName is disabled by the user in App access. Do not retry it, read it again, or try to bypass this with shell or another app. " +
                "Reconsider the plan: if another app, screen, share target or web route can still achieve the user's goal, continue there. " +
                "If this app is required, stop and tell the user plainly that this app is disabled in Safety center › App permissions › App access (in Chinese 「安全中心 › 应用权限 › 应用访问」; use that exact name, no other wording or English in brackets) and can be allowed there; do not repeat this error or show its code."
        NOT_ALLOWED ->
            "Application $packageName has not been allowed in App access yet (new users start with every app not allowed). The user was asked and did not allow it, so do not retry it, read it again, or try to bypass this with shell or another app. " +
                "Reconsider the plan: if another app, screen, share target or web route can still achieve the user's goal, continue there. " +
                "If this app is required, stop and tell the user plainly that it can be allowed in Safety center › App permissions › App access (in Chinese 「安全中心 › 应用权限 › 应用访问」); do not repeat this error or show its code."
        "app_access_protected" ->
            "This is an authorization or screen-sharing interface that only the user may operate. Stop and ask the user to handle this step. Do not tap or type here."
        "app_access_unavailable" ->
            "App access settings are unavailable, so permission cannot be checked. Do not use phone tools. Tell the user to repair or reset it in Safety center › App permissions › App access (in Chinese 「安全中心 › 应用权限 › 应用访问」)."
        else ->
            "Cannot verify which application is in front. This operation was not performed and no permission was changed. Observe the screen again to identify the app; if it stays uncertain, stop and ask the user."
    },
) {
    companion object {
        /** 应用访问拒绝不是普通操作失败:要交给模型,不能当成任务异常。 */
        fun isAppAccessCode(code: String): Boolean = code == "app_blocked" || code == NOT_ALLOWED || code.startsWith("app_access_")

        /** 默认不授权时、还没授权过的 App(0.7.2.7)。 */
        const val NOT_ALLOWED = "app_not_allowed"
    }
}
