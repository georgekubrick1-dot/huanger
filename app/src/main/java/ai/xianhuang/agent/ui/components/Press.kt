package ai.xianhuang.agent.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role

/**
 * 按压水波纹只画在看得见的形状里。
 *
 * 默认的 `clickable` 波纹铺满整个节点、不认 `background(shape)`:节点没先 `clip(shape)`,
 * 或者点按区为凑够 44dp 比看得见的胶囊、圆按钮大,按下时就会冒出一块比按钮大的灰圆 / 灰方块。
 *
 * - 点按区和形状一样大:用 [shapeClickable](先裁再接点击)。
 * - 点按区比形状大:外层 [pressTarget] 接点击、不画波纹;里面那块看得见的形状用 [pressRipple] 画同一个 [MutableInteractionSource] 的波纹。
 */
fun Modifier.shapeClickable(
    shape: Shape,
    enabled: Boolean = true,
    role: Role? = null,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier = clip(shape).clickable(enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = onClick)

/** 大于看得见形状的点按区:接点击、读屏语义,不画波纹(波纹由 [pressRipple] 画在里面的形状上)。 */
fun Modifier.pressTarget(
    interaction: MutableInteractionSource,
    enabled: Boolean = true,
    role: Role? = null,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier = clickable(interaction, indication = null, enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = onClick)

/** 在看得见的形状里画 [interaction] 的按压波纹,裁在 [shape] 内。 */
fun Modifier.pressRipple(interaction: MutableInteractionSource, shape: Shape): Modifier =
    clip(shape).indication(interaction, ripple())
