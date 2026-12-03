package ai.xianhuang.agent.ui

import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme

/**
 * 语音文字输入栏 VoiceInputBar(Figma 文档卡 4603:20535,母版 4545:7980)。首页对话(ChatScreen)只有这一条输入栏:
 * 05/06 推荐态、空态、08 对话态、09 带卡片时都是它,外观只随母版的两个属性变:主题(浅/深)和「输入提示」文字。
 *
 * 母版:46 高实心胶囊(浅白 / 深 #404040,投影 #664D33 8% / 16 / y4),内边距左 20 右 8 上下 8;
 * 左边 加号 14 →(隔 20)话筒 11.8×14.1 →(隔 10)文字,文字从胶囊左边 75.8 起;右边只有 30 的发送键(空时禁用底)。
 * 母版没有的两样按原行为补在规则内:任务在跑时发送左边多一个同尺寸的停止键;多行时胶囊长高,按键留在底部。
 *
 * 只管外观和排布;输入框、按住说话、附件面板这些状态由 [Composer] 传进来。
 */
@Composable
internal fun VoiceInputBar(
    modifier: Modifier,
    /** 「输入提示」:没字、没聚焦、没在转写时显示(见 [VoiceInputBarSpec.showsHint])。 */
    hint: String,
    showHint: Boolean,
    /** 加号:null 时不显示(沙箱没就绪、任务在跑),文字仍从 75.8 起。 */
    onPlus: (() -> Unit)?,
    plusLabel: String,
    plusEnabled: Boolean,
    plusRotation: Float,
    /** 话筒上的手势(按住说话、点一下给提示);由 [Composer] 按有没有语音源给。 */
    micGesture: Modifier,
    busy: Boolean,
    canSend: Boolean,
    stopLabel: String,
    sendLabel: String,
    onStop: () -> Unit,
    onSend: () -> Unit,
    micListening: Boolean = false,
    micLevel: () -> Float = { 0f },
    micFeedback: Int = 0,
    plusRotationProvider: (() -> Float)? = null,
    /** 输入框本身(和它上面的按住说话手势层、转写中的提示)。 */
    field: @Composable BoxScope.() -> Unit,
) {
    val p = HomeComposer.palette()
    val c = HuangerTheme.colors
    // 停止、发送两个键在输入栏里的位置(Row 坐标);点在键旁边留白里的也算点到最近的那个键(见 [VoiceInputBarSpec.nearKey])
    val keys = remember { arrayOfNulls<Rect>(2) }
    val send by rememberUpdatedState(onSend)
    val stop by rememberUpdatedState(onStop)
    val sendOn by rememberUpdatedState(canSend)
    val busyNow by rememberUpdatedState(busy)
    Row(
        with(HomeComposer) { modifier.fillMaxWidth().homeBar() }
            .pointerInput(Unit) {
                val slack = VoiceInputBarSpec.KeySlack.toPx()
                awaitEachGesture {
                    // 子项(输入框、加号、键本身)接了的不管;只有落在空白里、没动、抬起的那一下才补给最近的键
                    val down = awaitFirstDown()
                    var moved = false
                    while (true) {
                        val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (!ch.pressed) {
                            if (moved || ch.isConsumed) return@awaitEachGesture
                            when (VoiceInputBarSpec.nearKey(down.position, keys[0].takeIf { busyNow }, keys[1], slack)) {
                                COMPOSER_STOP -> { ch.consume(); stop() }
                                COMPOSER_SEND -> if (sendOn) { ch.consume(); send() }
                            }
                            return@awaitEachGesture
                        }
                    }
                }
            }
            .heightIn(min = HomeComposer.Height)
            .padding(start = HomeComposer.PadStart, end = HomeComposer.PadEnd, top = HomeComposer.PadVertical, bottom = HomeComposer.PadVertical),
        // 所有子项都是 30 高:单行时竖向居中,多行时加号、话筒和按键留在底部
        verticalAlignment = Alignment.Bottom,
    ) {
        // 加号 14,右边隔 20 是话筒(格子宽 34)
        Box(
            Modifier.size(VoiceInputBarSpec.PlusSlot, HomeComposer.Send)
                .then(if (onPlus != null) Modifier.clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                    enabled = plusEnabled, onClickLabel = plusLabel, onClick = onPlus,
                ) else Modifier),
            contentAlignment = Alignment.CenterStart,
        ) { if (onPlus != null) HomeComposer.Plus(p.plus, plusRotation, rotationProvider = plusRotationProvider) }
        // 话筒:独立的键,始终在(母版没有聚焦变体),右边隔 10 是文字;应用商店精简包没有语音输入,不显示
        if (!ai.xianhuang.agent.BuildConfig.STORE) Box(
            Modifier.size(VoiceInputBarSpec.MicSlot, HomeComposer.Send).testTag(VoiceInputBarSpec.MIC_TAG).then(micGesture),
            contentAlignment = Alignment.CenterStart,
        ) {
            val reduce = HuangerTheme.reduceMotion
            val ringsPhase = rememberVoiceMicPhase(micListening && !reduce, micLevel)
            val currentMicLevel by rememberUpdatedState(micLevel)
            Box(Modifier.testTag(if (micListening) "composer-mic-on" else "composer-mic-off")
                .micTapFeedback(micFeedback)
                .drawBehind {
                    if (micListening) {
                        val rings = VoiceMicRings.live(currentMicLevel(), ringsPhase.value, reduce)
                        drawCircle(VoiceMicRings.Color, radius = rings.outer.toPx() / 2, alpha = rings.outerAlpha)
                        drawCircle(VoiceMicRings.Color, radius = rings.inner.toPx() / 2, alpha = rings.innerAlpha)
                    }
                }) {
                HomeComposer.Mic(if (micListening) VoiceMicRings.Color else p.mic)
            }
        }
        Box(Modifier.weight(1f).heightIn(min = HomeComposer.Send).padding(end = 4.dp), contentAlignment = Alignment.CenterStart) {
            if (showHint) Text(hint, Modifier.testTag(VoiceInputBarSpec.HINT_TAG), style = HomeComposer.Hint, color = p.hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            field()
        }
        // 任务在跑时停止和发送两个键都一直在、位置固定:没写字时发送是灰的、点不了,
        // 不因输入框清空就把发送去掉——那样停止会右移到发送原来的位置,连点两下发送第二下就点中停止(#32)。
        if (busy) {
            Box(
                Modifier.size(HomeComposer.Send).onPlaced { keys[0] = it.boundsInParent() }.testTag(COMPOSER_STOP).background(c.ink, CircleShape).clip(CircleShape)
                    .clickable(onClickLabel = stopLabel, role = Role.Button, onClick = onStop)
                    .semantics { contentDescription = stopLabel },
                contentAlignment = Alignment.Center,
            ) { Icon(HuangerIcons.Stop, null, Modifier.size(20.dp), tint = c.bg) }
            Spacer(Modifier.width(6.dp))
        }
        Box(
            Modifier.size(HomeComposer.Send).onPlaced { keys[1] = it.boundsInParent() }.testTag(COMPOSER_SEND)
                .background(if (canSend) c.accent else p.sendIdle, CircleShape).clip(CircleShape)
                .clickable(enabled = canSend, onClickLabel = sendLabel, role = Role.Button, onClick = onSend)
                .semantics { contentDescription = sendLabel },
            contentAlignment = Alignment.Center,
        ) { HomeComposer.SendArrow(if (canSend) c.onAccent else p.arrowIdle) }
    }
}

/** [VoiceInputBar] 的几何和显示规则(纯逻辑,单测覆盖)。 */
internal object VoiceInputBarSpec {
    /** 加号 14 + 到话筒的 20。 */
    val PlusSlot: Dp = 34.dp
    /** 话筒 11.77 + 到文字的 10。 */
    val MicSlot: Dp = 21.77.dp
    /** 胶囊高 46,左内边距 20(与 [HomeComposer] 同值;这里单列,纯逻辑测试不必加载画路径的 HomeComposer)。 */
    val Height: Dp = 46.dp
    val PadStart: Dp = 20.dp
    /** 文字起点:左内边距 20 + 加号格 34 + 话筒格 21.77 = 75.77(母版 75.8)。 */
    val TextStart: Dp get() = PadStart + PlusSlot + MicSlot
    const val MIC_TAG = "composer-mic"
    const val HINT_TAG = "composer-hint"

    /** 「输入提示」只在没字、没聚焦、没在转写时显示:一聚焦(光标出来、键盘弹起)就立刻藏起来。 */
    fun showsHint(text: String, focused: Boolean, converting: Boolean): Boolean = text.isEmpty() && !focused && !converting

    /**
     * 键旁边多算的点按范围。键只有 30 大,输入栏上下各留 8、右边留 8;vivo Y37(0.6.14 中间包)上点在发送键上沿外一两个像素
     * 什么也不发生,要弹起键盘、键挪到屏幕中间点正了才发出去。落在这圈留白里的点按算点到最近的键。
     */
    val KeySlack: Dp = 10.dp

    /**
     * [at] 落在哪个键的扩大范围里(键各向外扩 [slack]);两个都够得着时取中心更近的那个。[stop] 为 null 表示没有停止键。
     * 都不在时为 null。坐标都在输入栏(Row)里。
     */
    fun nearKey(at: Offset, stop: Rect?, send: Rect?, slack: Float): String? {
        fun dist(r: Rect) = (r.center - at).getDistance()
        return listOfNotNull(stop?.let { COMPOSER_STOP to it }, send?.let { COMPOSER_SEND to it })
            .filter { (_, r) -> r.inflate(slack).contains(at) }
            .minByOrNull { (_, r) -> dist(r) }?.first
    }

    /** 右边的键,从左到右:在跑时停止 + 发送,否则只有发送;右边不再有话筒。 */
    fun trailing(busy: Boolean): List<String> = if (busy) listOf(COMPOSER_STOP, COMPOSER_SEND) else listOf(COMPOSER_SEND)
}
