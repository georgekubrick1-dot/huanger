package ai.xianhuang.agent.capsule

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.ChatCopy
import ai.xianhuang.agent.ui.Spinner
import ai.xianhuang.agent.ui.VoiceCopy
import ai.xianhuang.agent.ui.VoiceDropButton
import ai.xianhuang.agent.ui.VoiceMode
import ai.xianhuang.agent.ui.VoiceSlideHint
import ai.xianhuang.agent.ui.VoiceWave
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.voice.HoldToTalk
import ai.xianhuang.agent.voice.SpeechEngineSpec
import ai.xianhuang.agent.voice.VoiceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 悬浮胶囊长按说话,规则和对话输入栏一样:松开直接发出,按着往上滑过一段进取消区(变红)松开就不要了,滑回来又恢复发送。
 * 松开时落在哪([CapsuleVoice.drop])、发出后胶囊上闪的那句([CapsuleVoice.sent]),
 * 一次说话的会话和界面状态([CapsuleTalk],状态机用和输入栏同一个 [HoldToTalk]),
 * 和按住时浮在胶囊旁边的面板([CapsuleVoicePanel]:说给谁、实时的字、波形,「松开发送,上滑取消」提示)。
 * 说完交给谁、怎么发由 [CapsuleController] 定(和双击发屏幕同一套找目标)。
 */
object CapsuleVoice {
    /**
     * 松开时去哪,和对话输入栏的三个落点([HoldToTalk.Destination])一一对应:直接发出、放进输入框(打开闲晃,字填进
     * 对话输入框不发,自己改了再发)、丢掉。
     */
    enum class Drop { Send, Edit, Cancel, Stop }

    /** 对应输入栏状态机里的落点。 */
    fun destination(drop: Drop): HoldToTalk.Destination = when (drop) {
        Drop.Send -> HoldToTalk.Destination.Send
        Drop.Edit -> HoldToTalk.Destination.Edit
        // 停止:这段话不要了,把正在跑的任务停下(停的是同一条 TaskService.cancel,不另写一套)
        Drop.Cancel, Drop.Stop -> HoldToTalk.Destination.Cancel
    }

    /** 胶囊上闪的那句里最多带几个字。 */
    private const val SENT_CHARS = 12

    /**
     * 往上滑多少算进了取消区:平时 [liftPx](和输入栏一样 80dp);胶囊贴着屏幕顶、上面没那么多地方时
     * 按手指上面剩下的六成算,但不少于 [minPx],免得手指一抖就取消。
     */
    fun cancelLift(pressY: Float, liftPx: Float, minPx: Float): Float =
        minOf(liftPx, maxOf(minPx, pressY * 0.6f))

    /**
     * 手指从按下处 [pressY] 移到 ([x], [y])(屏幕坐标)时落在哪:落在某个按钮([targets])上就是那个按钮;
     * 不在按钮上时照旧:往上滑过 [liftPx] 是取消,其余(含原地松开、滑回来)是发送。
     */
    fun drop(pressY: Float, y: Float, liftPx: Float, x: Float = Float.NaN, targets: Targets? = null): Drop =
        targets?.takeIf { !x.isNaN() }?.hit(x, y) ?: if (pressY - y > liftPx) Drop.Cancel else Drop.Send

    /** 屏幕上的一块(像素,屏幕坐标)。 */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
        fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
        fun inflate(by: Float) = Box(left - by, top - by, right + by, bottom + by)
        fun union(o: Box) = Box(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))
    }

    /**
     * 按住胶囊时浮出的三个按钮在屏幕上的位置。手指落在按钮四周 [slop] 以内也算(手指比按钮粗);
     * 几个都够得着时取中心最近的那个。
     */
    data class Targets(val send: Box, val edit: Box, val cancel: Box, val slop: Float = 0f, val stop: Box? = null) {
        val all: List<Pair<Drop, Box>> get() = listOfNotNull(Drop.Send to send, Drop.Edit to edit, Drop.Cancel to cancel, stop?.let { Drop.Stop to it })
        val bounds: Box get() = all.map { it.second }.reduce(Box::union)

        fun hit(x: Float, y: Float): Drop? = all.filter { it.second.inflate(slop).contains(x, y) }
            .minByOrNull { (_, b) -> (b.centerX - x) * (b.centerX - x) + (b.centerY - y) * (b.centerY - y) }?.first
    }

    /**
     * 三个按钮排成一行,从胶囊 [ball](看得见的那颗,屏幕坐标)朝屏幕里面展开:贴左边时往右排,贴右边时往左排,
     * 离胶囊最近的是「发送」,然后「输入框」,最远的「取消」(拇指往里伸,先碰到最常用的)。
     * 按钮边长 [size]、间距 [gap]、离胶囊 [offset];整行夹在 [safe](避开状态栏、刘海、手势条和屏幕边)以内,
     * 胶囊贴着顶或底时按钮行也不出去。
     */
    fun targets(ball: Box, side: DockSide, safe: Box, size: Float, gap: Float, offset: Float, slop: Float = gap / 2, stop: Boolean = false): Targets {
        // 晃儿在干活时多一个「停止」(0.7.0.1 一键停止),排在最远
        val n = if (stop) 4 else 3
        val row = n * size + (n - 1) * gap
        val left = if (side == DockSide.Left) ball.right + offset else ball.left - offset - row
        val x0 = left.coerceIn(safe.left, maxOf(safe.left, safe.right - row))
        // 胶囊很宽(上面闪着一句)或屏幕很窄、旁边排不下:那一行挪到胶囊上面(上面没地方就下面),不压在胶囊上
        val beside = x0 >= ball.right || x0 + row <= ball.left
        val want = when {
            beside -> ball.centerY - size / 2
            ball.top - offset - size >= safe.top -> ball.top - offset - size
            else -> ball.bottom + offset
        }
        val top = want.coerceIn(safe.top, maxOf(safe.top, safe.bottom - size))
        fun at(i: Int) = Box(x0 + i * (size + gap), top, x0 + i * (size + gap) + size, top + size)
        // 从胶囊往里数第 0、1、2 个
        val order = (0 until n).toList().let { if (side == DockSide.Left) it else it.reversed() }
        return Targets(send = at(order[0]), edit = at(order[1]), cancel = at(order[2]), slop = slop, stop = if (stop) at(order[3]) else null)
    }

    /** 发出后胶囊上那句:插话、回答还是发出,后面带说的话的前几个字。 */
    fun sent(kind: CardInputKind, text: String): String {
        val head = text.trim().let { if (it.length > SENT_CHARS) it.take(SENT_CHARS) + "…" else it }
        return when (kind) {
            CardInputKind.Steer -> tr(R.string.capsule_voice_steered, head)
            CardInputKind.Answer -> tr(R.string.capsule_voice_answered, head)
            CardInputKind.Continue, CardInputKind.Start -> tr(R.string.capsule_voice_sent, head)
        }
    }

    /** U-4:真发出去了([sentTo] 不为 null)才有「已插话 / 已回答 / 已发出」;没发出为 null,调用方把字放回输入框。 */
    fun sentNote(kind: CardInputKind, text: String, sentTo: String?): String? = sentTo?.let { sent(kind, text) }

    /** 胶囊上的一句话是怎么发出的:按住说话(含读屏的「说话」)、卡片输入框里打字、截屏(双击或卡片里截的)。 */
    enum class Via { Voice, Typed, Screen }

    /**
     * 按 [kind] 发出的一句话进哪个对话:插话、回答、接着说进那个任务的对话 [runConversation](没有任务时发不出,为 null);
     * 开始说进 [conversation],没有时用 [newConversation] 新开一个。
     */
    fun destination(kind: CardInputKind, runConversation: String?, conversation: String?, newConversation: () -> String): String? =
        when (kind) {
            CardInputKind.Steer, CardInputKind.Answer, CardInputKind.Continue -> runConversation
            CardInputKind.Start -> conversation ?: newConversation()
        }

    /**
     * 松开在「输入框」上时字放进哪个对话:有任务的放进任务所在的对话 [runConversation],否则是卡片接着的对话 [conversation];
     * 都没有(闲着时按住说、选了新对话)为 null,由调用方新开一个。
     */
    fun editTarget(runConversation: String?, conversation: String?): String? = runConversation ?: conversation

    /**
     * 发出之后要不要把 App 拉到前台、打开哪个对话:只有按住说话松开发出的([Via.Voice])打开它进的那个对话 [sentTo];
     * 打字、截屏发出的不拉起,没发出去([sentTo] 为 null:上滑取消、没听清、没有可发的地方)也不拉起。
     */
    fun openAfterSend(via: Via, sentTo: String?): String? = sentTo?.takeIf { via == Via.Voice }

    /** 面板顶上那句:说给谁。和卡片输入框交给谁一致;没有输入框(要你接管、同意)或开新对话时是「在听」。 */
    fun title(card: CardView?): String {
        val input = card?.let(CapsuleCards::input)?.kind ?: return tr(R.string.voice_listening)
        val goal = when (card) {
            is CardView.Detail -> card.run.run.goal
            is CardView.Chat -> card.run?.run?.goal ?: card.title.takeIf { card.target != null }
            is CardView.Kept -> null
        }?.takeIf { it.isNotBlank() }
        return when (input) {
            CardInputKind.Steer -> goal?.let { tr(R.string.voice_steer_to, it) } ?: tr(R.string.voice_listening)
            CardInputKind.Answer -> tr(R.string.capsule_voice_answer_title)
            CardInputKind.Continue, CardInputKind.Start -> goal?.let { tr(R.string.capsule_voice_continue_title, it) } ?: tr(R.string.voice_listening)
        }
    }
}

/**
 * 松开后等结果:到 [ms] 还没有人取消就调 [onTimeout]。
 * [arm] 重新计时(上一次作废);会话交出结果、重新按住、面板收起时 [cancel]。
 * 单独拎出来是为了能测:引擎卡住时面板一定要自己收掉。
 */
internal class VoiceWait(private val scope: CoroutineScope, private val onTimeout: () -> Unit) {
    private var job: Job? = null

    fun arm(ms: Long) {
        cancel()
        job = scope.launch {
            delay(ms)
            onTimeout()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}

/**
 * 胶囊上一次说话:开会话([begin])、收事件、按着时推计时、手指移动时算落点([move])、松开([finish])。
 * 用手指按着时([byTouch])落点跟着手指(上滑过 [lift] 是取消);读屏的「说话」没有手指,只会发出。说完([HoldToTalk.State.Done]、
 * [HoldToTalk.State.Problem])交给 [onResult]。手还按着时会话先结束了,结果由 [HoldToTalk] 留着,
 * 等手指离开按那时的落点处理(在取消区就丢掉,其余发出);读屏没有手指,会话一结束就当「发出」。
 * 松开后在转、手指又按下:旧的那段不要了,重新开始听。只在主线程用。
 */
internal class CapsuleTalk(
    private val context: Context,
    private val voice: () -> VoiceSource,
    private val scope: CoroutineScope,
    private val onResult: (HoldToTalk.State) -> Unit,
) {
    /** [begin] 的结果:开始了,或者为什么没开始。 */
    sealed interface Begin {
        data object Started : Begin
        data object NoPermission : Begin
        data class Unavailable(val why: SpeechEngineSpec.Why) : Begin
    }

    // 「太短」从手指按下算:开始听时已经按了 HOLD_MS,状态机只再数剩下的
    val hold = HoldToTalk(clock = SystemClock::elapsedRealtime, maxMs = MAX_MS, minMs = MIN_TOTAL_MS - HOLD_MS)

    /** 面板在显示(按着、或松开后在转)。 */
    var active by mutableStateOf(false)
        private set
    /** 已松开(或读屏的「发出」),在等字。 */
    var released by mutableStateOf(false)
        private set
    var byTouch by mutableStateOf(true)
        private set
    var aim by mutableStateOf(CapsuleVoice.Drop.Send)
        private set
    /** 手指此刻停在哪个按钮上(高亮、放大那个);不在按钮上为 null。 */
    var hover by mutableStateOf<CapsuleVoice.Drop?>(null)
        private set
    var title by mutableStateOf("")
    var engine by mutableStateOf("")
        private set

    /** 手指按下处(屏幕纵坐标)和往上滑多少算取消;读屏时没用。 */
    private var pressY = 0f
    private var lift = Float.MAX_VALUE
    /** 三个按钮此刻在屏幕上的位置(由面板量好告诉这里);还没量到时只按上滑算。 */
    var targets: CapsuleVoice.Targets? = null
    /** 手指移进了另一个落点(换按钮、进出取消区):轻震一下。 */
    var onAimChanged: (CapsuleVoice.Drop) -> Unit = {}
    private var collector: Job? = null
    private var ticker: Job? = null
    private var watcher: Job? = null
    /** 松开后等结果的兜底,见 [armWatchdog];[waitMs] 按这次用的引擎定。 */
    private val watchdog = VoiceWait(scope) {
        if (!active || !released) return@VoiceWait
        abort()
        onResult(HoldToTalk.State.Problem(null))
    }
    private var waitMs = WAIT_PROVIDER_MS
    private var startedAt = 0L

    /**
     * 能不能用、有没有录音权限:都行才开始听。胶囊不是 Activity,弹不了系统的权限框。
     * [targets] 是这次按住时三个按钮的位置(屏幕坐标);读屏没有手指,不给。
     */
    fun begin(
        title: String, byTouch: Boolean, pressY: Float = 0f, liftPx: Float = Float.MAX_VALUE,
        targets: CapsuleVoice.Targets? = null,
    ): Begin {
        if (active && !released) return Begin.Started
        val source = voice()
        val spec = source.spec()
        if (spec is SpeechEngineSpec.Unavailable) return Begin.Unavailable(spec.why)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return Begin.NoPermission
        // 上一段松开后还在转(服务商卡住、或自带识别在收尾):用户重新按,上一段不要了;会话由 press 取消
        if (active) stop()
        hold.reset()
        val session = source.start()
        this.title = title
        this.byTouch = byTouch
        engine = VoiceCopy.engine(spec)
        waitMs = when (spec) {
            is SpeechEngineSpec.System -> WAIT_SYSTEM_MS
            is SpeechEngineSpec.Provider -> WAIT_PROVIDER_MS
            else -> WAIT_STREAM_MS
        }
        aim = CapsuleVoice.Drop.Send
        hover = null
        this.targets = targets.takeIf { byTouch }
        released = false
        this.pressY = pressY
        lift = liftPx
        startedAt = SystemClock.elapsedRealtime()
        hold.press(session)
        active = true
        collector = scope.launch { session.events.collect { hold.onEvent(it) } }
        watcher = scope.launch {
            hold.state.collect { s ->
                // 读屏没有手指可等:会话自己结束了就当按了「发出」
                if (s is HoldToTalk.State.Listening && s.ended && !this@CapsuleTalk.byTouch) finish(CapsuleVoice.Drop.Send)
                if (s is HoldToTalk.State.Done || s is HoldToTalk.State.Problem) {
                    stop()
                    hold.reset()
                    onResult(s)
                }
            }
        }
        ticker = scope.launch {
            while (active && !released) {
                delay(TICK_MS)
                // 到点按此刻的落点收尾(状态机到点也会自己松开,但它不知道落点)
                if (SystemClock.elapsedRealtime() - startedAt >= MAX_MS) finish(aim) else hold.tick()
            }
        }
        return Begin.Started
    }

    /** 手指移到了屏幕坐标 ([x], [y]):落在按钮上就是那个按钮;不在按钮上时上滑过 [lift] 进取消区,滑回来恢复发送。 */
    fun move(x: Float, y: Float) {
        if (!active || released || !byTouch) return
        val t = targets
        val over = t?.hit(x, y)
        val next = over ?: CapsuleVoice.drop(pressY, y, lift)
        hover = over
        if (next != aim) {
            aim = next
            onAimChanged(next)
        }
        // 状态机也要知道手指在哪个落点上:会话在按着时出错,停在取消上就不提示
        hold.aim(CapsuleVoice.destination(next))
    }

    /** 手指在屏幕坐标 ([x], [y]) 离开:按那里的落点收尾。 */
    fun lift(x: Float, y: Float) {
        if (!byTouch) return
        finish(if (active && !released) CapsuleVoice.drop(pressY, y, lift, x, targets) else aim)
    }

    /** 松开在「停止」上:这段话丢掉,由 [CapsuleController] 停掉正在跑的任务。 */
    var onStop: () -> Unit = {}

    /** 松开(或读屏的「发出」):取消就丢掉,停止就丢掉并停任务,否则收尾等字(放进输入框的识别完不发,交给闲晃的输入框)。 */
    fun finish(at: CapsuleVoice.Drop) {
        if (!active || released) return
        if (at == CapsuleVoice.Drop.Cancel || at == CapsuleVoice.Drop.Stop) {
            abort()
            if (at == CapsuleVoice.Drop.Stop) onStop()
            return
        }
        aim = at
        hover = null
        released = true
        hold.aim(CapsuleVoice.destination(at))
        hold.release()
        armWatchdog()
    }

    /**
     * 松开后的兜底:引擎自己的收尾时限(自带识别 2 秒,流式连接加收尾约 20 秒,整段转写 30 秒)之外再留一点余量,
     * 到点还没交出结果就收起面板、当没听清。会话卡住时面板不会一直停在「转文字…」留在屏幕上。
     */
    private fun armWatchdog() {
        if (!active || !released) return
        watchdog.arm(waitMs)
    }

    /** 这一段不要了(滑进取消区松开、胶囊被拆、触摸被系统收走)。可以重复调。 */
    fun abort() {
        stop()
        hold.dispose()
    }

    private fun stop() {
        active = false
        released = false
        ticker?.cancel()
        ticker = null
        watcher?.cancel()
        watcher = null
        collector?.cancel()
        collector = null
        watchdog.cancel()
    }

    companion object {
        /** 按住不动这么久才算长按(毫秒)。 */
        const val HOLD_MS = 400L
        /** 从手指按下算,不到这么久松开就当没听清。 */
        const val MIN_TOTAL_MS = 500L
        /** 往上滑过这么多(dp)进取消区,和输入栏一样;胶囊贴着屏幕顶时最少 [MIN_LIFT_DP]。 */
        const val LIFT_DP = 80
        const val MIN_LIFT_DP = 32
        const val MAX_MS = 60_000L
        private const val TICK_MS = 100L
        /** 松开后等结果的上限,在引擎自己的收尾时限上各留一点余量(见 [armWatchdog])。 */
        private const val WAIT_SYSTEM_MS = 8_000L
        private const val WAIT_STREAM_MS = 25_000L
        private const val WAIT_PROVIDER_MS = 35_000L
    }
}

/** 面板离胶囊多远、提示离面板多远。 */
private val PanelGap = 16.dp
private val HintGap = 14.dp
private val PanelShape = RoundedCornerShape(24.dp)
private val HeadText = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp)
private val TimeText = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp, fontFeatureSettings = "tnum")
private val ChipText = TextStyle(fontSize = 11.5.sp, lineHeight = 15.sp)
private val SaidText = TextStyle(fontSize = 17.5.sp, lineHeight = 26.sp)
private val FootText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
/** 背后的 App 稍微压暗,注意力在面板上。 */
private const val DIM = 0.28f

/** 胶囊上的落点对应输入栏的哪种配色。 */
internal fun CapsuleVoice.Drop.mode(): VoiceMode = when (this) {
    CapsuleVoice.Drop.Send -> VoiceMode.Send
    CapsuleVoice.Drop.Edit -> VoiceMode.Edit
    CapsuleVoice.Drop.Cancel -> VoiceMode.Cancel
    CapsuleVoice.Drop.Stop -> VoiceMode.Stop
}

/**
 * 按住胶囊说话时整屏的那一层(不接触摸):背后稍微压暗;胶囊朝屏幕里面一排三个落点按钮(发送、输入框、取消,位置见
 * [CapsuleVoice.targets],屏幕坐标,这一层的窗口铺满整屏、从屏幕左上角起);面板贴着胶囊和按钮那一行
 * ([anchorTop]..[anchorBottom],屏幕纵坐标)那一边,放得下就在上面,否则在下面;提示在面板外侧(离胶囊更远),
 * 落点变了跟着变色。[insetTop]/[insetBottom] 是状态栏、底部手势条占的高度。
 */
@Composable
internal fun CapsuleVoicePanel(talk: CapsuleTalk, anchorTop: Int, anchorBottom: Int, insetTop: Int, insetBottom: Int) {
    if (!talk.active) return
    val state by talk.hold.state.collectAsState()
    val dim by animateFloatAsState(DIM, if (HuangerTheme.reduceMotion) snap() else tween(200), label = "voice-dim")
    val targets = talk.targets
    val buttons = talk.byTouch && !talk.released && targets != null
    Layout(
        content = {
            // 松开后在转时藏起来(位置照样留着,面板不跳)
            Box(Modifier.alpha(if (talk.byTouch && !talk.released) 1f else 0f)) {
                VoiceSlideHint(
                    talk.aim.mode(), tag = "capsule-voice-hint",
                    idleText = if (targets != null) stringResource(R.string.capsule_voice_hint_targets) else null,
                )
            }
            Panel(talk, state)
            if (buttons) targets?.all?.forEach { (drop, _) ->
                VoiceDropButton(drop.mode(), hot = talk.hover == drop, tag = "capsule-voice-${drop.name.lowercase()}")
            }
        },
        modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)).testTag("capsule-voice"),
    ) { measurables, cons ->
        val loose = cons.copy(minWidth = 0, minHeight = 0)
        val hint = measurables[0].measure(loose)
        val panel = measurables[1].measure(loose)
        val boxes = if (buttons) targets?.all.orEmpty() else emptyList()
        val keys = measurables.drop(2).mapIndexed { i, m ->
            val b = boxes[i].second
            m.measure(androidx.compose.ui.unit.Constraints.fixed(b.width.toInt(), b.height.toInt())) to b
        }
        val gap = PanelGap.roundToPx()
        val between = HintGap.roundToPx()
        val total = hint.height + between + panel.height
        val top = insetTop + gap
        val bottom = cons.maxHeight - insetBottom - gap
        // 胶囊上面放得下就放上面(提示在最上),否则放下面(提示在最下)
        val goBelow = anchorTop - gap - total < top
        val groupTop = (if (goBelow) anchorBottom + gap else anchorTop - gap - total)
            .coerceAtMost(bottom - total).coerceAtLeast(top)
        layout(cons.maxWidth, cons.maxHeight) {
            if (goBelow) {
                panel.place((cons.maxWidth - panel.width) / 2, groupTop)
                hint.place((cons.maxWidth - hint.width) / 2, groupTop + panel.height + between)
            } else {
                hint.place((cons.maxWidth - hint.width) / 2, groupTop)
                panel.place((cons.maxWidth - panel.width) / 2, groupTop + hint.height + between)
            }
            keys.forEach { (p, b) -> p.place(b.left.toInt(), b.top.toInt()) }
        }
    }
}

/** 面板:顶上在录的点、说给谁、用的哪个转文字、用时;中间实时的字;波形;底下松开会怎样。 */
@Composable
private fun Panel(talk: CapsuleTalk, state: HoldToTalk.State) {
    val c = HuangerTheme.colors
    val listening = state as? HoldToTalk.State.Listening
    val converting = talk.released || state is HoldToTalk.State.Converting
    val aim = if (converting) CapsuleVoice.Drop.Send else talk.aim
    val cancel = aim == CapsuleVoice.Drop.Cancel
    val edit = aim == CapsuleVoice.Drop.Edit
    Column(
        Modifier.padding(horizontal = 14.dp).widthIn(max = 520.dp).fillMaxWidth()
            .glass(c, PanelShape, need = false)
            .then(if (cancel) Modifier.border(1.5.dp, c.bad, PanelShape) else if (edit) Modifier.border(1.5.dp, c.warnSolid, PanelShape) else Modifier)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)
            .testTag("capsule-voice-panel"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val dot = when {
                cancel -> c.bad
                edit -> c.warnSolid
                converting -> c.ink2
                else -> c.accent
            }
            Box(Modifier.size(8.dp).drawBehind { drawCircle(dot) })
            Text(talk.title, Modifier.weight(1f, fill = false), style = HeadText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (talk.engine.isNotEmpty()) {
                Text(
                    talk.engine, Modifier.background(c.fill, RoundedCornerShape(7.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
                    style = ChipText, color = c.ink2, maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            listening?.let { Text(ChatCopy.clock(it.elapsedMs), style = TimeText, color = c.ink3) }
        }
        val heard = listening?.let { it.stable + it.tail }.orEmpty()
        val words = buildAnnotatedString {
            if (heard.isEmpty()) {
                val ghost = when {
                    converting -> ""
                    listening?.live == true -> stringResource(R.string.voice_say_now)
                    else -> stringResource(R.string.voice_recording)
                }
                withStyle(SpanStyle(color = c.ink3)) { append(ghost) }
            } else {
                withStyle(SpanStyle(color = c.ink)) { append(listening?.stable.orEmpty()) }
                withStyle(SpanStyle(color = c.ink2)) { append(listening?.tail.orEmpty()) }
            }
        }
        if (converting && heard.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 52.dp).testTag("capsule-voice-sending"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                Spinner(Modifier.size(15.dp), spinning = !HuangerTheme.reduceMotion, track = c.accentSoft, head = c.accent)
                Text(stringResource(if (talk.aim == CapsuleVoice.Drop.Edit) R.string.voice_editing else R.string.voice_sending), style = SaidText, color = c.ink2, maxLines = 1)
            }
        } else {
            Text(
                words,
                Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 52.dp).alpha(if (cancel) 0.4f else 1f),
                style = if (cancel) SaidText.copy(textDecoration = TextDecoration.LineThrough) else SaidText,
                maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
        }
        if (!converting) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                VoiceWave(listening?.level ?: 0f, flat = cancel, reduceMotion = HuangerTheme.reduceMotion, color = if (cancel) c.ink3 else c.accent)
            }
        }
        // 在转时中间已经写着「转文字…」,底下不再重复
        if (converting) return@Column
        val foot = when {
            !talk.byTouch -> stringResource(R.string.capsule_voice_foot_a11y)
            cancel -> stringResource(R.string.voice_release_cancel)
            edit -> stringResource(R.string.voice_release_edit)
            listening?.live == true -> stringResource(R.string.voice_foot_send)
            else -> stringResource(R.string.voice_foot_convert_send)
        }
        Text(foot, Modifier.fillMaxWidth().padding(top = 8.dp), style = FootText, color = c.ink3, maxLines = 2)
    }
}

/** 长按胶囊时要不要多一个「停止」(0.7.0.1 一键停止):晃儿正在干活或停着等你时才有,停的是 [runKey] 那件事。 */
internal object CapsuleStop {
    private val WORKING = setOf(
        CapsuleKind.Running, CapsuleKind.Held, CapsuleKind.HandedOver, CapsuleKind.NeedTakeover,
        CapsuleKind.NeedConfirm, CapsuleKind.NeedAnswer, CapsuleKind.NeedStep,
    )

    fun target(kind: CapsuleKind?, runKey: String?): String? = runKey?.takeIf { kind in WORKING }
}
