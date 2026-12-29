package ai.xianhuang.agent.ui.biz

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerTheme

/**
 * 底栏晃儿头顶的情境气泡「要{xxx}，按住直接说」(规则见 [HuangerNudgeRules]、时机见 [HuangerNudgeTiming])。
 * 一行字,底部正中小尖角指向晃儿;从尖角处弹出、淡出。点它等同点晃儿。
 */
@Composable
internal fun HuangerNudgeBubble(text: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val reduceMotion = HuangerTheme.reduceMotion
    val origin = TransformOrigin(0.5f, 1f)
    AnimatedVisibility(
        visible = text != null,
        modifier = modifier,
        enter = if (reduceMotion) fadeIn(snap()) else fadeIn(tween(160)) +
            scaleIn(spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.6f, transformOrigin = origin),
        exit = if (reduceMotion) fadeOut(snap()) else fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.85f, transformOrigin = origin),
    ) {
        val last = remember { arrayOfNulls<String>(1) }
        if (text != null) last[0] = text
        BubbleBody(last[0].orEmpty(), onClick)
    }
}

@Composable
private fun BubbleBody(text: String, onClick: () -> Unit) {
    val p = SuperAgendaPalette.current
    val density = LocalDensity.current
    val cornerRadius = 14.dp
    val tailWidth = 13.dp
    val tailHeight = 7.dp
    val shape = remember(density) {
        val r = with(density) { cornerRadius.toPx() }
        val tw = with(density) { tailWidth.toPx() }
        val th = with(density) { tailHeight.toPx() }
        GenericShape { size, _ -> buildSpeechBubblePath(this, size, r, tw, th) }
    }
    Box(
        Modifier.wrapContentWidth().widthIn(max = 260.dp)
            .agendaBubbleShadow(cornerRadius, tailWidth, tailHeight, p.shadowBubble, dy = 6.dp, blur = 20.dp)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(p.aiBubbleTop, p.aiBubbleBottom)), shape)
            .drawBehind {
                val path = Path().also { buildSpeechBubblePath(it, size, cornerRadius.toPx(), tailWidth.toPx(), tailHeight.toPx()) }
                drawPath(path, p.aiBubbleBorder, style = Stroke(width = 1.25.dp.toPx(), join = StrokeJoin.Round))
            }
            .clickable(role = Role.Button, onClickLabel = "跟晃儿说", onClick = onClick)
            .padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 9.dp + tailHeight)
            .testTag("huanger-nudge-bubble"),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = SuperAgendaType.Title13.copy(fontWeight = FontWeight.SemiBold), color = p.ink, maxLines = 1)
    }
}

private fun buildSpeechBubblePath(
    path: Path,
    size: Size,
    r: Float,
    tailW: Float,
    tailH: Float,
) {
    val bodyH = (size.height - tailH).coerceAtLeast(r * 2f)
    val cr = r.coerceAtMost(minOf(size.width / 2f, bodyH / 2f))
    val cx = size.width / 2f
    val halfTail = tailW / 2f

    path.reset()
    path.moveTo(cr, 0f)
    path.lineTo(size.width - cr, 0f)
    path.arcTo(Rect(size.width - 2f * cr, 0f, size.width, 2f * cr), -90f, 90f, false)
    path.lineTo(size.width, bodyH - cr)
    path.arcTo(Rect(size.width - 2f * cr, bodyH - 2f * cr, size.width, bodyH), 0f, 90f, false)
    path.lineTo(cx + halfTail, bodyH)
    path.lineTo(cx, size.height)
    path.lineTo(cx - halfTail, bodyH)
    path.lineTo(cr, bodyH)
    path.arcTo(Rect(0f, bodyH - 2f * cr, 2f * cr, bodyH), 90f, 90f, false)
    path.lineTo(0f, cr)
    path.arcTo(Rect(0f, 0f, 2f * cr, 2f * cr), 180f, 90f, false)
    path.close()
}

private fun Modifier.agendaBubbleShadow(
    cornerRadius: Dp,
    tailWidth: Dp,
    tailHeight: Dp,
    color: Color,
    dy: Dp,
    blur: Dp,
): Modifier = drawBehind {
    if (color.alpha <= 0.001f) return@drawBehind
    val rPx = cornerRadius.toPx()
    val bodyH = (size.height - tailHeight.toPx()).coerceAtLeast(rPx * 2f)
    val androidPath = android.graphics.Path().apply {
        addRoundRect(
            android.graphics.RectF(0f, 0f, size.width, bodyH),
            rPx,
            rPx,
            android.graphics.Path.Direction.CW,
        )
        val cx = size.width / 2f
        val hw = tailWidth.toPx() / 2f
        moveTo(cx - hw, bodyH - 1f)
        lineTo(cx, size.height)
        lineTo(cx + hw, bodyH - 1f)
        close()
    }
    // 第一层: 宽柔环境投影, 托起整个气泡使其在卡片上明显浮出
    val ambientPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.TRANSPARENT
        setShadowLayer(
            blur.toPx() * 0.65f,
            0f,
            dy.toPx(),
            android.graphics.Color.argb(
                (color.alpha * 255).toInt(),
                (color.red * 255).toInt(),
                (color.green * 255).toInt(),
                (color.blue * 255).toInt(),
            ),
        )
    }
    // 第二层: 近处清晰接触影, 勾出底部与小尖角的立体边界
    val keyPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.TRANSPARENT
        setShadowLayer(
            3.5.dp.toPx(),
            0f,
            2.dp.toPx(),
            android.graphics.Color.argb(
                ((color.alpha * 0.68f).coerceAtMost(1f) * 255).toInt(),
                (color.red * 255).toInt(),
                (color.green * 255).toInt(),
                (color.blue * 255).toInt(),
            ),
        )
    }
    drawContext.canvas.nativeCanvas.drawPath(androidPath, ambientPaint)
    drawContext.canvas.nativeCanvas.drawPath(androidPath, keyPaint)
}

/**
 * 业务页上管情境气泡的那一层:放在底栏晃儿正上方。[page] 换了(或这一层被拆掉:进了二级页、回了对话页)就算重新进入。
 * [contextOf] 在要冒的那一刻才取页面上的内容。点气泡调 [onClick](由宿主新开空对话)。
 */
@Composable
internal fun HuangerNudgeHost(page: NudgePage, contextOf: () -> NudgeContext, onClick: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.runtime.key(page) {
        val relay = ai.xianhuang.agent.ui.HeldVoice.relay
        val window = androidx.compose.ui.platform.LocalWindowInfo.current
        val ime = WindowInsets.ime
        val density = LocalDensity.current
        val latestContext = androidx.compose.runtime.rememberUpdatedState(contextOf)
        var text by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val clock = android.os.SystemClock::uptimeMillis
            var enteredAt = clock()
            var shownThisVisit = false
            var shownAt = 0L
            var wasFocused = true
            while (true) {
                kotlinx.coroutines.delay(HuangerNudgeTiming.POLL_MS)
                val now = clock()
                val focused = window.isWindowFocused
                // 回到前台、弹窗收起:停留时间重新算(这次进入冒过的仍不再冒)
                if (focused && !wasFocused) enteredAt = now
                wasFocused = focused
                // 弹窗、底部弹层(各自一个窗口,本窗口失去焦点)、输入法、正在按住说话时不冒,冒着的也收起
                val blocked = !focused || ime.getBottom(density) > 0 || relay.hold.value?.pressed == true
                if (text == null) {
                    if (HuangerNudgeTiming.ready(now, enteredAt, relay.lastTouchMs, relay.pressing, blocked, shownThisVisit, HuangerNudgeClock.lastShownAt)) {
                        text = HuangerNudgeRules.text(HuangerNudgeRules.phrase(latestContext.value()))
                        shownAt = now
                        shownThisVisit = true
                        HuangerNudgeClock.lastShownAt = now
                    }
                } else if (HuangerNudgeTiming.expired(shownAt, now) || blocked) {
                    text = null
                }
            }
        }
        HuangerNudgeBubble(text, onClick = { text = null; onClick() }, modifier = modifier)
    }
}
