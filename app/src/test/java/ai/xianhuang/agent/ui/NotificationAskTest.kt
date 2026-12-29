package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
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

    // 0.7.3.4 红米全新安装回归 R4:引导走到配对一步自己要一次通知权限,用户在系统框上点了「拒绝且不再询问」,立刻被带进系统通知设置页。
    // 系统请求的回调分不清「没弹框」和「弹了、当场拒了」,所以页面自己发起的那一次一律不跳设置页。

    @Test fun pageInitiatedAskOnlyShowsTheSystemDialogAndNeverOpensSettings() {
        assertEquals(NotificationAsk.Step.AskQuietly, NotificationAsk.step(byUser = false, sdkInt = 35, granted = false))
        assertEquals(NotificationAsk.Step.AskQuietly, NotificationAsk.step(byUser = false, sdkInt = 33, granted = false))
        // 安卓 12 及以下没有权限框可弹(通知是用户在设置里关的):留在原页,页面上有「允许通知」按钮
        assertEquals(NotificationAsk.Step.Nothing, NotificationAsk.step(byUser = false, sdkInt = 31, granted = true))
        assertEquals(NotificationAsk.Step.Nothing, NotificationAsk.step(byUser = false, sdkInt = 35, granted = true))
        for (sdk in listOf(29, 31, 32, 33, 34, 35)) for (granted in listOf(true, false)) {
            val step = NotificationAsk.step(byUser = false, sdkInt = sdk, granted = granted)
            assertTrue("sdk $sdk granted $granted", step == NotificationAsk.Step.AskQuietly || step == NotificationAsk.Step.Nothing)
        }
    }

    @Test fun tappingAllowNotificationsStillFallsBackToSettings() {
        // 用户自己点「允许通知」:系统不再弹框(回调里判断)才去设置页,这个行为不变
        assertEquals(NotificationAsk.Step.AskThenSettings, NotificationAsk.step(byUser = true, sdkInt = 35, granted = false))
        assertEquals(NotificationAsk.Step.AskThenSettings, NotificationAsk.step(byUser = true, sdkInt = 33, granted = false))
        // 用不着权限框:直接去应用通知设置页(安卓 12 及以下;或权限在、被关的是别的)
        assertEquals(NotificationAsk.Step.OpenSettings, NotificationAsk.step(byUser = true, sdkInt = 31, granted = true))
        assertEquals(NotificationAsk.Step.OpenSettings, NotificationAsk.step(byUser = true, sdkInt = 35, granted = true))
    }

    private fun src(name: String) = java.io.File("src/main/java/ai/xianhuang/agent/ui/$name").readText()

    @Test fun setupGuideAsksQuietlyByItselfAndTheButtonKeepsTheOldBehaviour() {
        val guide = src("PhoneSetupScreen.kt")
        val auto = guide.substringAfter("LaunchedEffect(notificationsOff) {").substringBefore("LaunchedEffect(view.phase)")
        assertTrue(auto.contains("onFix(Fix.AskNotifications)"))
        assertFalse(auto.contains("Fix.AllowNotifications"))
        assertTrue(guide.contains("onAllowNotifications = { onFix(Fix.AllowNotifications) },"))
    }

    @Test fun quietLaunchersNeverOpenNotificationSettings() {
        val activity = src("MainActivity.kt")
        fun callback(name: String) = activity.substringAfter("private val $name = registerForActivityResult(").substringBefore("\n    }\n")
        assertFalse(callback("guideNotificationPermission").contains("openNotificationSettings"))
        assertFalse(callback("quietNotificationPermission").contains("openNotificationSettings"))
        // 用户自己点的那一个:系统不再弹框时去设置页
        assertTrue(callback("notificationPermission").contains("openNotificationSettings()"))
        val perform = activity.substringAfter("Fix.AllowNotifications, Fix.AskNotifications -> {").substringBefore("Fix.AllowCalendar")
        assertTrue(perform.contains("NotificationAsk.Step.AskQuietly -> guideNotificationPermission.launch("))
        assertTrue(perform.contains("NotificationAsk.Step.AskThenSettings -> notificationPermission.launch("))
        assertTrue(perform.contains("NotificationAsk.step(byUser = fix == Fix.AllowNotifications,"))
    }
}
