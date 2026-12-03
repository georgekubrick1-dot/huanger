package ai.xianhuang.agent.ui

import android.content.Context

/**
 * 首次上手只剩登录一步(0.7.2.7 起):登录(含《隐私政策 / 用户协议》同意)后直接进对话页。
 * 欢迎页(晃儿的三句丑话)和开场的手机操作引导都去掉了;手机操作权限等第一次用到时由询问卡引过去(见 PhoneUseAsk)。
 */
enum class OnboardingStep { Login }

/** 首次打开时走哪几步(纯函数,便于测试)。 */
object Onboarding {
    data class Inputs(
        /** 已登录闲晃账号(模型随账号由闲晃提供)。 */
        val signedIn: Boolean,
    )

    fun start(i: Inputs): OnboardingStep? = if (!i.signedIn) OnboardingStep.Login else null

    /** [step] 做完后的下一步;没有了为 null(进对话)。登录完直接进对话。 */
    @Suppress("UNUSED_PARAMETER")
    fun next(step: OnboardingStep, i: Inputs): OnboardingStep? = null

    /** 底部分页点:第几步。 */
    fun dot(step: OnboardingStep): Int = step.ordinal
    val DOTS = OnboardingStep.entries.size

    /** 上手这一步放在哪一页;null(不在上手流程里)是对话页。 */
    fun route(step: OnboardingStep?): Route? = when (step) {
        OnboardingStep.Login -> Route.Welcome
        null -> null
    }

    /**
     * 冷启动时页面栈的初值:第一帧就停在上手第一步(没登录就是登录页),不再先画对话主页、首帧之后才跳
     * (0.7.1 r2 第 8 项:没登录冷启动偶发闪一帧「夜深了 / 推荐任务」)。
     */
    fun initialStack(step: OnboardingStep?): List<Route> = listOfNotNull(Route.Chat, route(step))
}

/** 上手流程里「配置模型」做完没有;存在本机。 */
class OnboardingState(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun modelSetupDone(): Boolean = prefs.getBoolean(MODEL_DONE, false)

    fun markModelSetupDone() {
        prefs.edit().putBoolean(MODEL_DONE, true).apply()
    }

    private companion object {
        const val PREFS = "onboarding"
        const val MODEL_DONE = "model_setup_done"
    }
}
