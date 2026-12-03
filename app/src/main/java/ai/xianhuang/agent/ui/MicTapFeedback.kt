package ai.xianhuang.agent.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import ai.xianhuang.agent.ui.theme.HuangerTheme

/** 单点录音开始/停止的短促缩放；不参与长按手势，遵守减少动效设置。 */
@Composable
internal fun Modifier.micTapFeedback(event: Int): Modifier {
    val scale = remember { Animatable(1f) }
    val reduce = HuangerTheme.reduceMotion
    LaunchedEffect(event, reduce) {
        scale.snapTo(1f)
        if (event > 0 && !reduce) {
            scale.animateTo(0.86f, tween(65))
            scale.animateTo(1f, tween(115))
        }
    }
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}
