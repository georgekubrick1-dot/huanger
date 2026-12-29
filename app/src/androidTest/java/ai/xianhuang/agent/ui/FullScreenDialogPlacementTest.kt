package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.biz.BizPages
import ai.xianhuang.agent.ui.biz.ChatImage
import ai.xianhuang.agent.ui.biz.ChatImageViewer
import ai.xianhuang.agent.ui.biz.LocalImage
import ai.xianhuang.agent.ui.biz.MapFullScreen
import ai.xianhuang.agent.ui.biz.MapPoint
import ai.xianhuang.agent.ui.biz.RouteItem
import ai.xianhuang.agent.ui.biz.RouteMapInfo
import ai.xianhuang.agent.ui.biz.RouteMapState
import ai.xianhuang.agent.ui.biz.SendStatus
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy

/**
 * 0.7.3.10:全屏弹窗(看大图、放大画面、全屏地图)在整屏上铺满、不下移。
 * Compose 1.7 的 Dialog(usePlatformDefaultWidth = false)在 Android 15+ 上窗口从状态栏下沿开始、高度却是整屏,
 * 内容整体下移一个状态栏高、底部被裁(见 RewardDialog 的说明)。每个弹窗量它根节点在屏幕上的位置,要求上下都贴屏幕边(差 ≤ 2px),
 * 整屏截图存外部文件目录 dialog-shots/<名字>.png。图片全是代码画的色带和 TOP / BOTTOM 字样,不含任何个人信息。
 */
@SdkSuppress(minSdkVersion = 30)
@RunWith(AndroidJUnit4::class)
class FullScreenDialogPlacementTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext

    /** 和屏幕同比例的测试图:上下色带 + TOP / BOTTOM,一眼看出有没有被裁。 */
    private fun pattern(): Bitmap {
        val w = 540; val h = 1200
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(70, 110, 160))
        val band = Paint().apply { color = Color.rgb(240, 140, 40) }
        c.drawRect(0f, 0f, w.toFloat(), 60f, band)
        c.drawRect(0f, h - 60f, w.toFloat(), h.toFloat(), band)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 44f; textAlign = Paint.Align.CENTER }
        c.drawText("TOP", w / 2f, 45f, text)
        c.drawText("BOTTOM", w / 2f, h - 15f, text)
        c.drawText("TEST IMAGE", w / 2f, h / 2f, text)
        return bmp
    }

    private fun png(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun show(name: String, tag: String, content: @Composable () -> Unit) {
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Box(Modifier.fillMaxSize().background(HuangerTheme.colors.bg))
                content()
            }
        }
        compose.waitForIdle()
        Thread.sleep(800)
        compose.waitForIdle()
        val wm = context.getSystemService(android.view.WindowManager::class.java)
        val screen = wm.maximumWindowMetrics.bounds
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val top = node.positionOnScreen.y
        val bottom = top + node.size.height
        val dir = File(context.getExternalFilesDir(null), "dialog-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { inst.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        android.util.Log.i("DialogPlacement", "$name screen=${screen.height()} dialog=$top..$bottom")
        assertTrue("$name:弹窗顶 $top 没贴屏幕顶", kotlin.math.abs(top) <= 2f)
        assertTrue("$name:弹窗底 $bottom 没贴屏幕底 ${screen.height()}", kotlin.math.abs(bottom - screen.height()) <= 2f)
    }

    @Test fun sourceZoom() = show("source-zoom", "source-zoom") { ZoomedShot(pattern().asImageBitmap()) {} }

    @Test fun screensZoom() = show("screens-zoom", "screens-zoom-dialog") { FrameZoom(pattern()) {} }

    @Test fun timelineShot() = show("timeline-shot", "timeline-shot-viewer") { ShotViewer(pattern().asImageBitmap(), "测试画面") {} }

    @Test fun chatImage() {
        val img = ChatImage("t1", "cid-t1", null, null, LocalImage(png(pattern()), "image/png"), SendStatus.Failed, "测试失败")
        show("chat-image", "chat-image-viewer") { ChatImageViewer(listOf(img), 0) {} }
    }

    @Test fun routeMap() {
        val points = listOf(MapPoint(1, "测试节点一", 30.5, 114.3), MapPoint(2, "测试节点二", 30.6, 114.4), MapPoint(3, "测试节点三", 30.55, 114.35))
        val image = png(pattern())
        @Suppress("UNCHECKED_CAST")
        val pages = Proxy.newProxyInstance(BizPages::class.java.classLoader, arrayOf(BizPages::class.java)) { _, m, _ ->
            when (m.name) {
                "routeMap" -> RouteMapInfo(points, null, null)
                "routeMapImage" -> image
                "getMyAccountId" -> null
                else -> throw UnsupportedOperationException(m.name)
            }
        } as BizPages
        val map = RouteMapState(pages, MainScope(), "test-route").also { it.loadPoints() }
        show("route-map", "route-map-dialog") { MapFullScreen(map, RouteItem("test-route", "测试路线")) {} }
    }
}
