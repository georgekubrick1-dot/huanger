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

    /** Build.VERSION_CODES.TIRAMISU;写成常量方便 JVM 单测。 */
    const val TIRAMISU = 33
}
