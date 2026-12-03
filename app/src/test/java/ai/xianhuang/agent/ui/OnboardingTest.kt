package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnboardingTest {
    private fun inputs(signedIn: Boolean = false) = Onboarding.Inputs(signedIn)

    // 0.7.2.7:上手只剩登录;登录后直接进对话,不再走欢迎页和开场手机操作引导
    @Test fun freshInstallOnlyLoginThenChat() {
        val i = inputs()
        assertEquals(OnboardingStep.Login, Onboarding.start(i))
        assertNull(Onboarding.next(OnboardingStep.Login, i))
        assertNull(Onboarding.next(OnboardingStep.Login, i.copy(signedIn = true)))
    }

    @Test fun signedInSkipsEverything() {
        assertNull(Onboarding.start(inputs(signedIn = true)))
    }

    @Test fun noIntroOrPhoneStepAnyMore() {
        assertEquals(listOf(OnboardingStep.Login), OnboardingStep.entries)
        assertEquals(1, Onboarding.DOTS)
    }

    // 0.7.1 r2 第 8 项(V2046A,0.7.0.3 V2357A 同):没登录冷启动偶发先画一帧对话主页(「夜深了 / 推荐任务」)再跳登录页。
    // 页面栈初值就按登录态定:没登录第一帧就是登录页,对话页只垫在下面、不渲染(只画 nav.current)
    @Test fun signedOutColdStartFirstFrameIsLoginNotHome() {
        val step = Onboarding.start(inputs(signedIn = false))
        val nav = NavStack(Onboarding.initialStack(step))
        assertEquals(Route.Welcome, nav.current)
        assertEquals(listOf(Route.Chat, Route.Welcome), nav.stack)
        // 登录页上按返回仍是退出 App,不会弹出登录页露出主页(g1-D1)
        org.junit.Assert.assertTrue(nav.backLeavesApp(signedIn = false))
    }

    @Test fun signedInColdStartGoesStraightToHome() {
        val nav = NavStack(Onboarding.initialStack(Onboarding.start(inputs(signedIn = true))))
        assertEquals(Route.Chat, nav.current)
        assertEquals(listOf(Route.Chat), nav.stack)
    }

    @Test fun firstStepRoutesMatchOnboardingPages() {
        assertEquals(Route.Welcome, Onboarding.route(OnboardingStep.Login))
        assertNull(Onboarding.route(null))
    }
}
