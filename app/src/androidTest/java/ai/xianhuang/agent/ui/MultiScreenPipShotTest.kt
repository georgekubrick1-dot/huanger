package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.task.ComparisonScreen
import ai.xianhuang.agent.task.ComparisonStatus
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 单屏小窗和多屏(两块、三块)小窗的对照截图:同一套组件([PipWindow]),外框紧贴画面、颜色辉光、三档大小、贴边排开。
 * 每种 × 浅色、深色各一张,写到外部文件目录 multiscreen-shots/(adb pull 出来对比)。同时检查:
 * - 多屏每块的外框和单屏同一档同样大小(只有一块屏时完全一样);
 * - 几块屏互不重叠、都在顶栏和输入框之间;
 * - 点一块放大只放大那一块,拉满后左上角是和单屏一样的「晃儿在操作 / 接管」。
 */
@RunWith(AndroidJUnit4::class)
class MultiScreenPipShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val top = 140f
    private val bottom = 260f

    private fun frame(color: Int, label: String): Bitmap = Bitmap.createBitmap(360, 780, Bitmap.Config.ARGB_8888).also { b ->
        Canvas(b).apply {
            drawColor(Color.WHITE)
            drawRect(0f, 0f, 360f, 90f, Paint().apply { this.color = color })
            drawRect(24f, 140f, 336f, 300f, Paint().apply { this.color = Color.LTGRAY })
            drawRect(24f, 330f, 336f, 490f, Paint().apply { this.color = Color.LTGRAY })
            drawText(label, 30f, 60f, Paint().apply { this.color = Color.WHITE; textSize = 40f })
            // 画面最底下一条:外框贴屏、不裁底部时它在框内贴着下沿
            drawRect(0f, 750f, 360f, 780f, Paint().apply { this.color = color })
        }
    }

    private val apps = listOf(
        Triple("淘宝", Color.rgb(255, 80, 0), ComparisonStatus.Running),
        Triple("京东", Color.rgb(225, 37, 27), ComparisonStatus.Retrying),
        Triple("拼多多", Color.rgb(230, 0, 18), ComparisonStatus.Done),
    )

    private fun screens(n: Int, hand: Int? = null) = apps.take(n).mapIndexed { i, (label, color, status) ->
        ComparisonScreen(label, 100 + i, MutableStateFlow(frame(color, label)), MutableStateFlow(status),
            handControl = MutableStateFlow(hand == i))
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "multiscreen-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // createComposeRule 一个用例只能 setContent 一次:内容和深浅色放在状态里换
    private var hosted = false
    private var sceneDark by androidx.compose.runtime.mutableStateOf(false)
    private var scene by androidx.compose.runtime.mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})
    private var sceneKey by androidx.compose.runtime.mutableIntStateOf(0)

    private fun host(dark: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) {
        if (!hosted) {
            hosted = true
            compose.setContent {
                HuangerTheme(dark = sceneDark, reduceMotion = true) {
                    Box(Modifier.width(400.dp).height(820.dp).background(HuangerTheme.colors.bg).testTag("shot")) {
                        androidx.compose.runtime.key(sceneKey) { scene() }
                    }
                }
            }
        }
        compose.runOnIdle { sceneDark = dark; scene = content; sceneKey++ }
        compose.waitForIdle()
    }

    private fun single(name: String, dark: Boolean, pip: PipUi) {
        val f = frame(Color.rgb(255, 80, 0), "淘宝")
        host(dark) {
            AgentPip(pip, f, webContent = false, reduceMotion = true, topInset = top, bottomInset = bottom,
                onExpand = {}, onCollapse = {}, onAttention = {})
        }
        save(name)
    }

    private fun multi(name: String, dark: Boolean, n: Int, hand: Int? = null, initial: Map<Int, PipUi> = emptyMap()) {
        val s = screens(n, hand)
        host(dark) { ComparisonPips(s, top, bottom, reduceMotion = true, initial = initial) }
        save(name)
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).getBoundsInRoot().let {
        with(compose.density) { Rect(it.left.toPx(), it.top.toPx(), it.right.toPx(), it.bottom.toPx()) }
    }

    @Test fun shots() {
        for (dark in listOf(false, true)) {
            val m = if (dark) "dark" else "light"
            single("single-running-$m", dark, PipUi(visible = true))
            single("single-needs-you-$m", dark, PipUi(visible = true, mode = PipMode.NeedsYou))
            single("single-expanded-$m", dark, PipUi(visible = true, expanded = true))
            single("single-full-$m", dark, PipUi(visible = true, expanded = true, full = true))
            multi("dual-$m", dark, 2)
            multi("triple-$m", dark, 3)
            // 第二块被用户接管:和单屏「要你处理」同样的橙色呼吸光晕
            multi("triple-handcontrol-$m", dark, 3, hand = 1)
            multi("triple-expanded-$m", dark, 3, initial = mapOf(101 to PipUi(expanded = true)))
            multi("dual-full-$m", dark, 2, initial = mapOf(100 to PipUi(expanded = true, full = true)))
        }
    }

    @Test fun eachScreenFrameMatchesSingleScreenSize() {
        val f = frame(Color.rgb(255, 80, 0), "淘宝")
        host(false) {
            AgentPip(PipUi(visible = true), f, webContent = false, reduceMotion = true, topInset = top, bottomInset = bottom,
                onExpand = {}, onCollapse = {}, onAttention = {})
        }
        compose.waitForIdle()
        val one = bounds("pip-window").size
        multi("size-check", false, 2)
        val a = bounds("comparison-pip-0")
        val b = bounds("comparison-pip-1")
        // 两块都放得下时,每块和单屏收起时一样大(外框紧贴画面:高 = (宽 − 内边距) × 画面比例 + 内边距)
        assertEquals(one.width, a.width, 1.5f)
        assertEquals(one.height, a.height, 1.5f)
        val inset = with(compose.density) { 6.dp.toPx() }
        assertEquals((a.width - inset) * 780f / 360f + inset, a.height, 2f)
        assertFalse("overlap $a $b", a.overlaps(b))
    }

    @Test fun threeScreensStayApartAndInside() {
        multi("inside-check", false, 3)
        val r = (0 until 3).map { bounds("comparison-pip-$it") }
        val areaBottom = with(compose.density) { 820.dp.toPx() } - bottom
        r.forEach { assertTrue("$it", it.top >= top - 1f && it.bottom <= areaBottom + 1f) }
        for (i in r.indices) for (j in i + 1 until r.size) assertFalse("$i/$j", r[i].overlaps(r[j]))
    }

    @Test fun tapExpandsOnlyThatScreenThenFullShowsTakeover() {
        val clicked = mutableListOf<Pair<Int, PipControl.Action>>()
        val s = screens(3)
        host(false) { ComparisonPips(s, top, bottom, reduceMotion = true, onControl = { id, a -> clicked += id to a }) }
        val small = bounds("comparison-pip-1").size
        compose.onNodeWithTag("comparison-pip-1").performClick()
        compose.waitForIdle()
        val big = bounds("comparison-pip-1").size
        assertTrue("expanded $small -> $big", big.width > small.width * 1.5f)
        assertEquals(small.width, bounds("comparison-pip-0").width, 1.5f)
        // 放大的这块独占右边,其他两块挪到左边,互不压住
        val r = (0 until 3).map { bounds("comparison-pip-$it") }
        for (i in r.indices) for (j in i + 1 until r.size) assertFalse("$i/$j ${r[i]} ${r[j]}", r[i].overlaps(r[j]))
        compose.onNodeWithTag("pip-size").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("pip-operator", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("pip-hand-control").performClick()
        compose.runOnIdle { assertEquals(listOf(101 to PipControl.Action.TakeOver), clicked) }
    }

    private val Rect.size get() = androidx.compose.ui.geometry.Size(width, height)
}
