package ai.xianhuang.agent.cap.phone.a11y

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 真实系统授权页逐次确认/取消,不写录屏 app-op、不复用 MediaProjection 授权。 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29, maxSdkVersion = 29)
class LegacyScreenCaptureDeviceTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val context = instr.targetContext
    private val automation get() = instr.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private fun launch() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(1_000)
    }

    private fun button(positive: Boolean): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val id = node.viewIdResourceName.orEmpty()
            val text = node.text?.toString().orEmpty()
            if (node.isClickable && node.isEnabled &&
                (id.endsWith(if (positive) ":id/button1" else ":id/button2") ||
                    if (positive) text in listOf("立即开始", "现在开始", "Start now", "允许")
                    else text in listOf("取消", "Cancel"))) return node
            for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        val root = automation.rootInActiveWindow ?: return null
        // 只在系统录屏授权页操作,不误点闲晃自己的按钮。
        if (root.packageName?.toString() == context.packageName) return null
        return find(root)
    }

    private fun answer(positive: Boolean) {
        val node = DeviceSupport.pollUntil(10_000) { button(positive) }
        assertNotNull("system screen capture consent did not appear", node)
        assertTrue(node!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun noProjectionService() {
        assertNotNull("single-frame service did not stop", DeviceSupport.pollUntil(5_000) {
            true.takeIf { !DeviceSupport.sh("dumpsys activity services ${context.packageName}").contains("ai.xianhuang.agent.cap.phone.a11y.ScreenCaptureService") }
        })
    }

    @Test fun consecutiveScreenshotsEachRequireNewConsentAndProducePixels() = runBlocking {
        launch()
        repeat(2) {
            val shot = async(Dispatchers.Main) { LegacyScreenCapture.capture(context) }
            answer(true)
            val result = withTimeout(10_000) { shot.await() }
            assertTrue("capture result=$result", result is ScreenAccessibility.MainShot.Ok)
            val bitmap = (result as ScreenAccessibility.MainShot.Ok).bitmap
            try {
                assertTrue(bitmap.width > 100 && bitmap.height > 100)
                val colors = mutableSetOf<Int>()
                for (y in 0 until bitmap.height step 40) for (x in 0 until bitmap.width step 40) colors += bitmap.getPixel(x, y)
                assertTrue("captured only a blank frame", colors.size > 3)
                val reference = requireNotNull(automation.takeScreenshot())
                try {
                    assertEquals(reference.width, bitmap.width)
                    assertEquals(reference.height, bitmap.height)
                    var matching = 0
                    var sampled = 0
                    for (y in bitmap.height / 4 until bitmap.height * 3 / 4 step 40) {
                        for (x in bitmap.width / 4 until bitmap.width * 3 / 4 step 40) {
                            sampled++
                            if (bitmap.getPixel(x, y) == reference.getPixel(x, y)) matching++
                        }
                    }
                    assertTrue("captured consent dialog rather than app: $matching/$sampled", matching > sampled * 0.8)
                } finally { reference.recycle() }
                val dir = java.io.File(context.getExternalFilesDir(null), "api29-shots").apply { mkdirs() }
                java.io.File(dir, "projection-$it.png").outputStream().use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
            } finally { bitmap.recycle() }
            noProjectionService()
        }
    }

    @Test fun deniedConsentReturnsFailureWithoutProjection() = runBlocking {
        launch()
        val shot = async(Dispatchers.Main) { LegacyScreenCapture.capture(context) }
        answer(false)
        assertTrue(withTimeout(5_000) { shot.await() } is ScreenAccessibility.MainShot.Failed)
        noProjectionService()
    }

    @Test fun cancelledCallerDoesNotLeaveCaptureRunning() = runBlocking {
        launch()
        val shot = async(Dispatchers.Main) { LegacyScreenCapture.capture(context) }
        assertNotNull(DeviceSupport.pollUntil(10_000) { button(false) })
        shot.cancel()
        shot.join()
        // 关闭已经显示的系统授权页,不能通过系统设置悄悄批准。
        answer(false)
        noProjectionService()
        val next = async(Dispatchers.Main) { LegacyScreenCapture.capture(context) }
        answer(false)
        assertTrue(withTimeout(5_000) { next.await() } is ScreenAccessibility.MainShot.Failed)
    }
}
