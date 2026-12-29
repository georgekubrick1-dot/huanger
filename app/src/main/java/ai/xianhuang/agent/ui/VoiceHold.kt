package ai.xianhuang.agent.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.GlassBackdrop
import ai.xianhuang.agent.ui.components.GlassBar
import ai.xianhuang.agent.ui.components.GlassBlurSupported
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.floatShadow
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.voice.HoldToTalk
import ai.xianhuang.agent.voice.SpeechEngineSpec
import ai.xianhuang.agent.voice.SpeechFailure
import ai.xianhuang.agent.voice.VoiceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * 对话输入栏的按住说话:松开直接发出,按着上滑进取消区(变红)松开就不要了,滑回来又恢复发送。
 * 输入框上的手势([holdToTalk])、按住时整条变蓝的输入栏([VoiceBarCover])、
 * 输入栏上方的「在听」卡片和「松开发送,上滑取消」提示、没听清之类的轻提示([VoiceFloat])、
 * 松开后等识别结果时输入框里的「识别完就发出…」([VoiceSending])、
 * 「还不能语音输入」和录音权限的说明([VoiceSheetHost])。状态都在 [HoldToTalk] 里,这里只管画和接线。
 */

/** 按住约这么久(毫秒)才开始听;不到就是点一下打字。 */
private const val HOLD_MS = 300L

/** 从手指按下算,不到这么久(毫秒)松开就当误触、没听清。 */
private const val MIN_TOTAL_MS = 500L

/** 一次最多听这么久;最后 [COUNTDOWN_MS] 卡片右下角倒数。 */
private const val MAX_MS = 60_000L
private const val COUNTDOWN_MS = 10_000L

/** 手指往上滑过这么多就进了取消区(「松开 取消」);滑回来不到这么多又恢复「松开 发送」。 */
private val CancelLift = 80.dp

/** 底部弹层:哪种说明。 */
internal sealed interface VoiceSheet {
    data object Permission : VoiceSheet
    /** 已经允许录音,识别服务仍说没有权限或录音出错:说明系统的麦克风总开关和权限管理,或被别的应用占用。 */
    data object MicBlocked : VoiceSheet
    data class Unavailable(val why: SpeechEngineSpec.Why) : VoiceSheet
}

/** 按住说话时界面上要的文字;不碰界面,单测直接测。 */
internal object VoiceCopy {
    /** 卡片顶上的小标签:用的是哪个转文字。 */
    fun engine(spec: SpeechEngineSpec): String = when (spec) {
        is SpeechEngineSpec.Doubao -> tr(R.string.speech_doubao_model)
        is SpeechEngineSpec.System -> tr(if (spec.onDevice) R.string.voice_engine_phone_offline else R.string.voice_engine_phone)
        is SpeechEngineSpec.Provider -> spec.model
        SpeechEngineSpec.Huanger -> "闲晃语音"
        is SpeechEngineSpec.Unavailable -> ""
    }

    /** 失败时输入栏上方那一句;权限、引擎用不了平时走说明弹层,这里只给一句标题兜底。 */
    fun failure(why: SpeechFailure): String = when (why) {
        SpeechFailure.Busy -> tr(R.string.voice_busy)
        SpeechFailure.Network -> tr(R.string.voice_network)
        SpeechFailure.MicUnavailable, SpeechFailure.AudioError -> tr(R.string.voice_mic_unavailable)
        // 服务商的错沿用模型出错时的说法(额度、Key、找不到模型……)
        is SpeechFailure.Provider -> tr(R.string.voice_provider_failed, why.error.message.orEmpty())
        SpeechFailure.NoPermission -> tr(R.string.voice_permission_title)
        is SpeechFailure.Unavailable -> tr(R.string.voice_unavailable_title)
    }

    val NO_MATCH get() = tr(R.string.voice_no_match)

    fun unavailable(why: SpeechEngineSpec.Why): String = when (why) {
        SpeechEngineSpec.Why.DoubaoNotConfigured -> tr(R.string.speech_doubao_missing)
        SpeechEngineSpec.Why.NoSystemNoModel -> tr(R.string.voice_unavailable_no_engine)
        SpeechEngineSpec.Why.SystemGone -> tr(R.string.voice_unavailable_system_gone)
        SpeechEngineSpec.Why.SystemNoResponse -> tr(R.string.voice_unavailable_system_silent)
        SpeechEngineSpec.Why.SystemFailed -> tr(R.string.voice_unavailable_system_failed)
        SpeechEngineSpec.Why.ProviderGone -> tr(R.string.voice_unavailable_provider_gone)
        SpeechEngineSpec.Why.Off -> tr(R.string.voice_unavailable_off)
        SpeechEngineSpec.Why.SignedOut -> "登录闲晃账号后才能语音输入"
    }

    /** 最后十秒的倒数;还早时为 null。 */
    fun countdown(elapsedMs: Long): String? {
        val left = MAX_MS - elapsedMs
        if (left > COUNTDOWN_MS) return null
        return tr(R.string.voice_left, ((left + 999) / 1000).toInt().coerceAtLeast(0))
    }
}

/** 录音权限被拒过的记号:系统不再弹框时(拒过、也不该再解释)改弹说明,按钮直达 App 的权限页。 */
internal object MicPermission {
    private const val PREFS = "voice_input"
    private const val DENIED = "mic_denied"

    fun denied(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(DENIED, false)

    fun record(context: Context, granted: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DENIED, !granted).apply()
}

/**
 * 录音权限这一关(输入栏按住说话、卡片输入框的话筒共用):有权限时 [ensure] 返回 true;
 * 没有时第一次弹系统框(允许后调 [ensure] 给的 onGranted),拒过且系统不再弹框、或不在 Activity 里(悬浮胶囊的浮层)
 * 时调 [onBlocked] 由界面说明;系统框里拒绝调 [onDenied]。
 */
@Stable
internal class MicGate(private val context: Context) {
    internal var launcher: ((String) -> Unit)? = null
    internal var onBlocked: () -> Unit = {}
    internal var onDenied: () -> Unit = {}
    private var pending: (() -> Unit)? = null

    fun granted(): Boolean = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun ensure(onGranted: (() -> Unit)? = null): Boolean {
        if (granted()) return true
        val activity = context.findActivity()
        val ask = launcher
        val blocked = ask == null || (MicPermission.denied(context) && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO))
        if (blocked || ask == null) onBlocked() else {
            pending = onGranted
            ask(Manifest.permission.RECORD_AUDIO)
        }
        return false
    }

    internal fun result(granted: Boolean) {
        MicPermission.record(context, granted)
        val next = pending
        pending = null
        if (granted) next?.invoke() else onDenied()
    }
}

/** 界面要的那一份 [MicGate];不在能弹系统权限框的地方(没有 ActivityResultRegistryOwner)时只会走 onBlocked。 */
@Composable
internal fun rememberMicGate(onBlocked: () -> Unit, onDenied: () -> Unit = {}): MicGate {
    val context = LocalContext.current
    val gate = remember(context) { MicGate(context) }
    gate.onBlocked = onBlocked
    gate.onDenied = onDenied
    if (androidx.activity.compose.LocalActivityResultRegistryOwner.current != null) {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> gate.result(granted) }
        gate.launcher = { launcher.launch(it) }
    } else gate.launcher = null
    return gate
}

/**
 * 输入栏一次按住说话的界面状态:手指是不是还按着([holding])、卡片上的引擎标签、弹层和轻提示。
 * 开会话、转事件、收尾都交给 [hold]。
 */
internal fun voiceDrop(screen: Offset, distancePx: Float, thresholdPx: Float, editBounds: Rect?): HoldToTalk.Destination = when {
    editBounds?.contains(screen) == true -> HoldToTalk.Destination.Edit
    distancePx <= thresholdPx -> HoldToTalk.Destination.Send
    else -> HoldToTalk.Destination.Cancel
}

@Stable
internal class VoiceHold(private val voice: VoiceSource, private val scope: CoroutineScope) {
    // 「太短」按手指按下算不到半秒:开始听时已经按了 HOLD_MS,状态机只再数剩下的
    val hold = HoldToTalk(clock = SystemClock::elapsedRealtime, maxMs = MAX_MS, minMs = MIN_TOTAL_MS - HOLD_MS)

    /** 长按开始以后手指还没离开。 */
    var holding by mutableStateOf(false)
        private set
    var engine by mutableStateOf("")
        private set
    var sheet by mutableStateOf<VoiceSheet?>(null)
    var toast by mutableStateOf<String?>(null)

    /** 有录音权限时返回 true;没有时去要(或弹说明)并返回 false,这一次不开始。由界面装上(要 Activity)。 */
    internal var ensureMic: () -> Boolean = { true }
    internal var haptic: () -> Unit = {}
    internal var regionHaptic: () -> Unit = {}
    internal var editBounds: Rect? = null
    private var collector: Job? = null
    // Converting 不携带落点；只为等待文案保留松开时的选择，不参与发送或取消。
    var waitingDestination by mutableStateOf(HoldToTalk.Destination.Send)
        private set

    fun move(screen: Offset, distancePx: Float, thresholdPx: Float) {
        if (!holding) return
        val target = voiceDrop(screen, distancePx, thresholdPx, editBounds)
        val previous = (hold.state.value as? HoldToTalk.State.Listening)?.destination ?: return
        hold.aim(target)
        waitingDestination = (hold.state.value as? HoldToTalk.State.Listening)?.destination ?: waitingDestination
        if (target != previous) regionHaptic()
    }

    /**
     * 长按到时:先看能不能用、有没有权限,都行才开始听。
     * 上一段松开后还在转(服务商卡住、或自带识别在收尾)也可以重新按:上一段不要了,由 [HoldToTalk.press] 取消。
     */
    fun begin() {
        if (holding) return
        toast = null
        editBounds = null
        waitingDestination = HoldToTalk.Destination.Send
        hold.reset()
        val spec = voice.spec()
        if (spec is SpeechEngineSpec.Unavailable) {
            sheet = VoiceSheet.Unavailable(spec.why)
            return
        }
        if (!ensureMic()) return
        haptic()
        val session = voice.start()
        engine = VoiceCopy.engine(spec)
        hold.press(session)
        holding = true
        collector?.cancel()
        collector = scope.launch { session.events.collect { hold.onEvent(it) } }
    }

    fun drag(upPx: Float, thresholdPx: Float) {
        if (holding) hold.drag(upPx, thresholdPx)
    }

    /** 手指离开:交给状态机(在取消区就丢掉、太短当没听清,否则收尾,识别完由界面发出)。 */
    fun end() {
        if (!holding) return
        waitingDestination = (hold.state.value as? HoldToTalk.State.Listening)?.destination ?: waitingDestination
        holding = false
        hold.release()
    }

    /** 手势被打断、离开页面、转屏、App 到后台:这一段不要了。 */
    fun abort() {
        holding = false
        hold.dispose()
        collector?.cancel()
        collector = null
    }
}

private val IdleState = MutableStateFlow<HoldToTalk.State>(HoldToTalk.State.Idle)

/**
 * 输入栏要的那一份 [VoiceHold];没有 [voice] 或用户在设置里选了「不用」时为 null(输入框只能打字)。
 * 松开后识别出的字交给 [onSend] 直接发出;没认出字、出错时不调,只提示。
 */
@Composable
internal fun rememberVoiceHold(voice: VoiceSource?, onEdit: (String) -> Unit = {}, onSend: (String) -> Unit): VoiceHold? {
    val off = remember(voice) {
        val spec = voice?.spec()
        voice == null || (spec is SpeechEngineSpec.Unavailable && spec.why == SpeechEngineSpec.Why.Off)
    }
    val scope = rememberCoroutineScope()
    val vh = remember(voice, off) { if (off || voice == null) null else VoiceHold(voice, scope) } ?: return null
    val hapticContext = androidx.compose.ui.platform.LocalContext.current
    // 第一次按住才要权限;拒过且系统不再弹框时,改成说明 + 去系统设置
    val gate = rememberMicGate(onBlocked = { vh.sheet = VoiceSheet.Permission })
    // 长按开始、滑进滑出取消/编辑区域也走独立震动：系统「触感反馈」关闭时同样有震感（与单点一致）。
    vh.haptic = { MicVibration.click(hapticContext) }
    vh.regionHaptic = { MicVibration.region(hapticContext) }
    vh.ensureMic = { gate.ensure() }
    val state by vh.hold.state.collectAsState()
    LaunchedEffect(state) {
        when (val s = state) {
            is HoldToTalk.State.Done -> {
                // 状态机只在认出了字时给 Done(空的是没听清),这里再挡一次:不发空消息
                if (s.text.isNotBlank()) {
                    if (s.destination == HoldToTalk.Destination.Edit) onEdit(s.text) else onSend(s.text)
                } else vh.toast = VoiceCopy.NO_MATCH
                vh.hold.reset()
            }
            is HoldToTalk.State.Problem -> {
                when (val why = s.why) {
                    null -> vh.toast = VoiceCopy.NO_MATCH
                    is SpeechFailure.Unavailable -> vh.sheet = VoiceSheet.Unavailable(why.why)
                    // 录音权限还没给:照旧弹系统框或「去设置」。已经给了仍报没有权限,或识别服务报录音出错:
                    // 另弹说明(系统的麦克风总开关、权限管理)。麦克风起不来的其他情况照旧提示可能被占用
                    SpeechFailure.NoPermission -> if (vh.ensureMic()) vh.sheet = VoiceSheet.MicBlocked
                    SpeechFailure.AudioError -> vh.sheet = VoiceSheet.MicBlocked
                    else -> vh.toast = VoiceCopy.failure(why)
                }
                vh.hold.reset()
            }
            else -> Unit
        }
    }
    // 按着时由界面推着走:计时、到 60 秒收尾(录音到点自己停,不收尾字就丢了)
    val listening = state is HoldToTalk.State.Listening
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 按住说话立即打断朗读
    LaunchedEffect(listening) { if (listening) ai.xianhuang.agent.voice.ReadAloud.get(ctx).stop() }
    LaunchedEffect(listening) {
        while (listening) {
            delay(100)
            vh.hold.tick()
        }
    }
    LaunchedEffect(vh.toast) {
        val t = vh.toast ?: return@LaunchedEffect
        delay(if (t == VoiceCopy.NO_MATCH) 2_000 else 3_500)
        vh.toast = null
    }
    // 离开页面、转屏、App 到后台:丢掉正在说的这一段
    LifecycleStartEffect(vh) { onStopOrDispose { vh.abort() } }
    return vh
}

/**
 * 接住从业务页带过来的按住(按住底栏晃儿,见 [HeldVoiceRelay]):对话页输入栏一出来就开始听,
 * 手指后面的移动、松开照输入栏上按住说话一样处理(上滑取消、松开发送)。没有语音输入时调 [onNoVoice]。
 * 不能用(没选转文字、没权限)时 [VoiceHold.begin] 照旧弹说明或要权限,这一次不听。
 */
@Composable
internal fun PickUpHeldVoice(vh: VoiceHold?, relay: HeldVoiceRelay = HeldVoice.relay, onNoVoice: () -> Unit) {
    val threshold = with(LocalDensity.current) { CancelLift.toPx() }
    val noVoice by rememberUpdatedState(onNoVoice)
    LaunchedEffect(vh, relay) {
        relay.hold.collect { h ->
            if (h == null) return@collect
            when (HeldVoiceRelay.step(h)) {
                HeldVoiceRelay.Step.Drop -> relay.clear(h.seq)
                HeldVoiceRelay.Step.Start -> {
                    if (vh == null) { relay.clear(h.seq); noVoice() }
                    else {
                        vh.begin()
                        if (vh.holding) relay.started(h.seq) else relay.clear(h.seq)
                    }
                }
                HeldVoiceRelay.Step.Move -> vh?.move(h.at, (h.at - h.down).getDistance(), threshold)
                HeldVoiceRelay.Step.Release -> { vh?.end(); relay.clear(h.seq) }
                HeldVoiceRelay.Step.Abort -> { vh?.abort(); relay.clear(h.seq) }
            }
        }
    }
}

/** [vh] 此刻的状态;没有 [vh] 时一直是平时。 */
@Composable
internal fun voiceState(vh: VoiceHold?): HoldToTalk.State = (vh?.hold?.state ?: IdleState).collectAsState().value

/** 手指已经离开、在等识别结果；Edit 只填草稿，Send 识别完发送。 */
internal fun voiceSending(vh: VoiceHold?, state: HoldToTalk.State): Boolean =
    vh != null && !vh.holding && (state is HoldToTalk.State.Converting || state is HoldToTalk.State.Listening)

internal fun voiceWaitingCopy(destination: HoldToTalk.Destination): Int =
    if (destination == HoldToTalk.Destination.Edit) R.string.voice_editing else R.string.voice_sending

/**
 * 盖在没聚焦的输入框上的手势:点一下照旧打字([onTap] 聚焦弹键盘),按住约 0.3 秒开始听,
 * 按着往上滑过 [CancelLift] 进取消区,滑回来恢复发送;松开交给状态机。
 */
@Composable
internal fun Modifier.holdToTalk(vh: VoiceHold, beforeHold: () -> Unit = {}, onTap: () -> Unit): Modifier {
    val tap by rememberUpdatedState(onTap)
    val prepareHold by rememberUpdatedState(beforeHold)
    val threshold = with(LocalDensity.current) { CancelLift.toPx() }
    val coordinates = remember(vh) { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { coordinates[0] = it }.pointerInput(vh, threshold) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            // true:点一下;false:手指动了或没了,不算我们的;null:按满了,开始听
            val tapped = withTimeoutOrNull<Boolean>(HOLD_MS) {
                var result: Boolean? = null
                while (result == null) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    result = when {
                        ch == null -> false
                        !ch.pressed -> { ch.consume(); true }
                        (ch.position - down.position).getDistance() > viewConfiguration.touchSlop -> false
                        else -> null
                    }
                }
                result
            }
            when (tapped) {
                true -> { tap(); return@awaitEachGesture }
                false -> return@awaitEachGesture
                null -> Unit
            }
            prepareHold()
            vh.begin()
            if (!vh.holding) return@awaitEachGesture
            var ended = false
            try {
                while (true) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (ch == null) { vh.abort(); ended = true; break }
                    val layout = coordinates[0]
                    if (layout != null && layout.isAttached) {
                        vh.move(layout.localToScreen(ch.position), (ch.position - down.position).getDistance(), threshold)
                    }
                    ch.consume()
                    if (!ch.pressed) {
                        ended = true
                        vh.end()
                        break
                    }
                }
            } finally {
                if (!ended) vh.abort()
            }
        }
    }
}

/**
 * 按住时覆盖输入栏，只显示波形；文字提示放在上方。
 * 发送：品牌橙 → 紫 → 蓝（主题图表里的三色）缓缓流动，从中间往两边一圈圈荡开声波，声音越大波越亮；
 * 编辑：琥珀 → 橙的暖色流动；取消：玫红，流动和声波都停下、波形放平。关了动画时只有静止的渐变。
 */
@Composable
internal fun VoiceBarCover(vh: VoiceHold, state: HoldToTalk.State, reduceMotion: Boolean, modifier: Modifier = Modifier) {
    val s = state as? HoldToTalk.State.Listening
    if (!vh.holding || s == null) return
    val mode = voiceMode(s)
    val tones = voiceTones(mode)
    val loud by animateFloatAsState(if (mode == VoiceMode.Cancel) 0f else s.level.coerceIn(0f, 1f), if (reduceMotion) snap() else tween(75), label = "bar-loud")
    val motion = voiceMotion(running = !reduceMotion && mode != VoiceMode.Cancel, level = { loud })
    Row(
        modifier.voiceFlow(tones, motion, { loud }).testTag("voice-bar").padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VoiceWave(s.level, flat = s.cancelArmed, reduceMotion = reduceMotion, color = HuangerTheme.colors.onAccent)
    }
}

/**
 * 听写时那块底:[tones] 缓缓横向流动,从中间往两边一圈圈荡开声波([loud] 越大波越亮、扩得越远越快),顶上一道很淡的高光。
 * 输入栏按住说话([VoiceBarCover])和卡片输入框的语音转写浮层(CardVoiceInput)共用。
 */
internal fun Modifier.voiceFlow(tones: List<Color>, motion: VoiceMotion, loud: () -> Float, shape: Shape = CircleShape): Modifier =
    clip(shape).drawBehind {
        drawRect(flowBrush(tones, motion.flow.value, size.width))
        val r = motion.ripple.value
        if (r >= 0f) {
            val l = loud().coerceIn(0f, 1f)
            val ring = (1.2f + 0.8f * l).dp.toPx()
            val reach = 0.42f + 0.28f * l
            for (i in 0 until RIPPLES) {
                val p = (r + i.toFloat() / RIPPLES) % 1f
                val a = (1f - p) * (0.08f + 0.36f * l)
                drawCircle(Color.White.copy(alpha = a), radius = size.height * 0.32f + size.width * reach * p, center = center, style = Stroke(ring))
            }
        }
        // 顶上一道很淡的高光，像玻璃面
        drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), endY = size.height * 0.55f))
    }

/** 按住说话的三种去向，决定配色。 */
internal enum class VoiceMode { Send, Edit, Cancel, Stop }

internal fun voiceMode(s: HoldToTalk.State.Listening): VoiceMode = when {
    s.cancelArmed -> VoiceMode.Cancel
    s.destination == HoldToTalk.Destination.Edit -> VoiceMode.Edit
    else -> VoiceMode.Send
}

/** 三个渐变色，全部取自主题：发送用图表的橙/紫/蓝，编辑用琥珀/橙，取消用玫红（往紫偏一点）。切换时颜色过渡。 */
@Composable
internal fun voiceTones(mode: VoiceMode): List<Color> {
    val c = HuangerTheme.colors
    val violet = c.series.getOrElse(2) { c.accent }
    val blue = c.series.getOrElse(1) { c.accent }
    val target = when (mode) {
        VoiceMode.Send -> listOf(c.accent, violet, blue)
        VoiceMode.Edit -> listOf(c.warnSolid, c.accent, c.warnSolid)
        VoiceMode.Cancel -> listOf(c.bad, lerp(c.bad, violet, 0.35f), c.bad)
        // 停止任务:中性的墨色,不用红色
        VoiceMode.Stop -> listOf(c.ink, c.ink2, c.ink)
    }
    val spec = if (HuangerTheme.reduceMotion) snap<Color>() else tween(220)
    return target.mapIndexed { i, t -> animateColorAsState(t, spec, label = "voice-tone-$i").value }
}

/** 流动（0..1 循环）和声波（0..1 循环；停着时为 -1）。只在画的时候读，不引起重组。 */
internal class VoiceMotion(val flow: State<Float>, val ripple: State<Float>)

private val Still = mutableStateOf(0f)
private val NoRipple = mutableStateOf(-1f)

/** 按实时音量推进流动和声波相位：安静时缓缓呼吸，声音越大推进越快，帧间连续不跳变。 */
internal object VoiceWaveDynamics {
    fun flowRatePerSec(level: Float): Float {
        val l = level.coerceIn(0f, 1f)
        return (1000f / FLOW_MS) * (0.75f + 1.15f * l)
    }

    fun rippleRatePerSec(level: Float): Float {
        val l = level.coerceIn(0f, 1f)
        return (1000f / RIPPLE_MS) * (0.65f + 1.65f * l)
    }

    /** 波形抖动频率(Hz):安静时约 0.65Hz 轻微呼吸,大声说话时升至约 3.4Hz 快速律动。 */
    fun waveHz(level: Float): Float {
        val l = level.coerceIn(0f, 1f)
        return 0.65f + 2.75f * l
    }

    /** 单根细条高度(dp):安静时在 4..6.5dp 之间轻微起伏,大声时拉满到 22dp 并叠加高频谐波抖动。 */
    fun barHeightDp(barIndex: Int, level: Float, phaseRad: Float, flat: Boolean, reduceMotion: Boolean): Float {
        if (flat) return 4f
        val l = level.coerceIn(0f, 1f)
        val peak = 8f + kotlin.math.abs(kotlin.math.sin(barIndex * 1.7f)) * 14f
        if (reduceMotion) {
            return (4.5f + (peak - 4.5f) * (0.12f + 0.88f * l)).coerceIn(4f, 22f)
        }
        val primary = 0.5f + 0.5f * kotlin.math.sin(phaseRad + barIndex * 0.85f)
        val jitter = 0.5f + 0.5f * kotlin.math.sin(phaseRad * 2.3f + barIndex * 1.9f)
        val wave = primary * (1f - 0.38f * l) + jitter * (0.38f * l)
        val quiet = 4.2f + 1.8f * primary
        val active = 4.6f + (peak - 4.6f) * (0.30f + 0.70f * wave)
        return (quiet + (active - quiet) * l).coerceIn(4f, 22f)
    }
}

@Composable
internal fun voiceMotion(running: Boolean, level: () -> Float = { 0f }): VoiceMotion {
    if (!running) return VoiceMotion(Still, NoRipple)
    val currentLevel by rememberUpdatedState(level)
    val flow = remember { mutableFloatStateOf(0f) }
    val ripple = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastNanos = -1L
        while (true) {
            withFrameNanos { nanos ->
                val dt = if (lastNanos < 0L) 0f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                lastNanos = nanos
                val l = currentLevel().coerceIn(0f, 1f)
                flow.floatValue = (flow.floatValue + dt * VoiceWaveDynamics.flowRatePerSec(l)) % 1f
                ripple.floatValue = (ripple.floatValue + dt * VoiceWaveDynamics.rippleRatePerSec(l)) % 1f
            }
        }
    }
    return remember(flow, ripple) { VoiceMotion(flow, ripple) }
}

/** 横向流动的渐变：镜像平铺，周期 2 个宽度，[flow] 走完一圈刚好接上，不跳。 */
internal fun flowBrush(tones: List<Color>, flow: Float, width: Float): Brush {
    val w = width.coerceAtLeast(1f)
    val x = flow * 2f * w
    return Brush.linearGradient(tones, start = Offset(x - w, 0f), end = Offset(x, 0f), tileMode = TileMode.Mirror)
}

private const val FLOW_MS = 2600
private const val RIPPLE_MS = 1800
private const val RIPPLES = 3

/** 输入栏里实时显示的字最多留多少个(末尾的);再多就前面用省略号。 */
private const val LIVE_CHARS = 18

/** 波形:14 根细条,幅度和抖动频率都随实时音量变化;安静时轻微呼吸,说话越大声摆动越快越高。关了动画时只跟音量高度走。 */
@Composable
internal fun VoiceWave(level: Float, flat: Boolean, reduceMotion: Boolean, color: Color) {
    val loudState = animateFloatAsState(if (flat) 0f else level.coerceIn(0f, 1f), if (reduceMotion) snap() else tween(65), label = "wave-level")
    val phaseState = remember { mutableFloatStateOf(0f) }
    if (!reduceMotion && !flat) {
        LaunchedEffect(Unit) {
            val twoPi = (2.0 * Math.PI).toFloat()
            var lastNanos = -1L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos < 0L) 0f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    lastNanos = nanos
                    val hz = VoiceWaveDynamics.waveHz(loudState.value)
                    phaseState.floatValue = (phaseState.floatValue + dt * hz * twoPi) % twoPi
                }
            }
        }
    }
    androidx.compose.foundation.Canvas(Modifier.width(67.dp).height(22.dp)) {
        val loud = if (flat) 0f else loudState.value
        val phase = if (reduceMotion || flat) 0f else phaseState.floatValue
        val barW = 3.dp.toPx()
        val gap = 3.dp.toPx()
        val corner = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
        for (k in 0 until WAVE_BARS) {
            val h = VoiceWaveDynamics.barHeightDp(k, loud, phase, flat, reduceMotion).dp.toPx()
            val x = k * (barW + gap)
            val y = (size.height - h) / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = androidx.compose.ui.geometry.Size(barW, h),
                cornerRadius = corner,
            )
        }
    }
}

private const val WAVE_BARS = 14

/**
 * 输入栏上方浮起的那一层,不占布局(放在输入栏前面、高度算 0、往上画):
 * 按着时的「松开发送,上滑取消」提示、「在听」卡片,以及没听清之类的轻提示。
 * [title] 是卡片顶上那句(平时「在听」,任务在跑时「插话给『…』」)。
 */
@Composable
internal fun VoiceFloat(vh: VoiceHold, state: HoldToTalk.State, title: String, backdrop: GlassBackdrop?, reduceMotion: Boolean) {
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    val listening = state as? HoldToTalk.State.Listening
    // 卡片收起的动画里还要画最后那一刻的内容
    val last = remember { arrayOfNulls<HoldToTalk.State.Listening>(1) }
    if (listening != null) last[0] = listening
    Box(
        Modifier.fillMaxWidth().layout { m, cons ->
            val p = m.measure(cons.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            layout(cons.maxWidth, 0) { p.place(0, -p.height - gap) }
        },
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            AnimatedVisibility(vh.holding && listening != null, enter = fadeIn(tween(if (reduceMotion) 0 else 200)), exit = fadeOut(tween(if (reduceMotion) 0 else 150))) {
                val target = listening?.destination ?: HoldToTalk.Destination.Send
                val c = HuangerTheme.colors
                val pill = RoundedCornerShape(16.dp)
                val pillMode = when (target) { HoldToTalk.Destination.Edit -> VoiceMode.Edit; HoldToTalk.Destination.Cancel -> VoiceMode.Cancel; else -> VoiceMode.Send }
                val pillTones = voiceTones(pillMode)
                Text(
                    stringResource(when (target) {
                        HoldToTalk.Destination.Edit -> R.string.voice_release_edit
                        HoldToTalk.Destination.Cancel -> R.string.voice_release_cancel
                        else -> R.string.voice_hint_send_edit
                    }),
                    Modifier.padding(bottom = 14.dp).then(
                        if (pillMode == VoiceMode.Send) Modifier.background(c.surface, pill)
                        else Modifier.background(Brush.horizontalGradient(pillTones), pill),
                    ).padding(horizontal = 14.dp, vertical = 7.dp).testTag("voice-cancel-hint"),
                    color = if (target == HoldToTalk.Destination.Send) c.ink2 else c.onAccent, style = HintText,
                )
            }
            AnimatedVisibility(
                listening != null,
                enter = if (reduceMotion) fadeIn(snap()) else
                    fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 12 } + scaleIn(tween(200), initialScale = 0.98f),
                exit = fadeOut(tween(if (reduceMotion) 0 else 150)),
            ) {
                last[0]?.let { s ->
                    ListenCard(s, title, vh.engine, backdrop, Modifier.onGloballyPositioned { layout ->
                        val origin = layout.localToScreen(Offset.Zero)
                        vh.editBounds = Rect(origin, androidx.compose.ui.geometry.Size(layout.size.width.toFloat(), layout.size.height.toFloat()))
                    })
                }
            }
            val toast = vh.toast
            if (toast != null && listening == null) VoiceToast(toast)
        }
    }
}

/** 「松开发送,上滑取消」的小胶囊;滑进取消区变红(错误色)写「松开 取消」,滑回来恢复。输入栏和悬浮胶囊共用。 */
@Composable
internal fun VoiceSlideHint(armed: Boolean, modifier: Modifier = Modifier, tag: String = "voice-cancel-hint") =
    VoiceSlideHint(if (armed) VoiceMode.Cancel else VoiceMode.Send, modifier, tag)

/**
 * 同上,按落点 [mode] 上色、写字:发送是白底「松开发送,上滑取消」(或给的 [idleText]),编辑、取消用和输入栏同一组渐变、
 * 写「松开 编辑 / 松开 取消」。悬浮胶囊有三个按钮时用 [idleText] 说「挪到按钮上松开」。
 */
@Composable
internal fun VoiceSlideHint(mode: VoiceMode, modifier: Modifier = Modifier, tag: String = "voice-cancel-hint", idleText: String? = null) {
    val c = HuangerTheme.colors
    val shape = RoundedCornerShape(16.dp)
    val tones = voiceTones(if (mode == VoiceMode.Send) VoiceMode.Cancel else mode)
    val armed = mode != VoiceMode.Send
    Row(
        modifier.floatShadow(c, shape).then(if (armed) Modifier.background(Brush.horizontalGradient(tones), shape) else Modifier.background(c.surface, shape))
            .padding(horizontal = 14.dp, vertical = 7.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val fg = if (armed) c.onAccent else c.ink2
        if (idleText == null || armed) Icon(if (mode == VoiceMode.Edit) HuangerIcons.Edit else HuangerIcons.Up, null, Modifier.size(15.dp), tint = fg)
        val text = when (mode) {
            VoiceMode.Cancel -> stringResource(R.string.voice_release_cancel)
            VoiceMode.Stop -> stringResource(R.string.capsule_voice_release_stop)
            VoiceMode.Edit -> stringResource(R.string.voice_release_edit)
            VoiceMode.Send -> idleText ?: stringResource(R.string.voice_hint_send_cancel)
        }
        Text(text, style = HintText, color = fg)
    }
}

/**
 * 按住说话时手指可以挪过去松开的一个落点按钮(悬浮胶囊旁边那一排:发送、输入框、取消)。图标和字沿用输入栏:
 * 发送是输入栏发送键的箭头,输入框是编辑的笔,取消是叉;颜色和输入栏三种落点同一组([voiceTones]):
 * 平时是浮起的白底(深色主题下是深色面)、图标带落点的颜色;手指停在上面([hot])时铺满那一组渐变、放大一点。
 * 大小由调用方给([modifier] 里定宽高),这里只画。
 */
@Composable
internal fun VoiceDropButton(mode: VoiceMode, hot: Boolean, modifier: Modifier = Modifier, tag: String = "voice-drop-${mode.name.lowercase()}") {
    val c = HuangerTheme.colors
    val reduce = HuangerTheme.reduceMotion
    val scale by animateFloatAsState(if (hot) 1.14f else 1f, if (reduce) snap() else tween(140), label = "drop-scale")
    val tones = voiceTones(mode)
    val shape = RoundedCornerShape(20.dp)
    val label = stringResource(when (mode) {
        VoiceMode.Send -> R.string.voice_target_send
        VoiceMode.Edit -> R.string.voice_target_edit
        VoiceMode.Cancel -> R.string.voice_target_cancel
        VoiceMode.Stop -> R.string.capsule_voice_stop
    })
    val tint = if (hot) c.onAccent else tones[0]
    Column(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }.floatShadow(c, shape)
            .then(if (hot) Modifier.background(Brush.linearGradient(tones), shape) else Modifier.background(c.surface, shape))
            .then(if (hot) Modifier else Modifier.border(1.dp, c.edge, shape))
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when (mode) {
            VoiceMode.Send -> Icon(HuangerIcons.Up, null, Modifier.size(22.dp), tint = tint)
            VoiceMode.Edit -> Icon(HuangerIcons.Edit, null, Modifier.size(21.dp), tint = tint)
            VoiceMode.Cancel -> Icon(HuangerIcons.XMark, null, Modifier.size(20.dp), tint = tint)
            VoiceMode.Stop -> Icon(HuangerIcons.Stop, null, Modifier.size(18.dp), tint = tint)
        }
        Text(label, Modifier.padding(top = 3.dp), style = DropText, color = if (hot) c.onAccent else c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val DropText = TextStyle(fontSize = 11.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)

/**
 * 「在听」卡片:顶上一个红点(在录)、说给谁、用的哪个转文字、用时;中间实时的字(末尾还可能变的几个字浅一些);
 * 底下说松开以后会怎样(直接发出、上滑取消),最后十秒倒数。上滑进取消区时字划掉、边框变红。
 */
@Composable
private fun ListenCard(s: HoldToTalk.State.Listening, title: String, engine: String, backdrop: GlassBackdrop?, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    val shape = RoundedCornerShape(22.dp)
    val edit = s.destination == HoldToTalk.Destination.Edit
    val mode = voiceMode(s)
    val tones = voiceTones(mode)
    val motion = voiceMotion(running = !HuangerTheme.reduceMotion && mode != VoiceMode.Cancel, level = { s.level })
    val tint = when (mode) { VoiceMode.Cancel -> c.badSoft; VoiceMode.Edit -> c.warnSoft; VoiceMode.Send, VoiceMode.Stop -> Color.Transparent }
    GlassBar(
        modifier.fillMaxWidth().testTag("voice-listen")
            .background(tint, shape)
            .drawWithContent {
                drawContent()
                // 描边：和输入栏同一组颜色流动；发送时细一点，编辑/取消时粗一点更醒目
                val stroke = (if (mode == VoiceMode.Send) 1.5.dp else 2.dp).toPx()
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline, flowBrush(tones, motion.flow.value, size.width), style = Stroke(stroke))
            },
        backdrop, shape,
    ) {
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RecDot(armed = s.cancelArmed, level = s.level)
                Text(title, Modifier.weight(1f, fill = false), style = HeadText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (engine.isNotEmpty()) {
                    Text(
                        engine, Modifier.background(c.fill, RoundedCornerShape(7.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                        style = ChipText, color = c.ink2, maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(ChatCopy.clock(s.elapsedMs), style = TimeText, color = c.ink3)
            }
            val heard = s.stable + s.tail
            val words = if (heard.isEmpty()) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = c.ink3)) {
                        append(stringResource(if (s.live) R.string.voice_say_now else R.string.voice_recording))
                    }
                }
            } else {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = c.ink)) { append(s.stable) }
                    withStyle(SpanStyle(color = c.ink2)) { append(s.tail) }
                }
            }
            Text(
                words,
                Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 54.dp).alpha(if (s.cancelArmed) 0.4f else 1f),
                style = if (s.cancelArmed) ListenText.copy(textDecoration = TextDecoration.LineThrough) else ListenText,
                maxLines = 6, overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(
                    stringResource(when { s.cancelArmed -> R.string.voice_release_cancel; edit -> R.string.voice_release_edit; else -> R.string.voice_hint_send_edit }),
                    Modifier.weight(1f), style = FootText, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                VoiceCopy.countdown(s.elapsedMs)?.let { Text(it, style = FootText, color = c.warn) }
            }
        }
    }
}

/** 卡片顶上那个点:在录时橙色光晕随声音大小呼吸(安静时轻微呼吸,大声时更快更亮);要取消时变红、不动。 */
@Composable
internal fun RecDot(armed: Boolean, level: Float = 0f) {
    val c = HuangerTheme.colors
    val reduce = HuangerTheme.reduceMotion
    val loudState = animateFloatAsState(if (armed) 0f else level.coerceIn(0f, 1f), if (reduce) snap() else tween(70), label = "rec-level")
    val phase = remember { mutableFloatStateOf(0f) }
    if (!armed && !reduce) {
        LaunchedEffect(Unit) {
            var lastNanos = -1L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos < 0L) 0f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    lastNanos = nanos
                    val hz = 0.75f + 1.85f * loudState.value
                    phase.floatValue = (phase.floatValue + dt * hz) % 1f
                }
            }
        }
    }
    val dot = if (armed) c.bad else c.accent
    val soft = c.accentSoft
    Box(
        Modifier.size(8.dp).drawBehind {
            if (!armed) {
                val l = loudState.value
                val wave = if (reduce) 0f else 0.5f - 0.5f * kotlin.math.cos((phase.floatValue * 2.0 * Math.PI).toFloat())
                val reach = (2.2f + 4.8f * l) * (0.45f + 0.55f * wave)
                val alpha = (0.45f + 0.55f * l) * (1f - 0.35f * wave)
                if (reach > 0f) drawCircle(soft.copy(alpha = (soft.alpha * alpha).coerceIn(0f, 1f)), radius = size.minDimension / 2 + reach.dp.toPx())
            }
            drawCircle(dot)
        },
    )
}

/** 输入栏上方的一句轻提示(没听清、识别服务忙……),一会儿自己消失。 */
@Composable
private fun VoiceToast(text: String) {
    val c = HuangerTheme.colors
    Text(
        text,
        Modifier.background(c.ink.copy(alpha = 0.88f), RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 9.dp).testTag("voice-toast"),
        style = ToastText, color = c.bg, maxLines = 2,
    )
}

/** 松开后在等识别结果：编辑只填草稿，发送识别完发出。 */
@Composable
internal fun VoiceSending(destination: HoldToTalk.Destination, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    Row(modifier.testTag("voice-sending"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Spinner(Modifier.size(13.dp), spinning = !HuangerTheme.reduceMotion, track = c.accentSoft, head = c.accent)
        Text(stringResource(voiceWaitingCopy(destination)), style = HuangerType.Body, color = c.ink2, maxLines = 1)
    }
}

/** 按着说话时对话内容虚化变淡,注意力在卡片上;安卓 12 以下只变淡。 */
@Composable
internal fun Modifier.voiceDim(on: Boolean, reduceMotion: Boolean): Modifier {
    val p by animateFloatAsState(if (on) 1f else 0f, if (reduceMotion) snap() else tween(250), label = "voice-dim")
    if (p == 0f) return this
    return graphicsLayer {
        alpha = 1f - 0.55f * p
        if (GlassBlurSupported) {
            val r = 1.5.dp.toPx() * p
            renderEffect = if (r >= 0.5f) BlurEffect(r, r, TileMode.Clamp) else null
        }
    }
}

/** 「还不能语音输入」(「去选」到设置里选转文字)和录音权限的说明(「去设置」到系统里 Huanger 的权限页)。 */
@Composable
internal fun VoiceSheetHost(vh: VoiceHold, onPickSpeech: () -> Unit) =
    VoiceSheetHost(vh.sheet, onDismiss = { vh.sheet = null }, onPickSpeech = onPickSpeech)

/** 同上,弹哪张由调用方记着([sheet] 为 null 不弹);[onPickSpeech] 为 null 时「还不能语音输入」只有「知道了」。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceSheetHost(sheet: VoiceSheet?, onDismiss: () -> Unit, onPickSpeech: (() -> Unit)?) {
    sheet ?: return
    val c = HuangerTheme.colors
    val context = LocalContext.current
    val title: String
    val body: String
    val action: String?
    val go: () -> Unit
    when (sheet) {
        is VoiceSheet.Unavailable -> {
            title = stringResource(R.string.voice_unavailable_title)
            body = VoiceCopy.unavailable(sheet.why)
            action = onPickSpeech?.let { stringResource(R.string.voice_go_pick) }
            go = onPickSpeech ?: {}
        }
        VoiceSheet.Permission, VoiceSheet.MicBlocked -> {
            val blocked = sheet == VoiceSheet.MicBlocked
            title = stringResource(if (blocked) R.string.voice_mic_blocked_title else R.string.voice_permission_title)
            body = stringResource(if (blocked) R.string.voice_mic_blocked_body else R.string.voice_permission_body)
            action = stringResource(R.string.voice_permission_open)
            go = {
                ai.xianhuang.agent.settings.SettingsJumper.open(context,
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    ai.xianhuang.agent.settings.SettingsSpots.microphone)
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 18.dp).testTag("voice-sheet")) {
            Text(title, style = HuangerType.Title, color = c.ink)
            Text(body, Modifier.padding(top = 8.dp), style = SheetBody, color = c.ink2)
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HuangerButton(stringResource(R.string.ok_got_it), onDismiss, Modifier.weight(1f), kind = ButtonKind.Tonal, size = ButtonSize.Medium)
                if (action != null) HuangerButton(action, { onDismiss(); go() }, Modifier.weight(1f), size = ButtonSize.Medium)
            }
        }
    }
}

private val BarLabel = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
private val HintText = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
private val HeadText = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp)
private val ChipText = TextStyle(fontSize = 11.5.sp, lineHeight = 15.sp)
private val TimeText = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp, fontFeatureSettings = "tnum")
private val ListenText = TextStyle(fontSize = 18.sp, lineHeight = 27.sp)
private val FootText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
private val ToastText = TextStyle(fontSize = 13.5.sp, lineHeight = 19.sp)
private val SheetBody = TextStyle(fontSize = 14.sp, lineHeight = 23.sp)
