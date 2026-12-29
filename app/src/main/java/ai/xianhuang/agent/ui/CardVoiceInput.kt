package ai.xianhuang.agent.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.floatShadow
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.voice.HoldToTalk
import ai.xianhuang.agent.voice.SpeechEngineSpec
import ai.xianhuang.agent.voice.SpeechEvent
import ai.xianhuang.agent.voice.SpeechFailure
import ai.xianhuang.agent.voice.SpeechSession
import ai.xianhuang.agent.voice.VoiceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 卡片输入框的语音输入(0.6.17):决策卡「其他」「备注」框、悬浮胶囊和网页面板的输入框尾部一个话筒,点一下打开语音转写浮层——
 * 一个文本框和「取消」「确定」。打开就开始听(不用按住),转写实时填进浮层的文本框;文本框是底部输入栏听写时的样子
 * (流动渐变 + 声波,[voiceFlow]、[VoiceWave])。字可以手改;「确定」把字插回原输入框的光标处(没有光标时接在末尾),
 * 不覆盖已有的字;「取消」什么都不改。会话、权限、失败说明和底部听写同一套([VoiceSource]、[MicGate]、[VoiceCopy]、[VoiceSheetHost])。
 * 插入点只要把输入框包进 [CardVoiceInput],在输入区尾部放它给的话筒。
 */

/** 卡片输入框语音输入要的东西;App 里不提供时用 Application 上的 [ai.xianhuang.agent.HuangerApp.voice],界面测试换成假的。 */
internal class CardVoiceHost(
    val source: VoiceSource?,
    /** 测试用:代替系统的录音权限检查,返回 false 当作没给权限(这时调 [MicGate] 的 onBlocked 那条路)。 */
    val micGranted: (() -> Boolean)? = null,
)

internal val LocalCardVoice = staticCompositionLocalOf<CardVoiceHost?> { null }

/** 浮层的字怎么插回原输入框。纯逻辑,单测见 CardVoiceTextTest。 */
internal object CardVoiceText {
    /**
     * 把 [spoken] 插进 [field]:有选中时不覆盖选中的字,插在选区开头;光标在末尾(或没碰过)时按 [HoldToTalk.join] 接上,
     * 在中间时直接插进去。插完光标放在插进去的字后面。[spoken] 是空白时原样返回。
     */
    fun insert(field: TextFieldValue, spoken: String): TextFieldValue {
        val s = spoken.trim()
        if (s.isEmpty()) return field
        val text = field.text
        val at = field.selection.min.coerceIn(0, text.length)
        if (at >= text.length) {
            val joined = HoldToTalk.join(text, s)
            return TextFieldValue(joined, TextRange(joined.length))
        }
        val head = text.substring(0, at)
        val joinedHead = HoldToTalk.join(head, s)
        val tail = text.substring(at)
        // 后面的字也按同样的规矩接上(拉丁字之间留空格,中文直接挨着)
        val full = if (tail.first().isWhitespace()) joinedHead + tail else HoldToTalk.join(joinedHead, tail)
        return TextFieldValue(full, TextRange(joinedHead.length))
    }

    /** 只有字(没有光标信息,如胶囊的草稿):接在末尾。 */
    fun append(existing: String, spoken: String): String = insert(TextFieldValue(existing, TextRange(existing.length)), spoken).text
}

/**
 * 浮层里一次听写:开会话([start])、收事件、手改([edit])、停下([pause])、收尾([finish])。
 * [text] 是浮层文本框里的字 = 开始这一段前已有的字([committed],含手改的)接上这一段听到的。
 * 中途出错(断网、识别服务出错)时已经转出来的字留着,只记下 [failure] 让界面提示。只在主线程用。
 */
@Stable
internal class CardDictation(private val clock: () -> Long = SystemClock::elapsedRealtime, private val maxMs: Long = MAX_MS) {
    var text by mutableStateOf("")
        private set
    var listening by mutableStateOf(false)
        private set
    /** 已经松开(到点、点了暂停、或非实时引擎点了确定)在等最后的字。 */
    var finishing by mutableStateOf(false)
        private set
    var level by mutableFloatStateOf(0f)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set
    /** 这一段为什么停了;null 是好好停的。没听清([noMatch])单独记。 */
    var failure by mutableStateOf<SpeechFailure?>(null)
        private set
    var noMatch by mutableStateOf(false)
        private set

    private var committed = ""
    private var session: SpeechSession? = null
    private var collector: Job? = null
    private var startedAt = 0L
    /** 非实时引擎点了「确定」:等最后的字到了再交出去。 */
    private var onDone: ((String) -> Unit)? = null

    fun start(s: SpeechSession, scope: CoroutineScope) {
        stopSession()
        committed = text
        session = s
        listening = true
        finishing = false
        failure = null
        noMatch = false
        level = 0f
        elapsedMs = 0
        startedAt = clock()
        collector = scope.launch { s.events.collect { onEvent(it) } }
    }

    fun onEvent(e: SpeechEvent) {
        if (session == null) return
        when (e) {
            is SpeechEvent.Level -> level = e.value
            is SpeechEvent.Partial -> text = HoldToTalk.join(committed, (e.stable + e.tail).trim())
            SpeechEvent.Converting -> finishing = true
            is SpeechEvent.Final -> {
                val heard = e.text.trim()
                if (heard.isNotEmpty()) text = HoldToTalk.join(committed, heard)
                // 什么都没认出来:浮层里原来的字不动,提示没听清
                else if (text == committed) noMatch = true
                end()
            }
            is SpeechEvent.Failed -> {
                // 已经转出来的字留在浮层里,只提示为什么停了
                failure = e.why
                end()
            }
        }
    }

    /** 按着听时定时调:更新用时,到 [maxMs] 收尾(和底部听写一样一次最多一分钟)。 */
    fun tick() {
        if (!listening || finishing) return
        elapsedMs = clock() - startedAt
        if (elapsedMs >= maxMs) pause()
    }

    /** 手改了浮层的字:这一段不再往里填(还在听就停掉),以手改的为准。 */
    fun edit(value: String) {
        if (listening) stopSession()
        text = value
        committed = value
    }

    /** 停下这一段:实时引擎按已听到的收尾,非实时引擎去转;结果到了再停。 */
    fun pause() {
        val s = session ?: return
        if (finishing) return
        finishing = true
        s.release()
    }

    /** 单点停止：立即退出录音态，保留最终结果收尾；重复点击不再释放或重开麦。 */
    fun stopInline() {
        val wasListening = listening
        listening = false
        level = 0f
        if (wasListening) pause()
    }

    /**
     * 「确定」:把浮层的字交给 [deliver]。实时引擎(边说边出字)当下就交,丢掉还在听的;
     * 非实时引擎还在录、还没出字时先去转,字到了再交。
     */
    fun confirm(live: Boolean, deliver: (String) -> Unit) {
        if (listening && !live) {
            onDone = deliver
            pause()
            return
        }
        stopSession()
        deliver(text)
    }

    /** 关掉浮层、离开页面:丢掉正在听的这一段(浮层的字由调用方决定要不要)。 */
    fun dispose() {
        stopSession()
        onDone = null
    }

    private fun end() {
        session = null
        collector = null
        listening = false
        finishing = false
        level = 0f
        onDone?.let { d -> onDone = null; d(text) }
    }

    private fun stopSession() {
        session?.cancel()
        session = null
        collector?.cancel()
        collector = null
        listening = false
        finishing = false
        level = 0f
    }

    companion object {
        const val MAX_MS = 60_000L
    }
}

/** 一个输入框的语音输入:话筒点了以后开浮层、要权限、开会话;浮层开着时 [open] 为 true。 */
@Stable
internal class CardVoiceController(
    private val source: VoiceSource,
    private val scope: CoroutineScope,
) {
    val dictation = CardDictation()
    var open by mutableStateOf(false)
        private set
    var live by mutableStateOf(true)
        private set
    var engine by mutableStateOf("")
        private set
    var sheet by mutableStateOf<VoiceSheet?>(null)
    /** 浮层没开时在输入框下面的一句提示(没权限、用不了……),一会儿自己消失。 */
    var notice by mutableStateOf<String?>(null)

    internal var ensureMic: (() -> Unit) -> Boolean = { true }
    internal var canShowSheet: Boolean = true
    internal var beforeOpen: () -> Unit = {}
    internal var stopReading: () -> Unit = {}
    /** 不为 null 时是直接录(0.7.0.0 决策卡):不开浮层,转出来的字直接进原输入框。 */
    internal var inline: CardVoiceInline? = null

    /** 点了话筒(或浮层里的「接着说」):先看能不能用、有没有权限,都行才开浮层开始听。直接录时再点一下是停。 */
    fun begin() {
        notice = null
        val line = inline
        if (line != null && (dictation.listening || dictation.finishing)) {
            dictation.stopInline()
            return
        }
        val spec = source.spec()
        if (spec is SpeechEngineSpec.Unavailable) {
            if (canShowSheet) sheet = VoiceSheet.Unavailable(spec.why) else notice = VoiceCopy.unavailable(spec.why)
            return
        }
        if (!ensureMic { begin() }) return
        if (line != null) {
            // 每次点话筒是新的一段:从输入框当前的字和光标接着写;别的框在录就先停掉
            CardVoiceSolo.claim(line)
            line.quiet = false
            notice = null
            dictation.dispose()
            dictation.edit("")
            line.onStart()
            engine = VoiceCopy.engine(spec)
            stopReading()
            val s = source.start()
            live = s.live
            dictation.start(s, scope)
            return
        }
        if (!open) {
            beforeOpen()
            dictation.dispose()
            dictation.edit("")
        }
        open = true
        engine = VoiceCopy.engine(spec)
        stopReading()
        val s = source.start()
        live = s.live
        dictation.start(s, scope)
    }

    fun confirm(deliver: (String) -> Unit) = dictation.confirm(live) { text ->
        open = false
        if (text.isNotBlank()) deliver(text)
    }

    fun cancel() {
        dictation.dispose()
        open = false
    }
}

/**
 * 包一个卡片输入框:[field] 画原来的输入框,在输入区尾部放给它的话筒(`mic()`);点了话筒,这里换成语音转写浮层,
 * 确定后把字交给 [onInsert](由调用方插到光标处或末尾),取消什么都不交。[enabled] 为 false、没有语音来源或用户在设置里选了「不用」时
 * 话筒是空的,输入框照旧。[onOpen] 在浮层打开前调(悬浮胶囊要先让窗口能接收键盘)。
 */
@Composable
internal fun CardVoiceInput(
    onInsert: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tag: String = CARD_VOICE,
    onOpen: () -> Unit = {},
    /** 浮层底下「取消」「确定」怎么画;不给时用通用的 [HuangerButton](决策卡传自己的按钮样式)。 */
    buttons: CardVoiceButtons = DefaultCardVoiceButtons,
    /** 给了就是直接录:点话筒开始听、再点停,不开浮层,转出来的字实时交给 [CardVoiceInline.onText];[onInsert] 不用。 */
    inline: CardVoiceInline? = null,
    field: @Composable (mic: @Composable () -> Unit) -> Unit,
) {
    val vc = if (enabled) rememberCardVoice(onOpen) else null
    if (vc == null) {
        Box(modifier) { field {} }
        return
    }
    vc.inline = inline
    val insert by rememberUpdatedState(onInsert)
    if (inline != null) {
        val d = vc.dictation
        inline.stop = { if (d.listening) d.dispose() }
        // 被别的框抢走时安静地停:没听到字也不提示「没听清」
        inline.pause = { if (d.listening) { inline.quiet = true; d.pause() } }
        androidx.compose.runtime.DisposableEffect(inline) { onDispose { d.dispose(); CardVoiceSolo.release(inline) } }
        // 空结果不交付，避免调用方用录音开始时的快照覆盖当前草稿。
        LaunchedEffect(d, inline) {
            androidx.compose.runtime.snapshotFlow { d.text }.collect { if (it.isNotBlank()) inline.onText(it) }
        }
        // 点按空结果静默结束；真正失败仍显示，设备错误仍由原有 sheet 处理。
        val why = d.failure
        val problem = when {
            inline.quiet -> null
            why is SpeechFailure.AudioError || why is SpeechFailure.Unavailable -> null
            why != null -> VoiceCopy.failure(why)
            else -> null
        }
        LaunchedEffect(problem) { if (problem != null) vc.notice = problem }
    }
    Column(modifier) {
        if (vc.open) CardVoicePanel(vc, tag, buttons, onConfirm = { vc.confirm { insert(it) } }, onCancel = vc::cancel)
        else {
            inline?.listening = vc.dictation.listening
            field {
                CardVoiceMic(
                    tag,
                    listening = inline != null && vc.dictation.listening,
                    level = { vc.dictation.level },
                ) { vc.begin() }
            }
        }
        if (inline == null) vc.notice?.let { Text(it, Modifier.padding(top = 6.dp).testTag("$tag-notice"), style = NoticeText, color = HuangerTheme.colors.warn) }
    }
    if (inline != null) InlineVoiceNotice(vc)
    VoiceSheetHost(vc.sheet, onDismiss = { vc.sheet = null }, onPickSpeech = null)
}

/** 单点失败提示不占布局；取出后立即消费，重组不会再次弹出。 */
@Composable
internal fun InlineVoiceNotice(controller: CardVoiceController) {
    val context = LocalContext.current
    LaunchedEffect(controller, controller.notice) {
        val message = controller.notice ?: return@LaunchedEffect
        controller.notice = null
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** 卡片输入框里要的那一份 [CardVoiceController];没有语音来源、用户选了「不用」时为 null。 */
@Composable
internal fun rememberCardVoice(
    onOpen: () -> Unit,
    sourceOverride: VoiceSource? = null,
): CardVoiceController? {
    val context = LocalContext.current
    val host = LocalCardVoice.current
    val source = sourceOverride ?: host?.source ?: (context.applicationContext as? ai.xianhuang.agent.HuangerApp)?.voice
    val off = remember(source) {
        source == null || (source.spec().let { it is SpeechEngineSpec.Unavailable && it.why == SpeechEngineSpec.Why.Off })
    }
    val scope = rememberCoroutineScope()
    val vc = remember(source, off) { if (off || source == null) null else CardVoiceController(source, scope) } ?: return null
    val inActivity = remember(context) { context.findActivity() != null }
    val needMic = stringResource(R.string.card_voice_need_mic)
    val gate = rememberMicGate(
        // 拒过且系统不再弹框:在 App 里弹说明(去设置);悬浮胶囊里弹不了,在输入框下面说一句
        onBlocked = { if (inActivity) vc.sheet = VoiceSheet.Permission else vc.notice = needMic },
        onDenied = { vc.notice = needMic },
    )
    vc.canShowSheet = inActivity
    vc.ensureMic = { again ->
        val fake = host?.micGranted
        if (fake != null) fake().also { if (!it) gate.onBlocked() } else gate.ensure(again)
    }
    vc.beforeOpen = onOpen
    vc.stopReading = { ai.xianhuang.agent.voice.ReadAloud.get(context).stop() }
    val d = vc.dictation
    LaunchedEffect(d.listening) {
        while (d.listening) {
            delay(100)
            d.tick()
        }
    }
    // 录音出错、引擎用不了:和底部听写一样弹说明(已经转出来的字照样留在浮层里)
    LaunchedEffect(d.failure) {
        if (!inActivity) return@LaunchedEffect
        when (val why = d.failure) {
            SpeechFailure.AudioError -> vc.sheet = VoiceSheet.MicBlocked
            is SpeechFailure.Unavailable -> vc.sheet = VoiceSheet.Unavailable(why.why)
            else -> Unit
        }
    }
    LaunchedEffect(vc.notice) {
        if (vc.notice == null) return@LaunchedEffect
        delay(3_500)
        vc.notice = null
    }
    // 离开页面、App 到后台:正在听的这一段停掉,浮层和已经转出来的字留着
    LifecycleStartEffect(vc) { onStopOrDispose { if (d.listening) d.pause() } }
    return vc
}

/** 直接录(不开浮层)要的东西:[onStart] 开始一段时记下输入框的字和光标,[onText] 收这一段转出来的字;[stop] 由 [CardVoiceInput] 填,手打字时调它停掉。 */
@Stable
internal class CardVoiceInline(val onStart: () -> Unit, val onText: (String) -> Unit) {
    var stop: () -> Unit = {}
    /** 好好停下这一段(已经转出来的字留着);别的框开始录、或焦点移到别的框时调。 */
    var pause: () -> Unit = {}
    /** 这一段是被别的框停掉的,不提示没听清。开始新一段时清掉。 */
    var quiet by mutableStateOf(false)
    /** 这个框正在录(给输入框画选中态)。 */
    var listening by mutableStateOf(false)
}

/** 同一时间只有一个框在录:开始录时先把正在录的那个框停掉(字留着)。 */
internal object CardVoiceSolo {
    private var current: CardVoiceInline? = null

    fun claim(line: CardVoiceInline) {
        val was = current
        current = line
        if (was != null && was !== line) was.pause()
    }

    /** [line] 拿到焦点了:别的框还在录就停掉。 */
    fun focus(line: CardVoiceInline) {
        val was = current ?: return
        if (was !== line) { current = null; was.pause() }
    }

    fun release(line: CardVoiceInline) { if (current === line) current = null }
}

/**
 * 输入框尾部的话筒:32 的点击区里 18 的话筒,颜色同输入框提示字。
 * [listening] 时按组件库 VoiceMic「录音中」:话筒变品牌橙,外面两圈橙色光圈随实时音量呼吸
 * (安静时轻微慢呼吸,说话越大声光圈扩得越明显、频率越快;减少动效时按音量静态映射在基础圈附近)。读屏报「停止识别」。
 */
@Composable
internal fun CardVoiceMic(
    tag: String = CARD_VOICE,
    tint: Color = HuangerTheme.colors.ink3,
    listening: Boolean = false,
    level: () -> Float = { 0f },
    onClick: () -> Unit,
) {
    val label = stringResource(if (listening) R.string.card_voice_stop else R.string.card_voice_mic)
    val micContext = LocalContext.current
    var feedback by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val reduce = HuangerTheme.reduceMotion
    // 动画相位与实时音量只在绘制阶段读(drawBehind 里),每帧只重画光圈、不重组
    val ringsPhase = rememberVoiceMicPhase(listening && !reduce, level)
    val currentLevel by rememberUpdatedState(level)
    Box(
        Modifier.size(32.dp)
            .drawBehind {
                if (listening) {
                    val r = VoiceMicRings.live(currentLevel(), ringsPhase.value, reduce)
                    drawCircle(VoiceMicRings.Color, radius = r.outer.toPx() / 2, alpha = r.outerAlpha)
                    drawCircle(VoiceMicRings.Color, radius = r.inner.toPx() / 2, alpha = r.innerAlpha)
                }
            }
            .micTapFeedback(feedback)
            .clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClickLabel = label, onClick = {
                MicVibration.click(micContext)
                feedback++
                onClick()
            })
            .semantics { contentDescription = label }.testTag("$tag-mic"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(HuangerIcons.Mic, null, Modifier.size(18.dp).testTag(if (listening) "$tag-mic-on" else "$tag-mic-off"), tint = if (listening) VoiceMicRings.Color else tint)
    }
}

/** 驱动单点听写双圈呼吸的连续相位(0..1 循环),频率随实时音量连续变速。 */
@Composable
internal fun rememberVoiceMicPhase(running: Boolean, level: () -> Float): androidx.compose.runtime.State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    val currentLevel by rememberUpdatedState(level)
    if (running) {
        LaunchedEffect(Unit) {
            var lastNanos = -1L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos < 0L) 0f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    lastNanos = nanos
                    val hz = VoiceMicRings.breathingHz(currentLevel())
                    phase.floatValue = (phase.floatValue + dt * hz) % 1f
                }
            }
        }
    } else {
        phase.floatValue = 0f
    }
    return phase
}

/**
 * 组件库「闲晃/组件/表单/语音按钮 VoiceMic」(5532:24903)录音中的光圈,#FD6715:
 * 录音中 外 28 / 16%、内 20 / 30%;录音中·放大 外 32 / 8%、内 24 / 22%。[at] 的 t=0 是录音中、1 是放大。
 * [live] 在本地实时音量驱动下融合基础呼吸与声音响应:安静时轻微慢呼吸,说话越大声光圈扩得越大、透明度对比和呼吸频率越明显。
 * 单测见 VoiceMicRingsTest。
 */
internal object VoiceMicRings {
    val Color = androidx.compose.ui.graphics.Color(0xFFFD6715)
    const val DURATION_MS = 600
    const val HOLD_MS = 50
    /** Figma 的 EASE_IN_AND_OUT。 */
    val Easing = androidx.compose.animation.core.CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    data class Rings(val outer: androidx.compose.ui.unit.Dp, val outerAlpha: Float, val inner: androidx.compose.ui.unit.Dp, val innerAlpha: Float)

    fun at(t: Float): Rings {
        val k = t.coerceIn(0f, 1f)
        fun lerp(a: Float, b: Float) = a + (b - a) * k
        return Rings(lerp(28f, 32f).dp, lerp(0.16f, 0.08f), lerp(20f, 24f).dp, lerp(0.30f, 0.22f))
    }

    /** 呼吸频率(Hz):安静时约 0.65Hz(约 1.5s 一呼一吸),大声说话时加快到约 2.65Hz 抖动呼吸。 */
    fun breathingHz(level: Float): Float {
        val l = level.coerceIn(0f, 1f)
        return 0.65f + 2.0f * l
    }

    /**
     * 按实时音量 [level](0..1)与连续相位 [phase](0..1)计算双圈尺寸和透明度:
     * - 安静(level=0):在外圈 28..29.2dp、内圈 20..21dp 之间轻微呼吸;
     * - 说话越大声:基础半径向外托起并叠加更大脉动幅度(满格时外圈可达 35.5dp、内圈可达 26.5dp),同时光圈更亮。
     */
    fun live(level: Float, phase: Float, reduceMotion: Boolean = false): Rings {
        val l = level.coerceIn(0f, 1f)
        if (reduceMotion) {
            val outer = 28f + 4f * l
            val inner = 20f + 4f * l
            val outerAlpha = (0.14f + 0.10f * l).coerceIn(0f, 1f)
            val innerAlpha = (0.28f + 0.12f * l).coerceIn(0f, 1f)
            return Rings(outer.dp, outerAlpha, inner.dp, innerAlpha)
        }
        val wave = Easing.transform((0.5f - 0.5f * kotlin.math.cos((phase.coerceIn(0f, 1f) * 2.0 * Math.PI).toFloat())).coerceIn(0f, 1f))
        val swing = 0.28f + 0.72f * l
        val lift = 0.55f * l
        val outer = 28f + 2.5f * lift + (4f + 2.2f * l) * swing * wave
        val inner = 20f + 2.0f * lift + (4f + 1.5f * l) * swing * wave
        val outerBaseAlpha = 0.13f + 0.14f * l
        val innerBaseAlpha = 0.26f + 0.18f * l
        val outerAlpha = (outerBaseAlpha - (0.04f + 0.08f * l) * wave).coerceIn(0.05f, 1f)
        val innerAlpha = (innerBaseAlpha - (0.05f + 0.09f * l) * wave).coerceIn(0.10f, 1f)
        return Rings(outer.dp, outerAlpha, inner.dp, innerAlpha)
    }
}

/**
 * 语音转写浮层:上面是底部输入栏听写时那样的文本框(流动渐变 + 声波,白字;停了以后渐变不动),
 * 转出来的字实时填进去,能手改;右上角暂停 / 接着说。出错时下面一句说明(已转的字留着)。最下面「取消」「确定」。
 */
@Composable
private fun CardVoicePanel(vc: CardVoiceController, tag: String, buttons: CardVoiceButtons, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val c = HuangerTheme.colors
    val d = vc.dictation
    val reduce = HuangerTheme.reduceMotion
    val shape = RoundedCornerShape(16.dp)
    val boxShape = RoundedCornerShape(12.dp)
    val tones = voiceTones(VoiceMode.Send)
    val motion = voiceMotion(running = !reduce && d.listening, level = { d.level })
    // 文本框里的光标:字从外面(转写)变了就放到末尾
    var tfv by remember { mutableStateOf(TextFieldValue(d.text, TextRange(d.text.length))) }
    val shown = if (tfv.text == d.text) tfv else TextFieldValue(d.text, TextRange(d.text.length))
    Column(
        Modifier.fillMaxWidth().floatShadow(c, shape).background(c.surface, shape).padding(8.dp).testTag("$tag-panel"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().voiceFlow(tones, motion, { d.level }, boxShape).padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (d.listening) RecDot(armed = false, level = d.level)
                Text(
                    if (d.listening) ChatCopy.clock(d.elapsedMs) else stringResource(R.string.card_voice_paused),
                    Modifier.padding(start = if (d.listening) 8.dp else 0.dp).weight(1f),
                    style = HeadText, color = c.onAccent.copy(alpha = 0.85f), maxLines = 1,
                )
                if (vc.engine.isNotEmpty()) Text(vc.engine, style = HeadText, color = c.onAccent.copy(alpha = 0.7f), maxLines = 1)
                if (d.listening) CardVoiceStop(tag, enabled = !d.finishing, reduce = reduce) { d.pause() }
                else {
                    val resume = stringResource(R.string.card_voice_resume)
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = !d.finishing, role = Role.Button, onClickLabel = resume) { vc.begin() }
                            .semantics { contentDescription = resume }.testTag("$tag-toggle"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(HuangerIcons.Mic, null, Modifier.size(18.dp), tint = c.onAccent)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(top = 4.dp, end = 6.dp)) {
                if (d.text.isEmpty()) Text(
                    stringResource(if (d.listening) R.string.voice_say_now else R.string.card_voice_empty),
                    style = PanelText, color = c.onAccent.copy(alpha = 0.7f),
                )
                BasicTextField(
                    shown, { v -> tfv = v; if (v.text != d.text) d.edit(v.text) },
                    // 改转写出来的字时拖光标不拉对话页的左右抽屉(0.7.3.3,见 ChatSwipeGuard)
                    Modifier.fillMaxWidth().testTag("$tag-text").chatSwipeExempt(),
                    textStyle = PanelText.copy(color = c.onAccent), maxLines = 6, cursorBrush = SolidColor(c.onAccent),
                )
            }
            if (d.listening) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                VoiceWave(d.level, flat = d.finishing, reduceMotion = reduce, color = c.onAccent)
                Spacer(Modifier.width(8.dp))
                VoiceCopy.countdown(d.elapsedMs)?.let { Text(it, style = HeadText, color = c.onAccent) }
            }
        }
        val why = d.failure
        val problem = when {
            why != null -> stringResource(R.string.card_voice_kept, VoiceCopy.failure(why))
            d.noMatch -> VoiceCopy.NO_MATCH
            else -> null
        }
        problem?.let { Text(it, Modifier.padding(horizontal = 4.dp).testTag("$tag-problem"), style = NoticeText, color = c.warn) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            buttons(tag, !d.finishing && (d.text.isNotBlank() || (d.listening && !vc.live)), onCancel, onConfirm)
        }
    }
}

/** 浮层底下那一行按钮:参数依次是测试标签前缀、「确定」能不能点、取消、确定;两个按钮在行里等分。 */
internal typealias CardVoiceButtons = @Composable RowScope.(tag: String, confirmEnabled: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) -> Unit

internal val DefaultCardVoiceButtons: CardVoiceButtons = { tag, confirmEnabled, onCancel, onConfirm ->
    HuangerButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f).testTag("$tag-cancel"), kind = ButtonKind.Tonal, size = ButtonSize.Small)
    HuangerButton(
        stringResource(R.string.card_voice_confirm), onConfirm, Modifier.weight(1f).testTag("$tag-confirm"), size = ButtonSize.Small,
        enabled = confirmEnabled,
    )
}

/** 卡片输入框语音输入的测试标签前缀:话筒 `-mic`、浮层 `-panel`、浮层文本框 `-text`、`-confirm`、`-cancel`、`-toggle`、`-notice`、`-problem`。 */
internal const val CARD_VOICE = "card-voice"

/**
 * 录音中的「停止识别」按钮(0.6.18):白色胶囊里一个红色实心方块 + 「点击停止」,外圈一层随录音呼吸的白色光晕
 * (减少动效时不动);按下时胶囊缩小、变暗,松手回弹。白底红字放在浮层的橙色流动底上,深浅主题都清楚。
 * 读屏报「停止识别」。点了停下这一段(实时引擎按已听到的收尾)。
 */
@Composable
private fun CardVoiceStop(tag: String, enabled: Boolean, reduce: Boolean, onStop: () -> Unit) {
    val label = stringResource(R.string.card_voice_stop)
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) CardVoiceStopStyle.PRESSED_SCALE else 1f, label = "stop-press")
    val halo = if (reduce || !enabled) 0f else androidx.compose.animation.core.rememberInfiniteTransition(label = "stop-halo").animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(800), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "stop-halo-v",
    ).value
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier.padding(start = 8.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (enabled) 1f else 0.6f }
            .drawBehind {
                if (halo > 0f) {
                    val grow = 3.dp.toPx() * halo
                    drawRoundRect(
                        Color.White.copy(alpha = 0.35f * (1f - halo * 0.5f)),
                        topLeft = androidx.compose.ui.geometry.Offset(-grow, -grow),
                        size = androidx.compose.ui.geometry.Size(size.width + 2 * grow, size.height + 2 * grow),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2 + grow),
                    )
                }
            }
            .clip(shape)
            .background(if (pressed) CardVoiceStopStyle.PressedBg else CardVoiceStopStyle.Bg, shape)
            .clickable(interaction, androidx.compose.material3.ripple(color = CardVoiceStopStyle.Red), enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onStop)
            .semantics { contentDescription = label }
            .testTag("$tag-toggle")
            .heightIn(min = 32.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(CardVoiceStopStyle.Square).background(CardVoiceStopStyle.Red, RoundedCornerShape(2.dp)).testTag("$tag-stop-square"))
            Text(stringResource(R.string.card_voice_tap_stop), style = StopText, color = CardVoiceStopStyle.Red, maxLines = 1)
        }
    }
}

/** 停止按钮的取值:白底(按下浅灰)、录音红 #D32F2F、10dp 实心方块、按下缩到 92%。单测见 CardVoiceStopStyleTest。 */
internal object CardVoiceStopStyle {
    val Bg = Color.White
    val PressedBg = Color(0xFFEDEDED)
    val Red = Color(0xFFD32F2F)
    val Square = 10.dp
    const val PRESSED_SCALE = 0.92f
}

private val StopText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)

private val HeadText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
private val PanelText = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
private val NoticeText = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)

