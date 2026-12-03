package ai.xianhuang.agent.rn

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 示例 RN 页「我的」(`XhMe`)用 APK 里内置的 Hermes bundle 画出来(不连 Metro),
 * 跟着 HuangerTheme 换深浅色:浅色是浅底,切到深色当场变深底,不重建页面。
 */
@RunWith(AndroidJUnit4::class)
class RnPageDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun mePageRendersAndFollowsDarkMode() {
        var dark by mutableStateOf(false)
        compose.setContent { HuangerTheme(dark = dark) { RnPage("XhMe", onBack = {}) } }
        // me/design.tsx 的页面实底;这里验收 JS 最终画面,不是 root 的通用过渡色。
        waitForBackground("浅色", androidx.compose.ui.graphics.Color(0xFFFAF6F0))
        shot("light")
        compose.runOnIdle { dark = true }
        waitForBackground("深色", androidx.compose.ui.graphics.Color(0xFF232323))
        shot("dark")
    }

    /** 不靠 JS 内容的背景采样:新页面挂载就有底色,深浅变化不能换掉原生 surface。 */
    @Test fun tabSurfacesHaveThemedBackgroundAndSurviveThemeChanges() {
        var dark by mutableStateOf(true)
        var page by mutableStateOf("XhDiscover")
        compose.setContent { HuangerTheme(dark = dark) { RnPage(page, onBack = {}) } }
        for (name in listOf("XhDiscover", "XhPlan", "XhFriends", "XhMe", "XhDiscover")) {
            compose.runOnIdle { page = name }
            compose.waitForIdle()
            var original: android.view.View? = null
            compose.runOnIdle {
                original = requireNotNull(findSurface(compose.activity.window.decorView))
                assertSurfaceBackground(original!!, true, name)
            }
            for (nextDark in listOf(false, true)) {
                compose.runOnIdle { dark = nextDark }
                compose.waitForIdle()
                compose.runOnIdle {
                    val current = requireNotNull(findSurface(compose.activity.window.decorView))
                    org.junit.Assert.assertSame("主题变化不能重建 $name", original, current)
                    assertSurfaceBackground(current, nextDark, name)
                }
            }
        }
    }

    private fun findSurface(view: android.view.View): android.view.View? {
        if (view.javaClass.simpleName == "ReactSurfaceView") return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) findSurface(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun assertSurfaceBackground(view: android.view.View, dark: Boolean, name: String) {
        val color = (view.background as? android.graphics.drawable.ColorDrawable)?.color
        // 独立于实现的 RN 正本期望,不能再用 HuangerTheme 的黑底来证明自己正确。
        // 发现、安排、晃友共用一张窗影图,过渡底 = 图的底部实色(0.6.18.4)
        val expected = when {
            name in setOf("XhDiscover", "XhPlan", "XhFriends") -> if (dark) 0xFF121212.toInt() else 0xFFFCF8F3.toInt()
            dark && name == "XhMe" -> 0xFF232323.toInt()
            dark -> 0xFF292929.toInt()
            else -> 0xFFFAF8F5.toInt()
        }
        org.junit.Assert.assertEquals("$name JS 首帧前必须是业务页实底", expected, color)
    }

    /** 验收截图存到 App 外部文件目录 rn-shots/(adb pull 取),不影响断言。 */
    private fun shot(name: String) {
        Thread.sleep(800)
        val bmp = compose.onNodeWithTag("rn-page-XhMe").captureToImage().asAndroidBitmap()
        val dir = java.io.File(compose.activity.getExternalFilesDir(null), "rn-shots").apply { mkdirs() }
        java.io.File(dir, "XhMe-$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** RN 在自己的线程上渲染,Compose 的 idle 不等它:轮询页面底部附近的底色,最多 30 秒(首次要起 Hermes)。 */
    private fun waitForBackground(label: String, expected: androidx.compose.ui.graphics.Color) {
        var last = androidx.compose.ui.graphics.Color.Transparent
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            val px = compose.onNodeWithTag("rn-page-XhMe").captureToImage().toPixelMap()
            last = px[px.width / 2, px.height - 8]
            val tolerance = 2f / 255f
            if (kotlin.math.abs(last.red - expected.red) <= tolerance &&
                kotlin.math.abs(last.green - expected.green) <= tolerance &&
                kotlin.math.abs(last.blue - expected.blue) <= tolerance) return
            Thread.sleep(300)
        }
        assertTrue("$label 时 RN 页底色 ${last.toArgb()} 不等于 ${expected.toArgb()}", false)
    }
}
