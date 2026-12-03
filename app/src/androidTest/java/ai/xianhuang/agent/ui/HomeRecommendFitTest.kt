package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.16 首页推荐面板自适应:面板高度跟内容走、不在面板里单独滚;矮屏放不下时问候区和面板整页一起上滑,
 * 整页滑到底再上拉照样拉出底 Tab。按 ChatScreen 的叠放(顶栏高 [TOP]、输入栏高 [COMPOSER])摆组件,
 * 固定密度 2.0 让 412×915dp 也放得进 1080×2400 的模拟器。截图在 files/home-recommend-fit/。组件级,不替代登录后整页验收。
 */
@RunWith(AndroidJUnit4::class)
class HomeRecommendFitTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private class Screen(val name: String, val w: Dp, val h: Dp, val dark: Boolean = false, val tabLift: Dp = 0.dp)

    private var screen by mutableStateOf(Screen("init", 360.dp, 640.dp))
    private var picked: String? = null
    private var tabs: ChatTabs? = null
    private val density = 2f

    private fun setContent(withTabs: Boolean = false) {
        tabs = if (withTabs) ChatTabs().apply { fallbackHeight = 100f * density } else null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                val s = screen
                run {
                    HuangerTheme(dark = s.dark, reduceMotion = true) {
                        val scope = rememberCoroutineScope()
                        val connection = remember(tabs) { tabs?.connection(scope, reduceMotion = { true }, hideOnFlingToTop = true) { true } }
                        Box(Modifier.size(s.w, s.h).testTag(SHOT)) {
                            HomeBackground {
                                HomeRecommendPage(
                                    null, top = TOP, bottom = COMPOSER, tabLift = { s.tabLift },
                                    listModifier = if (connection == null) Modifier else Modifier.nestedScroll(connection),
                                ) { picked = it.id }
                                // 输入栏的位置(只画个占位,看清面板和它的距离)
                                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(COMPOSER).background(Color(0x22FF8800)).testTag(COMPOSER_TAG))
                            }
                        }
                    }
                }
            }
        }
    }

    /** 同一份组合里换尺寸、主题(不整棵重建),再回到顶。 */
    private fun show(s: Screen) {
        compose.runOnIdle { screen = s }
        compose.waitForIdle()
        if (scrollMax() > 0f) { page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }; compose.waitForIdle() }
    }
    /** 不裁剪的位置(boundsInRoot 会被滚动视口裁掉,看不见的卡拿到的是空矩形)。 */
    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { n ->
        Rect(n.positionInRoot, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat()))
    }
    private fun Float.dp() = this / density
    private val page get() = compose.onNodeWithTag(HOME_RECOMMEND_PAGE_TAG)
    /** 推荐来自 StarterStore(后台下发时条数、id 都可能和内置的不同),按界面上实际画出来的卡数。 */
    private fun lastIndex(): Int = compose.onAllNodes(SemanticsMatcher("home task card") { n ->
        n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("home-task-card-") == true
    }, useUnmergedTree = true).fetchSemanticsNodes().size - 1
    private fun scrollToEnd() { page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }; compose.waitForIdle() }
    private fun scrollMax(): Float = page.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()

    private fun assertNoInnerScroll() {
        val inner = compose.onAllNodesBySemantics(hasScrollAction() and hasAnyAncestor(hasTestTag(HOME_TASK_LIST_TAG)))
        assertEquals("面板里不能再有滚动节点", 0, inner)
        assertFalse("面板本身不能滚", compose.onNodeWithTag(HOME_TASK_LIST_TAG, useUnmergedTree = true).fetchSemanticsNode().config.contains(SemanticsActions.ScrollBy))
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesBySemantics(m: SemanticsMatcher): Int =
        onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().size

    /** 面板下沿到最后一张卡下沿:只有面板内边距,不留大块空白。 */
    private fun assertPanelHugsContent() {
        val panel = bounds(HOME_TASK_LIST_TAG)
        val last = bounds(homeTaskCardTag(lastIndex()))
        val gap = (panel.bottom - last.bottom).dp()
        assertTrue("面板下沿离最后一张卡 ${gap}dp,应只有内边距", gap in 0f..12f)
    }

    @Test fun tallScreensPanelFitsContentAndStaysAboveComposer() {
        setContent()
        for (s in listOf(Screen("412x915", 412.dp, 915.dp), Screen("360x800", 360.dp, 800.dp))) {
            show(s)
            assertNoInnerScroll()
            assertPanelHugsContent()
            val panel = bounds(HOME_TASK_LIST_TAG)
            val composerTop = bounds(COMPOSER_TAG).top
            assertTrue("${s.name}: 面板下沿 ${panel.bottom.dp()} 超出可用区(输入栏顶 ${composerTop.dp()})", panel.bottom <= composerTop)
            // 内容放得下:整页不需要滚
            assertEquals("${s.name}: 放得下时整页不该有可滚距离", 0f, scrollMax())
            picked = null
            compose.onNodeWithTag(homeTaskCardTag(lastIndex())).assertIsDisplayed().performClick()
            compose.runOnIdle { assertTrue("点最后一张卡应触发选择", picked != null) }
        }
    }

    @Test fun shortScreenScrollsWholePageToLastCard() {
        setContent()
        for (lift in listOf(0.dp, 52.dp)) {
            show(Screen("360x640-lift$lift", 360.dp, 640.dp, tabLift = lift))
            assertNoInnerScroll()
            assertPanelHugsContent()
            assertTrue("矮屏用例至少要有 6 张卡", lastIndex() >= 5)
            val headerTopBefore = bounds(HOME_TASK_LIST_TAG).top
            assertTrue("矮屏放不下,整页应能滚", scrollMax() > 0f)
            scrollToEnd()
            compose.waitForIdle()
            // 整页一起往上走了(面板上沿跟着上移),不是面板里面在滚
            assertTrue("面板应随整页上移", bounds(HOME_TASK_LIST_TAG).top < headerTopBefore)
            val last = bounds(homeTaskCardTag(lastIndex()))
            val viewport = bounds(HOME_RECOMMEND_PAGE_TAG)
            assertTrue("最后一张卡下沿 ${last.bottom.dp()} 应在视口下沿 ${viewport.bottom.dp()} 以内", last.bottom <= viewport.bottom + 0.5f)
            assertTrue("最后一张卡下沿应在输入栏上方", last.bottom <= bounds(COMPOSER_TAG).top - lift.value * density + 0.5f)
            picked = null
            compose.onNodeWithTag(homeTaskCardTag(lastIndex())).assertIsDisplayed().performClick()
            compose.runOnIdle { assertTrue("点最后一张卡应触发选择", picked != null) }
        }
    }

    /** 整页先滚,滑到底再上拉才拉出 Tab;滑回顶再下拉收回。 */
    @Test fun pageScrollsFirstThenPullsTabsAtBottom() {
        setContent(withTabs = true)
        show(Screen("360x640", 360.dp, 640.dp))
        val t = tabs!!
        val panelTop = bounds(HOME_TASK_LIST_TAG).top
        // 一小段上滑:整页在滚,Tab 不动
        page.performTouchInput { swipeUp(startY = centerY + 40f, endY = centerY - 40f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals("中间段的滚动不该拉出 Tab", 0f, t.reveal)
        assertTrue("整页应已往上滚", bounds(HOME_TASK_LIST_TAG).top < panelTop)
        // 一直上拉到底再继续拉:Tab 跟着出来
        repeat(4) { page.performTouchInput { swipeUp(durationMillis = 400) }; compose.waitForIdle() }
        assertTrue("滑到底再上拉应拉出 Tab(reveal=${t.reveal})", t.reveal > 0f)
        // 回到顶再下拉:收回
        repeat(5) { page.performTouchInput { swipeDown(durationMillis = 400) }; compose.waitForIdle() }
        assertEquals("到顶下拉应收回 Tab", 0f, t.reveal)
    }

    @Test fun screenshotsLightDark() {
        setContent()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "home-recommend-fit").apply { mkdirs() }
        for (dark in listOf(false, true)) for ((name, w, h) in listOf(Triple("360x640", 360.dp, 640.dp), Triple("360x800", 360.dp, 800.dp), Triple("412x915", 412.dp, 915.dp))) {
            val theme = if (dark) "dark" else "light"
            show(Screen(name, w, h, dark))
            capture(dir, "$name-$theme")
            if (name == "360x640") {
                scrollToEnd()
                compose.waitForIdle()
                capture(dir, "$name-$theme-scrolled")
                show(Screen(name, w, h, dark, tabLift = 52.dp))
                scrollToEnd()
                compose.waitForIdle()
                capture(dir, "$name-$theme-tab-scrolled")
            }
        }
    }

    private fun capture(dir: File, name: String) {
        val bmp = compose.onNodeWithTag(SHOT).captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val SHOT = "home-fit-shot"
        const val COMPOSER_TAG = "home-fit-composer"
        /** 顶栏(状态栏 + 标题栏)和输入栏组件(上内边距 10 + 胶囊 46 + 下边距)的大致高度。 */
        val TOP = 88.dp
        val COMPOSER = 76.dp
    }
}
