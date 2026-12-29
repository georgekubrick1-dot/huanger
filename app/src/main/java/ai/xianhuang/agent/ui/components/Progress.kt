package ai.xianhuang.agent.ui.components

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * App 统一的细进度条:实心轨道 + 圆头,不画 Material3 默认的末端圆点(stop indicator)和
 * 进度与轨道之间的空隙。[progress] 为 null 时是不定进度。全 App 的线性进度条都用它,
 * 不要直接用 [LinearProgressIndicator](会带出末端橙点)。
 */
@Composable
fun XhLinearProgress(
    progress: (() -> Float)?,
    modifier: Modifier = Modifier,
    color: Color = HuangerTheme.colors.accent,
    trackColor: Color = HuangerTheme.colors.greySoft,
) {
    val m = modifier.clip(CircleShape)
    if (progress != null) LinearProgressIndicator(progress = progress, modifier = m,
        color = color, trackColor = trackColor, gapSize = 0.dp, drawStopIndicator = {})
    else LinearProgressIndicator(m, color = color, trackColor = trackColor, gapSize = 0.dp)
}
