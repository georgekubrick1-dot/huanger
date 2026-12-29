package ai.xianhuang.agent.ui

/**
 * 安卓 13 起的通知权限:登录后在主界面要一次,拒了不再追问(设置 › 通知里仍能去打开)。纯判断,单测见 NotificationAskTest。
 *
 * 0.6.16.1:原来只在 `onStart` 里问。新用户是在同一次启动里登录(验证码 → 邀请码 → 上手引导 → 对话页),
 * `onStart` 那时还没登录,所以要等到第二次打开 App 才弹。现在登录状态变成已登录、且界面在前台时也问一次,
 * 但要等上手引导走完([onboarding] 为 false)再问,不和引导页、到账弹窗抢。
 */
internal object NotificationAsk {
    /** 现在该不该弹系统的通知权限请求。 */
    fun shouldAsk(
        sdkInt: Int,
        signedIn: Boolean,
        granted: Boolean,
        askedBefore: Boolean,
        foreground: Boolean,
        onboarding: Boolean,
    ): Boolean = sdkInt >= TIRAMISU && signedIn && !granted && !askedBefore && foreground && !onboarding

    /** 页面要通知权限时这一步怎么走。 */
    enum class Step {
        /** 弹系统的权限框;用户拒了、系统不肯弹,都留在原页。 */
        AskQuietly,
        /** 弹系统的权限框;系统不再弹(选过「不再询问」)就去应用通知设置页。 */
        AskThenSettings,
        /** 用不着权限框(安卓 12 及以下,或权限在):去应用通知设置页。 */
        OpenSettings,
        /** 什么都不做。 */
        Nothing,
    }

    /**
     * [byUser]:用户自己点了页面上的「允许通知」;否则是页面自己发起的(手机操作引导走到配对一步时要一次)。
     * 页面自己发起的只弹系统的权限框,不跳设置页:系统请求的回调分不清「系统根本没弹框」和「弹了框、用户当场点了拒绝且不再询问」,
     * 两种都跳的话,刚说了「不」的人立刻被带进系统通知设置页(0.7.3.4 红米全新安装回归 R4)。引导页上本来就有「允许通知」按钮,
     * 用户自己点它时,系统不再弹框才去设置页。
     */
    fun step(byUser: Boolean, sdkInt: Int, granted: Boolean): Step = when {
        sdkInt >= TIRAMISU && !granted -> if (byUser) Step.AskThenSettings else Step.AskQuietly
        byUser -> Step.OpenSettings
        else -> Step.Nothing
    }

    /** Build.VERSION_CODES.TIRAMISU;写成常量方便 JVM 单测。 */
    const val TIRAMISU = 33
}
