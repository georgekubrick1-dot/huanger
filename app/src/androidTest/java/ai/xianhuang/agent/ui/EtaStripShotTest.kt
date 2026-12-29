package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.eta.EtaShown
import ai.xianhuang.agent.core.eta.EtaView
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 吊顶上「第 3 步/约 8 步 · 25 秒/约 1 分钟」的几种样子(0.7.3.20)。截图存 files/eta/。 */
@RunWith(AndroidJUnit4::class)
class EtaStripShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val dir get() = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "eta").apply { mkdirs() }

    private data class Scene(val step: Int, val usedMs: Long, val eta: EtaView?, val usage: String? = "111 点", val width: Int = 411, val font: Float = 1f)

    private fun shot(name: String, dark: Boolean, vararg scenes: Scene) {
        val now = System.currentTimeMillis()
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Column(Modifier.background(HuangerTheme.colors.bg).testTag("shot")) {
                    for (s in scenes) CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, s.font)) {
                        val steps = List(s.step) { StepRow(it + 1, "点击第 ${it + 1} 处", "", StepState.Ok) }
                        Column(Modifier.width(s.width.dp)) {
                            WorkPanelView(Exchange("比价", steps, ExchangeStatus.Working, live = true, startedAt = now - s.usedMs, eta = s.eta),
                                WorkPanel.Mode.Live, reduceMotion = true, usage = s.usage, stateKey = name + scenes.indexOf(s), initiallyOpen = false)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private val eta = EtaView(EtaShown(8, 60_000))
    private val running = arrayOf(Scene(0, 5_000, EtaView(null), null), Scene(0, 9_000, eta, null), Scene(3, 25_000, eta), Scene(9, 65_000, eta),
        Scene(3, 125_000, eta.copy(waiting = true)), Scene(3, 25_000, null))

    @Test fun light() = shot("01-light", false, *running)
    @Test fun dark() = shot("02-dark", true, *running)
    @Test fun narrowLargeFont() = shot("03-narrow-large-font", false, Scene(3, 25_000, eta, width = 320), Scene(3, 25_000, eta, width = 360, font = 1.3f),
        Scene(32, 925_000, EtaView(EtaShown(40, 1_200_000)), width = 320, font = 1.3f), Scene(32, 925_000, EtaView(EtaShown(40, 1_200_000)), width = 320, font = 1.6f))
}
