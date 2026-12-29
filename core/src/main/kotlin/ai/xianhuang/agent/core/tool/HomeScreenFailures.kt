package ai.xianhuang.agent.core.tool

/**
 * phone_home_screen 没做成时随结果给模型的说明(按错误码,和 prompts/feedback 里 failure.<码> 的那些一起查,见 FAILURE_MESSAGES)。
 * 原来这两个码没有说明,结果里只有 "The action failed: home_screen_needs_own_task":复验 s23_c8a2 里模型接着试了 HOME 键、
 * 系统命令、三个桌面包名,白走 26 步。只写事实(现在是什么情况、什么行得通),和 feedback 同一口径;
 * 放在代码里是因为 feedback/ 有总字节上限(PromptDirectiveLintTest.feedbackBytesCapped),这两句只跟这一个工具有关。
 */
internal object HomeScreenFailures {
    // 两个码的值和 uistate 里的 HOME_NEEDS_OWN_TASK / HOME_HELPER_OUTDATED 一样(tool 不依赖 uistate,这里各写一份;HomeScreenFailureTextTest 核对)
    const val HOME_NEEDS_OWN_TASK = "home_screen_needs_own_task"
    const val HOME_HELPER_OUTDATED = "home_screen_helper_outdated"

    /**
     * 主屏正被另一个任务占着(复验3 13r_occB、s23_occB):原来报 phone_unavailable,说明前半段是「助手没开 / 无障碍没开、
     * 问用户已开启继续还是改用网页」,真正的原因在最后一句,模型照着前半段重试、去问开通。单列一个码,只说这件事。
     */
    const val MAIN_SCREEN_BUSY = PhoneNotReady.MAIN_SCREEN_BUSY

    val TEXT: Map<String, String> = mapOf(
        MAIN_SCREEN_BUSY to "Not done: another 闲晃 task is using the user's main screen right now, and only one task can hold it. " +
            "The phone setup is fine and nothing needs turning on; calling again right away gives the same result. " +
            "It works once that task ends: the user can let it finish or stop it in 闲晃, then this call can be made again.",
        HOME_NEEDS_OWN_TASK to "Not done, and it cannot work later in this task: the task already uses the phone on its background screen, " +
            "the launcher exists only on the user's main screen, and a task can move there only as its first phone step. " +
            "Key presses, commands and launcher packages do not get there either. " +
            "The home-screen part works when the user sends it as a separate message that asks for the home-screen change alone; " +
            "tell them that, not to send the same words again.",
        HOME_HELPER_OUTDATED to "Not done: 闲晃's phone helper on this phone cannot go to the launcher (an older helper, or it did not accept this task), " +
            "so retrying gives the same result. It works after the user restarts or updates the phone helper in 闲晃.",
    )
}
