package ai.xianhuang.agent.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationAskTest {
    private fun ask(
        sdk: Int = 34, signedIn: Boolean = true, granted: Boolean = false,
        asked: Boolean = false, fg: Boolean = true, onboarding: Boolean = false,
    ) = NotificationAsk.shouldAsk(sdk, signedIn, granted, asked, fg, onboarding)

    @Test fun newUserSignedInInSameLaunchIsAskedOnceOnboardingEnds() {
        // 同一次启动里:刚登录、还在上手引导 → 不问;引导走完进对话页 → 问
        assertFalse(ask(onboarding = true))
        assertTrue(ask(onboarding = false))
    }

    @Test fun notSignedInNeverAsks() = assertFalse(ask(signedIn = false))

    @Test fun alreadyGrantedOrAskedDoesNotAskAgain() {
        assertFalse(ask(granted = true))
        assertFalse(ask(asked = true))
    }

    @Test fun backgroundDoesNotAsk() = assertFalse(ask(fg = false))

    @Test fun belowAndroid13DoesNotAsk() = assertFalse(ask(sdk = 32))
}
