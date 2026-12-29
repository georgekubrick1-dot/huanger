package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.components.BarIconButton
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 吊顶(顶部「工作进度」区)对照定稿 5a96a255(收起、展开并排)的预览截图。和对话页同样的摆法:
 * 页面底和壁纸([HomeBackground])、下面一段正文(时间 + 用户气泡)、上面盖着顶栏(头像 + 状态)和吊顶,
 * 吊顶展开时整块底由放标题区的那一列画([ceilingBlock])。收起、展开 × 深色、浅色各一张,
 * 写到外部文件目录 work-panel-shots/(adb pull 出来人工看)。不跑真机任务。
 */
@RunWith(AndroidJUnit4::class)
class WorkPanelShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val now = System.currentTimeMillis()
    private val ex = Exchange(
        "用支付宝给本机充 50 元话费",
        listOf(
            StepRow(1, "看了支付宝", "", StepState.Ok, reason = "我先打开支付宝，找到话费充值的入口看一下", at = now - 60_000),
            StepRow(2, "提交50元话费订单", "", StepState.Ok, at = now - 40_000),
            StepRow(3, "号码和50元面额都核对上了，我点50元", "", StepState.Ok, at = now - 20_000),
            StepRow(4, "我这就用支付宝给本机（159 8882 8034）再充50元话费", "", StepState.Run, at = now - 5_000),
        ),
        ExchangeStatus.Working, live = true, runId = "run-1",
        startedAt = now - 900_000,
    )

    /** [wide]:折叠屏展开时的宽度(693dp)。测试机没这么宽,把密度调小放进去,壁纸和界面的比例跟真的一样。 */
    private fun shot(name: String, open: Boolean, dark: Boolean, wide: Boolean = false) {
        compose.setContent {
            val real = LocalDensity.current
            val width = if (wide) 693.dp else 400.dp
            val screen = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
            val density = if (wide) androidx.compose.ui.unit.Density(real.density * screen / 693f, 1f) else real
            androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides density) {
            HuangerTheme(dark = dark, reduceMotion = true) {
                val p = ChatPalette.current
                var topHeight by remember { mutableIntStateOf(0) }
                var titleHeight by remember { mutableIntStateOf(0) }
                var ceilingOpen by remember { mutableStateOf(false) }
                Box(Modifier.width(width).height(560.dp).testTag("shot")) {
                    HomeBackground {
                        // 正文:和对话页一样从吊顶下沿往下 4 开始
                        Column(
                            Modifier.fillMaxWidth().padding(top = with(density) { topHeight.toDp() } + 4.dp, start = 16.dp, end = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("15:03", color = p.ink3, style = ChatText.Status)
                            Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Box(Modifier.align(Alignment.CenterEnd)) { UserBubble("帮我点一杯7块9的，茶百道杨枝甘露。", null) }
                            }
                        }
                        Column(Modifier.onSizeChanged { topHeight = it.height }.ceilingBlock(ceilingOpen, titleHeight.toFloat())) {
                            Box(Modifier.onSizeChanged { titleHeight = it.height }) {
                                TopBar(
                                    ChatCopy.APP_TITLE, left = HuangerIcons.Menu, leftLabel = "菜单", background = Color.Transparent,
                                    iconTint = p.ink, titleContent = { ChatTitle("等你处理", ChatCopy.Tone.Warn, p) },
                                    right = {
                                        Row {
                                            BarIconButton(HuangerIcons.Mute, "朗读", {}, tint = p.ink)
                                            BarIconButton(HuangerIcons.History, "历史", {}, tint = p.ink)
                                        }
                                    },
                                )
                            }
                            WorkPanelView(
                                ex, WorkPanel.Mode.Live, reduceMotion = true, usage = "111 点", title = "充话费",
                                stateKey = name, initiallyOpen = open, onExpandedChange = { ceilingOpen = it },
                            )
                        }
                    }
                }
            }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "work-panel-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun collapsedDark() = shot("collapsed-dark", open = false, dark = true)

    @Test fun expandedDark() = shot("expanded-dark", open = true, dark = true)

    @Test fun collapsedLight() = shot("collapsed-light", open = false, dark = false)

    @Test fun expandedLight() = shot("expanded-light", open = true, dark = false)

    @Test fun expandedDarkFold() = shot("expanded-dark-fold", open = true, dark = true, wide = true)

    @Test fun expandedLightFold() = shot("expanded-light-fold", open = true, dark = false, wide = true)
}
