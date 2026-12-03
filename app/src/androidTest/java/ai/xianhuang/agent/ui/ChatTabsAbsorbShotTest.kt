package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.14.2 底栏收起动效(从底栏线条起)和新上滑提示的关键帧截图:按 ChatScreen 的叠放(输入栏 → 底栏 → 光层)和顶起算法,
 * 用测试时钟一帧一帧放真实动画。组件级截图,不替代登录后整页验收。图片在 files/tabsnap-shots/。
 */
@RunWith(AndroidJUnit4::class)
class ChatTabsAbsorbShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private var dark by mutableStateOf(false)
    private lateinit var tabs: ChatTabs
    private lateinit var scope: CoroutineScope

    private fun setContent() {
        tabs = ChatTabs()
        compose.setContent {
            scope = rememberCoroutineScope()
            HuangerTheme(dark = dark, reduceMotion = false) {
                val density = LocalDensity.current
                var composerHeight by remember { mutableIntStateOf(0) }
                // 和 ChatScreen 同一套:输入栏自己垫着导航栏,底栏含导航栏,输入栏只让多出来的那段
                val inset = WindowInsets.navigationBars.getBottom(density)
                tabs.fallbackHeight = with(density) { 58.dp.toPx() } + inset
                val bar = if (tabs.barHeight > 0f) tabs.barHeight else tabs.fallbackHeight
                val lift = ((bar - inset).coerceAtLeast(0f) * tabs.reveal).toInt()
                Box(Modifier.width(375.dp).height(420.dp).testTag("shot")) {
                    HomeBackground {
                        Composer(
                            Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, -lift) }.onSizeChanged { composerHeight = it.height },
                            text = "", onText = {}, mode = ComposerMode.Idle, hasHistory = true, onSend = {}, onStop = {},
                        )
                        ChatTabBarLayer(tabs, 0, onSelect = {}, Modifier.align(Alignment.BottomCenter))
                        ChatTabsOverlay(
                            tabs, composerHeight.toFloat(), inset.toFloat(),
                            tabLiftPx = { lift.toFloat() }, barHeightPx = { bar },
                            modifier = Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, -lift) },
                        )
                    }
                }
            }
        }
    }

    private fun shot(name: String) {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "tabsnap-shots").apply { mkdirs() }
        val bitmap = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        File(dir, "$name-${if (dark) "dark" else "light"}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun absorbFromTheBarLine() {
        setContent()
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark = isDark }
            compose.waitForIdle()
            compose.runOnIdle { tabs.show(scope, reduceMotion = true) }
            compose.waitForIdle()
            shot("absorb-0-before")
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { tabs.hide(scope, fancy = true) }
            var at = 0L
            for ((ms, name) in listOf(40L to "absorb-1-start", 160L to "absorb-2-spread", 320L to "absorb-3-out", 480L to "absorb-4-edge", 620L to "absorb-5a-trace-begin", 760L to "absorb-5b-trace-sides", 980L to "absorb-5-trace", 1500L to "absorb-6-end")) {
                compose.mainClock.advanceTimeBy(ms - at); at = ms
                shot(name)
                if (name == "absorb-1-start") assertEquals("$name dark=$isDark", 1f, tabs.reveal)
            }
            assertEquals(0f, tabs.reveal)
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun pullHintNeverShowsTheBar() {
        setContent()
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark = isDark }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.runOnIdle { tabs.playHint(scope, reduceMotion = false) }
            var at = 0L
            for ((ms, name) in listOf(120L to "hint-1-start", 420L to "hint-2-peak", 4500L to "hint-3-end")) {
                compose.mainClock.advanceTimeBy(ms - at); at = ms
                shot(name)
                assertEquals(0f, tabs.reveal)
                if (name.endsWith("peak")) assertTrue(tabs.hintGlow > 0.5f)
            }
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun realtimeForRecording() {
        setContent()
        compose.mainClock.autoAdvance = false
        fun play(ms: Long) { var t = 0L; while (t < ms) { compose.mainClock.advanceTimeBy(16); Thread.sleep(16); t += 16 } }
        for (isDark in listOf(false, true, false, true)) {
            compose.runOnIdle { dark = isDark }
            compose.runOnIdle { tabs.show(scope, reduceMotion = true) }
            play(1000)
            compose.runOnIdle { tabs.hide(scope, fancy = true) }
            play(1800)
        }
        compose.mainClock.autoAdvance = true
    }
}
