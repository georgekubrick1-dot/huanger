package ai.xianhuang.agent.location

import ai.xianhuang.agent.ChineseUi
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 透明的定位授权页(0.7.3.5 真机回归 R7):先弹闲晃自己的说明框,「继续」才弹系统授权框,「不用」直接关、不弹系统框。
 * 要在还没给过定位权限的机器上跑(给过的直接跳过)。
 */
@RunWith(AndroidJUnit4::class)
class LocationPermissionActivityTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createAndroidComposeRule<LocationPermissionActivity>()

    @Before
    fun notGrantedYet() {
        assumeFalse(AndroidLocationSource.granted(InstrumentationRegistry.getInstrumentation().targetContext))
    }

    @Test
    fun explainsFirstAndDeclineClosesWithoutTheSystemPrompt() {
        compose.onNodeWithTag("location-ask").assertIsDisplayed()
        compose.onNodeWithText("要用一下你的位置").assertIsDisplayed()
        // 没有在等的请求(测试里直接打开):通用说法
        compose.onNodeWithTag("location-ask-why").assertTextEquals("这一步要用你现在的位置。不给也能继续用闲晃。")
        compose.onNodeWithTag("location-ask-continue").assertTextEquals("继续").assertIsDisplayed()
        // 说明框开着时这一页还在最前面(系统授权框没弹)
        assertEquals(Lifecycle.State.RESUMED, compose.activity.lifecycle.currentState)
        compose.onNodeWithTag("location-ask-decline").assertTextEquals("不用").performClick()
        compose.waitUntil(5_000) { compose.activity.isFinishing || compose.activity.isDestroyed }
        assertFalse(AndroidLocationSource.granted(compose.activity))
    }

    @Test
    fun continueOpensTheSystemPrompt() {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        compose.onNodeWithTag("location-ask-continue").performClick()
        // 系统授权框盖上来:这一页退到后面(不再是 RESUMED)
        compose.waitUntil(10_000) { compose.activity.lifecycle.currentState != Lifecycle.State.RESUMED }
        // 在系统框上点「不允许」(原生系统权限框的按钮编号):结果交回,这一页关掉
        compose.waitUntil(10_000) {
            ui.rootInActiveWindow?.findAccessibilityNodeInfosByViewId(SYSTEM_DENY)?.firstOrNull()
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        compose.waitUntil(10_000) { compose.activity.isFinishing || compose.activity.isDestroyed }
        assertFalse(AndroidLocationSource.granted(compose.activity))
    }

    private companion object {
        const val SYSTEM_DENY = "com.android.permissioncontroller:id/permission_deny_button"
    }
}
