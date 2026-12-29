package ai.xianhuang.agent.capsule

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

import androidx.compose.runtime.produceState

import ai.xianhuang.agent.ui.KeptPageCopy
import ai.xianhuang.agent.ui.AgentTakeoverCard
import ai.xianhuang.agent.ui.TakeoverCardModel
import ai.xianhuang.agent.takeover.Takeover

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.core.userscreen.CapturedScreen
import ai.xianhuang.agent.ui.MarkdownText
import ai.xianhuang.agent.ui.ScreenCopy
import ai.xianhuang.agent.ui.ScreenThumb
import ai.xianhuang.agent.ui.UserMessage
import androidx.compose.ui.graphics.ImageBitmap
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerLogo
import ai.xianhuang.agent.ui.components.StepItem
import ai.xianhuang.agent.ui.components.StepState
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerMotion
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.voice.HoldToTalk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private val CardShape = ai.xianhuang.agent.ui.ChatShapes.Card
private val ScreenShape = RoundedCornerShape(14.dp)
private val CardWidth = 322.dp
private val ScreenWidth = 104.dp
private val ZoomWidth = 300.dp
private val Title = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
private val Sub = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
/** 标题下面那一行状态(17 稿:10/14,前面 5dp 圆点),同对话页顶栏 [ai.xianhuang.agent.ui.ChatText.Status]。 */
private val Status = ai.xianhuang.agent.ui.ChatText.Status
/**
 * 正文 13/20,同对话页 [ai.xianhuang.agent.ui.ChatText.Body]。0.7.0.0 对话信息流正文调到 15/23([ai.xianhuang.agent.ui.ChatText.Feed]),
 * 胶囊卡片不跟:卡片只有 322 宽,标题 14、副标题 12,正文放到 15 会比标题大、来回挤成长条。
 */
private val Body = ai.xianhuang.agent.ui.ChatText.Body
private val Strong = Body.copy(fontWeight = FontWeight.SemiBold)
private val Step = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)

/** 卡片上的固定说法(按钮、链接、读屏描述)。 */
object CardCopy {
    val STOP: String get() = tr(R.string.chat_stop)
    /** 大窗停止键的读屏说法:说清停的是什么。 */
    val STOP_TASK: String get() = tr(R.string.capsule_stop_task)
    val RESUME: String get() = tr(R.string.chat_continue)
    val HAND_BACK_DONE: String get() = tr(R.string.capsule_hand_back_done)
    /** 暂停原因是 App 在主屏上由用户在用(拉到主屏、为打字挪到主屏):按钮写「做好了，交回」。 */
    fun handsBack(why: String): Boolean = why == ai.xianhuang.agent.task.TaskGate.MOVED_AWAY || why == ai.xianhuang.agent.task.TaskGate.MOVED_FOR_TYPING
    /** 和对话页的确认卡同一套说法。 */
    val APPROVE_ONCE_ONLY: String get() = tr(R.string.chat_allow_once)
    val APPROVE_FOR_TASK: String get() = tr(R.string.confirm_allow_task)
    val DECLINE: String get() = tr(R.string.chat_refuse)
    val SEE_PROCESS: String get() = tr(R.string.card_see_process)
    val BACK_TO_HUANGER: String get() = tr(R.string.card_back_to_huanger)
    val SEND: String get() = tr(R.string.chat_send)
    val NEW_CHAT: String get() = tr(R.string.chat_new)
    val CONTINUE_LAST: String get() = tr(R.string.card_continue_last)
    val COLLAPSE: String get() = tr(R.string.collapse)
    val SCREEN: String get() = tr(R.string.card_screen)
    val SCREEN_LABEL: String get() = tr(R.string.card_screen_label)
    val ZOOMED: String get() = tr(R.string.card_zoomed)
    val ZOOM_HINT: String get() = tr(R.string.card_zoom_hint)
    val HIDE_CAPSULE: String get() = tr(R.string.capsule_hide)

    /** 关掉胶囊后的提示:到哪里重新打开(「设置 › 悬浮胶囊」,名字和设置里的一致)。 */
    fun hiddenHint(): String = tr(R.string.capsule_hidden_hint, tr(R.string.settings_title), tr(R.string.capsule_settings_title))
}

/** 卡片上的按钮;都转成任务服务现有的动作(见 [CapsuleController])。[runKey] 是按下时那件事的编号。 */
interface CardActions {
    fun collapse()
    fun stop(runKey: String)
    fun takeOver(runKey: String)
    /** 接管卡「已完成，交回」:等待中是「我自己做完了」,接手中是「处理好了」(见 [ai.xianhuang.agent.ui.TakeoverCardModel])。 */
    fun finishedMyself(runKey: String) {}
    fun handBack(runKey: String) {}
    /** 接管卡「跳过」:不处理这一步,Agent 自己换办法或如实汇报。 */
    fun skip(runKey: String) {}
    fun handControl(runKey: String, on: Boolean)
    fun resume(runKey: String)
    fun answer(runKey: String, text: String)
    fun approve(runKey: String, requestKey: Int)
    /** 同意,并且本次任务内同类的不再问(卡上给了这一项时);默认同 [approve]。 */
    fun approveForTask(runKey: String, requestKey: Int) = approve(runKey, requestKey)
    fun decline(runKey: String, requestKey: Int)
    /** 回到闲晃:[conversationId] 为空(还没有对话、或停在新对话)时只把闲晃带到前台。 */
    fun openHuanger(conversationId: String?)
    fun zoom(on: Boolean)
    /** 点了底部的输入框:这时浮层才改成能接收键盘。 */
    fun openInput()
    fun draft(text: String)
    /** 发出输入框里的话(交给谁见 [CapsuleCards.input])。 */
    fun send()
    /** 空闲卡片:[fresh] 为 true 开新对话,false 接着最近的对话。 */
    fun freshChat(fresh: Boolean)
    /** 对话卡片滚到了顶:往前多加载几轮。 */
    fun loadEarlier()
    /** 输入框左边的截屏按钮:卡片先藏起来,截下用户此刻的屏幕,挂在输入框上面。 */
    fun captureScreen()
    /** 附件条上的 ×:不要这张截图。 */
    fun dropScreen()
    /** 留在后台运行的那一页的卡片上的「关闭网页」。 */
    fun closeKeptPage() {}
    /** 卡片最底下的「关闭悬浮胶囊」:设置里的开关改成关闭,胶囊和卡片当场收掉(任务照常跑、照常发通知)。 */
    fun hideCapsule() {}
}

/** 截下来、挂在输入框上面等着发的一屏:[thumb] 是缩略图(不让截图的页面没有)。 */
data class PendingScreen(val shot: CapturedScreen, val thumb: ImageBitmap?)

/**
 * 卡片底部输入框此刻的样子:[open] 时是能打字的框(浮层能接收键盘),否则是一行提示,点了才打开;
 * [screen] 是截下来挂在上面的那一屏(随下一句发出,只发它也行)。
 */
data class CardInputUi(val open: Boolean = false, val draft: String = "", val screen: PendingScreen? = null) {
    /** 写了字或挂着一屏:可以发。 */
    val canSend: Boolean get() = draft.isNotBlank() || screen != null

    /** 卡片收起、胶囊藏起时:输入框收起,截下的那一屏不留,没发出的字留着,下次展开接着改。 */
    fun collapsed(): CardInputUi = CardInputUi(draft = draft)

    /** 说的话接在没发出的字后面(和对话页输入框同一个接法)。 */
    fun withSpoken(text: String): CardInputUi = copy(draft = HoldToTalk.join(draft, text))
}

/**
 * 点开胶囊的卡片,不带状态,只说一件事(挑哪件见 [CapsuleCards.of])。
 * 任务卡片([CardView.Detail])左边是虚拟屏小画面 [preview](只有那件事有画面时才有),右边按状态放步骤、要你做的事和按钮;
 * 对话卡片([CardView.Chat])是那个对话的来回 [thread](还在读时为 null,中间先空着)。
 * 对话卡片固定 [height] 高(看得见的卡片,不含阴影边;不给时按屏幕高度的 [CardDocking.SHARE]),不随内容变;任务卡片
 * 按内容高、最多 [height],下面不留空——任务卡片中间那段取小画面(按画面的宽高比)和右边文字里高的那个。干活中的步骤最多和小画面
 * 一样高(还没有画面时按主屏的宽高比算,画面来了卡片不跳),步骤再多卡片也不变高:最新一步在底下,旧的往上滚着看;别的内容放不下就在里面滚,
 * 要你点的按钮和输入框固定在下面。高度变了(换卡片、内容变了)时一下到位:浮层窗口跟着内容大小,只变一次,不逐帧改窗口;上边不动(见 [CardDocking])。
 * 展开、收起的动效在外面套([OverlayMotion])。
 * [onHandle] 报标题栏在窗口里的位置(像素):按着它能拖卡片。
 * [zoomed] 时整张换成放大的画面,点一下回来。[elapsed] 把开始时刻换成用时(每秒更新)。
 */
@Composable
fun CapsuleCard(
    card: CardView,
    preview: Bitmap?,
    zoomed: Boolean,
    actions: CardActions,
    elapsed: @Composable (Long?) -> String?,
    modifier: Modifier = Modifier,
    input: CardInputUi = CardInputUi(),
    thread: ChatThread? = null,
    height: Dp = Dp.Unspecified,
    onHandle: (Rect) -> Unit = {},
) {
    val field = CapsuleCards.input(card)
    // 任务还在进行(任何子状态:干活中、问你、等同意、等条件、等接管)时,标题栏右边、收起键左边一个醒目的「停止」(0.7.1);
    // 输入栏里不再另放一个,一张卡只有一个停止
    val stopKey = CapsuleCards.stopKey(card)
    val stop: (() -> Unit)? = stopKey?.let { k -> { actions.stop(k) } }
    val h = if (height == Dp.Unspecified) (LocalConfiguration.current.screenHeightDp * CardDocking.SHARE).dp else height
    val report by rememberUpdatedState(onHandle)
    val handle = Modifier.testTag("capsule-header").onGloballyPositioned { c ->
        val b = c.boundsInWindow()
        report(Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
    }
    val inputRow: @Composable () -> Unit = {
        field?.let { InputRow(it, input, actions) }
    }
    Box(modifier.padding(CapsuleShadowRoom)) {
        when {
            zoomed && preview != null -> Zoomed(preview, actions, stop)
            card is CardView.Detail -> Detail(card, preview, actions, elapsed, h, handle, inputRow, stop)
            card is CardView.Chat -> ChatCard(card, thread, actions, elapsed, h, handle, inputRow, stop)
            card is CardView.Kept -> KeptCard(card, preview, actions, h, handle)
        }
    }
}

/**
 * 浮层里的东西出现、收起的动效(卡片展开收起,收起后一颗回到边上):浮层窗口一下就是最后的大小和位置,里面的东西只靠图层的
 * 缩放和透明度从 [origin] 那边长出来(按此刻的大小给出方位,例如卡片从胶囊那边),真开始出来时调 [onOpened];
 * [open] 变成 false 时缩回那边、淡掉,做完调 [onClosed]。
 * 只动图层,不改布局,也就不逐帧改窗口。关了动画时直接到位,收起时马上调 [onClosed]。
 * 展开、收起都等不了没完没了的帧:浮层收不到下一帧时超时就位(见 [runOverlayOpen]、[runOverlayClose]),不把卡片留在半开(移植上游 Mika #621)。
 */
@Composable
fun OverlayMotion(
    open: Boolean, origin: (Size) -> TransformOrigin, onClosed: () -> Unit, onOpened: () -> Unit = {}, content: @Composable () -> Unit,
) {
    val still = HuangerTheme.reduceMotion
    val shown = remember { Animatable(if (still) 1f else 0f) }
    val closed by rememberUpdatedState(onClosed)
    val opened by rememberUpdatedState(onOpened)
    val from by rememberUpdatedState(origin)
    LaunchedEffect(open, still) {
        if (open) {
            if (still) {
                shown.snapTo(1f)
                opened()
            } else {
                var openedCalled = false
                var finished = false
                runOverlayOpen(still) {
                    // 刚出来那一帧要排版、窗口换大小,最慢:等它画完再起步,动画的头几帧不被它吃掉
                    if (shown.value == 0f) repeat(SETTLE_FRAMES) { withFrameNanos { } }
                    openedCalled = true
                    opened()
                    shown.animateTo(1f, tween(CARD_IN_MS, easing = HuangerMotion.Decelerate))
                    finished = true
                }
                // 帧停了(浮层收不到下一帧)时上面走不完:值归位、回调补上,卡片不留在半开的缩放上,窗口状态也不卡在 opening(#323)
                if (!finished) shown.snapTo(1f)
                if (!openedCalled) opened()
            }
        } else {
            runOverlayClose(still) {
                shown.animateTo(0f, tween(CARD_OUT_MS, easing = FastOutLinearInEasing))
                // 让完全看不见的那一帧先画出来,再换内容、挪窗口,不留一帧半透明的卡片
                withFrameNanos { }
            }
            // 动画帧停了也不能把中间帧永远留在屏上;收尾回调负责换内容、收回窗口状态。
            if (!still) shown.snapTo(0f)
            closed()
        }
    }
    Box(
        Modifier.graphicsLayer {
            val v = shown.value
            val scale = CARD_FROM_SCALE + (1f - CARD_FROM_SCALE) * v
            scaleX = scale
            scaleY = scale
            // 透明度走得比缩放快:一出来就看得清,收起时最后才淡完
            alpha = (v * 2f).coerceAtMost(1f)
            transformOrigin = from(size)
        },
    ) { content() }
}

/**
 * 等收起动画和最后一帧,但浮层拿不到后续帧时也必须收尾。等待时长跟随系统的动画速度;
 * 极大的慢动作倍率最多按十倍算,避免窗口状态无限期停在 closing。
 */
internal suspend fun runOverlayClose(reduceMotion: Boolean, animate: suspend () -> Unit) {
    if (reduceMotion) return
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor
        ?.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(10f) ?: 1f
    withTimeoutOrNull((CARD_OUT_MS * scale).toLong() + CLOSE_GRACE_MS) { animate() }
}

/**
 * 等展开动画走完,但浮层拿不到后续帧时也必须落位:与收起([runOverlayClose])同一形状,帧停超时后由调用处
 * 直接把值归位并补上展开回调。等待时长跟随系统的动画速度;极大的慢动作倍率最多按十倍算,避免卡在中间缩放的时间无限长。
 */
internal suspend fun runOverlayOpen(reduceMotion: Boolean, animate: suspend () -> Unit) {
    if (reduceMotion) return
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor
        ?.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(10f) ?: 1f
    withTimeoutOrNull((CARD_IN_MS * scale).toLong() + OPEN_GRACE_MS) { animate() }
}

private const val CARD_IN_MS = 240
private const val CARD_OUT_MS = 180
private const val CLOSE_GRACE_MS = 500L
private const val OPEN_GRACE_MS = 500L
private const val CARD_FROM_SCALE = 0.6f
private const val SETTLE_FRAMES = 2

/**
 * 底部输入框:平时是一行提示(浮层不抢键盘),点了打开成能打字的框并弹出输入法;回车或右边的按钮发出。
 * 停止不在这里:任务进行中时在标题栏上(见 [HeaderStop]),一张卡只有一个停止。
 */
@Composable
private fun InputRow(field: CardInput, ui: CardInputUi, actions: CardActions) {
    ui.screen?.let { ScreenChip(it, actions::dropScreen) }
    // 同对话页输入栏 VoiceInputBar 的外观(46 高实心胶囊、浅白 / 深 #404040、圆形发送键);左边是截屏键(胶囊里截图附带)
    // 输入区尾部的话筒:点了换成语音转写浮层,确定后字接在草稿末尾(见 CardVoiceInput)
    Box(Modifier.padding(top = 12.dp).fillMaxWidth()) {
        ai.xianhuang.agent.ui.CardVoiceInput(
            onInsert = { spoken -> actions.draft(ai.xianhuang.agent.ui.CardVoiceText.append(ui.draft, spoken)) },
            tag = "capsule-voice-input", onOpen = actions::openInput,
        ) { mic -> InputField(field, ui, actions, mic) }
    }
}

/** 输入框左边的截屏按钮:圆钮里一块屏。 */
@Composable
private fun CameraKey(onClick: () -> Unit) {
    val c = HuangerTheme.colors
    Box(
        Modifier.testTag("capsule-camera").size(30.dp).clip(HuangerShapes.Pill)
            .clickable(role = Role.Button, onClickLabel = ScreenCopy.CAMERA, onClick = onClick)
            .semantics { contentDescription = ScreenCopy.CAMERA },
        contentAlignment = Alignment.Center,
    ) {
        Icon(HuangerIcons.Camera, null, Modifier.size(18.dp), tint = ai.xianhuang.agent.ui.HomeComposer.palette().plus)
    }
}

/** 输入框上面那一条:缩略图、「你此刻的屏幕」、App · 时刻,右边 × 不要它;不让截图的页面写「没截到」。 */
@Composable
private fun ScreenChip(p: PendingScreen, onRemove: () -> Unit) {
    val c = HuangerTheme.colors
    val s = p.shot.screen
    Row(
        Modifier.testTag("capsule-attachment").padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.ink.copy(alpha = 0.05f)).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (s.blocked) Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) { Icon(HuangerIcons.Lock, null, Modifier.size(16.dp), tint = c.ink2) }
        else ScreenThumb(p.thumb, 34.dp)
        Column(Modifier.weight(1f)) {
            Text(if (s.blocked) ScreenCopy.BLOCKED else ScreenCopy.TAG, style = Strong.copy(fontSize = 12.5.sp), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ScreenCopy.detail(s), style = Sub, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(
            Modifier.testTag("capsule-attachment-remove").size(26.dp).clip(HuangerShapes.Pill)
                .clickable(role = Role.Button, onClickLabel = ScreenCopy.REMOVE, onClick = onRemove)
                .semantics { contentDescription = ScreenCopy.REMOVE },
            contentAlignment = Alignment.Center,
        ) {
            Icon(HuangerIcons.Close, null, Modifier.size(15.dp), tint = c.ink3)
        }
    }
}

/** 发送键:有东西可发时是蓝底,否则灰的点不了。 */
@Composable
private fun SendKey(enabled: Boolean, onSend: () -> Unit, start: Dp = 0.dp) {
    val c = HuangerTheme.colors
    Box(
        Modifier.testTag("capsule-send").padding(start = start).size(KeySize).clip(HuangerShapes.Pill)
            .background(if (enabled) c.accent else ai.xianhuang.agent.ui.HomeComposer.palette().sendIdle)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = CardCopy.SEND, onClick = onSend)
            .semantics { contentDescription = CardCopy.SEND },
        contentAlignment = Alignment.Center,
    ) {
        // 同对话页输入栏的发送箭头
        ai.xianhuang.agent.ui.HomeComposer.SendArrow(if (enabled) c.onAccent else ai.xianhuang.agent.ui.HomeComposer.palette().arrowIdle)
    }
}

@Composable
private fun InputField(field: CardInput, ui: CardInputUi, actions: CardActions, mic: @Composable () -> Unit = {}) {
    val c = HuangerTheme.colors
    val bar = ai.xianhuang.agent.ui.HomeComposer
    val bp = bar.palette()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    if (!ui.open) {
        Row(
            with(bar) { Modifier.fillMaxWidth().homeBar() }.heightIn(min = bar.Height).padding(start = 10.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CameraKey(actions::captureScreen)
            Box(
                Modifier.testTag("capsule-input").weight(1f).heightIn(min = bar.Height)
                    .clickable(role = Role.Button, onClickLabel = field.hint, onClick = actions::openInput).padding(start = 8.dp, end = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(ui.draft.ifEmpty { field.hint }, style = bar.Hint, color = if (ui.draft.isEmpty()) bp.hint.copy(alpha = 0.55f) else bp.hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            mic()
            // 同对话页:发送键一直在(没东西可发时灰的);挂着一屏时不用打开输入框也能直接发
            SendKey(ui.screen != null || ui.draft.isNotBlank(), actions::send)
        }
        return
    }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    // 和对话页一样:打开时、外面的字一变(说完接上来),光标放到末尾,接着打都在后面
    var fieldValue by remember { mutableStateOf(TextFieldValue(ui.draft, TextRange(ui.draft.length))) }
    val shownValue = if (fieldValue.text == ui.draft) fieldValue else TextFieldValue(ui.draft, TextRange(ui.draft.length))
    Row(
        with(bar) { Modifier.fillMaxWidth().homeBar() }.heightIn(min = bar.Height).padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        CameraKey(actions::captureScreen)
        Box(Modifier.weight(1f).heightIn(min = bar.Send).padding(start = 8.dp, end = 4.dp), contentAlignment = Alignment.CenterStart) {
            if (ui.draft.isEmpty()) Text(field.hint, style = bar.Hint, color = bp.hint.copy(alpha = 0.55f), maxLines = 1)
            BasicTextField(
                shownValue, { v -> fieldValue = v; if (v.text != ui.draft) actions.draft(v.text) },
                Modifier.testTag("capsule-field").fillMaxWidth().focusRequester(focus).semantics { contentDescription = field.hint },
                textStyle = bar.Hint.copy(color = bp.hint), maxLines = 4, cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (ui.canSend) actions.send() }),
            )
        }
        Box(Modifier.heightIn(min = bar.Send), contentAlignment = Alignment.Center) { mic() }
        // 发送键一直占着位置(没字时灰、点不了):不因字清空就去掉(#32)
        SendKey(ui.canSend, actions::send)
    }
}

/** 输入框右边的停止键:黑底圆钮里一个方块,同对话页输入栏(网页提问条 [ai.xianhuang.agent.ui.PageAskBar] 在用)。 */
@Composable
internal fun StopKey(onStop: () -> Unit) {
    val c = HuangerTheme.colors
    Box(
        Modifier.testTag("capsule-stop").size(KeySize).clip(HuangerShapes.Pill).background(c.ink)
            .clickable(role = Role.Button, onClickLabel = CardCopy.STOP, onClick = onStop)
            .semantics { contentDescription = CardCopy.STOP },
        contentAlignment = Alignment.Center,
    ) {
        Icon(HuangerIcons.Stop, null, Modifier.size(18.dp), tint = c.bg)
    }
}

/** 停止、发送键:同对话页输入栏 30。 */
private val KeySize = 30.dp

private const val TITLE_MAX = 12

@Composable
private fun cardWidth() = minOf(CardWidth, (LocalConfiguration.current.screenWidthDp - 24).coerceAtLeast(240).dp)

/** 卡片的底:[fixed] 时就是 [height] 高(对话卡片),否则按内容高、最多 [height](任务卡片)。 */
@Composable
private fun CardFrame(height: Dp, fixed: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val c = HuangerTheme.colors
    Column(
        Modifier.testTag("capsule-card").width(cardWidth()).then(if (fixed) Modifier.height(height) else Modifier.heightIn(max = height))
            .panelSurface().padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 12.dp),
        content = content,
    )
}

/**
 * 标题栏(按着它能拖卡片,见 [CapsuleCard] 的 onHandle),按 17 稿「悬浮面板」:左边晃儿头像(对话页顶栏那一个),
 * 中间标题和状态(要你处理时前面一个橙点,同对话页顶栏 [ai.xianhuang.agent.ui.ChatTitle]),右边圆底的收起;下面一条分隔线。
 */
@Composable
private fun Header(title: String, sub: String, actions: CardActions, handle: Modifier, needsYou: Boolean = false, stop: (() -> Unit)? = null) {
    val p = ai.xianhuang.agent.ui.ChatPalette.current
    Column {
        Row(handle.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PanelLogo()
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(title, style = Title, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (needsYou) {
                        Box(Modifier.size(5.dp).background(p.statusDot, androidx.compose.foundation.shape.CircleShape))
                        Spacer(Modifier.width(3.dp))
                    }
                    Text(sub, style = Status, color = if (needsYou) p.brand else p.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            stop?.let { HeaderStop(it) }
            CloseButton(actions::collapse)
        }
        HeaderDivider()
    }
}

/**
 * 大窗标题栏上的停止(0.7.1):淡红底、红色方块加「停止」两个字,和旁边灰底的收起分得开;点一下就停,不再确认
 * (停错了在对话里「从断点继续」)。整个 34dp 高、约 70dp 宽都能点:和标题两行字同高,不把标题栏撑高、不挤卡片内容
 * (旁边收起只有 32 圆);读屏念「停止晃儿正在做的事」。
 */
@Composable
internal fun HeaderStop(onStop: () -> Unit) {
    val c = HuangerTheme.colors
    val label = CardCopy.STOP_TASK
    Box(
        Modifier.testTag("capsule-stop").height(34.dp).clip(HuangerShapes.Pill)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onStop)
            .semantics(mergeDescendants = true) { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.height(32.dp).clip(HuangerShapes.Pill).background(c.badSoft).padding(start = 10.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(HuangerIcons.Stop, null, Modifier.size(14.dp), tint = c.bad)
            Text(CardCopy.STOP, style = Strong.copy(fontSize = 13.sp, lineHeight = 16.sp), color = c.bad, maxLines = 1)
        }
    }
}

/** 标题栏左边的晃儿头像:对话页顶栏同一张(浅 / 深两版),这里按 34×21 放。 */
@Composable
private fun PanelLogo() {
    val dark = HuangerTheme.colors.isDark
    Image(
        androidx.compose.ui.res.painterResource(if (dark) R.drawable.chat_logo_dark else R.drawable.chat_logo_light),
        null, Modifier.size(34.dp, 21.dp),
    )
}

/** 圆底的收起(17 稿:32 圆,浅白底 / 深 #404040,× 16)。 */
@Composable
private fun CloseButton(onClick: () -> Unit) {
    val p = ai.xianhuang.agent.ui.ChatPalette.current
    Box(
        Modifier.size(32.dp).clip(HuangerShapes.Pill).background(p.composer)
            .clickable(role = Role.Button, onClickLabel = CardCopy.COLLAPSE, onClick = onClick)
            .semantics { contentDescription = CardCopy.COLLAPSE },
        contentAlignment = Alignment.Center,
    ) {
        Icon(HuangerIcons.Close, null, Modifier.size(16.dp), tint = p.ink)
    }
}

/** 标题栏下面的分隔线:token hair,0.5dp(同对话页吊顶)。 */
@Composable
private fun HeaderDivider() {
    Box(Modifier.padding(top = 12.dp).fillMaxWidth().height(0.5.dp).background(HuangerTheme.colors.hair))
}

/** 空闲卡片的标题栏:「接着「…」聊 · 新对话」或「新对话 · 接着上次聊」;没有任何对话时只有「新对话」。 */
@Composable
private fun IdleHeader(card: CardView.Chat, actions: CardActions, handle: Modifier) {
    val c = HuangerTheme.colors
    val continuing = !card.fresh && card.conversationId != null
    Column { Row(handle.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelLogo()
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (continuing) tr(R.string.card_continuing, card.title.orEmpty().let(ScreenCopy::plain).let { if (it.length > TITLE_MAX) it.take(TITLE_MAX) + "…" else it }) else CardCopy.NEW_CHAT,
                Modifier.weight(1f, fill = false), style = Title, color = ai.xianhuang.agent.ui.ChatPalette.current.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (card.conversationId != null) {
                Text(" · ", style = Sub, color = c.ink3)
                TextLink(if (continuing) CardCopy.NEW_CHAT else CardCopy.CONTINUE_LAST) { actions.freshChat(continuing) }
            }
        }
        CloseButton(actions::collapse)
    }
    HeaderDivider() }
}

@Composable
private fun IconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(HuangerShapes.Pill).clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = HuangerTheme.colors.ink3)
    }
}

/** 任务卡片:此刻在操作 App 或网页的那件事;按内容高,中间那段取左边小画面和右边文字里高的那个(步骤最多和小画面一样高)。 */
@Composable
private fun Detail(
    card: CardView.Detail, preview: Bitmap?, actions: CardActions, elapsed: @Composable (Long?) -> String?,
    height: Dp, handle: Modifier, input: @Composable () -> Unit, stop: (() -> Unit)? = null,
) {
    val c = HuangerTheme.colors
    val r = card.run
    val sub = listOfNotNull(CapsuleCards.status(r.kind), elapsed(r.startedAt)).joinToString(" · ")
    CardFrame(height, fixed = false) {
        Header(ScreenCopy.plain(r.run.goal).ifBlank { "闲晃" }, sub, actions, handle, needsYou = r.kind.needsYou, stop = stop)
        val placeholder = CapsuleCards.screenPlaceholder(r.run, card.content)
        val screen = preview?.takeIf { CapsuleCards.showsScreen(card.content) && !placeholder }
        // 步骤那段的高度上限 = 小画面的高;还没有画面时按主屏的宽高比算同样的高,画面来了不跳
        val config = LocalConfiguration.current
        val stepsMax = ScreenWidth / (screen?.let(::ratio) ?: ratio(config.screenWidthDp, config.screenHeightDp))
        val takeover = (card.content as? CardContent.Takeover)?.takeIf { !r.run.controllingMainScreen }
        if (takeover != null) {
            // 接管卡(决策卡·需要你)整宽排在小画面那一行下面。原来它按内容高、不限高,小画面那行(weight)排在它后面量:
            // 字一长,接管卡把卡片剩下的高全占了,小画面那行只剩 0 高(画面按宽高比照画、压到标题栏上),
            // 输入框和最下面的「回到闲晃」被挤出卡片(卡片 clip 掉,看不见)。
            // 现在接管卡最多占卡片高的 [PINNED_SHARE],标题和说明在卡里自己滚,三个按钮固定在卡底;小画面那行只用剩下的高、裁在自己里面;
            // 输入框和「回到闲晃」始终在卡片里。
            Row(
                Modifier.testTag("capsule-scroll").padding(top = 10.dp).weight(1f, fill = false).fillMaxWidth().clipToBounds(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (screen != null) MiniScreen(screen, foreground = r.run.foregroundPhone) { actions.zoom(true) }
                else if (placeholder) ScreenPlaceholder(CapsuleCards.screenPlaceholderNote(r.run))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (takeover.body.isNotEmpty()) Text(takeover.body, style = Body, color = c.ink2)
                    takeover.queueLine?.let { Text(it, style = Sub, color = c.ink3) }
                }
            }
            Box(Modifier.padding(top = 4.dp).heightIn(max = height * PINNED_SHARE)) { Pinned(takeover, r.run.key, actions, r.run.stage, bounded = true) }
        } else Row(Modifier.padding(top = 10.dp).weight(1f, fill = false).fillMaxWidth().clipToBounds(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (screen != null) MiniScreen(screen, foreground = r.run.foregroundPhone) { actions.zoom(true) }
            else if (placeholder) ScreenPlaceholder(CapsuleCards.screenPlaceholderNote(r.run))
            Column(Modifier.weight(1f)) {
                val content = card.content
                // 干活中的步骤单独排(自己滚、最多和小画面一样高),没有要你点的按钮
                if (content is CardContent.Working) Steps(content.steps, stepsMax) else {
                    // 文字放不下就在这一段里滚。提问的选项、花钱确认的卡跟在问的话后面、和它一起滚:卡自己不滚、选项多了字长了就整块变高,
                    // 这一段放不下时滚这一段,不把卡截掉;「继续」「交回」这类一行按钮放在下面,不跟着滚走
                    val cardInFlow = !r.run.controllingMainScreen && (content is CardContent.Question || content is CardContent.Confirm)
                    // 确认卡比这一段高时(三项选项的删除确认,0.7.3.5 真机回归 F-03:「提交决定」被卡片下沿切掉大半),一打开就停在底部:
                    // 选项和「提交决定」完整可见,上面的说明往下拉着看;放得下时不滚,和原来一样。每次申报(key)各记各的位置
                    val scroll = if (cardInFlow && content is CardContent.Confirm) remember(content.key) { ScrollState(CONFIRM_OPENS_AT_END) } else rememberScrollState()
                    // 这一段的高度后来才定下来、又变矮了(窗口换大小)时也还停在底部;用户自己拖过就不再管
                    if (cardInFlow && content is CardContent.Confirm) LaunchedEffect(scroll) {
                        val untouched = launch { scroll.interactionSource.interactions.first { it is androidx.compose.foundation.interaction.DragInteraction.Start } }
                        snapshotFlow { scroll.maxValue }.collect { if (untouched.isActive) scroll.scrollTo(it) }
                    }
                    Column(
                        Modifier.testTag("capsule-scroll").weight(1f, fill = false).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (content) {
                            // 干活中在上面单独排
                            is CardContent.Working -> Unit
                            // 要你做什么写在下面的接管卡标题上,这里只留说明(付款的商品、金额)和排队
                            is CardContent.Takeover -> {
                                if (content.body.isNotEmpty()) Text(content.body, style = Body, color = c.ink2)
                                content.queueLine?.let { Text(it, style = Sub, color = c.ink3) }
                            }
                            is CardContent.Confirm -> {
                                Text(content.title, style = Strong, color = c.warn)
                                Text(content.body, style = Body, color = c.ink2)
                                Text(content.note ?: ConfirmationCopy.NOTE, Modifier.testTag("capsule-confirm-note"), style = Sub, color = c.ink3)
                            }
                            is CardContent.Question -> Text(content.prompt, style = Body, color = c.ink)
                            is CardContent.Held -> Text(content.why, style = Body, color = c.ink2)
                            // 结束了的是对话卡片,不在这里
                            is CardContent.Result -> Unit
                        }
                        if (cardInFlow) Pinned(content, r.run.key, actions)
                    }
                    // 接管卡要整宽(三个按钮),排在小画面那一行下面
                    if (!r.run.controllingMainScreen && !cardInFlow && content !is CardContent.Takeover) Pinned(content, r.run.key, actions)
                }
            }
        }
        if (r.run.foregroundPhone && (card.content is CardContent.Working || r.run.controllingMainScreen)) {
            // 前台录制中收起亲手操作就是结束录制:写「录完了」,不写「做好了，交回」(平时录制时顶部是录制条,卡片不出来)
            val label = when {
                r.run.recordingOnMain -> R.string.pip_finish_recording
                r.run.handControl -> R.string.capsule_hand_back_done
                else -> R.string.pip_hand_control
            }
            Action(tr(label), ButtonKind.Accent) {
                actions.handControl(r.run.key, !r.run.handControl)
            }
        }
        input()
        FooterLinks(actions, CardCopy.BACK_TO_HUANGER to { actions.openHuanger(r.run.conversationId) })
    }
}

/**
 * 留在后台运行的那一页的卡片:标题「后台网页 · 还剩 1 小时 52 分」,实时画面(它那块显示的最新一帧,点一下放大),
 * 站点和来自哪个对话,下面「打开对话」「关闭网页」。按内容高。剩下的时间每分钟走一次。
 */
@Composable
private fun KeptCard(card: CardView.Kept, preview: Bitmap?, actions: CardActions, height: Dp, handle: Modifier) {
    val c = HuangerTheme.colors
    val p = card.page
    val now by produceState(System.currentTimeMillis(), p.id) {
        while (true) {
            delay(KEPT_TICK_MS)
            value = System.currentTimeMillis()
        }
    }
    CardFrame(height, fixed = false) {
        Header(tr(R.string.kept_card_title), tr(R.string.kept_card_left, KeptPageCopy.duration(p.closesAt - now)), actions, handle)
        Column(Modifier.padding(top = 10.dp).weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (preview != null) {
                val image = remember(preview) { preview.asImageBitmap() }
                Box(
                    Modifier.testTag("kept-live").fillMaxWidth().aspectRatio(ratio(preview)).clip(ScreenShape)
                        .border(1.dp, c.glassEdge, ScreenShape).background(Color.Black)
                        .clickable(role = Role.Image, onClickLabel = CardCopy.SCREEN) { actions.zoom(true) }
                        .semantics { contentDescription = tr(R.string.kept_card_live) },
                ) {
                    Image(image, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                }
            }
            Text(p.host, style = Strong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(tr(R.string.kept_card_from, ScreenCopy.plain(p.goal).let { if (it.length > TITLE_MAX) it.take(TITLE_MAX) + "…" else it }), tr(R.string.kept_card_live))
                    .joinToString(" · "),
                style = Sub, color = c.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.padding(top = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).testTag("kept-open")) { Action(tr(R.string.kept_open_chat), ButtonKind.Tonal) { actions.openHuanger(p.conversationId) } }
            // 关闭是红字的淡红按钮,和别的按钮分开
            Box(
                Modifier.weight(1f).height(40.dp).testTag("kept-close").clip(HuangerShapes.Pill).background(c.badSoft)
                    .clickable(role = Role.Button, onClick = actions::closeKeptPage),
                contentAlignment = Alignment.Center,
            ) { Text(tr(R.string.kept_close), style = Strong, color = c.bad) }
        }
    }
}

private const val KEPT_TICK_MS = 30_000L

/** 悬浮大窗里不跟着来回滚的那张卡(接管卡、对话卡片下面的卡)最多占卡片高的多少,剩下的留给标题栏、输入框和「回到闲晃」。 */
private const val PINNED_SHARE = 0.5f

/** 任务卡片里确认卡那一段的起始滚动位置:取最大值,排版时夹到真正的底(内容放得下时就是 0)。 */
internal const val CONFIRM_OPENS_AT_END = Int.MAX_VALUE

/**
 * 要你点的卡和按钮(接管、同意、选项、继续)。对话卡片里它是来回里的一条([ThreadItem.Card],见 [ThreadCard]):排在被提出的地方、跟着来回滚;
 * 任务卡片里选项跟在问的话后面一起滚,接管卡和「继续」固定在中间那段下面。它自己从不滚动,按内容高。
 * 接管用对话页同一张「Agent接管卡」([AgentTakeoverCard]):「我来操作」「已完成，交回」「跳过」,去向同 [TakeoverCardModel];
 * 前面还有别的事在排队([CardContent.Takeover.canTakeOver] 为 false)时不给「我来操作」。[stage] 是这次接管走到哪了。
 */
@Composable
internal fun Pinned(content: CardContent?, key: String, actions: CardActions, stage: Takeover.Stage = Takeover.Stage.None, bounded: Boolean = false) {
    // [bounded]:外面限了高(悬浮大窗)。接管卡的字在卡里滚、按钮固定在卡底;别的卡整张在这里滚
    Column(
        (if (bounded && content !is CardContent.Takeover) Modifier.verticalScroll(rememberScrollState()) else Modifier),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (content) {
            is CardContent.Takeover -> AgentTakeoverCard(
                ai.xianhuang.agent.ui.DecisionCardCopy.kind(tr(R.string.decision_kind), content.need, tr(R.string.takeover_card_title)), null, TakeoverCardModel.phase(stage),
                Modifier.testTag("capsule-takeover"),
                onAct = { act -> capsuleTakeoverAct(actions, key, act) },
                showPrimary = content.canTakeOver,
                scrollText = bounded,
                paid = content.paid,
            )
            is CardContent.Confirm -> {
                Spacer(Modifier.height(0.dp))
                // 和对话页的确认卡一致:「允许这一次」「拒绝」两项,先选再「提交决定」;选择按这次申报的 key 记、提交带回 key
                // 不花钱的删除多一项「本次任务内都允许」(content.taskWide,ADR 0062)
                val options = ai.xianhuang.agent.ui.ConfirmChoice.options(CardCopy.APPROVE_ONCE_ONLY, CardCopy.DECLINE,
                    CardCopy.APPROVE_FOR_TASK.takeIf { content.taskWide })
                ai.xianhuang.agent.ui.CompactDecision(options, "confirm-$key-${content.key}", onSubmit = { o ->
                    when (ai.xianhuang.agent.ui.ConfirmChoice.choice(options, o)) {
                        ai.xianhuang.agent.core.action.ConfirmChoice.Once -> actions.approve(key, content.key)
                        ai.xianhuang.agent.core.action.ConfirmChoice.Task -> actions.approveForTask(key, content.key)
                        ai.xianhuang.agent.core.action.ConfirmChoice.Deny -> actions.decline(key, content.key)
                        null -> Unit
                    }
                })
            }
            // 和对话页的决策卡一致:点选项只选中,点「提交决定」才作答(胶囊里用小号版);自由回答走底下的输入框
            is CardContent.Question -> if (content.options.isNotEmpty()) {
                Spacer(Modifier.height(0.dp))
                // 付款卡(0.7.2.0):和对话页一样一点即生效,「不付了」次按钮在左、「确认付款」主按钮在右
                if (content.pay) ai.xianhuang.agent.ui.OneTapButtons(content.options, onPick = { o -> actions.answer(key, o) })
                else ai.xianhuang.agent.ui.CompactDecision(content.options, "$key|${content.prompt}", onSubmit = { o -> actions.answer(key, o) })
            }
            is CardContent.Held -> if (content.resumable) {
                Spacer(Modifier.height(0.dp))
                // 拉到主屏接管的:按钮写「做好了，交回」,和小窗、对话里的交回一致
                // 为打字挪到主屏的也是「做好了，交回」:点了把 App 挪回副屏(TaskRun.resume → returnFromTyping)
                // 和对话页的暂停卡同一种按钮(「Agent接管卡」母版的主要按钮)
                ai.xianhuang.agent.ui.PausedButtons(
                    ai.xianhuang.agent.ui.PausedCardModel.primary(true, CardCopy.handsBack(content.why)),
                    onResume = { actions.resume(key) }, onCancel = null,
                )
            }
            else -> Unit
        }
    }
}

/**
 * 对话卡片:那个对话的来回在中间滚;要你回答、同意、接管的卡是来回里的一条(排在被提出的地方,有了结果原地变只读),
 * 不固定在来回下面;「继续」这一行按钮(没有单独成条)仍在来回下面。再下面是输入框和「回到 Huanger」。
 * 不带任务时是空闲卡片(标题栏能切新对话)。
 */
@Composable
private fun ChatCard(
    card: CardView.Chat, thread: ChatThread?, actions: CardActions, elapsed: @Composable (Long?) -> String?,
    height: Dp, handle: Modifier, input: @Composable () -> Unit, stop: (() -> Unit)? = null,
) {
    val r = card.run
    CardFrame(height) {
        if (r == null) IdleHeader(card, actions, handle)
        else Header(
            ScreenCopy.plain(thread?.title ?: r.run.goal).ifBlank { "闲晃" },
            listOfNotNull(CapsuleCards.status(r.kind), elapsed(r.startedAt)).joinToString(" · "),
            actions, handle, needsYou = r.kind.needsYou, stop = stop,
        )
        Box(Modifier.padding(top = 8.dp).weight(1f).fillMaxWidth()) {
            // 换了对话(空闲卡片切到新对话)时从那个对话的最新一问重新读起
            if (thread != null) key(card.target) { ThreadList(thread, card.conversationId, actions) }
        }
        // 等你的那张卡已经在来回里时不再在下面另画一张;来回还没读出来、或是「继续」这类没有单独成条的,照旧画在这里
        val inThread = thread?.items?.any { it is ThreadItem.Card && it.live != null } == true
        // 这张卡不跟来回一起滚:最多占卡片一半高、放不下自己滚,不把输入框和「回到闲晃」挤出卡片
        if (r != null && !inThread) Box(Modifier.testTag("capsule-pinned").heightIn(max = height * PINNED_SHARE)) {
            Pinned(card.content, r.run.key, actions, bounded = true)
        }
        input()
        // 没有对话、或停在新对话时也有「回到闲晃」:只把闲晃带到前台
        FooterLinks(actions, CardCopy.BACK_TO_HUANGER to { actions.openHuanger(card.target) })
    }
}

/**
 * 卡片最底下一行:[primary](「查看过程」「回到 Huanger」;空闲卡片还没有对话时没有)。
 * 放大的胶囊里不放「关闭悬浮胶囊」(用户要求);想关胶囊去设置里关。
 */
@Composable
private fun FooterLinks(@Suppress("UNUSED_PARAMETER") actions: CardActions, primary: Pair<String, () -> Unit>?) {
    val (text, onClick) = primary ?: return
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        TextLink(text, onClick = onClick)
    }
}

/**
 * 对话的来回(旧的在上):打开时最新那句你说的话停在顶上;滚到顶往前多加载几轮,列表按每条的 key 停在原处;
 * 往下长的字只在你本来就在底部时跟着往下(同对话页);来了新的一问时滚到它。[footer] 排在最后一条后面。
 */
@Composable
internal fun ThreadList(thread: ChatThread, conversationId: String?, actions: CardActions, footer: (@Composable () -> Unit)? = null) {
    val c = HuangerTheme.colors
    val state = rememberLazyListState(initialFirstVisibleItemIndex = thread.anchor)
    var following by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
        following = !state.canScrollForward
        var wasScrolling = false
        snapshotFlow { state.isScrollInProgress to !state.canScrollForward }.collect { (scrolling, atEnd) ->
            if (scrolling || wasScrolling) following = atEnd
            wasScrolling = scrolling
        }
    }
    val anchorKey = thread.items.getOrNull(thread.anchor)?.key
    var lastAnchor by remember { mutableStateOf(anchorKey) }
    LaunchedEffect(anchorKey) {
        if (anchorKey == lastAnchor) return@LaunchedEffect
        lastAnchor = anchorKey
        state.scrollToItem(thread.anchor)
    }
    // 回答按 Markdown 排版(流式时在后台解析),排好了高度才变:按条数和最后一条排出来的高度跟,不按字数
    LaunchedEffect(state) {
        snapshotFlow {
            val info = state.layoutInfo
            info.totalItemsCount to info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }?.size
        }.collect { (n, _) ->
            if (following && !state.isScrollInProgress && n > 0) state.scrollToItem(n - 1, END_OFFSET)
        }
    }
    if (thread.hasEarlier) LaunchedEffect(thread.items.size) {
        snapshotFlow { state.firstVisibleItemIndex == 0 }.first { it }
        actions.loadEarlier()
    }
    LazyColumn(Modifier.testTag("capsule-thread").fillMaxWidth().fillMaxHeight(), state = state) {
        items(thread.items, key = { it.key }) { item ->
            when (item) {
                // 带着屏幕的那句:缩略图和「你此刻的屏幕 · App · 时刻」,附言另起一个气泡
                is ThreadItem.User -> BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp), contentAlignment = Alignment.CenterEnd) {
                    val maxWidth = maxWidth
                    Column(horizontalAlignment = Alignment.End) {
                        UserMessage(conversationId, item.text, ThreadThumbWidth) { text ->
                            // 同对话页 QueryBubble「用户」:按这一行(卡片里)的宽限宽,浅橙 / 深棕底
                            Text(
                                text,
                                Modifier.widthIn(max = ai.xianhuang.agent.ui.QueryBubble.maxWidth(maxWidth)).userBubble()
                                    .testTag("capsule-user-bubble").padding(horizontal = 12.dp, vertical = 8.dp),
                                style = Body, color = ai.xianhuang.agent.ui.ChatPalette.current.ink,
                            )
                        }
                        // 插的话的去向(已收到、已加入、下一件事)
                        item.note?.let { Text(it, Modifier.padding(top = 2.dp, end = 4.dp), style = Sub, color = c.ink3) }
                    }
                }
                is ThreadItem.Card -> ThreadCard(item, actions)
                is ThreadItem.Note -> Text(
                    item.text, Modifier.padding(bottom = 4.dp), style = Sub,
                    color = if (item.kind.needsYou) c.warn else c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                // 表格、代码块在自己那块里左右滑,不撑宽卡片;链接另开任务打开,浮层里也能点
                is ThreadItem.Answer -> if (!item.cut) {
                    // 同对话页晃儿的话:玻璃底、左下尾角,按卡片宽限宽;胶囊卡里不画业务卡片,[card:N] 占位去掉(写到一半的也不露)
                    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        MarkdownText(ai.xianhuang.agent.core.biz.BizCardMarkers.strip(ai.xianhuang.agent.core.biz.BizCardMarkers.trimPartial(item.text)), Body.copy(color = ai.xianhuang.agent.ui.ChatPalette.current.replyInk),
                            Modifier.replySurface().testTag("capsule-answer"), streaming = item.streaming)
                    }
                } else Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    // 被插话打断的那段:淡色,下面一行小字(和对话页同一句话)
                    MarkdownText(ai.xianhuang.agent.core.biz.BizCardMarkers.strip(item.text), Body.copy(color = c.ink2), Modifier.replySurface(), streaming = false)
                    Text(tr(R.string.steer_interrupted_reply), Modifier.padding(top = 2.dp), style = Sub, color = c.ink3)
                }
            }
        }
        // 接在来回后面的一段(浏览器页面板里此刻的步骤):紧跟着最后一条,跟到底部时一起往下
        footer?.let { f -> item(FOOTER_KEY) { f() } }
    }
}

/**
 * 来回里的一张卡:还在等你时就是那张能点的([Pinned]);有了结果后原地只读——同一种选项小卡和按钮,选中的照样高亮,
 * 选项不能再选、按钮不能按;接管卡是「已处理」态。再点不会交给任务任何东西。
 */
@Composable
internal fun ThreadCard(item: ThreadItem.Card, actions: CardActions) {
    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("capsule-thread-card")) {
        val live = item.live
        val q = item.q
        when {
            live != null -> Pinned(live, item.runKey, actions, item.stage)
            q.kind == "takeover" -> AgentTakeoverCard(ai.xianhuang.agent.ui.DecisionCardCopy.kind(tr(R.string.decision_kind), tr(R.string.takeover_card_title)), null, TakeoverCardModel.closedPhase(q), Modifier.testTag("capsule-takeover-done"))
            q.kind == "confirm" -> ai.xianhuang.agent.ui.CompactDecision(
                ai.xianhuang.agent.ui.ConfirmChoice.options(CardCopy.APPROVE_ONCE_ONLY, CardCopy.DECLINE,
                    CardCopy.APPROVE_FOR_TASK.takeIf { ai.xianhuang.agent.ui.DecidedAnswer.confirmForTask(q.answer) }), item.key, onSubmit = {},
                decided = ai.xianhuang.agent.ui.DecidedAnswer.confirm(q.answer),
            )
            else -> ai.xianhuang.agent.ui.CompactDecision(
                q.options, item.key, onSubmit = {},
                decided = ai.xianhuang.agent.ui.DecidedAnswer.ask(q.options, q.answer) { a, n -> tr(R.string.decision_answer_with_note, a, n) },
            )
        }
    }
}

private const val FOOTER_KEY = "thread-footer"

/** 卡片来回里截图缩略图的宽。 */
private val ThreadThumbWidth = 78.dp

/** 跟到底部时滚到最后一条再往下这么多像素,由列表夹到真正的底。 */
private const val END_OFFSET = 1_000_000

/**
 * 干活中的步骤(旧的在上):按内容高、最多 [max] 高。放不下时最新一步留在底下,旧的在上面截掉、顶上淡出,往上滚看更早的;
 * 来了新的一步时,本来就在底部才跟着往下,往上翻着看时不拽回去(同 [ThreadList])。
 * [tags] 和 [steps] 一一对应:那一步在哪(「网页」「App」),写成步骤前面的小标签;没有为 null。
 */
@Composable
internal fun Steps(steps: List<String>, max: Dp, tags: List<String?> = emptyList()) {
    val c = HuangerTheme.colors
    // 倒着排:第 0 项是最新一步,贴在底下
    val state = rememberLazyListState()
    var following by remember { mutableStateOf(true) }
    LaunchedEffect(state) {
        var wasScrolling = false
        snapshotFlow { state.isScrollInProgress to !state.canScrollBackward }.collect { (scrolling, atEnd) ->
            if (scrolling || wasScrolling) following = atEnd
            wasScrolling = scrolling
        }
    }
    LaunchedEffect(steps.size) {
        if (following && !state.isScrollInProgress) state.scrollToItem(0)
    }
    val fade = with(LocalDensity.current) { FadeEdge.toPx() }
    LazyColumn(
        Modifier.testTag("capsule-steps").fillMaxWidth().heightIn(max = max)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                // 上面还有更早的步骤:顶上淡出
                if (state.canScrollForward) drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, endY = fade), blendMode = BlendMode.DstIn)
            },
        state = state,
        reverseLayout = true,
    ) {
        // 按从旧到新的序号作 key:往上翻着看时来了新的一步,看着的那几步留在原处
        items(steps.size, key = { steps.lastIndex - it }) { j ->
            val i = steps.lastIndex - j
            val current = j == 0
            StepItem(if (current) StepState.Current else StepState.Done, first = i == 0, last = current, dotY = 11.dp) {
                Row(verticalAlignment = Alignment.Top) {
                    tags.getOrNull(i)?.let { t ->
                        Text(
                            t, Modifier.padding(top = 3.dp, end = 5.dp).background(c.accentSoft, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp),
                            style = TextStyle(fontSize = 10.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium), color = c.accent, maxLines = 1,
                        )
                    }
                    Text(
                        steps[i], Modifier.padding(vertical = 2.dp), style = if (current) Step.copy(fontWeight = FontWeight.Medium) else Step,
                        color = if (current) c.ink else c.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val FadeEdge = 28.dp

/** 胶囊上接管卡的按钮去向:和对话页 [ai.xianhuang.agent.ui.takeoverAct] 同一套动作,带着这件事的编号。 */
internal fun capsuleTakeoverAct(actions: CardActions, key: String, act: TakeoverCardModel.Act) = when (act) {
    TakeoverCardModel.Act.TakeOver -> actions.takeOver(key)
    TakeoverCardModel.Act.FinishedMyself -> actions.finishedMyself(key)
    TakeoverCardModel.Act.HandBack -> actions.handBack(key)
    TakeoverCardModel.Act.Skip -> actions.skip(key)
}

@Composable
private fun Action(text: String, kind: ButtonKind, onClick: () -> Unit) {
    HuangerButton(text, onClick, Modifier.fillMaxWidth(), kind = kind, size = ButtonSize.Medium)
}

@Composable
private fun TextLink(text: String, color: Color = HuangerTheme.colors.accent, onClick: () -> Unit) {
    Text(
        text, Modifier.clip(HuangerShapes.Pill).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 8.dp),
        style = Sub.copy(fontSize = 13.sp), color = color,
    )
}

/** 前台模式的小画面位置:不放主屏截图(截进去的是这张卡自己),写一句占位。 */
@Composable
private fun ScreenPlaceholder(note: String) {
    val c = HuangerTheme.colors
    Box(
        Modifier.testTag("capsule-screen-placeholder").width(ScreenWidth).clip(ScreenShape)
            .border(1.dp, c.glassEdge, ScreenShape).background(c.surface).padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(note, style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp), color = c.ink3)
    }
}

/** 虚拟屏小画面,点一下放大。 */
@Composable
private fun MiniScreen(frame: Bitmap, foreground: Boolean = false, onZoom: () -> Unit) {
    val c = HuangerTheme.colors
    val image = remember(frame) { frame.asImageBitmap() }
    Box(
        Modifier.testTag("capsule-screen").width(ScreenWidth).aspectRatio(ratio(frame)).clip(ScreenShape)
            .border(1.dp, c.glassEdge, ScreenShape).background(c.surface)
            .clickable(role = Role.Image, onClickLabel = CardCopy.SCREEN, onClick = onZoom)
            .semantics { contentDescription = CardCopy.SCREEN },
    ) {
        Image(image, null, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
        Text(
            if (foreground) tr(R.string.settings_phone_foreground) else CardCopy.SCREEN_LABEL, Modifier.align(Alignment.BottomStart).padding(6.dp)
                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
            style = TextStyle(fontSize = 10.sp, lineHeight = 14.sp), color = Color.White,
        )
    }
}

/** 放大的画面:点一下回到卡片。 */
@Composable
private fun Zoomed(frame: Bitmap, actions: CardActions, stop: (() -> Unit)? = null) {
    val image = remember(frame) { frame.asImageBitmap() }
    val width = minOf(ZoomWidth, (LocalConfiguration.current.screenWidthDp * 0.72f).dp)
    Box(
        Modifier.testTag("capsule-zoom").width(width).aspectRatio(ratio(frame)).glass(HuangerTheme.colors, CardShape, need = false)
            .clickable(role = Role.Image, onClickLabel = CardCopy.ZOOMED) { actions.zoom(false) }
            .semantics { contentDescription = CardCopy.ZOOMED },
    ) {
        Image(image, null, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
        Text(
            CardCopy.ZOOM_HINT, Modifier.align(Alignment.BottomCenter).padding(10.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            style = Sub, color = Color.White,
        )
        // 放大看画面时也能一步停(0.7.1)
        stop?.let { Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { HeaderStop(it) } }
    }
}

/** 画面的宽高比,夹在合理范围里(防止异常尺寸撑坏卡片)。 */
private fun ratio(b: Bitmap): Float = ratio(b.width, b.height)

private fun ratio(width: Int, height: Int): Float = if (height <= 0) 0.45f else (width.toFloat() / height).coerceIn(0.3f, 1.8f)

/**
 * 整张卡的底,按 17 稿「悬浮面板」:圆角 26,浅 #F9F6F1 / 深 #232323(--theme-bg-page),1 描边(--theme-border-glass),
 * 投影 0 12 32 黑 10%(深 30%)。
 */
@Composable
private fun Modifier.panelSurface(): Modifier {
    val dark = HuangerTheme.colors.isDark
    val shadow = Color.Black.copy(alpha = if (dark) 0.30f else 0.10f)
    return shadow(32.dp, CardShape, clip = false, ambientColor = shadow, spotColor = shadow)
        .clip(CardShape)
        .background(if (dark) PanelDark else PanelLight)
        .border(1.dp, if (dark) Color(0xFF5E5E5C).copy(alpha = 0.36f) else Color.White, CardShape)
}

private val PanelLight = Color(0xFFF9F6F1)
private val PanelDark = Color(0xFF232323)

/** 用户气泡的底:同对话页 QueryBubble「用户」(浅 #FFE8DA + 白描边,深 #4B3329 + #795B49 描边;圆角 12、右下 4)。 */
@Composable
private fun Modifier.userBubble(): Modifier {
    val p = ai.xianhuang.agent.ui.ChatPalette.current
    val shape = ai.xianhuang.agent.ui.ChatShapes.User
    return background(p.userBubble, shape).border(1.dp, p.userBubbleEdge, shape)
}

/** 晃儿的话的底:同对话页(玻璃、圆角 12 左下 4、左右 16 上下 9),按这一行的宽限宽([ai.xianhuang.agent.ui.bubbleMaxWidth])。 */
@Composable
private fun Modifier.replySurface(): Modifier =
    with(ai.xianhuang.agent.ui.ChatBubbles) { replyBubble() }
