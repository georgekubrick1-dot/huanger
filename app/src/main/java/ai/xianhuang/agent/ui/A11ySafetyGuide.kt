package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * 首次开无障碍时的说明(0.7.0.1):原来那段长文字换成三张线条插画——只在副屏干活、付款一定交给你、随时一键停下,
 * 最后一句「你可以随时在系统设置里关掉这项权限，晃儿会立刻停止」。
 * 插画用 1.5 宽圆头线条,墨色加一笔品牌色,和侧栏图标同一套画法;深浅色跟主题走。
 */
@Composable
fun A11ySafetyGuide(modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    Column(modifier.fillMaxWidth().testTag("a11y-safety-guide"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.safety_guide_title), style = HuangerType.Caption, color = c.ink)
        GuidePanel(GuideArt.SideScreen, stringResource(R.string.safety_guide_1), stringResource(R.string.safety_guide_1_sub))
        GuidePanel(GuideArt.Payment, stringResource(R.string.safety_guide_2), stringResource(R.string.safety_guide_2_sub))
        GuidePanel(GuideArt.Stop, stringResource(R.string.safety_guide_3), stringResource(R.string.safety_guide_3_sub))
        Text(stringResource(R.string.safety_guide_foot), style = HuangerType.Hint, color = c.ink2, modifier = Modifier.testTag("a11y-guide-foot"))
    }
}

enum class GuideArt { SideScreen, Payment, Stop }

@Composable
private fun GuidePanel(art: GuideArt, title: String, sub: String) {
    val c = HuangerTheme.colors
    Row(
        Modifier.fillMaxWidth().background(c.fill, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp).testTag("a11y-guide-${art.name}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(64.dp).background(c.surface, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            GuideIllustration(art, Modifier.size(52.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = HuangerType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.ink)
            Text(sub, Modifier.padding(top = 2.dp), style = HuangerType.Hint, color = c.ink2)
        }
    }
}

/** 48×48 画布上的线条插画。 */
@Composable
fun GuideIllustration(art: GuideArt, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    val ink = c.ink2
    val brand = c.accent
    Canvas(modifier) {
        val k = size.minDimension / 48f
        scale(k, k, pivot = Offset.Zero) { drawGuide(art, ink, brand) }
    }
}

private fun p(d: String) = PathParser().parsePathString(d).toPath()

private object GuidePaths {
    // 付款:手机上的键盘点阵与一只伸过来的手指
    val finger = p("M33 44V35.5C33 34.1 34.1 33 35.5 33C36.9 33 38 34.1 38 35.5V31.5C38 30.1 39.1 29 40.5 29C41.9 29 43 30.1 43 31.5V44")
}

private fun DrawScope.drawGuide(art: GuideArt, ink: Color, brand: Color) {
    val s = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val dashed = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 3f)))
    when (art) {
        GuideArt.SideScreen -> {
            // 你的主屏(实线)和后面晃儿自己的副屏(虚线,品牌色),副屏上有一个点按
            drawRoundRect(brand, Offset(22f, 4f), Size(20f, 34f), CornerRadius(3f), style = dashed)
            drawCircle(brand, 2.5f, Offset(32f, 21f), style = s)
            drawRoundRect(ink, Offset(6f, 10f), Size(20f, 34f), CornerRadius(3f), style = s)
            drawLine(ink, Offset(13f, 40f), Offset(19f, 40f), strokeWidth = 1.5f, cap = StrokeCap.Round)
        }
        GuideArt.Payment -> {
            // 手机上的支付键盘(九个点),由用户的手指来按;顶上是一把锁
            drawRoundRect(ink, Offset(6f, 4f), Size(24f, 40f), CornerRadius(3f), style = s)
            drawRoundRect(brand, Offset(13f, 9f), Size(10f, 7f), CornerRadius(1.5f), style = s)
            drawArc(brand, 180f, 180f, false, Offset(15f, 6f), Size(6f, 6f), style = s)
            for (r in 0 until 3) for (col in 0 until 3) drawCircle(ink, 1.2f, Offset(12f + col * 6f, 23f + r * 5.5f))
            drawPath(GuidePaths.finger, brand, style = s)
        }
        GuideArt.Stop -> {
            // 通知栏一条通知,右边是停止按钮(圆圈里一个方块)
            drawRoundRect(ink, Offset(4f, 12f), Size(40f, 16f), CornerRadius(4f), style = s)
            drawLine(ink, Offset(9f, 18f), Offset(24f, 18f), strokeWidth = 1.5f, cap = StrokeCap.Round)
            drawLine(ink, Offset(9f, 22.5f), Offset(19f, 22.5f), strokeWidth = 1.5f, cap = StrokeCap.Round)
            drawCircle(brand, 5f, Offset(36f, 20f), style = s)
            drawRoundRect(brand, Offset(34f, 18f), Size(4f, 4f), CornerRadius(0.5f))
            // 下面一枚胶囊,长按也能停
            drawRoundRect(ink, Offset(14f, 34f), Size(20f, 8f), CornerRadius(4f), style = s)
            drawCircle(brand, 1.6f, Offset(19f, 38f))
        }
    }
}
