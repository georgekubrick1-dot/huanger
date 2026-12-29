package ai.xianhuang.agent.ui


import ai.xianhuang.agent.ui.components.pressRipple
import ai.xianhuang.agent.ui.components.pressTarget
import androidx.compose.foundation.gestures.scrollBy
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.ConversationTokens
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.ui.components.DirectionalIcon
import ai.xianhuang.agent.ui.components.keepsKeyboard
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import ai.xianhuang.agent.core.biz.BizCardMarkers
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.web.KeptPage
import ai.xianhuang.agent.chat.SharedFile
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState
import ai.xianhuang.agent.task.unconsumed
import ai.xianhuang.agent.ui.components.BarIconButton
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.GlassBackdrop
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.components.cardSurface
import ai.xianhuang.agent.ui.components.floatShadow
import ai.xianhuang.agent.ui.components.glassSource
import ai.xianhuang.agent.ui.components.rememberGlassBackdrop
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerMotion
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerSize
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.viewer.FileViewer
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.voice.HoldToTalk
import ai.xianhuang.agent.voice.VoiceSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalTime

/**
 * 对话页:顶栏(左边打开侧栏、中间对话标题和此刻在做什么、右边新对话),对话在顶栏和玻璃输入栏之间滚动。
 * 进行中是一行状态加一条竖线步骤,不套卡片;要你处理时停在当前步,下面一张白卡;完成后过程收成一行,回答直接排在背景上。
 * Agent 的虚拟屏以悬浮小窗([AgentPip])盖在对话上,不占布局。
 */
@Composable
fun ChatScreen(
    vm: ChatViewModel,
    check: Prerequisites.Check,
    frames: StateFlow<Bitmap?>,
    webOpen: StateFlow<Boolean>,
    reduceMotion: Boolean,
    /** 小画面拉满时为 true:虚拟屏据此出高清预览,收回小窗再换回小图。 */
    onHdPreview: (Boolean) -> Unit = {},
    /** 左上角菜单:打开侧栏。 */
    onOpenDrawer: () -> Unit,
    /** 被拦下的提示里的「去设置」。 */
    openSettings: () -> Unit,
    openRun: (String) -> Unit = {},
    /** 任务要用手机而手机操作没准备好:最后一轮下面放一行去设置。 */
    phoneSetupNeeded: Boolean = false,
    openPhoneSetup: () -> Unit = {},
    /** 按运行记录取依据的来处(「来源」胶囊和点开后的截图);读盘的活由调用方放到后台线程。 */
    loadSource: suspend (runId: String) -> EvidenceSource? = { null },
    openSource: (runId: String?, legacyText: String?) -> Unit = { _, _ -> },
    /** 输入栏按住说话从这里开会话;null 时只能打字。 */
    voice: VoiceSource? = null,
    /** 「还不能语音输入」里的「去选」。 */
    openSpeechModel: () -> Unit = {},
    /** 右上角「历史记录」:从右边拉出话题列表。 */
    onOpenHistory: () -> Unit = {},
    /**
     * 业务卡片:按运行编号取每一轮的卡片批次,每批画在晃儿气泡里出卡之后那段话的上面(见 bodyRows),一行横向滑动;没有业务能力时为 null。
     * 画卡时第二个参数是替用户在对话里发一句话(路线卡上的「发布」用),发出去了返回 true。
     */
    turnCards: ai.xianhuang.agent.ui.biz.TurnCardsHost? = null,
    /** 显示中的任务是否由用户在小窗里亲手操作中。 */
    handControlFlow: StateFlow<Boolean>? = null,
    /** 付款验证交在副屏小窗上(0.7.2.0):小窗放到最大、盖提示和「完成 / 取消」。 */
    payOnPipFlow: StateFlow<Boolean>? = null,
    /** 显示中的任务:哪个 App 自己禁止了截屏(小窗用文字说明);没有为 null。 */
    secureAppFlow: StateFlow<String?>? = null,
    /** 画面连着全黑又认不出原因:小窗放占位,不放黑画面(见 TaskCenterState.noPicture)。 */
    noPictureFlow: StateFlow<Boolean>? = null,
    /** 显示中的任务在前台模式下主屏此刻是闲晃自己(小窗不画自己)。 */
    selfOnMainFlow: StateFlow<Boolean>? = null,
    /** 显示中的任务:预览上是用户禁用的 App 时它的显示名(小窗改成占位);没有为 null。 */
    blockedAppFlow: StateFlow<String?>? = null,
    /** 显示中的任务正在录制路书时已录下的界面步数;没在录为 null。 */
    recordingStepsFlow: StateFlow<Int?>? = null,
    /** 显示中的任务同时比价时的每块屏;小窗上方出缩略画面,点哪块小窗就看哪块。 */
    comparisonScreensFlow: StateFlow<List<ai.xianhuang.agent.task.ComparisonScreen>>? = null,
    /** 显示中的任务属于哪段对话(对话编号, 状态);多屏小窗只在这段对话里出(见 [ComparisonOwner])。 */
    shownTaskFlow: StateFlow<Pair<String, ai.xianhuang.agent.core.agent.TaskState>?>? = null,
    /** 结果卡片下的「分享成路书」;为 null 时不显示。 */
    routeShare: LushuShareHost? = null,
    /** 分享时没登录:去登录。 */
    onSignIn: () -> Unit = {},
    /** 底下 5 个 Tab 的状态(放在页面外面,跨页面保留);null 时没有底 Tab。 */
    tabs: ChatTabs? = null,
    /** 点了「晃儿」以外的 Tab。 */
    onTab: (ai.xianhuang.agent.ui.biz.BizTab) -> Unit = {},
    /** 「晃友」上的未读数。 */
    unread: Int = 0,
    /** 应用商店精简包有新版时标题下的一行提示(「x.y 可更新」+「更新」);为 null 时不显示。 */
    updateNotice: (@Composable () -> Unit)? = null,
) {
    routeShare?.let { LushuShareSheetHost(it.flow, onSignIn) }
    val handControl = handControlFlow?.collectAsState()?.value ?: false
    val payOnPip = payOnPipFlow?.collectAsState()?.value ?: false
    val secureApp = secureAppFlow?.collectAsState()?.value
    val selfOnMain = selfOnMainFlow?.collectAsState()?.value ?: false
    val noPicture = noPictureFlow?.collectAsState()?.value ?: false
    val blockedApp = blockedAppFlow?.collectAsState()?.value
    val recordingSteps = recordingStepsFlow?.collectAsState()?.value
    val ui by vm.ui.collectAsState()
    // 交给用户亲手操作副屏(录制路书开始时由任务打开):小窗拉满,左上角就是「交回」(录制时是「录完了」)
    androidx.compose.runtime.LaunchedEffect(handControl) { if (handControl) { vm.reopenPip(); vm.fullPip(true) } }
    // 付款验证交在副屏上(0.7.2.0):放到最大;收回时恢复成原来那一档(交出前没拉满就缩回中等大小)
    val pipBeforePay = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<PipUi?>(null) }
    androidx.compose.runtime.LaunchedEffect(payOnPip) {
        if (payOnPip) { pipBeforePay.value = vm.ui.value.pip; vm.reopenPip(); vm.fullPip(true) }
        else pipBeforePay.value?.let { before -> pipBeforePay.value = null; if (!before.full) { if (before.expanded) vm.fullPip(false) else vm.collapsePip() } }
    }
    val queued by vm.queued.collectAsState()
    val cardLedger = CardLedger.get(LocalContext.current)
    val ledgerRecords by cardLedger.records.collectAsState()
    // 对话里的通话卡:正在打的那一通的实时内容,加上这个对话打过的电话(每存下一通重读一次)
    val calls = (LocalContext.current.applicationContext as ai.xianhuang.agent.HuangerApp).calls
    val callFeed by calls.feed.collectAsState()
    val callsSaved by calls.saved.collectAsState()
    val callRecords by produceState(emptyList<ai.xianhuang.agent.calls.CallRecord>(), ui.conversationId, callsSaved) {
        val cid = ui.conversationId
        value = if (cid == null) emptyList() else withContext(Dispatchers.IO) { calls.history.list().filter { it.conversationId == cid } }
    }
    // 「你在操作，晃儿已暂停」那张卡只跟着此刻是不是你在操作走(见 TakeoverPause),不跟着执行层状态:接管中晃儿问你一句时卡照样开着
    // 多屏是显示中那个任务的:切到别的对话、新建对话时不跟过去(0.7.0.3 用户反馈)
    val comparisonOwner = shownTaskFlow?.collectAsState()?.value?.first
    val comparisonScreens = ComparisonOwner.screensFor(comparisonScreensFlow?.collectAsState()?.value.orEmpty(), comparisonOwner, ui.conversationId, shownTaskFlow != null)
    // 多屏并行时有没有一块屏在接管(见 ComparisonHands):暂停卡开着,「继续」= 把那块屏交回
    val screenHandControl = ComparisonHandsUi.anyHandControl(comparisonScreens)
    val takeoverLiveRun = ui.exchanges.lastOrNull()?.takeIf { it.status.isActive() }?.let { ex ->
        ex.runId?.takeIf {
            TakeoverPause.live(handControl, recording = recordingSteps != null,
                pausedForUserOnPage = (ex.status as? ExchangeStatus.Paused)?.why == ai.xianhuang.agent.task.TaskGate.USER_ON_PAGE,
                screenHandControl = screenHandControl)
        }
    }
    // 晃儿没发接管卡、你自己抢的屏(单屏小窗 / 多屏某块屏):只留灰字「你已接管<App>，等待交回」,不画暂停卡(见 TakeoverPause.selfGrab)。
    // 账本照样记一张(不画),交回时照旧收成一行「你已交回，晃儿继续」
    val takeoverSelfGrab = takeoverLiveRun != null &&
        TakeoverPause.selfGrab(handControl, screenHandControl, ui.exchanges.lastOrNull()?.interactions.orEmpty())
    // 暂停卡、换任务卡没有执行层的来回记录:按宿主此刻还在不在等它记进 CardLedger(在等 → 开着;不等了 → 关上、只读)
    LaunchedEffect(ui.exchanges, ui.switchAsk, queued, ui.conversationId, takeoverLiveRun) {
        val cid = ui.conversationId ?: return@LaunchedEffect
        ui.exchanges.forEach { ex ->
            val run = ex.runId ?: return@forEach
            // 接管的那张:你在操作 → 开着;交回了 → 记「已交回」收成一行(按交回的时刻排进对话流);任务停了 → 不画(杀进程重开时任务已不在,也走这里)
            TakeoverPause.sync(cardLedger, cid, run, ex.status.isActive(), takeoverLiveRun, ai.xianhuang.agent.task.TaskGate.USER_ON_PAGE)
            val st = (ex.status as? ExchangeStatus.Paused)?.takeIf { it.why != ai.xianhuang.agent.task.TaskGate.USER_ON_PAGE }
            val liveId = st?.let { "paused-$run-${it.why.hashCode()}" }
            if (st != null) cardLedger.open(cid, liveId!!, "paused", question = st.why,
                detail = PausedCardModel.primary(st.resumable, st.why == ai.xianhuang.agent.task.TaskGate.MOVED_FOR_TYPING)?.name)
            cardLedger.of(cid).filter { it.kind == "paused" && it.id.startsWith("paused-$run-") && it.id != liveId && !TakeoverPause.isTakeover(it.id, run) && !it.closed }.forEach { cardLedger.close(cid, it.id) }
        }
        val live = ui.switchAsk?.takeIf { a -> queued.any { it.id == a.id } }?.let { "switch-${it.id}" }
        cardLedger.of(cid).filter { it.kind == "switch" && it.id != live && !it.closed }.forEach { cardLedger.close(cid, it.id) }
    }
    // 密码箱卡:Vault 此刻在等的那张(只认这个对话的)开着,别的(存好、取消、超时、任务停了)关上、只读
    val vaultContext = LocalContext.current
    val vault = remember(vaultContext) { ai.xianhuang.agent.vault.Vault.get(vaultContext) }
    val vaultCard by vault.card.collectAsState()
    val liveVault = vaultCard?.takeIf { it.conversationId == ui.conversationId }
    LaunchedEffect(liveVault, ui.conversationId) { ui.conversationId?.let { VaultCards.sync(cardLedger, it, liveVault) { card -> vaultCardTitle(vaultContext, card) } } }
    val others by vm.otherRunning.collectAsState()
    val keptAny by vm.keptPage.collectAsState()
    // 只管这个对话留下的那一页
    val kept = keptAny?.takeIf { it.conversationId == ui.conversationId }
    val ownLive by frames.collectAsState()
    var comparisonPick by remember { mutableStateOf<Int?>(null) }
    val comparisonFocus = ComparisonStripCopy.focused(comparisonScreens.map { it.displayId }, comparisonPick)
    val focusedScreen = comparisonScreens.firstOrNull { it.displayId == comparisonFocus }
    val focusedLive = focusedScreen?.frames?.collectAsState()?.value
    val live = ComparisonStripCopy.pick(ownLive, comparisonFocus, comparisonScreens.firstOrNull()?.displayId) { focusedLive }
    val webLive by webOpen.collectAsState()
    // 任务一结束虚拟屏就释放了;完成时小窗还要停留几秒打勾,继续显示最后一帧
    var lastFrame by remember { mutableStateOf<Bitmap?>(null) }
    var lastFrameWasWeb by remember { mutableStateOf(false) }
    LaunchedEffect(live, webLive, ui.pip.mode) {
        live?.let {
            lastFrame = it
            if (webLive) lastFrameWasWeb = true
            else if (ui.pip.mode != PipMode.Done) lastFrameWasWeb = false
        }
    }
    // 屏上是用户禁用的 App:不放画面(连之前留下的最后一帧也不放),小窗只放占位
    // 连着全黑又认不出原因:不放黑画面,小窗写「暂时取不到画面」
    val frame = if (blockedApp != null || PipCopy.hidesFrame(noPicture, secureApp)) null else live ?: lastFrame.takeIf { ui.pip.visible && ui.pip.mode == PipMode.Done }
    val hd = ui.pip.visible && !ui.pip.closed && ui.pip.full
    LaunchedEffect(hd) { onHdPreview(hd) }
    DisposableEffect(Unit) { onDispose { onHdPreview(false) } }
    val webContent = if (ui.pip.mode == PipMode.Done) lastFrameWasWeb else webLive
    // 输入框里的字和附件、引用一样放在 ViewModel 里,按对话存成草稿:切底部 Tab、换对话、进程被杀后重开都还在
    val input = ui.input
    // 刚点过的新对话示例(编号,填进去的原话):发出去时回报给运营后台
    var pickedStarter by remember { mutableStateOf<Pair<String?, String>>(null to "") }
    val starterStoreContext = LocalContext.current
    val starterStore = ai.xianhuang.agent.account.StarterStore.get(starterStoreContext)
    // 点推荐任务时输入框里已经写了别的:先问一句再替换,不因误触把草稿换掉
    var pendingExample by remember { mutableStateOf<ChatCopy.Example?>(null) }
    var voiceHolding by remember { mutableStateOf(false) }
    var voiceListening by remember { mutableStateOf(false) }
    val online by rememberOnline()
    var editRequest by remember { mutableIntStateOf(0) }
    // 悬浮胶囊说的话放进了输入框:和编辑排队消息一样聚焦输入框、弹键盘
    val composerFocus by vm.composerFocus.collectAsState()
    LaunchedEffect(composerFocus) {
        if (composerFocus > 0) {
            editRequest++
            vm.composerFocused()
        }
    }
    var composerHeight by rememberSaveable { mutableIntStateOf(0) }
    var topHeight by rememberSaveable { mutableIntStateOf(0) }
    var titleHeight by rememberSaveable { mutableIntStateOf(0) }
    // 吊顶收起时那一行的高度(没有吊顶为 0)、展开出来那一块的完整高度(收着为 0)。
    // 对话流的上留白只让到标题 + 那一行([listTop]):展开那一块是盖在对话流上的浮层,展开收起、里面来了新步骤都不改对话流的布局,
    // 正文在屏幕上不动(0.6.16 吊顶抖动:原来上留白跟着整块高度走,动画每一帧把正文往下推,贴底跟随下一帧再拉回来)
    var stripHeight by rememberSaveable { mutableIntStateOf(0) }
    var ceilingBody by remember { mutableIntStateOf(0) }
    val listTop = titleHeight + stripHeight
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // 各项量过的高度:最后一项出了屏时,靠它算离最新消息还有多远
    val itemSizes = remember { ItemSizes() }

    // 跟随最新消息(默认开):跟随时消息、过程卡片、流式文字一有变化就把最新内容停在底部,不用手动拉;
    // 用户自己往上拖/甩离开底部就退出跟随(看历史不被拉回去),点「回到底部」或手动拉到底重新进入。
    // 这个状态与列表位置一起跨页面保存。规则见 [nextFollowing]。
    var followingTail by rememberSaveable { mutableStateOf(true) }
    var previousScrollMarker by rememberSaveable { mutableStateOf<String?>(null) }
    var previousConversation by rememberSaveable { mutableStateOf<String?>(null) }
    var previousRounds by rememberSaveable { mutableIntStateOf(-1) }
    // 用户手势:从按下拖动到松手后的惯性滚完;程序滚动(跟随、回到底部)不算
    var dragging by remember { mutableStateOf(false) }
    var userGesture by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        launch {
            listState.interactionSource.interactions.collect {
                when (it) {
                    is androidx.compose.foundation.interaction.DragInteraction.Start -> { dragging = true; userGesture = true }
                    is androidx.compose.foundation.interaction.DragInteraction.Stop,
                    is androidx.compose.foundation.interaction.DragInteraction.Cancel -> dragging = false
                }
            }
        }
        snapshotFlow {
            Triple(dragging, listState.isScrollInProgress, listState.layoutInfo.totalItemsCount > 0 && !listState.canScrollForward)
        }.collect { (drag, scrolling, atBottom) ->
            followingTail = nextFollowing(followingTail, userScrolling = userGesture, atBottom = atBottom)
            if (!drag && !scrolling) userGesture = false
        }
    }
    // 跟随时只要底下还有没露出来的内容(新消息、过程卡片变高、图片加载完)就贴到底;用户正在拖时不抢。
    // 这个条件可能在列表摆放途中变真(例如历史记录里的搜索结果换掉时子组合被回收):等到下一帧再滚,
    // 不在测量/摆放里面嵌套滚动(会抛 performMeasureAndLayout called during measure layout)
    LaunchedEffect(listState) {
        snapshotFlow { followingTail && !userGesture && !listState.isScrollInProgress && listState.canScrollForward }
            .collect {
                if (!it) return@collect
                androidx.compose.runtime.withFrameNanos { }
                if (followingTail && !userGesture && !listState.isScrollInProgress && listState.canScrollForward) listState.scrollToTail(animate = false)
            }
    }

    // 返回聊天时同一条内容不重新滚动；新进展仅在跟随末尾时滚动。
    val last = ui.exchanges.lastOrNull()
    val scrollMarker = "${ui.conversationId}:${ui.exchanges.size}:${ui.bodyMessages.size}:${last?.steps?.size}:${last?.steers?.size}:${last?.status?.hashCode()}:${ui.blocked?.hashCode()}"
    // 从历史记录搜索过来(移植自上游 Mika #566):滚到那条正文并短暂高亮;那条已经不在了就照常停在末尾
    val pendingJump by vm.jump.collectAsState()
    val jump = pendingJump?.takeIf { it.conversationId == ui.conversationId }
    var jumpHighlight by remember { mutableStateOf<ChatJump?>(null) }
    LaunchedEffect(jumpHighlight) {
        val active = jumpHighlight ?: return@LaunchedEffect
        kotlinx.coroutines.delay(JUMP_HIGHLIGHT_MS)
        if (jumpHighlight == active) jumpHighlight = null
    }
    val shownBodyIds = remember(ui.bodyMessages, ui.hiddenBodyIds, ui.exchanges) { displayedBody(ui).mapTo(HashSet()) { it.eventId } }
    val rowKeys = remember { RowKeyLog() }
    val highlightKey = jumpKey(shownBodyIds, jumpHighlight?.takeIf { it.conversationId == ui.conversationId }, rowKeys.keys)
    LaunchedEffect(jump) {
        val j = jump ?: return@LaunchedEffect
        // 行 key 的跳转(正文以外的行)要等列表按这个对话排一遍后才认得出:先等一帧
        if (j.eventId.startsWith(ChatFocus.ROW)) androidx.compose.runtime.withFrameNanos { }
        val key = jumpKey(shownBodyIds, j, rowKeys.keys)
        // 列表要先按这个对话排好;最多等 2 秒,等不到就当没找到
        val index = key?.let { k ->
            kotlinx.coroutines.withTimeoutOrNull(2_000) {
                var i = -1
                while (i < 0) {
                    i = rowKeys.keys.indexOf(k).takeIf { it >= 0 && listState.layoutInfo.totalItemsCount > it } ?: -1
                    if (i < 0) androidx.compose.runtime.withFrameNanos { }
                }
                i
            }
        } ?: -1
        previousScrollMarker = scrollMarker
        previousConversation = ui.conversationId
        previousRounds = ui.exchanges.size
        if (index >= 0) {
            followingTail = false
            listState.scrollToItem(index)
            // 定位后居中(0.7.2.1 chat-focus):那一行摆好后对到可见区(上下内边距之间)的中线;比可见区还高的长消息顶边对齐
            androidx.compose.runtime.withFrameNanos { }
            listState.layoutInfo.let { info ->
                val row = info.visibleItemsInfo.firstOrNull { it.index == index }
                val shift = row?.let { jumpCenterShift(it.offset, it.size, 0, info.viewportEndOffset - info.afterContentPadding) } ?: 0
                if (shift != 0) listState.scrollBy(shift.toFloat())
            }
            jumpHighlight = j
        } else {
            // 那条消息不在了:和平常打开对话一样停在末尾;从通知、安排点进来的提示一句,不静默
            followingTail = true
            if (listState.layoutInfo.totalItemsCount > 0) listState.scrollToTail(animate = false)
            if (j.flash) vm.focusMissed()
        }
        vm.consumeJump(j)
    }
    LaunchedEffect(scrollMarker) {
        if (previousScrollMarker == scrollMarker) return@LaunchedEffect
        // 正等着跳到某条消息:不去末尾(跳转那边会记下这次的位置)
        if (vm.jump.value?.conversationId == ui.conversationId) {
            if (previousConversation != ui.conversationId) itemSizes.clear()
            followingTail = false
            return@LaunchedEffect
        }
        val firstEntry = previousScrollMarker == null
        val changedConversation = previousConversation != ui.conversationId
        previousScrollMarker = scrollMarker
        previousConversation = ui.conversationId
        // 新一轮开始(XH1-002):不管原来在看哪里,都回到这一轮的用户消息,顶部进度区对得上它
        val rounds = ui.exchanges.size
        val newRound = !firstEntry && !changedConversation &&
            WorkPanel.newRoundStarted(previousRounds, rounds, last?.status?.isActive() == true)
        previousRounds = rounds
        if (changedConversation) { followingTail = true; itemSizes.clear() }
        if (!firstEntry && !changedConversation && !followingTail && !newRound) return@LaunchedEffect
        followingTail = true
        if (listState.layoutInfo.totalItemsCount > 0) {
            listState.scrollToTail(animate = !(firstEntry || changedConversation || reduceMotion))
            if (newRound) {
                // 滚到底后这一轮的用户消息顶边被顶出了内容区(这一轮已经很长、或这句话本身很长):退回到它的开头,停止跟随
                // (项的 offset 以内容区上沿为 0,标题和吊顶那一行让出的留白不算;展开那一块盖在内容区上,要让到它下面)
                val user = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                    vm.bodyActionKey(it.key.toString()) == "u${rounds - 1}"
                }
                val shift = WorkPanel.roundStartShift(user?.offset, ceilingBody)
                if (shift < 0) { followingTail = false; listState.scrollBy(shift.toFloat()) }
            }
        }
    }
    // 流式文字增长时跟住底部;没在跟随(用户在看历史)时不拉回去,正在拖动时也不抢。
    LaunchedEffect(last?.draft?.length) {
        if (last?.draft.isNullOrEmpty() || listState.isScrollInProgress || userGesture) return@LaunchedEffect
        if (!followingTail) return@LaunchedEffect
        listState.scrollToTail(animate = false)
    }
    // 没在跟随(用户在看历史)且底下还有内容时右下角放「回到最新消息」;点了滚到底,滚完才淡出
    val farFromTail by remember { derivedStateOf { !followingTail && listState.canScrollForward } }
    var jumping by remember { mutableStateOf(false) }
    /**
     * 发出输入框里的话(发送键和松开按住说话都走这里)。字从 ViewModel 现取(刚接上的语音也在里面);
     * 发出去后由 [ChatViewModel.send] 清掉这个对话草稿里的这一句,发不出去就留在草稿里。
     */
    fun sendInput(voice: Boolean = false) {
        val sent = vm.ui.value.input
        if (vm.send(sent, check)) {
            // 运营按它数每人每天发了几条:只在真发出去时记一次;发不出去(留草稿)、续做/重新开始、分支、复制都不记
            ai.xianhuang.agent.account.ClientTelemetry.action(starterStoreContext,
                if (voice) ai.xianhuang.agent.account.ClientTelemetry.Action.VoiceSend else ai.xianhuang.agent.account.ClientTelemetry.Action.ChatSend)
            // 点过示例再发:回报这条示例被用上了(改过也算)
            pickedStarter.first?.let { id -> if (sent.isNotBlank()) starterStore.sent(id) }
            pickedStarter = null to ""
        }
    }

    fun jumpToLatest() {
        if (jumping) return
        jumping = true
        followingTail = true
        scope.launch {
            try { listState.scrollToTail(animate = !reduceMotion) } finally { jumping = false; followingTail = true }
        }
    }

    // 输入栏变高(多半是输入法弹起,也可能是附件、多行输入):原本跟着最新消息时,对话流一起往上顶同样的距离,
    // 最后一条仍贴着输入栏;用户正往上翻看时不动。变矮时列表到底自己会收回来。
    var lastComposerHeight by remember { mutableIntStateOf(composerHeight) }
    LaunchedEffect(composerHeight) {
        val grown = composerHeight - lastComposerHeight
        lastComposerHeight = composerHeight
        if (grown > 0 && followingTail && !listState.isScrollInProgress) listState.scrollBy(grown.toFloat())
    }

    // 自动新开了对话、后台任务已满:弹一句;没发出去的话放回输入框
    val ctxNotice = LocalContext.current
    LaunchedEffect(vm) { vm.notices.collect { Toast.makeText(ctxNotice, it, Toast.LENGTH_LONG).show() } }

    // 已结束各轮的运行小结:每轮结束那一行写这一轮的 token,顶栏闲着时写这个对话合起来的
    // 跟进并进那一轮的条件检查不记轮次,它们的记录只在 stageRuns 里:一起读
    val endedRuns = (ui.exchanges.filter { !it.status.isActive() }.mapNotNull { it.recordedRun } + ui.exchanges.flatMap { it.stageRuns }).distinct()
    val runMetrics = rememberRunMetrics(endedRuns)
    // 用闲晃官方模型时按点数显示(每一轮、本对话合计),不写 Token;用自己的模型时照旧写 Token
    // 用官方模型时永远不写 Token:点数还没取到(刚打开、网络慢、取失败)时宁可先不写,也不退回 Token。
    // 单位按可观察状态算(登录、模型来源、主模型),见 ModelReadiness.usageUnit
    val usageUnit = rememberUsageUnit()
    val callPoints = rememberConversationPoints(ui.conversationId, endedRuns.size, usageUnit)
    val turnPoints = remember(callPoints, ui.exchanges.map { it.startedAt }) {
        callPoints?.let { PointsCopy.perTurn(ui.exchanges.map { it.startedAt }, it) }
    }

    val c = HuangerTheme.colors
    val backdrop = rememberGlassBackdrop()
    val context = LocalContext.current
    // 信源卡点开的副屏(见 SidePeek):只在点它的那段对话里出,小窗一开就拉满、手指直接落在副屏上;换了对话、离开对话页就收掉
    val sidePeek = remember(context) { ai.xianhuang.agent.task.SidePeek.of(context) }
    val peek = sidePeek?.shown?.collectAsState()?.value?.takeIf { it.conversationId == ui.conversationId }
    val peekFrame = peek?.frames?.collectAsState()?.value
    var peekPip by remember(peek) { mutableStateOf(PipUi(visible = true, expanded = true, full = true)) }
    LaunchedEffect(sidePeek, ui.conversationId) { sidePeek?.shown?.value?.let { if (it.conversationId != ui.conversationId) sidePeek.close() } }
    DisposableEffect(sidePeek) { onDispose { sidePeek?.close() } }
    val openSide: ((String) -> Unit)? = remember(sidePeek, ui.conversationId) { sidePeek?.let { p ->
        { pkg: String ->
            val cid = ui.conversationId
            scope.launch {
                val r = if (cid == null) ai.xianhuang.agent.task.SidePeek.Result.Unavailable else p.open(cid, pkg)
                // 用户正在主屏用它:在主屏打开就是回到它;副屏打不开:退回主屏打开,说一句
                if (r != ai.xianhuang.agent.task.SidePeek.Result.Opened) ContentLaunch.openApp(context, pkg)
                if (r == ai.xianhuang.agent.task.SidePeek.Result.Unavailable)
                    Toast.makeText(context, context.getString(R.string.source_card_side_unavailable), Toast.LENGTH_SHORT).show()
            }
        }
    } }
    // 朗读:右上角「声音」开着时,每轮结束把回答正文念出来;打开时已有的、换对话时旧的都不念
    val readAloud = remember { ai.xianhuang.agent.voice.ReadAloud.get(context) }
    val speaking by readAloud.enabled.collectAsState()
    // 一键朗读:此刻在念哪一条(长按菜单里据此给「朗读」或「停止朗读」);引擎用不了时提示一句
    val readingKey by readAloud.speaking.collectAsState()
    val readFailed by readAloud.failed.collectAsState()
    LaunchedEffect(readFailed) {
        if (readFailed > 0) Toast.makeText(context, context.getString(R.string.chat_read_aloud_failed), Toast.LENGTH_SHORT).show()
    }
    LaunchedEffect(ui.conversationId) {
        ui.exchanges.forEachIndexed { i, ex -> readAloud.markSeen("${ui.conversationId}:${ex.runId ?: i}") }
    }
    LaunchedEffect(last?.status, last?.runId) {
        val done = last?.status as? ExchangeStatus.Done ?: return@LaunchedEffect
        val key = "${ui.conversationId}:${last.runId ?: ui.exchanges.lastIndex}"
        if (last.live) readAloud.speak(key, BizCardMarkers.strip(done.answer)) else readAloud.markSeen(key)
    }
    // 边出字边念:回答还在出来时,说完一句念一句
    LaunchedEffect(last?.draft) {
        val draft = last?.draft ?: return@LaunchedEffect
        if (last.live && last.status == ExchangeStatus.Working) readAloud.feed("${ui.conversationId}:${last.runId ?: ui.exchanges.lastIndex}", draft)
    }
    /** 长按了的那条消息;菜单开着(收起的动画放完才清掉)。 */
    var menu by remember { mutableStateOf<MessageTarget?>(null) }
    /**
     * 选了「选择文字」的那条:它换回系统的长按选中。换对话时清掉;在页面里点一下(点空白取消选区)、按返回键、
     * 长按别的消息出菜单时也清掉(见 [SelectingTapTracker]),不然这条消息再也长按不出原来的菜单。
     */
    val selectingState = remember(ui.conversationId) { mutableStateOf<String?>(null) }
    var selecting by selectingState
    /** 菜单出现的进度:0 是没有,1 是完全出来;关了动画时直接到位。 */
    val lift = remember { Animatable(0f) }
    LaunchedEffect(menu) {
        if (menu != null) {
            if (reduceMotion) lift.snapTo(1f) else lift.animateTo(1f, tween(MENU_IN_MS, easing = HuangerMotion.Decelerate))
        }
    }
    /** 收起菜单:倒着放一遍出现的动画,放完再清掉;[then] 当场做。 */
    fun closeMenu(then: () -> Unit = {}) {
        then()
        scope.launch {
            if (reduceMotion) lift.snapTo(0f) else lift.animateTo(0f, tween(MENU_OUT_MS, easing = HuangerMotion.Decelerate))
            menu = null
        }
    }
    // 长按别的消息出菜单:先退出旧的选字状态,那条消息上留着的选区和「复制 / 全选」浮条跟着收掉,不盖在新菜单上
    val menuHost = remember(selecting) { MessageMenuHost(selecting) { selecting = null; menu = it } }
    val menuOpen = menu != null
    // 选字状态下返回键先退出选字,不退出 App
    BackHandler(enabled = selecting != null) { selecting = null }

    // 底 Tab:输入栏按 Tab 实际露出来的高度往上让;Tab 本身含导航栏,输入栏自己也垫着导航栏/输入法,只让多出来的那段
    val bottomInsetPx = with(density) {
        maxOf(WindowInsets.navigationBars.getBottom(density), WindowInsets.ime.getBottom(density))
    }
    tabs?.fallbackHeight = with(density) { 58.dp.toPx() } + WindowInsets.navigationBars.getBottom(density)
    // 0.6.17:Tab 滑出/收起时 reveal 每帧都变。这里只给一个「现读」的函数,在 offset/graphicsLayer/draw 里读,
    // 不在组合里读 reveal,免得每帧整页 ChatScreen 重组(中低端机上收起动效一顿一顿的主因)。
    val bottomInsetNow by rememberUpdatedState(bottomInsetPx)
    val tabLiftNow: () -> Int = remember(tabs) {
        {
            tabs?.let { t ->
                val bar = if (t.barHeight > 0f) t.barHeight else t.fallbackHeight
                ((bar - bottomInsetNow).coerceAtLeast(0f) * t.reveal).toInt()
            } ?: 0
        }
    }
    tabs?.let { t ->
        // 从业务页点「晃儿」回来:先放收起动画(往中间收拢,再撒进输入框)
        LaunchedEffect(t.pendingCollapse) { if (t.pendingCollapse) t.collapse(scope, reduceMotion) }
        // 新手提示(0.6.9):第一次进对话页 Tab 冒头两下提示能上滑拉出;第一次收回 Tab 时 toast 一句以后去哪打开
        val hints = remember { ChatTabsHints(context) }
        DisposableEffect(t) {
            t.onHidden = {
                if (hints.takeFirstHideToast()) Toast.makeText(context, context.getString(R.string.chat_tabs_first_hide_toast), Toast.LENGTH_LONG).show()
            }
            onDispose { t.onHidden = null }
        }
        val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
        LaunchedEffect(t) {
            // 新用户第一次进来常先弹通知权限、卸载旧版这类对话框;盖在上面时放提示等于白放。
            // 所以要窗口连续拿着焦点一段时间(启动画面、对话框都过去)才放,放的途中丢了焦点就作废、下次重来;
            // 完整放完才记下。用户自己拉出过 Tab(会了)也就不用提示了。
            while (hints.shouldHint()) {
                snapshotFlow { windowInfo.isWindowFocused }.first { it }
                val lost = kotlinx.coroutines.withTimeoutOrNull(HINT_SETTLE_MS) { snapshotFlow { windowInfo.isWindowFocused }.first { !it } }
                if (lost != null) continue
                if (t.visible || t.collapsing || t.pendingCollapse) { hints.markHinted(); break }
                val job = t.playHint(scope, reduceMotion) ?: continue
                val interrupted = kotlinx.coroutines.coroutineScope {
                    val lostFocus = async { snapshotFlow { windowInfo.isWindowFocused }.first { !it }; true }
                    val done = async { kotlinx.coroutines.withTimeoutOrNull(HINT_TOTAL_MS) { job.join() }; false }
                    val r = kotlinx.coroutines.selects.select<Boolean> {
                        lostFocus.onAwait { it }
                        done.onAwait { it }
                    }
                    lostFocus.cancel(); done.cancel()
                    r
                }
                if (interrupted) { t.cancelHint(); continue }
                hints.markHinted()
            }
        }
        // reveal/dissolve/scatter 每帧都变:只按布尔结果重组(derivedStateOf),不让整页每帧重组
        val backEnabled by remember(t) { derivedStateOf { t.visible && !t.collapsing } }
        BackHandler(enabled = backEnabled) { t.hide(scope, reduceMotion) }
        // 0.6.14.1:拉起之后下一个操作不是点底栏就收回(页面根上的 dismissTabsOnPress);到顶再往下拉、输入框区域下滑照旧收回
        // 0.6.14.2 不许停在半截:没有手指、没有动画时 reveal 停住一小会儿还在 0 和 1 之间,就吸附([ChatTabs.settle])
        LaunchedEffect(t) {
            snapshotFlow { t.reveal to t.fingerCount }.collectLatest { (r, fingers) ->
                if (fingers == 0 && r > 0f && r < 1f) { delay(ChatTabs.SETTLE_CHECK_MS); t.settle() }
            }
        }
        // 进后台、页面离开:正在放的动画直接到终点,半截的吸附
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        DisposableEffect(t, lifecycle) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event -> if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) t.finishNow() }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer); t.finishNow() }
        }
    }
    val tabConnection = remember(tabs) {
        tabs?.connection(scope, reduceMotion = { reduceMotion }) { followingTail && !listState.canScrollForward && !tabs.collapsing }
    }
    // 首页推荐页(0.6.16 起问候区和推荐面板整页一起滚,面板里不再单独滚):整页滑到底再上拉才拉出 Tab,滑到顶再下拉收回(和对话流同一套弹性跟手)
    val recommendListConnection = remember(tabs) {
        tabs?.connection(scope, reduceMotion = { reduceMotion }, hideOnFlingToTop = true) { !tabs.collapsing }
    }
        // 任务名(工作进度标题、决策卡「决策 · 任务名」)复用历史记录里的话题名;对话或轮数变了重新读,新话题是开始后才起好名的,这个对话有改动时也重新读
        val topicState by produceState<Pair<List<ai.xianhuang.agent.chat.Topic>, List<Int>>?>(null, ui.conversationId, ui.exchanges.size) {
            val id = ui.conversationId ?: run { value = null; return@produceState }
            val store = ai.xianhuang.agent.chat.ConversationStore.shared(context)
            suspend fun load() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { store.topics(id) to store.owners(id, store.turns(id).size) }.getOrNull()
            }
            value = load()
            store.changes.collect { changed -> if (changed == id) value = load() }
        }
    val topicTitles = topicState?.first
    // 各话题从第几轮开始、每一轮属于哪个话题(可回到旧话题):吊顶按它认「同一个任务」(见 RunGroups);还没读到为 null,只按跟进并
    val topicStarts = remember(topicTitles) { topicTitles?.map { it.start } }
    val topicOwners = topicState?.second
    // 续跑的、中途换成另一件事的那一轮,任务名写最近那件(见 ResumeAsks)
    val resumePrefix = stringResource(R.string.chat_resume_request, "\u0000").substringBefore("\u0000")
    // 首页推荐态（还没有任何消息）:对话流不滚,推荐页整页自己滚(放得下就不动);有了内容回到对话流
    val shownBody = displayedBody(ui)
    // 各轮的业务卡片批次(第一帧就是当前值,滚回屏幕不跳)
    val cardRunIds = remember(ui.exchanges) { ui.exchanges.map { it.runId } }
    val cardBatches = ai.xianhuang.agent.ui.biz.rememberTurnCardBatches(turnCards, cardRunIds)
    val recommendPage = ui.exchanges.isEmpty() && ui.blocked == null && shownBody.isEmpty() && ui.switchAsk == null
    // 推荐态和空态(还没开始一轮)的输入栏用首页样式
    val homeComposer = ui.exchanges.isEmpty() && ui.blocked == null && ui.switchAsk == null
    // 首页输入栏:Tab 露出时输入栏下沿离 Tab 顶 8(稿 721→729),比对话页多抬 1.5
    val homeComposerNow by rememberUpdatedState(homeComposer)
    val composerLiftNow: () -> Int = remember(tabs, density) {
        { if (homeComposerNow && tabs != null) tabLiftNow() + with(density) { (HomeComposer.TabExtra.toPx() * tabs.reveal).toInt() } else tabLiftNow() }
    }
    // 输入框区域(输入栏组件顶 = 输入框顶上方 10dp,到屏幕底):上滑拉出 Tab、下滑收回;首页和对话页共用
    var composerTop by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    var attachOpen by remember { mutableStateOf(false) }
    val imeUp = WindowInsets.ime.getBottom(density) > 0
    var pageTop by remember { mutableFloatStateOf(0f) }
    // 推荐页滚动视口在屏幕上的位置:推荐态整页都是手势区,按在视口里的交给推荐页自己滚(滑到底/到顶再走它的嵌套滚动);
    // 视口外(顶栏、输入栏区域)仍由 tabZone 接。只有一个滚动容器接手指,不和手势区来回抢
    var recommendListBounds by remember { mutableStateOf(Rect.Zero) }
    // dismissTabsOnPress 挂在页面根上:整页手势区、对话流和推荐卡片列表两份嵌套滚动的手指都从这里报抬起,共用「抬手收尾」
    HomeBackground(Modifier.onGloballyPositioned { pageTop = it.positionInRoot().y }.exitSelectingOnTap(selectingState).dismissTabsOnPress(tabs, scope, reduceMotion).tabZone(
        tabs, scope, reduceMotion,
        // 推荐态:推荐页盖在空对话流上面,对话流的嵌套滚动收不到,所以整页都算手势区(推荐页视口除外,见 recommendListBounds)
        zoneTop = { if (recommendPage) 0f else composerTop - pageTop },
        excluded = { p -> recommendPage && recommendListBounds.contains(p + Offset(0f, pageTop)) },
        enabled = { !voiceHolding && !menuOpen && !attachOpen && !imeUp },
    )) {
        val reactionsOn by vm.reactions.enabled.collectAsState()
        val allReactions by vm.reactions.all.collectAsState()
        val shownReactions = if (reactionsOn) ui.conversationId?.let { allReactions[it] }.orEmpty() else emptyMap()
        CompositionLocalProvider(LocalMessageMenu provides menuHost, LocalReactions provides shownReactions,
            LocalJumpTarget provides JumpTarget(highlightKey, jumpHighlight?.flash == true, reduceMotion)) {
            LazyColumn(
                Modifier.fillMaxSize()
                    // 输入栏衬底:输入栏所在那一块(胶囊上沿往上留 11 的安全距离,即 Composer 自己的上内边距)只露页面底
                    // (HomeBackground 的底色),对话流滚到这里就被挡住,不贴着、不钻到输入栏下面。
                    // 画在平移之前,按屏幕位置裁;用裁切让同一块页面底透出来,不另铺一块会和渐变对不齐的色块
                    .drawWithContent {
                        val lifted = if (tabs == null) 0f else maxOf(tabs.stretch, composerLiftNow().toFloat())
                        // 视口上沿:稿里「消息内容」是 clipsContent 的视口,上沿 = 工作进度条下沿(116)再往下 4(120),
                        // 和列表 contentPadding 的 top 一致;过程展开时 topHeight 跟着变高,裁切线一起下移。顶栏透明、透出 05 的窗影,消息滚出上沿直接裁平,
                        // 不进到顶栏后面;稿里裁切处没有渐隐。按屏幕位置裁(在平移之前),拉到底弹性上移时顶栏不动、裁切线不动。
                        // 推荐态 / 空态(05)不裁
                        clipRect(top = if (homeComposer) 0f else topHeight + 4.dp.toPx(), bottom = size.height - composerHeight - lifted) { this@drawWithContent.drawContent() }
                    }
                    .then(if (tabs == null || tabConnection == null) Modifier else Modifier
                        // 拉出来的弹性空间:整个对话流往上平移;松手弹回到刚好让出 Tab 的位置
                        .graphicsLayer { translationY = -maxOf(tabs.stretch, tabLiftNow().toFloat()) }
                        // 到底再上拉拉出、到顶再下拉收回。首页(推荐态、空态)内容不满一屏,整页上滑都能拉出;
                        // 推荐页盖在上面,整页滚动容器自己另挂一份(见下)
                        .nestedScroll(tabConnection))
                    // Tab 出来后点、滑、长按对话区收回:由页面根上的 dismissTabsOnPress 统一处理
                    // 推荐态时输入栏玻璃取推荐页的画面(两处都记会互相覆盖)
                    .behindMenu(menuOpen) { lift.value }.voiceDim(voiceHolding, reduceMotion).then(if (recommendPage) Modifier else Modifier.glassSource(backdrop)),
                state = listState,
                contentPadding = with(density) {
                    PaddingValues(
                        start = 16.dp, end = 16.dp, // 最后一条停在衬底上沿 = 胶囊上沿往上 11(Composer 上内边距已含在 composerHeight 里)
                        top = listTop.toDp() + 4.dp, bottom = composerHeight.toDp(),
                    )
                },
                // 不满一屏时贴底(见 [chatBottomAligned]):新对话第一条从输入栏上面升起,不在顶部被展开的运行过程挡住
                verticalArrangement = if (chatBottomAligned(homeComposer)) Arrangement.Bottom else Arrangement.Top,
            ) { rowKeys.recording(this) {
                if (!recommendPage && ui.exchanges.isEmpty() && ui.blocked == null) {
                    item("empty") {
                        HomeEmptyState(ui.conversationId) { ex ->
                            if (vm.pickExample(ex.text)) pickedStarter = ex.id.takeIf { it.isNotEmpty() } to ex.text else pendingExample = ex
                        }
                    }
                }
                var shownAt = 0L
                val cid = ui.conversationId
                val pausedRecords = cid?.let { c -> ledgerRecords[c].orEmpty().filter { it.kind == TakeoverPause.KIND } }
                val userOnPageWhy = ai.xianhuang.agent.task.TaskGate.USER_ON_PAGE
                // 交回那一行、点过的暂停卡按发生的时刻排进对话流(0.6.18.1),不挂在一轮末尾
                val pausedMarks = ui.exchanges.map { ex ->
                    TakeoverPause.marks(ex.runId, pausedRecords, ex.runId != null && ex.runId == takeoverLiveRun, userOnPageWhy)
                }
                val rows = bodyRows(shownBody, ui.exchanges, cardBatches, pausedMarks)
                // 业务卡片插在晃儿气泡里那段话写了占位的地方(见 bodyRows、answerPieces);没有业务能力或这一行没有卡时为 null
                val sendText: (String) -> Boolean = { text -> check != null && vm.send(text, check) }
                fun cardsSlot(batches: List<ai.xianhuang.agent.ui.biz.CardBatchItem>): BubbleCards? =
                    if (turnCards == null || batches.isEmpty()) null else BubbleCards(batches) { turnCards.render(it, sendText) }
                // 换任务卡(没有执行层来回记录的可交互卡):发出时记进 CardLedger,按第一次出现的时刻夹在对话流里,之后不置底、不跳位;
                // 选过、或排着的那件已经开始/取消/取回后,同一张卡只读(见 CardRules)
                val liveSwitch = ui.switchAsk?.takeIf { a -> queued.any { it.id == a.id } }
                if (cid != null && liveSwitch != null) cardLedger.open(cid, "switch-${liveSwitch.id}", "switch", question = liveSwitch.text)
                val ledgerCards = (if (cid == null) emptyList() else ledgerRecords[cid].orEmpty().filter { it.kind == "switch" || it.kind == VaultCards.KIND }.sortedBy { it.at }).iterator().let { PeekIterator(it) }
                fun ledgerCard(r: CardRecord) {
                    // 密码箱卡也停在它第一次出现的时刻:等你时能点,过去了原地变只读,不跟着新消息跑到最底下
                    if (r.kind == VaultCards.KIND) {
                        item(r.id) { liveVault?.takeIf { VaultCards.id(it) == r.id }?.let { VaultCard(vault, it) } ?: VaultDoneCard(r.question) }
                        return
                    }
                    val live = CardRules.live(r, liveSwitch != null && "switch-${liveSwitch.id}" == r.id)
                    item(r.id) {
                        SwitchCardRow(r, live, onPick = { stop -> if (cardLedger.decide(r.conversationId, r.id, picked = if (stop) 1 else 0)) vm.resolveSwitch(stop) })
                    }
                }
                // 通话卡(见 CallFeedCard.kt):按拨出的时刻夹在对话流里,打的时候实时更新,打完留在原处
                val callCards = PeekIterator(CallCards.of(cid, callFeed, callRecords).iterator())
                fun callCard(card: CallCard) {
                    item("call-${card.id}") {
                        CallFeedCardRow(card, calls::statusLabel, onHangup = { scope.launch { calls.hangup() } }, onTakeover = { scope.launch { calls.takeover() } })
                    }
                }
                rows.forEach { row ->
                    while (ledgerCards.peek()?.let { it.at < row.at } == true) ledgerCard(ledgerCards.next())
                    while (callCards.peek()?.let { it.at < row.at } == true) callCard(callCards.next())
                    if (row.message != null) {
                        val message = row.message
                        if (ChatTime.needsLabel(shownAt, message.atMs)) item("body-time-${message.eventId}") { TimeLabel(message.atMs) }
                        shownAt = message.atMs
                        val cards = cardsSlot(row.cards)
                        // 「用这个」发起的一轮:用户这边画成路书卡片(Exchange.lushuCard),不只是标题文字
                        val lushuCard = if (message.author == "user") ui.exchanges.firstOrNull { it.runId == message.runId }?.lushuCard else null
                        item("body-${message.eventId}") {
                            JumpHighlight(highlightKey == "body-${message.eventId}", reduceMotion, flash = jumpHighlight?.flash == true) {
                                BodyMessageBubble(message, ui.conversationId, cards, lushuCard, resumeSummary(message, ui.exchanges))
                            }
                        }
                        return@forEach
                    }
                    val i = row.exchangeIndex!!
                    val ex = ui.exchanges[i]
                    row.mark?.let { mark ->
                        val r = pausedRecords?.firstOrNull { it.id == mark.key } ?: return@forEach
                        if (ChatTime.needsLabel(shownAt, mark.at)) item("t$i-${mark.key}") { TimeLabel(mark.at) }
                        shownAt = mark.at
                        pausedMarkItem(r, userOnPageWhy)
                        return@forEach
                    }
                    // 后面没有晃儿的话可放的一批卡片:自己画成一个晃儿气泡,按出卡时刻排(见 bodyRows);键按批次序号,不随新批次变
                    if (!row.tail && row.interaction == null) {
                        val batch = row.cards.first()
                        cardsSlot(row.cards)?.let { cards -> item("b$i-${batch.index}") { CardsBubble(cards) } }
                        return@forEach
                    }
                    // 提问/确认/接管卡按提出的时刻单独排(见 bodyRows):用户的选择在它之后;处理过的接管保留已处理接管卡样式
                    row.interaction?.let { qIndex ->
                        val q = ex.interactions[qIndex]
                        if (ChatTime.needsLabel(shownAt, q.at)) item("t$i-q$qIndex") { TimeLabel(q.at) }
                        if (q.at > 0) shownAt = q.at
                        // 这一轮正停在接管上、这是它最新那张:原样可点(交回和底部那张、胶囊上的「处理好了」同一条路),不画成死卡片
                        val livePhase = TakeoverCardModel.bodyPhase(ex, qIndex, ui.takeoverStage, live = i == ui.exchanges.lastIndex, handControl = handControl)
                        // 卡片只是对话流里的一行:还在等你的那张也画在它被提出的这一行(同一个 key),不挂到末尾;
                        // 有了结果后原地变只读(同一种卡:选项不能再选、按钮不能按),不换成旧的问答气泡
                        val waiting = ChatTimeline.pendingIndex(ex) == qIndex
                        val cardTask = ResumeAsks.title(ui.exchanges, i, resumePrefix) ?: WorkPanel.headTitle(WorkPanel.Mode.Live, topicTitles, i, ex.goal, topicOwners)
                        item("q$i-$qIndex") {
                            InteractionCard(q, waiting, cardTask, livePhase, onTakeover = { act -> takeoverAct(vm, act) }) {
                                StatusCard(ex.status, ui.takeoverStage, vm, ex.recordedRun, loadSource, openSource, "q$i-$qIndex", check = check, taskName = cardTask)
                            }
                        }
                        return@forEach
                    }
                    shownAt = exchange(
                        i, ex, ui.conversationId, ui.takeoverStage, vm, loadSource, openSource, kept,
                        check = check,
                        taskName = ResumeAsks.title(ui.exchanges, i, resumePrefix) ?: WorkPanel.headTitle(WorkPanel.Mode.Live, topicTitles, i, ex.goal, topicOwners),
                        previousAt = shownAt,
                        // 只给最后一轮:更早的失败已经被后面的对话接过去了
                        recover = if (i == ui.exchanges.lastIndex && !ex.status.isActive()) ({ resume ->
                            // 从断点继续:只发原话(见 ResumeRequest;上次的进展由 core ResumeCarry 分来源带上);重新开始只发原话
                            val text = if (resume) ResumeRequest.text(ex) { context.getString(R.string.chat_resume_request, it) }
                            else context.getString(R.string.chat_restart_request, ResumeRequest.originalGoal(ex.goal,
                                context.getString(R.string.chat_resume_request, "\u0000").substringBefore("\u0000")))
                            vm.send(text, check)
                        }) else null,
                        routeShare = routeShare,
                        draftCards = cardsSlot(row.cards),
                        draft = liveDraft(ex, shownBody),
                        pausedRecords = pausedRecords,
                        takeoverLive = ex.runId != null && ex.runId == takeoverLiveRun,
                        takeoverSelf = takeoverSelfGrab,
                        bizCards = cardBatches.getOrNull(i)?.any { it.cards.isNotEmpty() } == true,
                        openSide = openSide,
                    )
                }
                // 排着的那件已经开始、取消或取回编辑了:卡片不再有意义
                // 还没排到时刻上的换任务卡(比所有行都晚出现的)排在最后
                while (ledgerCards.hasNext()) ledgerCard(ledgerCards.next())
                while (callCards.hasNext()) callCard(callCards.next())
                if (phoneSetupNeeded && ui.exchanges.isNotEmpty()) item("phone-setup") { PhoneSetupLine(openPhoneSetup) }
                ui.blocked?.let { problems ->
                    item("blocked") {
                        NeedCard(
                            stringResource(R.string.chat_cannot_start),
                            stringResource(R.string.chat_missing, problems.joinToString(stringResource(R.string.list_sep)) { StatusCopy.banner(it).title }),
                        ) {
                            CardButton(stringResource(R.string.ok_got_it), onClick = vm::dismissBlocked)
                            CardButton(stringResource(R.string.chat_go_settings), primary = true, onClick = { vm.dismissBlocked(); openSettings() })
                        }
                    }
                }
            } }
        }

        // 推荐态盖在(空的)对话流上面:问候区 + 推荐面板是一个整页滚动容器,自己收触摸;视口外由外层 tabZone 接
        if (recommendPage) {
            HomeRecommendPage(
                ui.conversationId,
                top = with(density) { topHeight.toDp() },
                bottom = with(density) { composerHeight.toDp() },
                tabLift = { with(density) { composerLiftNow().toDp() } },
                modifier = Modifier.behindMenu(menuOpen) { lift.value }.voiceDim(voiceHolding, reduceMotion).glassSource(backdrop),
                // 整页先自己滚(矮屏放不下时);滑到底再上拉拉出 Tab,滑到顶再下拉收回;
                // 按一下、滑一下收回,以及拉到一半手势被取消/列表没了的收尾,都由页面根上的 dismissTabsOnPress 处理
                listModifier = if (tabs == null || recommendListConnection == null) Modifier else Modifier
                    .onGloballyPositioned { recommendListBounds = it.boundsInRoot() }
                    .nestedScroll(recommendListConnection),
            ) { ex ->
                if (vm.pickExample(ex.text)) pickedStarter = ex.id.takeIf { it.isNotEmpty() } to ex.text else pendingExample = ex
            }
        }

        // 没有任务在跑、这个对话留着一页在后台运行时:顶栏写「后台保持着 1 个网页」;都没有时写这个对话用了多少 token
        // (对话合计只在最后这一行,不要它时删掉这一行)
        val sub: Pair<String, ChatCopy.Tone?>? = ChatCopy.subtitle(last, last?.let(vm::livePlace))
            ?: kept?.let { ChatCopy.KEPT_PAGE to ChatCopy.Tone.Ok }
            // 定稿:头像下面写状态。最后一轮结束了写「● 已完成」这类(灰点);这一轮的点数在吊顶「消耗 N 点」里
            ?: WorkPanel.endedTitleStatus(last)
            ?: UsageLabel.of(usageUnit,
                points = { callPoints?.sumOf { it.second }?.takeIf { it > 0 }?.let(PointsCopy::conversation) },
                tokens = { ChatTokensCopy.conversationSubtitle(endedRuns, runMetrics) })?.let { it to null }
        val chatPal = ChatPalette.current
        // 晃儿形象(0.6.18):思考中和对话流里「正在写的回答」同一套判定(waitingForModel + liveDraft),见 HuangerMoods
        val mood = HuangerMoods.of(last, hasDraft = last?.let { liveDraft(it, shownBody) } != null, voiceActive = voiceListening, online = online)
        // 首页(推荐态、空态,同 05 的 homeComposer):欢迎区背景沉浸铺到状态栏和顶栏后面,顶栏不垫底
        val showsStarters = homeComposer
        // 定稿(Figma 08 四张)里状态栏、顶部导航都没有填充,直接透出 05 的暖光窗影,这里也不垫底色
        // 吊顶展开时标题区连同过程内容是一块底([ceilingBlock]),由这一列整块画
        var ceilingOpen by remember(ui.conversationId) { mutableStateOf(false) }
        Column(Modifier.behindMenu(menuOpen) { lift.value }.onSizeChanged { topHeight = it.height }
            .ceilingBlock(ceilingOpen && !showsStarters, (titleHeight + stripHeight).toFloat())) {
            // 小窗只让开标题栏:放大、拉满时可以盖住下面的工作进度,不跟着它变大变小
            Column(Modifier.onSizeChanged { titleHeight = it.height }) { TopBar(
                ChatCopy.APP_TITLE,
                left = HuangerIcons.Menu, leftLabel = stringResource(R.string.chat_menu), onLeft = { tabs?.dismiss(scope, reduceMotion); onOpenDrawer() },
                // 别的对话里还有任务在跑(并行时)的小圆点不放菜单上:0.7.0.0 起侧栏不再列对话,点开找不到它;
                // 改放在右上角历史记录上,那里那条对话写着「进行中」,点进去能切过去
                // 首页(推荐态、空态):保持 05 已验收的「闲晃」标题、图标色和底色;只有对话页换成 08 的晃儿头像 + 一行状态
                background = if (showsStarters) (if (recommendPage) Color.Transparent else c.bg) else Color.Transparent,
                iconTint = if (showsStarters) Color.Unspecified else chatPal.ink,
                titleContent = if (showsStarters) null else ({ ChatTitle(sub?.first, sub?.second, chatPal, mood, reduceMotion) }),
                // 右上角两个:声音(朗读开关,开着时高亮)、历史记录(右边拉出话题列表,新建也在里面)
                right = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BarIconButton(
                            if (speaking) HuangerIcons.Speaker else HuangerIcons.Mute,
                            stringResource(if (speaking) R.string.chat_read_aloud_on else R.string.chat_read_aloud_off),
                            { readAloud.setEnabled(!speaking) },
                            tint = if (showsStarters) Color.Unspecified else chatPal.ink,
                        )
                        BarIconButton(HuangerIcons.History, stringResource(R.string.chat_history), { tabs?.dismiss(scope, reduceMotion); onOpenHistory() },
                            badge = others.isNotEmpty(),
                            tint = if (showsStarters) Color.Unspecified else chatPal.ink)
                    }
                },
                subtitle = sub?.first,
                subtitleColor = if (!showsStarters) Color.Unspecified else when (sub?.second) {
                    ChatCopy.Tone.Accent -> c.accent
                    ChatCopy.Tone.Warn -> c.warn
                    ChatCopy.Tone.Ok -> c.ok
                    ChatCopy.Tone.Done -> c.ink3
                    null -> Color.Unspecified
                },
            )
            updateNotice?.invoke()
            }
            // 工作进度:浮在标题下面、不随对话流滚动;跟着底部时放最新一轮,往上翻到哪一轮(话题)就换成那一轮的过程
            val lastIndex = ui.exchanges.lastIndex
            val focused by remember(ui.conversationId, lastIndex) {
                derivedStateOf {
                    // 分界线按标题 + 吊顶那一行算,不随吊顶展开变:不然展开把分界线往下推、换成另一轮的过程(收着的)又缩回来,来回切(0.6.16)
                    val info = listState.layoutInfo
                    val line = listTop
                    val visible = info.visibleItemsInfo
                        .filter { it.offset + it.size > line }
                        .map { visibleItem ->
                            val key = visibleItem.key
                            if (key is String && key.startsWith("body-")) vm.bodyTurnIndex(key.removePrefix("body-"))?.let { "u$it" } ?: key else key
                        }
                    WorkPanel.focusedIndex(visible, lastIndex, atTail = followingTail || !listState.canScrollForward)
                }
            }
            // 同一个任务只有一个吊顶(见 RunGroups):跟进(查单、问反馈、一次性复查)并进它那一轮,
            // 同一话题里用户接着说的(补充、回答、追加要求,0.6.16.1)也并进来;步数接着数,用时、点数是几轮合起来的
            val group = remember(ui.exchanges, focused, topicStarts, topicOwners, runMetrics) { WorkPanel.group(ui.exchanges, focused, topicStarts, runMetrics, topicOwners, resumePrefix) }
            group?.let { g ->
                // 结束的一轮界面没跟到步骤(对话重新读过)时,展开也列最近几步:从运行记录里补(0.7.0.1)
                val ex = rememberRecordedSteps(g)
                val mode = WorkPanel.mode(ex)
                val shownIndex = g.root
                val ended = !ex.status.isActive()
                WorkPanelView(
                    ex, mode, reduceMotion,
                    backgroundNote = ui.operatingPhone && g.members.last() == lastIndex,
                    openRun = { openRun(g.openRunId ?: it) },
                    usage = UsageLabel.of(usageUnit,
                        points = { WorkPanel.groupPoints(g.members, turnPoints, ui.exchanges)?.let(PointsCopy::amount) },
                        tokens = { ConversationTokens.turn(WorkPanel.metrics(g.records, runMetrics))?.let(ChatTokensCopy::amount) }),
                    metrics = if (ended) WorkPanel.metrics(g.records, runMetrics) else null,
                    title = ResumeAsks.title(ui.exchanges, g.members.last(), resumePrefix) ?: WorkPanel.headTitle(mode, topicTitles, shownIndex, ui.exchanges[g.root].goal, topicOwners),
                    // 每一组各自记展开收起;换对话、新一轮开始都是新的一份
                    stateKey = "${ui.conversationId}:$shownIndex:${ui.exchanges[g.root].startedAt}",
                    onExpandedChange = { ceilingOpen = it },
                    onStripHeight = { stripHeight = it },
                    onBodyHeight = { ceilingBody = it },
                )
            } ?: LaunchedEffect(Unit) { ceilingOpen = false; stripHeight = 0; ceilingBody = 0 }
        }

        // 回到最新消息:输入栏上方右边;收起的小窗按钮也在右下时摞在它上面
        val pipButton = ui.pip.visible && ui.pip.closed && ui.pip.mode != PipMode.Done
        AnimatedVisibility(
            farFromTail || jumping,
            Modifier.align(Alignment.BottomEnd).padding(
                end = 16.dp,
                bottom = with(density) { composerHeight.toDp() } + 12.dp + (if (pipButton) 52.dp else 0.dp),
            ).offset { androidx.compose.ui.unit.IntOffset(0, -tabLiftNow()) },
            enter = if (reduceMotion) fadeIn(snap()) else fadeIn(tween(180)),
            exit = if (reduceMotion) fadeOut(snap()) else fadeOut(tween(220)),
        ) {
            JumpToLatest { jumpToLatest() }
        }

        Composer(
            Modifier.align(Alignment.BottomCenter)
                .offset { androidx.compose.ui.unit.IntOffset(0, -composerLiftNow()) }
                .behindMenu(menuOpen) { lift.value }.onSizeChanged { composerHeight = it.height }
                .onGloballyPositioned { composerTop = it.positionInRoot().y },
            backdrop = backdrop,
            clearBackground = recommendPage,
            text = input,
            onText = vm::input,
            mode = ui.composer,
            hasHistory = ui.exchanges.isNotEmpty(),
            onSend = { sendInput() },
            onStop = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.ChatStop); vm.cancel() },
            // 应用商店精简包没有附件(不带文件处理环境和照片读取),输入栏不出「+」
            attachPanel = if (ai.xianhuang.agent.BuildConfig.STORE) null else ({
                when {
                    !ui.attachEnabled -> Text("当前设备暂不支持文件处理环境，无法添加附件。", Modifier.padding(24.dp))
                    ui.composer != ComposerMode.Idle -> Text("当前任务进行中，暂时不能添加附件。请待任务结束后添加图片或文件。", Modifier.padding(24.dp))
                    else -> AttachPanelHost(ui.attachments, onPicked = vm::attach, onToggle = vm::toggleAttachment)
                }
            }),
            attachments = ui.attachments,
            importing = ui.importing,
            rejected = ui.rejectedAttachments,
            overLimit = ui.overLimit,
            reduceMotion = reduceMotion,
            onRemove = vm::removeAttachment,
            onDismissRejected = vm::dismissRejected,
            quote = ui.quote,
            onRemoveQuote = vm::clearQuote,
            voice = voice,
            // 松开就发:说的话接在已有的字后面,和点发送键走同一条路(任务在跑时是插话、在问你时是回答);
            // 发不出去(比如还在导入附件、前置条件不满足)就留在这个对话的草稿里,不丢
            onVoiceSend = {
                vm.input(HoldToTalk.join(vm.ui.value.input, it))
                sendInput(voice = true)
            },
            onPickSpeech = openSpeechModel,
            steerTarget = last?.goal?.let(ChatCopy::plainTitle),
            onVoiceHolding = { voiceHolding = it },
            onVoiceListening = { voiceListening = it },
            onPanelOpen = { attachOpen = it },
            editRequest = editRequest,
            queueTray = {
                val active = ui.composer != ComposerMode.Idle
                FollowUpTray(
                    queued, active = active, canStartNow = !active || vm.canStartQueuedNow(),
                    onSteer = { vm.steerQueued(it) },
                    onEdit = { id -> vm.editQueued(id)?.let { editRequest++ } },
                    onCancel = { vm.cancelQueued(it) },
                    onStartNow = { vm.startQueued(it) },
                )
            },
        )

        // 同时比价 / 并行办事:每块屏一个悬浮小窗,和单个小窗同一个组件、同样的交互(三档大小、贴边、颜色辉光、接管),
        // 各自独立、排开不重叠(PipArrangement);这时不出单个小窗
        // 小窗按 Tab 露出的高度让位:只在这一小块里现读,Tab 滑动时不带着整页重组
        ReadNow(tabLiftNow) { tabLift ->
        if (comparisonScreens.size >= 2) ComparisonPips(comparisonScreens, titleHeight.toFloat(), (composerHeight + tabLift).toFloat(),
            reduceMotion = reduceMotion, onControl = vm::screenAction, onTouch = vm::touchScreen, onGrab = vm::grabScreen)
        // 信源卡点开的副屏:同一个小窗,一开就拉满,你在操作;「交回」、隐藏都是收掉副屏,拉到主屏是收掉后在主屏打开
        else if (peek != null && sidePeek != null && !ui.pip.visible) AgentPip(
            pip = peekPip,
            frame = peekFrame,
            webContent = false,
            reduceMotion = reduceMotion,
            topInset = titleHeight.toFloat(),
            bottomInset = (composerHeight + tabLift).toFloat(),
            onExpand = { peekPip = peekPip.copy(expanded = true) },
            onCollapse = { peekPip = peekPip.copy(expanded = false, full = false) },
            onAttention = {},
            onClose = { sidePeek.close() },
            onFull = { on -> peekPip = peekPip.copy(expanded = true, full = on) },
            onGrab = { sidePeek.close { ContentLaunch.openApp(context, peek.pkg) } },
            // 还没出第一帧时不当成「接管中拿不到画面」写提示
            handControl = peekFrame != null,
            control = PipControl(PipControl.Operator.You, PipControl.Action.HandBackFromPip),
            onControl = { sidePeek.close() },
            onTouch = sidePeek::touch,
        )
        else AgentPip(
            pip = ui.pip,
            frame = frame,
            webContent = webContent,
            reduceMotion = reduceMotion,
            topInset = titleHeight.toFloat(),
            bottomInset = (composerHeight + tabLift).toFloat(),
            onExpand = vm::expandPip,
            onCollapse = vm::collapsePip,
            // 关掉小画面:这个任务结束前只剩右下角的小按钮;提示一句还能去哪看
            onClose = {
                vm.closePip()
                Toast.makeText(context, context.getString(R.string.pip_closed_hint), Toast.LENGTH_SHORT).show()
            },
            onReopen = vm::reopenPip,
            onFull = vm::fullPip,
            onGrab = vm::grabPip,
            handControl = handControl,
            secureApp = secureApp,
            noPicture = noPicture,
            onMain = ui.takeoverStage == Takeover.Stage.HandedOver,
            selfOnMain = selfOnMain,
            blockedApp = blockedApp,
            control = vm.pipControl(ui, handControl, recordingSteps),
            onControl = vm::pipAction,
            onTouch = vm::touchPip,
            payPrompt = if (payOnPip) ({ PayOnPipBar(onDone = vm::handBack, onCancel = vm::skip) }) else null,
            // 要你处理时点小窗:收起,滚到要你处理的那张卡片(在最后一问一答里,它后面只可能还有文件卡片和去设置那一行)
            onAttention = {
                vm.attendPip()
                val count = listState.layoutInfo.totalItemsCount
                val after = (if (last?.files?.isNotEmpty() == true) 1 else 0) + (if (phoneSetupNeeded) 1 else 0)
                // 等你的那张卡在它被提出的那一行(不在末尾):按行 key 找;没有单独成行的(暂停)还在这一轮末尾
                val li = ui.exchanges.lastIndex
                val row = last?.let { ChatTimeline.pendingIndex(it) }?.takeIf { it >= 0 }?.let { rowKeys.keys.indexOf("q$li-$it") } ?: -1
                val card = if (row in 0 until count) row else count - 1 - after
                if (card >= 0) scope.launch { if (reduceMotion) listState.scrollToItem(card) else listState.animateScrollToItem(card) }
            },
        )
        }

        tabs?.let { t ->
            // 底 Tab 盖在输入栏下面;「晃儿」就是这一页,点它收回
            ChatTabBarLayer(t, unread, onSelect = { tab ->
                if (tab == ai.xianhuang.agent.ui.biz.BizTab.Huanger) t.hide(scope, reduceMotion, fancy = true) else onTab(tab)
            }, Modifier.align(Alignment.BottomCenter))
            // 收起时光核从底栏线条升进输入框、上滑提示时把手亮起,盖在输入栏上,不拦点击
            ChatTabsOverlay(
                t, composerHeight.toFloat(), bottomInsetPx.toFloat(),
                tabLiftPx = { composerLiftNow().toFloat() }, barHeightPx = { if (t.barHeight > 0f) t.barHeight else t.fallbackHeight },
                modifier = Modifier.align(Alignment.BottomCenter).offset { androidx.compose.ui.unit.IntOffset(0, -composerLiftNow()) },
            )
        }

        // 长按消息的菜单盖在最上面:复制纯文字;引用放到输入框上方;选择文字让那条换回系统的长按选中;
        // 已经答完的一轮还能从这里分支
        menu?.let { m ->
            val actionKey = vm.bodyActionKey(m.key)
            val branchTurn = vm.branchTurn(actionKey)
            val retryTurn = vm.retryTurn(actionKey)
            MessageMenu(
                m, progress = { lift.value },
                onCopy = { closeMenu {
                    ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.CopyMessage)
                    copyMessage(context, m.text)
                } },
                onQuote = { closeMenu { vm.quote(m.from, m.text) } },
                onSelect = {
                    closeMenu {
                        selecting = m.key
                        Toast.makeText(context, context.getString(R.string.chat_select_hint), Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { closeMenu() },
                onBranch = branchTurn?.let { turn -> {
                    closeMenu {
                        scope.launch {
                            val id = vm.branchFrom(turn)
                            val copy = vm.branchCopy.value
                            val message = when {
                                id == null -> R.string.chat_branch_failed
                                copy?.truncated == true -> R.string.chat_branch_attachments_skipped
                                else -> R.string.chat_branch_done
                            }
                            Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
                            vm.clearBranchCopy()
                        }
                    }
                } },
                onBranchRetry = retryTurn?.let { turn -> {
                    closeMenu {
                        scope.launch {
                            val result = vm.branchBefore(turn)
                            val message = when {
                                result == null -> R.string.chat_branch_failed
                                result.needsReattach -> R.string.chat_branch_attachments_readd
                                vm.branchCopy.value?.truncated == true -> R.string.chat_branch_attachments_skipped
                                else -> R.string.chat_branch_done
                            }
                            if (result != null && vm.ui.value.conversationId == result.conversationId) vm.input(result.prefill)
                            Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
                            vm.clearBranchCopy()
                        }
                    }
                } },
                onDelete = m.key.takeIf { it.startsWith("body-") }?.removePrefix("body-")?.let { id ->
                    ({ closeMenu { vm.hideBody(id) } })
                },
                // 晃儿的回答可以一键朗读;正在念这一条时这一项是「停止朗读」(参考上游 Mika e5dfe650d)
                onReadAloud = if (m.from == QuoteMessage.From.Huanger) ({
                    closeMenu {
                        if (readingKey == "msg:${m.key}") readAloud.stop()
                        else if (!readAloud.read("msg:${m.key}", m.text)) Toast.makeText(context, context.getString(R.string.chat_read_aloud_empty), Toast.LENGTH_SHORT).show()
                    }
                }) else null,
                reading = readingKey == "msg:${m.key}",
                // 过程不在正文里了:长按哪一轮的回答,就能进那一轮的运行过程
                onProcess = processRunOf(ui.exchanges, actionKey, topicStarts, topicOwners)?.let { id -> ({ closeMenu { openRun(id) } }) },
            )
        }
    }

    pendingExample?.let { ex ->
        ReplaceDraftDialog(
            onConfirm = {
                vm.input(ex.text)
                pickedStarter = ex.id.takeIf { it.isNotEmpty() } to ex.text
                pendingExample = null
            },
            onDismiss = { pendingExample = null },
        )
    }
    // 换了对话(或那句已经不在了)就不再问
    LaunchedEffect(ui.conversationId) { pendingExample = null }
}

/** 点推荐任务时输入框里已经有字:替换前确认一次。 */
@Composable
private fun ReplaceDraftDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ai.xianhuang.agent.ui.components.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_example_replace_title)) },
        text = { Text(stringResource(R.string.chat_example_replace_body)) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onConfirm, Modifier.testTag("confirm-replace-draft")) {
                Text(stringResource(R.string.chat_example_replace_action))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss, Modifier.testTag("cancel-replace-draft")) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** 「回到最新消息」:半透明圆底 + 轻阴影的向下箭头,点击区 44dp。 */
@Composable
private fun JumpToLatest(onClick: () -> Unit) {
    val c = HuangerTheme.colors
    val label = stringResource(R.string.chat_jump_latest)
    // 点按区 44,波纹只画在看得见的 40 圆里
    val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        Modifier.size(44.dp).testTag("chat-jump-latest")
            .pressTarget(press, role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            // 半透明,但浅色、深色背景上都要一眼看得见:底用文字色的反色压 80%,箭头用正文色
            Modifier.size(40.dp).floatShadow(c, CircleShape).background(c.surface.copy(alpha = 0.82f), CircleShape)
                .border(0.8.dp, c.edge, CircleShape).pressRipple(press, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(HuangerIcons.Chevron, label, Modifier.size(20.dp).graphicsLayer { rotationZ = 90f }, tint = c.ink)
        }
    }
}

/**
 * 底 Tab 的输入框区域手势:按下点在 [zoneTop](输入栏组件顶,即输入框顶上方 10dp;首页推荐态为 0,即整页)以下、到屏幕底(含输入框、露出的 Tab),
 * 且不在 [excluded] 里(推荐态的卡片列表,由列表自己的嵌套滚动处理),
 * 竖向拖过触摸阈值才接手,上滑跟手拉出、下滑收回([ChatTabs.zoneDragBy])。走 Initial 阶段先看:
 * 没过阈值前不消费,点一下打字、点加号、点发送、点 Tab 照旧;按着不动满了按住说话的时长就不再接(留给按住说话,之后的上滑取消也不算);
 * 接手后才消费,下面的输入框、按住说话因为手指移过阈值自己放弃。横向先动的不接。
 *
 * [zoneTop]/[excluded]/[enabled] 每次重组都换新的(里面捕获的推荐态、菜单、键盘是普通值),手势协程只按 tabs/reduceMotion 重启,
 * 所以经 rememberUpdatedState 读最新的那份;直接用参数会一直停在第一次的值(首页推荐态 zoneTop=0 带进对话页,整个对话流上滑都拉出 Tab)。
 */
@Composable
private fun Modifier.tabZone(
    tabs: ChatTabs?,
    scope: CoroutineScope,
    reduceMotion: Boolean,
    zoneTop: () -> Float,
    excluded: (Offset) -> Boolean = { false },
    enabled: () -> Boolean,
): Modifier {
    val currentZoneTop by rememberUpdatedState(zoneTop)
    val currentExcluded by rememberUpdatedState(excluded)
    val currentEnabled by rememberUpdatedState(enabled)
    return if (tabs == null) this else pointerInput(tabs, reduceMotion) {
        tabZoneGestures(tabs, scope, reduceMotion, { currentZoneTop() }, { currentExcluded(it) }, { currentEnabled() })
    }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.tabZoneGestures(
    tabs: ChatTabs,
    scope: CoroutineScope,
    reduceMotion: Boolean,
    zoneTop: () -> Float,
    excluded: (Offset) -> Boolean,
    enabled: () -> Boolean,
) {
    val slop = viewConfiguration.touchSlop
    val flingPx = TabZoneFling.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.y < zoneTop() || excluded(down.position) || !enabled() || tabs.collapsing) return@awaitEachGesture
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        var startY = 0f
        var claimed = false
        var ended = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size > 1 && !claimed) return@awaitEachGesture
                val ch = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                // 连同这一帧里合并掉的历史点一起记,快甩时点数少也算得准速度
                tracker.addPointerInputChange(ch)
                if (!claimed) {
                    if (!ch.pressed) return@awaitEachGesture
                    val d = ch.position - down.position
                    if (abs(d.y) > slop && abs(d.y) > abs(d.x)) {
                        // 按满了按住说话的时长还没动:那是按住说话,不接
                        if (ch.uptimeMillis - down.uptimeMillis >= TAB_ZONE_HOLD_MS || !enabled() || !tabs.zoneDragStart()) return@awaitEachGesture
                        claimed = true
                        startY = ch.position.y
                    } else if (abs(d.x) > slop || ch.uptimeMillis - down.uptimeMillis >= TAB_ZONE_HOLD_MS) return@awaitEachGesture
                    else continue
                }
                event.changes.forEach { it.consume() }
                if (!ch.pressed) {
                    ended = true
                    tabs.zoneDragEnd(scope, tracker.calculateVelocity().y, flingPx, reduceMotion)
                    return@awaitEachGesture
                }
                tabs.zoneDragBy(ch.position.y - startY)
            }
        } finally {
            if (claimed && !ended) tabs.zoneDragEnd(scope, 0f, flingPx, reduceMotion)
        }
    }
}

/** 甩得够快就按方向直接出来/收回,见 [ChatTabs.ZONE_FLING_DP_PER_S]。 */
private val TabZoneFling = ChatTabs.ZONE_FLING_DP_PER_S.dp
/** 和按住说话起听的时长一致(`VoiceHold.kt` 里的 300 毫秒):按着不动到这时就是按住说话。 */
private const val TAB_ZONE_HOLD_MS = 300L

/**
 * 选字状态下([selecting] 里是点了「选择文字」的那条消息)在页面里点一下就退出选字,判定见 [SelectingTapTracker]。
 * 和 [dismissTabsOnPress] 一样挂在页面根上、走 Final 阶段只看不消费:点到的东西照常响应,选区自己的「点一下取消」也先处理完。
 * 不在选字状态时不挂。
 */
private fun Modifier.exitSelectingOnTap(selecting: MutableState<String?>): Modifier =
    if (selecting.value == null) this else pointerInput(selecting) {
        val tracker = SelectingTapTracker(viewConfiguration.touchSlop, viewConfiguration.longPressTimeoutMillis)
        val downAt = HashMap<Long, Offset>()
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                var tapped = false
                event.changes.forEach { ch ->
                    val id = ch.id.value
                    when {
                        ch.changedToDownIgnoreConsumed() -> { downAt[id] = ch.position; tracker.down(id, ch.uptimeMillis) }
                        // 抬起或手势被取消(取消时 Compose 也会补一帧全部抬起)
                        !ch.pressed -> if (downAt.remove(id) != null && tracker.up(id, ch.uptimeMillis)) tapped = true
                        else -> downAt[id]?.let { tracker.move(id, (ch.position - it).getDistance()) }
                    }
                }
                if (tapped) selecting.value = null
            }
        }
    }

/**
 * 0.6.14.1 底 Tab「拉起之后下一个操作不是点底栏就收回」:页面上的每根手指都看一眼,判定见 [TabsDismissTracker]——
 * 上下滑看消息、横滑开左右侧栏、点卡片/按钮/链接、点输入框和发送、长按消息都算;按在底栏上、拉起 Tab 的那一下不算。
 * 走 Final 阶段只看不消费:下面的点击、滚动、长按、输入框区域的跟手拖都先处理完。
 */
private fun Modifier.dismissTabsOnPress(tabs: ChatTabs?, scope: CoroutineScope, reduceMotion: Boolean): Modifier =
    if (tabs == null) this else pointerInput(tabs, reduceMotion) {
        val slop = viewConfiguration.touchSlop
        val tracker = TabsDismissTracker()
        val downAt = HashMap<Long, Offset>()
        awaitPointerEventScope {
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val h = size.height.toFloat()
                    var dismiss = false
                    event.changes.forEach { ch ->
                        val id = ch.id.value
                        when {
                            ch.changedToDownIgnoreConsumed() -> { downAt[id] = ch.position; tracker.down(tabs, id, ch.position.y, h); tabs.fingerDown(id) }
                            // 抬起或手势被取消(取消时 Compose 也会补一帧全部抬起)
                            !ch.pressed -> if (downAt.remove(id) != null) {
                                if (tracker.up(tabs, id)) dismiss = true
                                tabs.fingerUp(id, scope, reduceMotion)
                            }
                            else -> downAt[id]?.let { if (tracker.move(tabs, id, (ch.position - it).getDistance(), slop)) dismiss = true }
                        }
                    }
                    if (dismiss) tabs.dismiss(scope, reduceMotion)
                }
            } finally {
                // 监听被摘掉(页面离开、键变了):按着的手指再也报不上来,当作都抬起
                tabs.fingersGone(scope, reduceMotion)
            }
        }
    }

// ---------- 空对话 ----------

/** 问候、一句「想让 Huanger 做什么？」和一列示例;点示例把它填进输入框,改好了再发。 */
@Composable
private fun EmptyState(conversation: String?, onPick: (ChatCopy.Example) -> Unit) {
    val c = HuangerTheme.colors
    val hour = remember(conversation) { LocalTime.now().hour }
    val context = LocalContext.current
    val store = remember { ai.xianhuang.agent.account.StarterStore.get(context) }
    val config by store.config.collectAsState()
    val examples = remember(config) { ChatCopy.examplesFrom(config.starters) }
    LaunchedEffect(examples) { store.shown(examples.map { it.id }.filter { it.isNotEmpty() }); store.flush() }
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 52.dp)) {
            Text(ChatCopy.greeting(hour), style = HuangerType.LargeTitle, color = c.ink)
            Text(config.greeting.takeUnless { ai.xianhuang.agent.BuildConfig.STORE } ?: ChatCopy.EMPTY_PROMPT, Modifier.padding(top = 6.dp), style = EmptyLead, color = c.ink2)
        }
        HuangerCard(Modifier.padding(top = 28.dp)) {
            examples.forEachIndexed { i, ex ->
                ExampleRow(exampleIcon(ex.kind), ex.title, ex.text, first = i == 0) {
                    if (ex.id.isNotEmpty()) store.picked(ex.id)
                    onPick(ex)
                }
            }
        }
    }
}

private fun exampleIcon(kind: ChatCopy.ExampleKind): ImageVector = when (kind) {
    ChatCopy.ExampleKind.App -> HuangerIcons.Apps
    ChatCopy.ExampleKind.Web -> HuangerIcons.Globe
    ChatCopy.ExampleKind.File -> HuangerIcons.Doc
    ChatCopy.ExampleKind.Schedule -> HuangerIcons.Clock
    ChatCopy.ExampleKind.Device -> HuangerIcons.Alarm
}

@Composable
private fun ExampleRow(icon: ImageVector, title: String?, text: String, first: Boolean, onClick: () -> Unit) {
    val c = HuangerTheme.colors
    Row(
        Modifier.fillMaxWidth()
            .then(if (first) Modifier else Modifier.drawBehind {
                val y = 0.25.dp.toPx()
                drawLine(c.hair, Offset(52.dp.toPx(), y), Offset(size.width, y), strokeWidth = 0.5.dp.toPx())
            })
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, Modifier.size(HuangerSize.Icon), tint = c.ink2)
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = HuangerType.Body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = c.ink)
            Text(text, style = if (title != null) HuangerType.Caption else ExampleText, color = if (title != null) c.ink2 else c.ink, maxLines = if (title != null) 2 else Int.MAX_VALUE,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

// ---------- 一问一答 ----------

private fun LazyListScope.exchange(
    index: Int, ex: Exchange, conversationId: String?, stage: Takeover.Stage, vm: ChatViewModel,
    loadSource: suspend (String) -> EvidenceSource?, openSource: (String?, String?) -> Unit,
    kept: KeptPage? = null,
    /** 决策卡上写了「其他」时按底部输入框的回答发出去要用的前提检查。 */
    check: Prerequisites.Check? = null,
    /** 上一轮最后显示过的时刻(微信式时间用);没有为 0。 */
    previousAt: Long = 0L,
    /** 没做完的一轮下面两个新运行入口:true 从断点继续,false 按原要求重新开始;为空不显示。 */
    recover: ((Boolean) -> Unit)? = null,
    routeShare: LushuShareHost? = null,
    /** 这一轮的任务名(话题名,没有时取用户原话开头),决策卡标题写成「决策 · 任务名」;取不到为空。 */
    taskName: String? = null,
    /** 这一轮还在跑、后面还没有晃儿的话可放的业务卡片:画在正在写的回答里(还没开始写时自己成一个气泡);没有为 null。 */
    draftCards: BubbleCards? = null,
    /** 这一轮正在写的实时文字(见 [liveDraft]);已经由同文的正文接替时为 null。 */
    draft: String? = ex.draft,
    /** 这个对话记下的暂停卡(见 CardLedger)。 */
    pausedRecords: List<CardRecord>? = null,
    /** 这一轮此刻是你在操作(见 [TakeoverPause.live]):画开着的「你在操作，晃儿已暂停」卡。 */
    takeoverLive: Boolean = false,
    /** 此刻的「你在操作」是你自己抢的屏(见 [TakeoverPause.selfGrab]):不画开着的暂停卡,只留来回里那行灰字。 */
    takeoverSelf: Boolean = false,
    /** 这一轮出过业务卡片:不再出兜底的信源卡。 */
    bizCards: Boolean = false,
    /** 信源卡点开:在副屏打开那个 App(见 SidePeek);为 null 时在主屏打开。 */
    openSide: ((String) -> Unit)? = null,
): Long {
    var shownAt = previousAt
    // 微信式时间:和上一条隔了 5 分钟以上时,在这条上方居中写一个灰色时间
    fun stamp(key: String, at: Long) {
        if (ChatTime.needsLabel(shownAt, at)) item("t$index-$key") { TimeLabel(at) }
        if (at > 0) shownAt = at
    }
    val active = ex.status.isActive()
    // 提问/接管卡不在这里画:它们按提出的时刻在正文里单独成行(见 bodyRows)
    // 这一轮里过去了的暂停卡(点过继续 / 取消,或任务已不停在这里):同一张卡、按钮都不能按,留在这一轮里不消失;
    // 「你在操作」那种交回之后只留一行「你已交回，晃儿继续」,开着时「继续」= 交回、「取消任务」随时能点(见 TakeoverPause)。
    // 和决策卡并存时各画各的:决策卡在它被提出的那一行,这张在这一轮末尾
    val userOnPageWhy = ai.xianhuang.agent.task.TaskGate.USER_ON_PAGE
    val takeoverCard = takeoverLive && ex.status.isActive()
    pausedCardItems(index, ex.runId, pausedRecords, takeoverCard, userOnPageWhy, onResume = vm::resume, onCancel = vm::cancel, selfGrab = takeoverSelf)
    // 安全时刻:付款页停下、不可逆操作先停时留的一行轻提示(每个任务最多两条);「等你同意」那几行在卡答过、任务结束后收掉
    safetyMomentRows(index, ex)
    val draft = draft?.takeIf(String::isNotBlank)
    // 键不随有没有回答变:占位气泡、卡片先出、回答后长出来时还是同一个气泡,不跳(0.6.18 占位见 draftRow)
    when (draftRow(ex, draft, draftCards != null)) {
        DraftRow.Draft -> item("d$index") { DraftText(draft.orEmpty(), ex.waitingForModel, draftCards) }
        DraftRow.Thinking -> item("d$index") { ThinkingBubble() }
        DraftRow.None -> Unit
    }
    // 终态正文已经由执行层发布到独立账本；这里仅保留仍需操作的卡片。
    // 提问、花钱确认、接管卡已经画在它被提出的那一行(见 bodyRows);这里只画没有单独成行的(暂停、排队、等解锁),
    // 和来回记录还没跟上时的兜底
    if (active && !StatusCardPlace.inRow(ex) && !(takeoverCard && ex.status is ExchangeStatus.Paused && ex.status.why == userOnPageWhy))
        item("r$index") { JumpRow("r$index") { StatusCard(ex.status, stage, vm, ex.recordedRun, loadSource, openSource, "r$index", recover, check, taskName) } }
    else if (!active) item("r$index") { JumpRow("r$index") {
        Column {
            val done = ex.status as? ExchangeStatus.Done
            done?.unverifiedLine?.let { Text(Pii.maskPhones(it), style = HuangerType.Caption, color = HuangerTheme.colors.ink2) }
            if (done != null) SourceChip(done.evidence, ex.recordedRun, loadSource, openSource)
            if ((ex.status as? ExchangeStatus.Cancelled)?.summarizing == true)
                Text(StatusCopy.STOP_SUMMARIZING, style = HuangerType.Caption, color = HuangerTheme.colors.ink3)
            // 如实停下的(受阻、用户说算了,P1)不弹恢复卡
            if ((ex.status is ExchangeStatus.Failed && !ex.status.honestStop) || ex.status is ExchangeStatus.Cancelled) RecoveryActions(ex.recordedRun, recover, taskName, conversationId,
                paused = PausedCheckpoint.of(ex)) { text -> if (check != null) vm.send(text, check) }
        }
    } }
    // 找内容的题(搜帖子、视频、书……)做完:回答点名的内容各一张卡,点开把来源 App 拉到主屏、尽量直达那条;
    // 没有合适的卡片(没有内容卡、也没有业务卡片)时兜底出信源卡:信息来自哪个 App,点开在副屏打开、小窗拉满
    contentCardsRow(index, ex, bizCards, openSide)
    // 这一轮结束后留在后台运行的那一页:还开着是绿色一行(能关),关了是一句原因
    keptPageRow(index, ex, kept, vm::closeKeptPage)
    if (ex.files.isNotEmpty()) item("f$index") { FileCards(ex.files) }
    // 办成且记下了路线:结果下面问一句要不要分享成路书
    routeShareRow(index, ex, conversationId, routeShare)
    // 安全小结:这一轮真的拦下过什么才出现
    safetySummaryRow(index, ex)
    learningNotes(index, ex, vm)
    return shownAt
}

/** 一句插话:它之前已说完的回复、被它打断的那段(淡色),然后是用户的原话和去向。 */
private fun LazyListScope.steerItems(index: Int, n: SteerNote, conversationId: String?, stamp: (String, Long) -> Unit) {
    n.finished?.takeIf(String::isNotBlank)?.let { done -> item("a$index-${n.id}") { FinishedReply(done, "a$index-${n.id}") } }
    n.interrupted?.takeIf(String::isNotBlank)?.let { cut -> item("i$index-${n.id}") { InterruptedReply(cut) } }
    stamp("m${n.id}", n.at)
    item("m$index-${n.id}") { UserBubble(n.text, conversationId, steerLabel(n.state), "m$index-${n.id}") }
}

/** 微信式的时间:居中的灰色小字。 */
@Composable
internal fun TimeLabel(at: Long) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(ChatTime.label(at), style = ChatText.Time, color = ChatPalette.current.ink)
    }
}

/**
 * 插话分成两段:第一句还没交给模型的([SteerState.unconsumed])之前的,和它连同之后的。
 * 正在长出来的回答排在两段中间。
 */
internal fun steersAroundDraft(steers: List<SteerNote>): Pair<List<SteerNote>, List<SteerNote>> {
    val first = steers.indexOfFirst { it.state.unconsumed }.let { if (it < 0) steers.size else it }
    return steers.take(first) to steers.drop(first)
}

/**
 * 一轮里的暂停卡:记下的、已经过去的([records] 里这一轮的,按 [TakeoverPause.shape] 画成一行或只读卡),
 * 和此刻你在操作时开着的那张([takeoverLive])。对话页和 Compose 测试共用。
 */
internal fun LazyListScope.pausedCardItems(
    index: Int, runId: String?, records: List<CardRecord>?, takeoverLive: Boolean, userOnPageWhy: String,
    onResume: () -> Unit, onCancel: () -> Unit,
    /** 你自己抢的屏(见 [TakeoverPause.selfGrab]):开着的那张不画,过去的照旧。 */
    selfGrab: Boolean = false,
) {
    // 记下了时刻的(交回那一行、点过的暂停卡)已经按时刻排进对话流(见 bodyRows 的 marks、[pausedMarkItem]);
    // 这里只画没记时刻的旧记录(0.6.18 之前留下的),照旧在这一轮末尾
    TakeoverPause.past(runId, records, takeoverLive, userOnPageWhy).filter { TakeoverPause.placeAt(it, userOnPageWhy) == null }.forEach { r ->
        pausedMarkItem(r, userOnPageWhy)
    }
    if (TakeoverPause.showCard(takeoverLive, selfGrab)) item("paused-live-$index") { TakeoverPausedCard(onResume = onResume, onCancel = onCancel) }
}

/** 一张过去了的暂停卡([TakeoverPause.shape]):收成一行「你已交回，晃儿继续」,或只读的旧暂停卡。key 是记录 id,在哪一行画都不变。 */
internal fun LazyListScope.pausedMarkItem(r: CardRecord, userOnPageWhy: String) {
    when (TakeoverPause.shape(r, userOnPageWhy)) {
        TakeoverPause.Shape.Line -> item(r.id) { HandedBackLine() }
        TakeoverPause.Shape.ReadOnlyCard -> item(r.id) {
            PausedCard(DecisionCardCopy.kind(stringResource(R.string.takeover_kind), stringResource(if (r.detail != null) R.string.chat_paused else R.string.chat_waiting_for_you)), Pii.maskPhones(r.question),
                r.detail?.let { d -> PausedCardModel.Primary.entries.firstOrNull { it.name == d } }, onResume = {}, onCancel = {}, enabled = false)
        }
        TakeoverPause.Shape.None -> Unit
    }
}

internal fun ExchangeStatus.isActive() =
    this !is ExchangeStatus.Done && this !is ExchangeStatus.Failed && this !is ExchangeStatus.Cancelled && this !is ExchangeStatus.Elsewhere

/**
 * 用户的话:蓝色气泡,圆角 20、右下尾角 6,最宽见 [QueryBubble.maxWidth](和晃儿的回答一样)。[note] 是插话的去向。
 * 带着用户此刻的屏幕时上面是截图缩略图和「你此刻的屏幕 · App · 时刻」,附言在下面的气泡里(见 [UserMessage])。
 * 带着附件时上面是照片格子和文件卡片(见 [SentAttachments]),点开在 App 里的查看页看;写的话在下面另起一个气泡,路径那几行不显示。
 * 引用了前面的消息时最上面是引的那条(见 [SentQuote])。长按气泡弹出复制 / 引用 / 选择文字([key] 认是哪一条,见 [MessageArea])。
 * 在浏览器页上对着一页问的,最上面是「网页 · 网站」和选中的字(见 [SentPage]),页面说明那几行不显示。
 */
@Composable
internal fun UserBubble(text: String, conversationId: String?, note: String? = null, key: String = "", handled: Boolean = false, summary: Pair<String, String>? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val paged = remember(text) { AttachedPage.parse(text) }
    val quoted = remember(text) { QuoteMessage.parse(paged.words) }
    val attached = remember(text) { AttachmentMessage.parse(quoted.words) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = BubbleGap), contentAlignment = Alignment.CenterEnd) {
        // 气泡和上面的网页、引用、附件卡片同一个最宽(见 [QueryBubble.maxWidth])
        val max = QueryBubble.maxWidth(maxWidth)
        Column(Modifier.jumpBubble(), horizontalAlignment = Alignment.End) {
            paged.page?.let { SentPage(it, max) }
            quoted.quote?.let { SentQuote(it, max) }
            if (attached.hasAttachments) {
                SentAttachments(attached, conversationId, max) { item ->
                    val id = conversationId ?: return@SentAttachments
                    scope.launch { if (!AttachFiles.openSent(context, id, item.path)) Toast.makeText(context, AttachCopy.GONE, Toast.LENGTH_SHORT).show() }
                }
            }
            if (attached.hasAttachments && attached.words.isNotEmpty()) Spacer(Modifier.size(6.dp))
            if ((!attached.hasAttachments || attached.words.isNotEmpty()) && (paged.page == null || quoted.words.isNotEmpty())) UserMessage(conversationId, attached.words.takeIf { attached.hasAttachments } ?: quoted.words, ChatThumbWidth) { words ->
                // 选择文字时蓝底上选中的底色用白色半透明,把手照旧是蓝色(画在气泡外面)
                val colors = HuangerTheme.colors
                val p = ChatPalette.current
                CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(colors.accent, colors.accent.copy(alpha = 0.3f))) {
                    // 晃儿点的表情(0.7.2.12):叠在气泡左下角外沿,挑出来之前不画
                    val reaction = LocalReactions.current[ai.xianhuang.agent.chat.ReactionBook.key(attached.words)]
                    Box(if (reaction != null) Modifier.padding(bottom = ReactionBadge.Overhang) else Modifier) {
                        MessageArea(
                            key, QuoteMessage.From.You, words, "selectable-user",
                            // QueryBubble「用户·已完成」:整块气泡(底、描边、字)不透明度 0.48;长按抬起的那张照常不透明
                            Modifier.widthIn(max = max)
                                .then(if (handled) Modifier.alpha(QueryBubble.HandledAlpha) else Modifier)
                                .testTag(if (handled) "user-bubble-handled" else "user-bubble").userBubbleSurface(),
                            lifted = { LiftedMessage(ChatShapes.User, p.userBubble) { UserBubbleText(words, summary) } },
                        ) { UserBubbleText(words, summary) }
                        reaction?.let { ReactionBadge(it, Modifier.align(Alignment.BottomStart)) }
                    }
                }
            }
            note?.let { Text(it, Modifier.padding(top = 3.dp, end = 4.dp), style = HuangerType.Hint, color = HuangerTheme.colors.ink3) }
        }
    }
}

/**
 * 屏上这个对话里晃儿给用户每句话点的表情:原文(见 [ai.xianhuang.agent.chat.ReactionBook.key])→ 表情。
 * 由 [ChatScreen] 从 [ChatViewModel.reactions] 取来提供;开关关着时为空。
 */
internal val LocalReactions = androidx.compose.runtime.compositionLocalOf<Map<String, String>> { emptyMap() }

/** 用户气泡左下角的表情角标(参考微信):白底、细边的小圆,压在气泡左下角外沿,不盖住字。 */
internal object ReactionBadge {
    val Size = 24.dp
    /** 角标往气泡外伸出的距离(左、下各这么多);气泡下面为它多留这么多空。 */
    val Overhang = 10.dp
}

@Composable
internal fun ReactionBadge(emoji: String, modifier: Modifier = Modifier) {
    Box(
        modifier.offset(x = -ReactionBadge.Overhang, y = ReactionBadge.Overhang)
            .size(ReactionBadge.Size)
            .shadow(2.dp, CircleShape, clip = false)
            .background(Color.White, CircleShape)
            .border(0.5.dp, Color(0x1F000000), CircleShape)
            .testTag("user-bubble-reaction"),
        contentAlignment = Alignment.Center,
    ) {
        Text(emoji, fontSize = 13.sp, lineHeight = 14.sp, color = Color.Black)
    }
}

@Composable
private fun UserBubbleText(words: String, summary: Pair<String, String>? = null) {
    if (summary != null) return Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(Pii.maskPhones(summary.first), style = ChatText.Feed, color = ChatPalette.current.ink)
        Text(summary.second, Modifier.padding(top = 6.dp).testTag("resume-summary"), style = HuangerType.Caption, color = HuangerTheme.colors.ink2)
    }
    // QueryBubble「用户」:左右 12、上下 8,信息流正文 [ChatText.Feed];字不另限宽,撑到气泡最宽([QueryBubble.maxWidth])再折行
    Text(words, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        style = ChatText.Feed, color = ChatPalette.current.ink)
}

/** QueryBubble「用户」的底(母版 4446:33409 / 4545:10369):浅 #FFE8DA + 1 白描边 + #C2A88C 淡投影,深 #4B3329 + #795B49 描边、无投影;圆角 12、右下 4。 */
@Composable
private fun Modifier.userBubbleSurface(): Modifier {
    val p = ChatPalette.current
    val dark = HuangerTheme.colors.isDark
    return (if (dark) this else this.shadow(12.dp, ChatShapes.User, clip = false, ambientColor = p.glassShadow.copy(alpha = 0.10f), spotColor = p.glassShadow.copy(alpha = 0.10f)))
        .background(p.userBubble, ChatShapes.User)
        // 组件库 11-17 QueryBubble「用户·浅色」(4464:3385):#FFDDC8 底 + 1 白边 + INNER 白 90% y1 r6;深色稿内阴影 0%,不画
        .then(if (dark) Modifier else Modifier.innerShadow(Color.White.copy(alpha = 0.90f), 1.dp, 6.dp, ChatShapes.User))
        .border(1.dp, p.userBubbleEdge, ChatShapes.User)
}

/** 长按抬起的那条消息:[color] 底、带阴影;太长时(最高半屏)只露开头,下面裁掉。 */
@Composable
private fun LiftedMessage(shape: Shape, color: Color, content: @Composable () -> Unit) {
    Box(
        Modifier.floatShadow(HuangerTheme.colors, shape).background(color, shape).clip(shape)
            .wrapContentHeight(Alignment.Top, unbounded = true),
    ) { content() }
}

/**
 * 一条消息气泡上下各留的空:用户气泡和晃儿的话都用它,两条消息之间都是 12。
 * 0726 前晃儿的话只有下面 4,连着两条只隔 4,比用户两条之间的 12 挤。
 */
internal val BubbleGap = 6.dp

/** 对话页里截图缩略图的宽。 */
private val ChatThumbWidth = 110.dp

/**
 * 正在生成的回答:和完成后的回答一样放在淡灰底上。[cards] 是这一轮已出、还没有哪段话写了占位的业务卡片:
 * 回答写到占位就插在那里(见 [answerPieces]);没写占位的这一轮结束后跟着最终回答接在最后。
 */
@Composable
private fun DraftText(text: String, generating: Boolean, cards: BubbleCards? = null) {
    val masked = Pii.maskPhones(text)
    if (cards == null) {
        MarkdownText(
            BizCardMarkers.strip(if (generating) BizCardMarkers.trimPartial(masked) else masked), AnswerText.copy(color = ChatPalette.current.replyInk),
            Modifier.padding(bottom = 12.dp).answerSurface(), streaming = generating,
        )
        return
    }
    // 这一轮还没结束:没写占位的卡片先不画,结束后跟着最终回答接在最后(见 bodyRows),免得先出现再被挤走
    val pieces = answerPieces(masked, cards.batches, finished = false)
    if (pieces.isEmpty()) return
    Column(Modifier.padding(bottom = 12.dp).answerSurface(cards = pieces.any { it is AnswerPiece.Cards })) {
        AnswerPieces(pieces, cards, generating)
    }
}

/**
 * 等模型回答时的占位气泡(0.6.18):和正在写的回答同一个底、同样的外边距,里面三个点轮流起伏。
 * 内容区固定一行回答字的高(23,同 [AnswerText] 行高)、固定宽,点只在里面做透明度 / 位移动画,气泡尺寸不随动效变;
 * 开始出字后同一行(同一个 key)换成 [DraftText],一行字时高度一样,不跳。减少动效时点不动。
 */
@Composable
internal fun ThinkingBubble() {
    val reduce = HuangerTheme.reduceMotion
    val ink = ChatPalette.current.replyInk
    val phase = if (reduce) 0f else rememberInfiniteTransition(label = "thinking").animateFloat(
        0f, 1f, infiniteRepeatable(tween(ThinkingDots.PERIOD_MS, easing = LinearEasing)), label = "thinking-phase",
    ).value
    val label = stringResource(R.string.chat_working)
    Box(
        Modifier.padding(bottom = 12.dp).then(with(ChatBubbles) { Modifier.replyBubble() })
            .semantics { contentDescription = label }.testTag(THINKING_BUBBLE),
    ) {
        Box(Modifier.size(ThinkingDots.Width, ThinkingDots.Height), contentAlignment = Alignment.CenterStart) {
            Row(horizontalArrangement = Arrangement.spacedBy(ThinkingDots.Gap), verticalAlignment = Alignment.CenterVertically) {
                repeat(ThinkingDots.COUNT) { i ->
                    val a = if (reduce) 0.6f else ThinkingDots.alpha(phase, i)
                    Box(
                        Modifier.size(ThinkingDots.Dot)
                            .graphicsLayer { alpha = a; translationY = -ThinkingDots.LIFT_DP * density * ThinkingDots.lift(if (reduce) 0f else phase, i) }
                            .background(ink, CircleShape),
                    )
                }
            }
        }
    }
}

internal const val THINKING_BUBBLE = "thinking-bubble"

/** 占位气泡里三个点的取值与动画曲线;纯函数,单测见 ThinkingRowTest。 */
internal object ThinkingDots {
    const val COUNT = 3
    const val PERIOD_MS = 1200
    const val LIFT_DP = 3f
    val Dot = 6.dp
    val Gap = 5.dp
    /** 内容区固定宽高:三个点加间距,高同一行回答字([ChatText.Feed] 行高 23),开始出字时气泡不跳。 */
    val Width = 28.dp
    val Height = 23.dp

    /** 第 [i] 个点在 [phase](0..1)时的起伏(0..1),点与点错开 1/6 周期。 */
    fun lift(phase: Float, i: Int): Float {
        val t = ((phase - i / 6f) % 1f + 1f) % 1f
        return if (t < 0.5f) kotlin.math.sin(t * 2f * Math.PI.toFloat()).coerceAtLeast(0f) else 0f
    }

    /** 透明度在 0.35..1 之间,跟着起伏。 */
    fun alpha(phase: Float, i: Int): Float = 0.35f + 0.65f * lift(phase, i)
}

/** 后面没有晃儿的话可放的业务卡片:自己成一个晃儿气泡(同样的底)。 */
@Composable
private fun CardsBubble(cards: BubbleCards) {
    Column(Modifier.padding(vertical = BubbleGap).answerSurface(cards = true), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cards.batches.forEach { key(it.index) { cards.render(it) } }
    }
}

/** 放进一个晃儿气泡的几批业务卡片;[render] 画其中一排(一排横向滑动)。 */
internal class BubbleCards(val batches: List<ai.xianhuang.agent.ui.biz.CardBatchItem>, val render: @Composable (ai.xianhuang.agent.ui.biz.CardBatchItem) -> Unit)

/** 气泡里的文字和插在中间的几排卡片,上下隔 10。 */
@Composable
private fun AnswerPieces(pieces: List<AnswerPiece>, cards: BubbleCards, streaming: Boolean, text: @Composable (String) -> Unit = { MarkdownText(it, AnswerText.copy(color = ChatPalette.current.replyInk), streaming = streaming) }) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        pieces.forEachIndexed { i, p ->
            when (p) {
                is AnswerPiece.Text -> key("t$i") { text(p.text) }
                // 键按这排第一张卡:回答长出来时同一排卡片还是同一个,横滑位置不丢
                is AnswerPiece.Cards -> key("c" + p.batch.cards.first().let { it.entityType + ":" + it.entityId }) { cards.render(p.batch) }
            }
        }
    }
}

/**
 * 「从断点继续：原话」那条消息下面给用户看的简单摘要(0.7.3.21,用户 12-28):上次做过什么、断在哪儿、为什么。
 * 只在画气泡时从前面几轮的步骤现算([ResumeDigest]),不写进消息、不发给模型:给模型的上次进展由 core ResumeCarry 分来源带上,
 * 拼进这句话会被当成用户的要求(见 [ResumeRequest])。不是续跑、前面找不到同一件事为 null。
 */
@Composable
private fun resumeSummary(message: ai.xianhuang.agent.chat.BodyMessage, exchanges: List<Exchange>): Pair<String, String>? {
    if (message.author != "user") return null
    val prefix = stringResource(R.string.chat_resume_request, "\u0000").substringBefore("\u0000")
    val chain = remember(message, exchanges, prefix) { ResumeDigest.chain(message.text, message.atMs, message.runId, exchanges, prefix) }
    if (chain.isEmpty()) return null
    val shown = chain.map { ex -> key(ex.runId ?: ex.startedAt) { rememberDigestSteps(ex) } }
    val asks = remember(chain, prefix) { ResumeAsks.of(chain, prefix) }
    return (prefix + asks.current) to digestText(remember(shown) { ResumeDigest.of(shown) }, asks)
}

/**
 * 摘要用的那一轮:步骤一律从运行记录读([ChatViewModel.digestRows]),当场和重新打开对话后写的一样;
 * 读到之前、读不到(记录已清掉)时用界面跟到的。读过的留一份,上下滑动时不再读盘、气泡高度不跳。
 */
@Composable
private fun rememberDigestSteps(ex: Exchange): Exchange {
    val run = ex.recordedRun ?: return ex
    val context = LocalContext.current
    val rows by produceState(digestCache[run].orEmpty(), run) {
        if (value.isEmpty()) value = withContext(Dispatchers.IO) {
            runCatching {
                ChatViewModel.digestRows(ai.xianhuang.agent.record.RunStore(context).events(run)) { ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(context, it) }
            }.getOrDefault(emptyList())
        }.also { if (it.isNotEmpty()) digestCache.put(run, it) }
    }
    return if (rows.isEmpty()) ex else ex.copy(steps = rows, lastStep = rows.last().step)
}

private val digestCache = android.util.LruCache<String, List<StepRow>>(32)

/** [ResumeDigest] 写成几行。 */
@Composable
internal fun digestText(d: ResumeDigest, asks: ResumeAsks? = null): String = Pii.maskPhones(listOfNotNull(
    asks?.earlier?.takeIf { it.isNotEmpty() }?.let { l -> stringResource(R.string.chat_digest_earlier, l.map { ResumeDigest.cut(it) }.joinToString(stringResource(R.string.chat_digest_sep))) },
    asks?.later?.takeIf { it.isNotEmpty() }?.let { l -> stringResource(R.string.chat_digest_later, l.map { ResumeDigest.cut(it) }.joinToString(stringResource(R.string.chat_digest_sep))) },
    if (d.done.isNotEmpty()) stringResource(if (d.more) R.string.chat_digest_done_recent else R.string.chat_digest_done, d.done.joinToString(stringResource(R.string.chat_digest_sep)))
    else if (d.at == null) stringResource(R.string.chat_digest_none) else null,
    d.at?.let { stringResource(R.string.chat_digest_at, d.step, it) },
    d.asked?.let { stringResource(R.string.chat_paused_at_nostep, it) },
    d.why?.let { stringResource(R.string.chat_digest_why, it) },
).joinToString("\n"))

@Composable
internal fun BodyMessageBubble(
    message: ai.xianhuang.agent.chat.BodyMessage, conversationId: String?, cards: BubbleCards? = null,
    lushuCard: ai.xianhuang.agent.core.lushu.LushuCard? = null,
    /** 用户点「从断点继续」发出的那句:气泡里显示的话(写最近那件事)和下面的简单摘要(见 [resumeSummary]);没有为 null。 */
    summary: Pair<String, String>? = null,
) {
    // 0.6.14 之前开始的外卖跟进轮:内部指令记成了用户原话,这里同样只显示弱化的跟进行(见 ScheduleGroups.legacyNote)
    val legacy = if (message.author == "user") remember(message.text) { ai.xianhuang.agent.ui.biz.ScheduleGroups.legacyNote(message.text) } else null
    if (legacy != null) return FollowupLine(legacy)
    when (message.author) {
        "user" -> if (lushuCard != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            LushuCardBubble(lushuCard, Modifier.fillMaxWidth(0.8f))
        } else UserBubble(message.text, conversationId, key = "body-${message.eventId}", handled = QueryBubble.handled(message), summary = summary)
        ai.xianhuang.agent.chat.FOLLOWUP_AUTHOR -> FollowupLine(message.text)
        else -> FinishedReply(message.text, "body-${message.eventId}", cards)
    }
}

/**
 * 晃儿替用户发起的一轮(定时任务、外卖跟进到点)开头那一行:不是用户说的话,不画成用户气泡;
 * 居中一行弱化的小字「晃儿帮你主动跟进 · 查看「店名」的外卖进度」,内部指令原文不显示。
 */
@Composable
private fun FollowupLine(note: String) {
    val c = HuangerTheme.colors
    val head = stringResource(R.string.followup_by_huanger)
    val maskedNote = remember(note) { Pii.maskPhones(note) }
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("followup-line"), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 320.dp).jumpBubble().clip(CircleShape).background(c.fill).padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(HuangerIcons.Clock, null, Modifier.size(14.dp), tint = c.accent)
            Text("$head · $maskedNote", style = HuangerType.Hint, color = c.ink2, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/**
 * 插话交给模型之前已经说完的回复:和回答一样的底和字,长按一样能复制、引用、选择文字。
 * [cards] 是放进这段话的业务卡片:插在字里写了占位的地方(见 [answerPieces]),没写的接在最后;
 * 长按菜单只认字(复制、引用的是去掉占位的整段),卡片照常点开、横滑。
 */
@Composable
internal fun FinishedReply(text: String, key: String, cards: BubbleCards? = null) {
    val masked = remember(text) { Pii.maskPhones(text) }
    if (cards == null) {
        Box(Modifier.padding(vertical = BubbleGap)) {
            AnswerArea(key, masked, Modifier.jumpBubble().answerSurface()) {
                Column {
                    AiGeneratedHead()
                    MarkdownText(BizCardMarkers.strip(masked), AnswerText.copy(color = ChatPalette.current.replyInk), streaming = false)
                    AiGeneratedLabel()
                }
            }
        }
        return
    }
    val pieces = remember(masked, cards.batches) { answerPieces(masked, cards.batches, finished = true) }
    Column(Modifier.padding(vertical = BubbleGap).jumpBubble().answerSurface(cards = true)) {
        AiGeneratedHead(Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        AnswerPieces(pieces, cards, streaming = false) { part ->
            AnswerArea(key, masked, Modifier) { MarkdownText(part, AnswerText.copy(color = ChatPalette.current.replyInk), streaming = false) }
        }
        AiGeneratedLabel()
    }
}

/**
 * 应用商店精简包:回答起始位置的显式文字标识「人工智能生成合成」(完整包不显示)。
 * 位置、文字与提交小米的《人工智能生成合成内容标识说明函》一致(文本起始处、文字提示);改动要同步改说明函。
 */
@Composable
private fun AiGeneratedHead(modifier: Modifier = Modifier) {
    if (!ai.xianhuang.agent.BuildConfig.STORE) return
    Text(
        AI_GENERATED_HEAD, modifier.padding(bottom = 6.dp).testTag("ai-generated-head"),
        style = HuangerType.Hint, color = HuangerTheme.colors.ink3,
    )
}

/** 应用商店精简包:回答下的显式「内容由 AI 生成」标识(完整包不显示)。 */
@Composable
private fun AiGeneratedLabel() {
    if (!ai.xianhuang.agent.BuildConfig.STORE) return
    Text(
        AI_GENERATED_LABEL, Modifier.padding(top = 6.dp).testTag("ai-generated-label"),
        style = HuangerType.Hint, color = HuangerTheme.colors.ink3,
    )
}

/**
 * Huanger 的一段回答:长按弹出复制 / 引用 / 选择文字(见 [MessageArea]),复制、引用的是去掉 Markdown 符号的纯文字;
 * [modifier] 是回答的底,抬起的那张是同样的字放在白卡上。选择文字时选区的把手在单独的弹出窗口里,拖把手不会带出侧栏。
 */
@Composable
private fun AnswerArea(key: String, answer: String, modifier: Modifier, content: @Composable () -> Unit) {
    val plain = remember(answer) { MarkdownModel.toPlainText(answer) }
    MessageArea(
        key, QuoteMessage.From.Huanger, plain, "selectable-answer", modifier,
        lifted = {
            LiftedMessage(ChatShapes.Reply, HuangerTheme.colors.surface) {
                MarkdownText(BizCardMarkers.strip(answer), AnswerText.copy(color = ChatPalette.current.replyInk), Modifier.padding(horizontal = 16.dp, vertical = 9.dp), streaming = false)
            }
        },
    ) { content() }
}

/** 被插话打断的那段回复:和回答同样的底,字用次要色,下面一行小字「被你的新消息打断」。 */
@Composable
private fun InterruptedReply(text: String) {
    val masked = remember(text) { Pii.maskPhones(text) }
    Column(Modifier.fillMaxWidth().padding(vertical = BubbleGap)) {
        MarkdownText(BizCardMarkers.strip(masked), AnswerText.copy(color = HuangerTheme.colors.ink2), Modifier.fillMaxWidth().answerSurface(), streaming = false)
        Text(stringResource(R.string.steer_interrupted_reply), Modifier.padding(top = 3.dp, start = 4.dp), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)
    }
}

/**
 * 晃儿的话的底:定稿的玻璃(浅:白 24%→10% + 白描边;深:#1C1C1C 70%→#1F1F1F 78% + 描边),圆角 12、左下 4。
 * [cards] 气泡里有业务卡片:占满能用的宽(卡片一行横滑要有地方露出下一张),左右内边距收到 10。
 */
@Composable
private fun Modifier.answerSurface(cards: Boolean = false): Modifier =
    if (!cards) with(ChatBubbles) { replyBubble() }
    else fillMaxWidth(QueryBubble.CardsWidth).chatGlass(ChatShapes.Reply).padding(horizontal = 10.dp, vertical = 10.dp)

// ---------- 进度 ----------

/**
 * 顶部固定的「工作进度」区——吊顶(规则见 [WorkPanel]),按定稿 5a96a255(收起、展开并排)还原:
 * - 吊顶标题栏和 App 顶部标题(头像、状态)是一体的:没有分隔线、没有单独的底色和描边,就是标题区多出来的一行(正文字号 [ChatText.Body],最低 40 高)。
 *   左边「N 步 · 用时」、中间「消耗 N 点」、右边展开箭头;收起、展开都是这一行,不写任务名(任务名只进读屏),收起时没有「查看过程」。点它展开收起,不画水波纹。
 * - 收起:这一行底边一条 1px 细线([ChatPalette.stripDivider]),对话流在线下 4 处裁平,线上线下都不叠半透明渐变。
 * - 展开:「● 正在处理 · 第 N 步」(橙点、粗体)同行右边橙色「查看过程」,下面逐行列出最近几步(短标题),较早的次要色,最新一条主色、可折两行。
 *   这一行和 App 标题栏一样透出壁纸(像标题栏往下拉开),下面的过程内容接着透出同一张壁纸、往下渐深([ceilingBlock]),中间用同一条 1px 细线分开;整块底边也是一条细线,和正文之间有投影。
 * 最高约占屏幕四分之一,里面能滚。在跑时默认展开,停下来等你时收起,结束后收成一行留着,下一轮开始时换成新的。
 * 读屏:整行读作「工作进度：<那一行>」,带「已展开 / 已收起」状态,点按说「展开 / 收起」。
 */
@Composable
internal fun WorkPanelView(
    ex: Exchange, mode: WorkPanel.Mode?, reduceMotion: Boolean,
    backgroundNote: Boolean = false,
    openRun: (String) -> Unit = {},
    usage: String? = null,
    metrics: RunMetrics? = null,
    /** 任务名(话题名;在跑时拿不到用原话开头,见 [WorkPanel.headTitle]):只进读屏那一句,不画在标题栏上(定稿没有)。 */
    title: String? = null,
    /** 展开收起按这个记:每一轮一份。 */
    stateKey: String = "",
    /** 预览、截图测试用:给了就按它定初始展开收起。 */
    initiallyOpen: Boolean? = null,
    /** 过程内容展开与否:放标题区的那一列据此画整块的底([ceilingBlock])。 */
    onExpandedChange: (Boolean) -> Unit = {},
    /** 收起时那一行的高度:对话流的上留白只让到这里,展开那一块盖在对话流上(0.6.16)。 */
    onStripHeight: (Int) -> Unit = {},
    /** 展开那一块的完整高度(动画途中也是展开完的高度,收着为 0)。 */
    onBodyHeight: (Int) -> Unit = {},
) {
    if (mode == null) {
        LaunchedEffect(Unit) { onExpandedChange(false); onStripHeight(0); onBodyHeight(0) }
        return
    }
    val live = mode == WorkPanel.Mode.Live
    var open by rememberSaveable(stateKey, mode) { mutableStateOf(initiallyOpen ?: live) }
    val paused = live && ChatCopy.paused(ex.status)
    val elapsed = if (live) rememberElapsed(ex.startedAt) else null
    val summary = WorkPanel.summary(ex, mode, metrics, usage, title)
    val panelName = stringResource(R.string.chat_work_panel)
    val state = stringResource(if (open) R.string.chat_work_expanded else R.string.chat_work_collapsed)
    val toggle = stringResource(if (open) R.string.collapse else R.string.chat_expand_steps)
    val lines = remember(ex.narrations, ex.steers, ex.steps, ex.status) { WorkPanel.lines(ex) }
    val hasMore = lines.isNotEmpty() || ex.recordedRun != null || (live && backgroundNote)
    val expanded = open && hasMore
    LaunchedEffect(expanded) { onExpandedChange(expanded); if (!expanded) onBodyHeight(0) }
    // 展开块最高 min(屏高×0.5, 420dp),且至少放得下 8 行(0.7.2.1 验收:原来屏高 1/4,横屏只剩 3 行多);见 [WorkPanel.bodyMaxHeightDp]
    val maxHeight = WorkPanel.bodyMaxHeightDp(
        androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp,
        androidx.compose.ui.platform.LocalDensity.current.fontScale,
    ).dp
    // 停下来等你处理(卡片、提问、接管)时自动收起,让出地方给卡片;用户再点开就照常展开
    LaunchedEffect(paused) { if (paused) open = false }
    val p = ChatPalette.current
    val viewProcess = stringResource(R.string.chat_view_process)
    val heads = WorkPanel.stripHeads(ex, mode, metrics, elapsed)
    val usageLabel = WorkPanel.usageLabel(usage)
    // 点吊顶展开收起:不画水波纹(只去掉这一处,不改全局主题)
    val toggleSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(Modifier.fillMaxWidth().testTag(WORK_PANEL_TAG)) {
        // 定稿:左「34 步 · 15分 0秒」,中「消耗 111 点」,右边展开箭头。用量那一段在整行(含箭头)正中:
        // 左右两段等宽(各 weight 1f),中间按内容宽;左边太长时省略号,不压到中间
        Row(
            Modifier.fillMaxWidth().heightIn(min = WorkStripHeight).onSizeChanged { onStripHeight(it.height) }
                // 底边一条细线:收起时和正文分开;展开时和下面的过程内容分开(两边透的是同一张壁纸,没有颜色差,靠这条线分,0.7.3.20)
                .stripDivider(p.stripDivider)
                .then(if (hasMore) Modifier.clickable(
                    interactionSource = toggleSource, indication = null,
                    onClickLabel = toggle, role = Role.Button,
                ) { open = !open } else Modifier)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$panelName：$summary"
                    if (hasMore) stateDescription = state
                }
                .testTag(WORK_PANEL_HEAD_TAG)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 定稿:左「34 步 · 15分 0秒」,中「消耗 111 点」,右展开箭头;用时每秒变,只画不进无障碍(读屏读 contentDescription 里的 summary)。
            // 「消耗 N 点」在整行正中:左右两格等宽(左放步数用时、右放箭头),中间按内容宽;没有用量时步数用时占满左边。
            // 在跑、写着估算时左边字多(0.7.3.20):用量靠到箭头边上,剩下的都给左边;还放不下就先不写用量,结束后照旧在正中。
            val estimating = WorkPanel.shownEta(ex, mode) != null
            val centered = usageLabel != null && !estimating
            FittingLine(heads, stateKey, Modifier.weight(1f), trailing = usageLabel.takeIf { estimating })
            if (centered) Text(usageLabel.orEmpty(), Modifier.testTag(WORK_PANEL_USAGE_TAG).clearAndSetSemantics {}, style = ChatText.Body, color = p.ink, maxLines = 1)
            Box(if (centered) Modifier.weight(1f) else Modifier, contentAlignment = Alignment.CenterEnd) {
                if (hasMore) Box(Modifier.size(24.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                    Icon(
                        ChatCaret, null,
                        Modifier.size(WorkCaretSize.first, WorkCaretSize.second).graphicsLayer { rotationZ = if (open) 180f else 0f },
                        tint = p.ink,
                    )
                }
            }
        }
        Reveal(expanded, reduceMotion) {
            // 时间正序、最新的在最下面;跟随:停在底部时新步骤、新说明一来就贴到底,用户往上翻看就不拉回去,翻回底部再接着跟
            val scroll = androidx.compose.foundation.rememberScrollState()
            var following by remember(stateKey) { mutableStateOf(true) }
            LaunchedEffect(scroll) {
                snapshotFlow { Triple(scroll.isScrollInProgress, scroll.value, scroll.maxValue) }.collect { (moving, v, max) ->
                    if (moving) following = v >= max
                }
            }
            LaunchedEffect(scroll, following) {
                if (following) snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) }
            }
            // 和上面那一行、App 标题透的是同一张壁纸,中间那条细线画在上面那一行的底边
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).onSizeChanged { if (expanded) onBodyHeight(it.height) }.testTag(WORK_BODY_TAG).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (live && !paused && !reduceMotion) {
                        Spinner(Modifier.size(8.dp), spinning = true, track = p.brand.copy(alpha = 0.3f), head = p.brand)
                    } else {
                        Box(Modifier.size(8.dp).background(if (live) p.brand else p.stepDot, CircleShape))
                    }
                    Text(
                        WorkPanel.processHead(ex, mode),
                        Modifier.weight(1f), style = ChatText.ProcessHead, color = p.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    // 「查看过程」只在展开后、这一行右边(定稿:收起时没有)
                    ex.recordedRun?.let { id -> ViewProcessLink(viewProcess, p.brand) { openRun(id) } }
                }
                Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(top = 8.dp)) {
                    WorkLines(lines, ex.stepActions, live = live)
                    if (live && backgroundNote) {
                        Row(
                            Modifier.padding(top = 8.dp, start = 16.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(HuangerIcons.Eye, null, Modifier.size(15.dp), tint = p.ink3)
                            Text(ChatCopy.BACKGROUND_NOTE, style = NoteText, color = p.ink3)
                        }
                    }
                }
            }
        }
    }
}

/** 吊顶标题栏的最低高度:正文 13/20 上下各留 10。 */
internal val WorkStripHeight = 40.dp
/** 展开箭头:跟正文字号相称(原来 9×5,配 11 号字)。 */
private val WorkCaretSize = 14.dp to 8.dp
/** 展开那一块底边投到正文上的阴影有多深。 */
private val CeilingShadowDepth = 14.dp

/**
 * 收起那一行的底边:一条 1px 细线,画在行内最底下。不再画渐变——原来行下 12dp 的半透明白/灰盖在被裁的那行正文上,看着发脏。
 */
private fun Modifier.stripDivider(color: Color): Modifier = drawBehind {
    val h = 1.dp.toPx().coerceAtLeast(1f)
    drawRect(color, topLeft = Offset(0f, size.height - h), size = androidx.compose.ui.geometry.Size(size.width, h))
}

/**
 * 吊顶展开时那一块的底:看着就是标题栏往下拉开了一截。
 * - App 标题栏和「N 步 · 用时」那一行不垫底,照常透出壁纸;
 * - 从那一行下沿([stripBottom])往下接着画同一张壁纸([drawWallpaper],位置、比例和页面背景一样),盖住下面的正文,上沿没有颜色差,只隔一条细线(画在那一行的底边);
 *   再叠一层往下逐渐加深的页面底色,字压在窗影上也看得清。
 *   0.7.3.9–0.7.3.19 是取壁纸在这一横行的平均色铺成实色:折叠屏展开时壁纸按宽放大,这一行正落在窗影的亮斑上,
 *   平均出一块棕色,上沿一道硬边、下沿和正文也接不上(0.7.3.20 用户反馈)。
 * - 底边和收起时一样是一条细线([ChatPalette.stripDivider]),下面一段 [ChatPalette.ceilingShadow] 的投影落在正文上。不展开时什么都不画。
 */
@Composable
internal fun Modifier.ceilingBlock(open: Boolean, stripBottom: Float): Modifier {
    if (!open) return this
    val p = ChatPalette.current
    val wallpaper = homeWallpaper()
    val base = homeBase()
    return drawBehind {
        val top = stripBottom.coerceIn(0f, size.height)
        val block = androidx.compose.ui.geometry.Size(size.width, size.height - top)
        drawRect(base, topLeft = Offset(0f, top), size = block)
        clipRect(top = top) { drawWallpaper(wallpaper) }
        drawRect(
            Brush.verticalGradient(*CeilingScrim.map { (at, alpha) -> at to base.copy(alpha = alpha) }.toTypedArray(), startY = top, endY = top + CeilingScrimDepth.toPx()),
            topLeft = Offset(0f, top), size = block,
        )
        val line = 1.dp.toPx().coerceAtLeast(1f)
        drawRect(p.stripDivider, topLeft = Offset(0f, size.height - line), size = androidx.compose.ui.geometry.Size(size.width, line))
        val depth = CeilingShadowDepth.toPx()
        drawRect(
            Brush.verticalGradient(
                0f to p.ceilingShadow.copy(alpha = 0.35f), 0.5f to p.ceilingShadow.copy(alpha = 0.09f), 1f to p.ceilingShadow.copy(alpha = 0f),
                startY = size.height, endY = size.height + depth,
            ),
            topLeft = Offset(0f, size.height), size = androidx.compose.ui.geometry.Size(size.width, depth),
        )
    }
}

/** 展开那一块的壁纸上叠的底色,从那一行下沿起多深加到最浓;再往下一直这么浓。 */
private val CeilingScrimDepth = 64.dp
/** 叠的底色沿着 [CeilingScrimDepth] 的浓度(两头平缓,看不出从哪开始)。 */
private val CeilingScrim = listOf(0f to 0f, 0.25f to 0.12f, 0.5f to 0.39f, 0.75f to 0.66f, 1f to 0.78f)

/** 橙色「查看过程」:正文字号,点它打开运行过程页。 */
@Composable
private fun ViewProcessLink(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clip(HuangerShapes.Pill).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp).testTag("work-view-process"),
        style = ChatText.Body, color = color, maxLines = 1,
    )
}

/** 顶部区的测试标签。 */
internal const val WORK_PANEL_TAG = "work-panel"
internal const val WORK_PANEL_HEAD_TAG = "work-panel-head"
internal const val WORK_PANEL_USAGE_TAG = "work-panel-usage"
/** 展开那一块(标题行以下):最高 [WorkPanel.bodyMaxHeightDp],超出在块内滚动;在跑的、已结束的、点了「显示全部」的都一样(0.7.2.1)。 */
internal const val WORK_BODY_TAG = "work-body"

/**
 * 吊顶内容区逐行列出的过程(定稿):途中说明、插话去向、做过的步骤按时间正序,最新的在最下面。
 * 较早的用次要色、一行;最新一条主色、最多两行。步骤用短标题([WorkPanel.stepLabel]),有具体动作的点开看。
 * 在跑的和已结束的一样(0.7.2.1):只列最近 [ChatCopy.VISIBLE_STEPS] 行,前面的收成一行「前面还有 n 步 · 显示全部」,点开看全部;
 * 点开后仍在展开那一块里(最高 [WorkPanel.bodyMaxHeightDp],块内滚动,不另套一层滚动,不把整段对话撑长);最多画 [WorkPanel.MAX_DRAWN_LINES] 行。
 */
@Composable
private fun WorkLines(lines: List<WorkPanel.Line>, actions: Map<Int, List<StepAction>>, live: Boolean) {
    if (lines.isEmpty()) return
    val p = ChatPalette.current
    val c = HuangerTheme.colors
    var all by rememberSaveable { mutableStateOf(WorkPanel.startsShowingAll(live)) }
    val expanded = remember { mutableStateMapOf<Int, Boolean>() }
    val hidden = WorkPanel.hiddenLines(lines.size, all)
    val hiddenSteps = lines.take(hidden).count { it is WorkPanel.Line.Step }
    // 编号列按看得到的最大编号量宽度,一位数、两位数编号后面的正文起点对齐
    val numberStyle = ChatText.Body.tnum()
    val maxStep = lines.drop(hidden).maxOfOrNull { (it as? WorkPanel.Line.Step)?.row?.step ?: 0 } ?: 0
    val numberWidth = stepNumberWidth(R.string.chat_work_step, maxStep, numberStyle)
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp).testTag("work-feed"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 已经是「看全部」时更早的那些只说一句(完整的在「查看过程」),不再能点
        if (hidden > 0) Text(
            ChatCopy.earlierSteps(hiddenSteps.coerceAtLeast(1)) + if (!all) " · " + stringResource(R.string.chat_show_all_steps) else "",
            if (all) Modifier.testTag("work-earlier") else Modifier.testTag("work-earlier").clickable(onClickLabel = stringResource(R.string.chat_expand_steps)) { all = true },
            style = ChatText.Body, color = if (all) p.stepText else p.brand,
        )
        lines.drop(hidden).withIndex().forEach { (i, line) ->
            val key = hidden + i
            val latest = key == lines.lastIndex
            val color = if (latest) p.ink else p.stepText
            val maxLines = if (latest) 2 else 1
            when (line) {
                is WorkPanel.Line.Said -> {
                    val text = remember(line.text) { Pii.maskPhones(MarkdownModel.toPlainText(line.text)) }
                    Text(text, Modifier.fillMaxWidth().testTag("work-feed-$key"), style = ChatText.Body, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                }
                is WorkPanel.Line.Steer -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(line.note.label, Modifier.padding(end = 8.dp), style = NoteText.copy(fontWeight = FontWeight.Medium), color = c.accent)
                    Text(line.note.text, Modifier.weight(1f), style = ChatText.Body, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                }
                is WorkPanel.Line.Step -> {
                    val detail = actions[line.row.step].orEmpty()
                    val stepOpen = expanded[key] == true
                    Column(
                        Modifier.fillMaxWidth().then(
                            if (detail.isEmpty()) Modifier
                            else Modifier.clickable(onClickLabel = stringResource(if (stepOpen) R.string.collapse else R.string.chat_expand_steps)) { expanded[key] = !stepOpen },
                        ),
                    ) {
                        // 前面是步骤编号(和运行过程页的「第 N 步」同一个编号),后面是这一步做了什么;同一字号,行高不变
                        Row(Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.chat_work_step, line.row.step), Modifier.width(numberWidth).testTag("work-step-no-$key"),
                                style = numberStyle, color = p.stepText, maxLines = 1, softWrap = false)
                            Spacer(Modifier.width(8.dp))
                            Text(Pii.maskPhones(WorkPanel.stepLabel(line.row)), Modifier.weight(1f).testTag("work-step-label-$key"), style = ChatText.Body, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                        }
                        if (line.row.subtitle.isNotEmpty()) Text(Pii.maskPhones(line.row.subtitle), style = HuangerType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // 点开:这一步实际做的几件事,一件一行「做了什么 · 对什么 · 结果」,说法和运行过程页一样
                        if (stepOpen) detail.forEach { a ->
                            Text(
                                Pii.maskPhones(ChatCopy.actionLine(a)), Modifier.padding(top = 2.dp),
                                style = HuangerType.Hint, color = if (a.failed) c.bad else c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 进度行右边每秒跳一下的用时。只画不进无障碍树:它每秒改一次字,无障碍就每秒收到一次内容变化,
 * 界面在任务跑着时永远「不空闲」——uiautomator dump 等不到空闲就失败、不写新文件,读到的是发送前那份旧控件树
 * (里面输入框还有原话、没有停止键),脚本据此补点发送,点中了停止(#32)。读屏用户从「正在…」那一行知道在做事。
 */
@Composable
internal fun ElapsedClock(elapsedMs: Long) {
    Text(ChatCopy.clock(elapsedMs), Modifier.clearAndSetSemantics {}, style = ClockText, color = HuangerTheme.colors.ink3)
}

/**
 * 吊顶左边那一行:[lines] 是同一句从长到短的几种写法(见 [EtaCopy.head]),[trailing] 是靠右的用量。写着时间的几种先带用量试、
 * 再不带用量试,最后才试只写步数的那一种,取头一种放得下的(时间是用户要看的,用量结束后还会写);都放不下时用最短的、末尾省略号。
 * 同一轮([stateKey])里只往后面的换:用时每秒变宽变窄,不这样会来回跳。每秒变,只画不进无障碍。
 */
@Composable
private fun FittingLine(lines: List<String>, stateKey: String, modifier: Modifier, trailing: String?) {
    val style = ChatText.Body.copy(fontFeatureSettings = "tnum")
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        fun width(text: String) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
        val level = remember(stateKey, constraints.maxWidth, density) { IntArray(1) }
        val beside = if (trailing == null) 0 else width(trailing) + with(density) { 8.dp.roundToPx() }
        val timed = lines.dropLast(1)
        val choices = if (trailing == null) lines.map { it to false }
        else timed.map { it to true } + timed.map { it to false } + listOf(lines.last() to true, lines.last() to false)
        val from = if (lines.size == 1) 0 else level[0]
        val pick = (from..choices.lastIndex).firstOrNull { i -> width(choices[i].first) + (if (choices[i].second) beside else 0) <= constraints.maxWidth }
            ?: choices.lastIndex
        if (lines.size > 1) level[0] = pick
        val (text, both) = choices[pick]
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f).clearAndSetSemantics {}, style = style, color = ChatPalette.current.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (both) Text(trailing.orEmpty(), Modifier.testTag(WORK_PANEL_USAGE_TAG).clearAndSetSemantics {}, style = ChatText.Body, color = ChatPalette.current.ink, maxLines = 1)
        }
    }
}

/** 从 [startedAt] 起的用时,每秒更新;不知道开始时刻(为 0)时为 null。 */
@Composable
private fun rememberElapsed(startedAt: Long): Long? {
    if (startedAt <= 0L) return null
    val now by produceState(System.currentTimeMillis(), startedAt) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L - value % 1_000L)
        }
    }
    return (now - startedAt).coerceAtLeast(0L)
}

/**
 * 转圈:淡色圆环,顶上一段实色。[spinning] 为假(关了动画、停下来等你)时停在原处。
 *
 * 只在绘制阶段转(drawWithContent + rotate),不用 graphicsLayer 的 rotationZ:图层旋转会让节点在屏幕上的
 * 外接框每一帧都变,无障碍按节点位置变化每秒发十来次「内容变了」,`uiautomator dump` 一直等不到界面空闲、
 * 任务跑着就读不了屏(联想平板铺量 2026-11-12:跑完的任务也被记成超时)。转的角度也只在绘制里读,不触发重组。
 */
@Composable
internal fun Spinner(modifier: Modifier, spinning: Boolean, track: Color, head: Color) {
    val turn = if (!spinning) null else rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "spin",
    )
    Box(
        modifier.drawWithContent { rotate(turn?.value ?: 0f) { this@drawWithContent.drawContent() } }
            .border(2.dp, track, CircleShape)
            .border(
                2.dp,
                Brush.sweepGradient(0f to Color.Transparent, 0.62f to Color.Transparent, 0.63f to head, 0.88f to head, 0.89f to Color.Transparent),
                CircleShape,
            ),
    )
}

/** 点开的内容:平时展开收起带动画,关了动画时直接出现、消失。 */
@Composable
private fun Reveal(visible: Boolean, reduceMotion: Boolean, content: @Composable () -> Unit) {
    if (reduceMotion) {
        if (visible) content()
    } else {
        AnimatedVisibility(visible, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) { content() }
    }
}

// ---------- 状态与结果 ----------

/** 接管卡上点了哪个动作交给对话页的哪个方法(「已完成，交回」在等待中是我自己做完了,接手后是处理好了)。 */
internal interface TakeoverActions {
    fun takeOver()
    fun finishedMyself()
    fun handBack()
    fun skip()
}

internal fun takeoverAct(to: TakeoverActions, act: TakeoverCardModel.Act) = when (act) {
    TakeoverCardModel.Act.TakeOver -> to.takeOver()
    TakeoverCardModel.Act.FinishedMyself -> to.finishedMyself()
    TakeoverCardModel.Act.HandBack -> to.handBack()
    TakeoverCardModel.Act.Skip -> to.skip()
}

private fun takeoverAct(vm: ChatViewModel, act: TakeoverCardModel.Act) = takeoverAct(object : TakeoverActions {
    override fun takeOver() { vm.takeOver() }
    override fun finishedMyself() { vm.finishedMyself() }
    override fun handBack() { vm.handBack() }
    override fun skip() { vm.skip() }
}, act)

@StringRes
fun takeoverReasonLabel(reason: String): Int? = when (reason) {
    "captcha" -> R.string.takeover_reason_captcha
    "login" -> R.string.takeover_reason_login
    "access_blocked" -> R.string.takeover_reason_access_blocked
    "payment" -> R.string.takeover_reason_payment
    "decision" -> R.string.takeover_reason_decision
    else -> null
}

/** 等你的那张卡画在哪:提问 / 花钱确认 / 接管有记下的来回([ChatTimeline.pendingIndex])时画在那一行,否则画在这一轮末尾。纯逻辑。 */
internal object StatusCardPlace {
    fun inRow(ex: Exchange): Boolean = ChatTimeline.pendingIndex(ex) >= 0
}

/** 一问一答此刻的状态:要你做的事是一张白卡([NeedCard]),结果直接排在背景上。 */
@Composable
private fun StatusCard(
    status: ExchangeStatus, stage: Takeover.Stage, vm: ChatViewModel, runId: String?,
    loadSource: suspend (String) -> EvidenceSource?, openSource: (String?, String?) -> Unit,
    /** 回答的长按菜单认这一条用的(见 [MessageArea])。 */
    key: String,
    recover: ((Boolean) -> Unit)? = null,
    check: Prerequisites.Check? = null,
    taskName: String? = null,
) {
    when (status) {
        ExchangeStatus.Working -> Unit
        ExchangeStatus.WaitingUnlock -> NeedCard(stringResource(R.string.chat_wait_unlock), stringResource(R.string.chat_unlock_body))
        is ExchangeStatus.NeedsTakeover -> {
            val label = takeoverReasonLabel(status.reason)
            val permission = TakeoverCopy.permissionTitle(status.permission)
            val title = when {
                // 系统权限框:按权限种类写(「需要授权位置权限」),不按模型给的原因写
                permission != null -> stringResource(permission)
                label != null -> stringResource(R.string.takeover_title_reason, stringResource(label))
                else -> stringResource(R.string.takeover_card_title)
            }
            val handedOver = stage == Takeover.Stage.HandedOver
            // 付款挪到主屏后主屏上不是收银台:如实说现在在哪一页,提醒别重复付款
            val movedPage by vm.takeoverPage.collectAsState()
            // 「我来处理」没成(挪不到主屏等):如实说,不静默退回
            val problem by vm.takeoverNote.collectAsState()
            // 前台模式没挪屏:App 本来就在主屏,不说「已把这个 App 放到主屏」
            val inPlace by vm.takeoverInPlace.collectAsState()
            // 网页接管:拿到主屏的是网页,不是 App
            val web by vm.takeoverWeb.collectAsState()
            val text = when {
                handedOver && movedPage != null -> stringResource(R.string.takeover_not_cashier, movedPage!!)
                handedOver -> listOfNotNull(stringResource(TakeoverCopy.cardHandedOverHint(inPlace, web, TakeoverCardModel.paidButton(status.reason))), problem).joinToString("\n")
                else -> listOfNotNull(status.message, problem).joinToString("\n")
            }
            // 付款的商品、金额、地址单独成行:这张卡片就是付款前的确认
            val body = Pii.maskPhones(listOfNotNull(text, StatusCopy.paymentLines(status.item, status.amount, status.address), StatusCopy.paymentNote(status.reason)).joinToString("\n"))
            // 「Agent接管卡」:三个按钮照稿始终都在,去向见 TakeoverCardModel(不再有「取消任务」)
            // 组件库 11-17 前缀「决策卡」;「·」后写具体原因(权限种类 / 付款等),没有原因才回退「请你处理」
            AgentTakeoverCard(DecisionCardCopy.kind(stringResource(R.string.decision_kind), title, stringResource(R.string.takeover_card_title)),
                body, TakeoverCardModel.phase(stage), onAct = { act -> takeoverAct(vm, act) }, paid = TakeoverCardModel.paidButton(status.reason))
        }
        // 先问用户(ADR 0030):系统授权框的允许、系统开关、删提醒。确认变体,三项「允许这一次(推荐)/ 以后都允许〈类别〉/ 不允许」
        // 付款卡(0.7.2.0):付款先问一律用它,外观沿用决策卡
        is ExchangeStatus.NeedsInput -> if (status.inquiry != null) {
            // 询问卡(0.7.2.7):决策卡的样子,卡头「询问」,按钮字和动作按卡片数据(跳页 / 回话 / 关闭)
            InquiryDecision(Pii.maskPhones(status.prompt), status.inquiry, taskName, onReply = vm::answer, onPause = pauseAction(vm),
                onFree = { text -> if (check != null) vm.sendFromCard(text, check) else vm.answer(text) })
        } else if (status.confirm && status.payCard != null && !status.options.isNullOrEmpty()) {
            PayCardDecision(status.payCard, status.payApp, status.options, taskName, onPick = vm::answer, onPause = pauseAction(vm))
        } else if (status.confirm && !status.options.isNullOrEmpty()) {
            AskFirstDecision(status.prompt, status.options, taskName, onPick = vm::answer, onPause = pauseAction(vm))
        } else {
            // 「09 · 决策卡」:点选项只选中,点「提交决定」才发出。选项作答走 answer(和原来点选项一样);
            // 写了「其他」走 send(和底部输入框发出的回答同一条路,会先看要不要分流)。
            // 待决策只取这个对话里正在问的这一条(ask_user 一次只问一个),不拉别的对话的来回答。
            val context = LocalContext.current
            val rawOptions = status.options.orEmpty()
            val maskedOptions = rawOptions.map(Pii::maskPhones)
            val blockedAppAsk = AskFirstChoiceCopy.isBlockedAppAsk(
                rawOptions,
                stringResource(R.string.appaccess_ask_allow),
                stringResource(R.string.appaccess_ask_decline),
                stringResource(R.string.appaccess_ask_allow_one),
                stringResource(R.string.appaccess_ask_allow_all),
                stringResource(R.string.appaccess_ask_cancel),
            )
            DecisionCard(listOf(DecisionItem(
                kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose)),
                question = Pii.maskPhones(status.prompt),
                options = maskedOptions,
                onPick = { picked ->
                    vm.answer(DecisionAnswer.resolvePicked(rawOptions, maskedOptions, picked) { a, n -> context.getString(R.string.decision_answer_with_note, a, n) })
                },
                onFree = if (blockedAppAsk) ({}) else ({ text -> if (check != null) vm.sendFromCard(text, check) else vm.answer(text) }),
                freeForm = !blockedAppAsk,
                stateKey = status.prompt to rawOptions,
                onPause = pauseAction(vm),
                // 问的是时间(「几点出发」):选项下面多一个「选个时间」,选好的时间和点选项一样作答
                extra = if (blockedAppAsk) null else pickTimeExtra(status.prompt) { vm.answer(it) },
            )))
        }
        // 只有花钱的操作要你同意,每次只同意这一次
        // 「09 · 决策卡」的确认变体:标题写明动作,只有「允许这一次」「拒绝」两项,先选再「提交决定」;
        // 没有「稍后」「其他」「备注」。提交带这次申报的 key(换了一次申报选择就重来),和原来两个按钮一样。
        is ExchangeStatus.NeedsConfirmation -> ConfirmDecision(Pii.maskPhones(status.title), if (status.showNumbers) status.body else Pii.maskPhones(status.body), status.key, taskName,
            approve = vm::approve, decline = vm::decline, note = status.note, onPause = pauseAction(vm),
            approveForTask = if (status.taskWide) vm::approveForTask else null)
        // 「Agent接管卡」母版:主要「继续」(为打字挪到主屏时是「做好了，交回」,把 App 挪回副屏)、次要「取消任务」;行为不变
        is ExchangeStatus.Paused -> PausedCard(
            DecisionCardCopy.kind(stringResource(R.string.takeover_kind), stringResource(if (status.resumable) R.string.chat_paused else R.string.chat_waiting_for_you)), Pii.maskPhones(status.why),
            PausedCardModel.primary(status.resumable, handsBack = status.why == ai.xianhuang.agent.task.TaskGate.MOVED_FOR_TYPING),
            onResume = vm::resume, onCancel = vm::cancel,
        )
        // 排队等开始:轮到时自动开始,点继续不能插队,只给取消
        is ExchangeStatus.Queued -> NeedCard(stringResource(R.string.chat_queued), Pii.maskPhones(status.why)) {
            CardButton(stringResource(R.string.action_cancel_task), onClick = vm::cancel)
        }
        // 长按整块回答弹菜单;复制、引用的只是回答的字,不带上面的提示和下面的来源
        is ExchangeStatus.Done -> Box(Modifier.padding(bottom = 12.dp)) {
            val maskedAnswer = Pii.maskPhones(status.answer)
            AnswerArea(key, maskedAnswer, Modifier.answerSurface()) {
                Column {
                    status.unverifiedLine?.let { line ->
                        Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(18.dp).background(HuangerTheme.colors.warnSoft, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(HuangerIcons.Exclaim, null, Modifier.size(11.dp), tint = HuangerTheme.colors.warn)
                            }
                            Text(Pii.maskPhones(line), style = HuangerType.Caption, fontWeight = FontWeight.SemiBold, color = HuangerTheme.colors.ink2)
                        }
                    }
                    AiGeneratedHead()
                    MarkdownText(BizCardMarkers.strip(maskedAnswer), AnswerText.copy(color = ChatPalette.current.replyInk))
                    // 来源:旧记录里模型写的依据文字,或运行记录里代码记下的来源;都没有就不显示
                    if (status.evidence != null || runId != null) SourceChip(status.evidence, runId, loadSource, openSource)
                    // 应用商店精简包:每条回答下显式标识「内容由 AI 生成」(《人工智能生成合成内容标识办法》,与提交小米的标识说明函一致)
                    AiGeneratedLabel()
                }
            }
        }
        is ExchangeStatus.Failed -> Column(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(HuangerTheme.colors.bad, CircleShape))
                Text(stringResource(R.string.chat_not_done), style = HuangerType.BodyStrong, color = HuangerTheme.colors.ink)
            }
            Text(Pii.maskPhones(status.reason), Modifier.padding(top = 4.dp), style = CardBody, color = HuangerTheme.colors.ink2)
            if (!status.honestStop) RecoveryActions(runId, recover, taskName) { text -> if (check != null) vm.send(text, check) }
        }
        // 另一台设备上的一轮:只说明在哪台上跑、本机没有执行,不给重试(那边可能还在跑)
        is ExchangeStatus.Elsewhere -> Column(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(HuangerTheme.colors.ink3, CircleShape))
                Text(status.line, style = HuangerType.BodyStrong, color = HuangerTheme.colors.ink)
            }
            Text(stringResource(R.string.chat_elsewhere_hint), Modifier.padding(top = 4.dp), style = CardBody, color = HuangerTheme.colors.ink2)
        }
        // 停止后补上的交代当作这一轮的回答,排在「已停止」下面;还在写时一行小字
        is ExchangeStatus.Cancelled -> Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Text(stringResource(if (status.paused) R.string.chat_paused else R.string.chat_stopped), Modifier.padding(start = 2.dp), style = HuangerType.Body, color = HuangerTheme.colors.ink2)
            if (status.summarizing) Text(
                StatusCopy.STOP_SUMMARIZING, Modifier.padding(start = 2.dp, top = 4.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink3,
            )
            status.summary?.let { summary ->
                val maskedSummary = Pii.maskPhones(summary)
                Box(Modifier.padding(top = 8.dp)) {
                    AnswerArea(key, maskedSummary, Modifier.answerSurface()) {
                        MarkdownText(BizCardMarkers.strip(maskedSummary), AnswerText.copy(color = ChatPalette.current.replyInk))
                    }
                }
            }
            RecoveryActions(runId, recover, taskName) { text -> if (check != null) vm.send(text, check) }
        }
    }
}

/**
 * 终态后旧现场已经释放:两个选项都开新运行,区别只是是否沿用摘要里的已确认进度。
 * 用「09 · 决策卡」(单选,先选再「提交决定」);选项「从断点继续(推荐)」在前、「重新开始」在后,去向见 [RecoveryChoice]。
 * 不给「其他」以外的自由回答去向:写了「其他」按底部输入框的一句话发出(和决策卡一样)。
 */
@Composable
internal fun RecoveryActions(
    runId: String?, recover: ((Boolean) -> Unit)?, taskName: String? = null, conversationId: String? = null,
    /** 决策卡上点「暂停」停下的这一轮(0.7.1.2):卡上写「已暂停」和停在哪一步、等的是哪一问;不是暂停的为 null。 */
    paused: PausedCheckpoint? = null,
    onFree: ((String) -> Unit)? = null,
) {
    if (runId == null) return
    // 发出过的断点继续卡记进 CardLedger:点过、或已经有了下一轮(recover 为 null)后,还是同一张卡、只读,不消失也不换样子
    val ledger = conversationId?.let { CardLedger.get(LocalContext.current) }
    val records = ledger?.records?.collectAsState()?.value
    val id = "recover-$runId"
    val record = conversationId?.let { c -> records?.get(c)?.firstOrNull { it.id == id } ?: ledger?.of(c)?.firstOrNull { it.id == id } }
    if (recover == null || record?.closed == true) {
        if (record != null) RecoveryDecided(record.picked, taskName, paused?.let { pausedDetail(it) })
        return
    }
    if (conversationId != null) androidx.compose.runtime.LaunchedEffect(id) { ledger?.open(conversationId, id, "recover") }
    val options = RecoveryChoice.options(
        stringResource(R.string.chat_option_recommended, stringResource(R.string.chat_resume_checkpoint)),
        stringResource(R.string.chat_restart_task),
    )
    DecisionCard(listOf(DecisionItem(
        kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose)),
        question = stringResource(if (paused != null) R.string.chat_paused_question else R.string.chat_recover_question),
        detail = paused?.let { pausedDetail(it) },
        options = options,
        onPick = { picked -> RecoveryChoice.resume(options, picked)?.let { resume ->
            if (conversationId == null || ledger?.decide(conversationId, id, picked = if (resume) 0 else 1) != false) recover(resume)
        } },
        onFree = { text -> if (conversationId != null) ledger?.close(conversationId, id); onFree?.invoke(text) },
    )))
}

/** 断点续跑卡上「停在第 N 步，等你回答：……」那一行;没有等着的问题时为 null。 */
@Composable
internal fun pausedDetail(p: PausedCheckpoint): String? {
    val q = p.question?.let(Pii::maskPhones) ?: return null
    return if (p.step > 0) stringResource(R.string.chat_paused_at, p.step, q) else stringResource(R.string.chat_paused_at_nostep, q)
}

/** 回答下面的「来源」小胶囊,只是入口;依据和截图在独立页面看。 */
@Composable
private fun SourceChip(text: String?, runId: String?, loadSource: suspend (String) -> EvidenceSource?, openSource: (String?, String?) -> Unit) {
    val source by produceState<EvidenceSource?>(null, runId) { value = runId?.let { loadSource(it) } }
    if (text == null && source?.items.isNullOrEmpty() && source?.screenshots.isNullOrEmpty()) return
    val c = HuangerTheme.colors
    Row(
        Modifier.padding(top = 12.dp).heightIn(min = 30.dp)
            .cardSurface(c, HuangerShapes.Pill).clip(HuangerShapes.Pill)
            .clickable(onClickLabel = stringResource(R.string.chat_view_source)) { openSource(runId, text) }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(HuangerIcons.Link, null, Modifier.size(15.dp), tint = c.ink2)
        Text(sourceLabel(source), style = PillText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 「需要你」卡片(要你处理、提问、确认、暂停、锁屏、被拦下):白卡,标题前一个橙色圆点,下面说明;
 * [options] 是一列可点的答案;按钮并排,次要的在左(浅色)、主要的在右(蓝色);[footer] 在最下面。
 */
@Composable
internal fun NeedCard(
    title: String,
    body: String,
    footer: (@Composable () -> Unit)? = null,
    options: (@Composable () -> Unit)? = null,
    buttons: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = HuangerTheme.colors
    HuangerCard(Modifier.padding(top = 8.dp, bottom = 12.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(c.warnSolid, CircleShape))
                Text(title, style = NeedTitle, color = c.ink)
            }
            Text(body, Modifier.padding(top = 6.dp), style = CardBody, color = c.ink2)
            if (options != null) {
                Column(Modifier.padding(top = 14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { options() }
            }
            if (buttons != null) {
                Row(Modifier.padding(top = 14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
            }
            footer?.let { Box(Modifier.padding(top = 10.dp).fillMaxWidth(), contentAlignment = Alignment.Center) { it() } }
        }
    }
}

@Composable
private fun RowScope.CardButton(text: String, primary: Boolean = false, onClick: () -> Unit) {
    HuangerButton(
        text, onClick, Modifier.weight(1f),
        kind = if (primary) ButtonKind.Primary else ButtonKind.Tonal, size = ButtonSize.Medium,
    )
}

@Composable
private fun TextLink(text: String, onClick: () -> Unit) {
    Text(text, Modifier.clip(HuangerShapes.Pill).clickable(onClick = onClick).padding(4.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink3)
}

/** 导出到「下载/Huanger」的文件:小卡片,名字、大小和存放处;点了能看的在 App 里打开([FileViewer]),其余交给系统里能打开它的 App。 */
@Composable
private fun FileCards(files: List<SharedFile>) {
    val context = LocalContext.current
    val c = HuangerTheme.colors
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in files) {
            Row(
                Modifier.fillMaxWidth().cardSurface(c, HuangerShapes.Card).clip(HuangerShapes.Card)
                    .clickable(onClickLabel = stringResource(R.string.chat_open), role = Role.Button) { openShared(context, f) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(36.dp).background(c.neutralSoft, FileTileShape), contentAlignment = Alignment.Center) {
                    Icon(HuangerIcons.Doc, null, Modifier.size(20.dp), tint = c.ink)
                }
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = FileName, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${ChatViewModel.sizeLabel(f.size)} · ${f.savedAs.substringBeforeLast('/')}",
                        style = FileMeta, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                DirectionalIcon(HuangerIcons.Chevron, null, Modifier.size(HuangerSize.SmallIcon), tint = c.ink3)
            }
        }
    }
}

private fun openShared(context: Context, f: SharedFile) = FileViewer.open(context, Uri.parse(f.uri), f.name)

// ---------- 输入栏 ----------

/** 「＋」面板:关着、开着、正让给键盘(点了输入框:键盘升起来时面板跟着矮下去,键盘到位再关)。 */
private enum class Panel { Closed, Open, Yielding }

/**
 * 玻璃胶囊输入栏:左边「＋」,右边发送(没内容时灰);任务在跑时多一个停止,输入框的灰字提示插话会交给当前任务。
 * 「＋」点开的附件面板([attachPanel])在输入栏下面、占键盘那块位置,和键盘互换:开面板收键盘,
 * 再点「＋」(这时是 ×)或点输入框就收起面板、换成键盘;返回先收面板。待发的附件在输入栏上方一排([PendingTray])。
 */
@Composable
internal fun Composer(
    modifier: Modifier,
    text: String,
    onText: (String) -> Unit,
    mode: ComposerMode,
    hasHistory: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    /** 沙箱就绪、没有任务在跑时才有「＋」;点开是这块面板。 */
    attachPanel: (@Composable () -> Unit)? = null,
    attachments: List<PendingAttachment> = emptyList(),
    importing: Boolean = false,
    rejected: List<String> = emptyList(),
    overLimit: Int = 0,
    onRemove: (String) -> Unit = {},
    onDismissRejected: () -> Unit = {},
    /** 要随下一句话发出去的引用;有时输入框上方一张小条,× 去掉。 */
    quote: QuoteMessage.Quote? = null,
    onRemoveQuote: () -> Unit = {},
    editRequest: Int = 0,
    /** 输入栏后面那层内容的画面;为 null 时输入栏不做模糊、用不透明底。 */
    backdrop: GlassBackdrop? = null,
    reduceMotion: Boolean = false,
    /** 按住说话从这里开会话;null 时输入框只能打字。 */
    voice: VoiceSource? = null,
    /** 按住说话松开后识别出的字(不会是空的):调用方接上已有的字直接发出。 */
    onVoiceSend: (String) -> Unit = {},
    /** 「还不能语音输入」里的「去选」:到设置里选转文字。 */
    onPickSpeech: () -> Unit = {},
    /** 任务在跑时说的话交给谁:卡片顶上写「插话给『…』」。 */
    steerTarget: String? = null,
    /** 输入框上方的排队条(判断为另一件事的插话);没有排队时不占地方。 */
    queueTray: (@Composable () -> Unit)? = null,
    /** 按着说话时为 true:对话内容跟着虚化。 */
    onVoiceHolding: (Boolean) -> Unit = {},
    /** 按住说话中或松开后还在识别(顶栏晃儿换成「听你说」)。 */
    onVoiceListening: (Boolean) -> Unit = {},
    /** 推荐态（Figma 05/06）:输入栏下不铺页面底色,直接透出暖光窗影;内容由推荐页自己在输入框上方裁掉。 */
    clearBackground: Boolean = false,
    /** 附件面板开着时为 true:这时输入框区域的滑动留给面板,不拉 Tab。 */
    onPanelOpen: (Boolean) -> Unit = {},
) {
    val c = HuangerTheme.colors
    var fieldFocused by remember { mutableStateOf(false) }
    // 输入栏这一块不另铺颜色:首页透出暖光窗影,对话页胶囊周围就是页面底;对话流在上沿 11 处被裁掉(见对话流的 drawWithContent)
    val busy = mode == ComposerMode.Busy
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    var panel by rememberSaveable { mutableStateOf(Panel.Closed) }
    // 松开就发:和发送键一样先收起附件面板
    val vh = rememberVoiceHold(voice, onEdit = { spoken ->
        panel = Panel.Closed
        onText(HoldToTalk.join(text, spoken))
        field.requestFocus()
        keyboard?.show()
    }) { spoken -> panel = Panel.Closed; onVoiceSend(spoken) }
    val vState = voiceState(vh)
    // 业务页按住底栏晃儿跳过来的:手指还按着,接着在这里听
    val heldContext = LocalContext.current
    PickUpHeldVoice(vh) { Toast.makeText(heldContext, heldContext.getString(R.string.voice_unavailable_off), Toast.LENGTH_SHORT).show() }
    val voiceHolding = vh?.holding == true
    LaunchedEffect(voiceHolding) { onVoiceHolding(voiceHolding) }
    // 顶栏晃儿「听你说」:按着,或松开后还在识别
    val voiceListening = voiceHolding || voiceSending(vh, vState)
    LaunchedEffect(editRequest) {
        if (editRequest > 0) {
            panel = Panel.Closed
            field.requestFocus()
            keyboard?.show()
        }
    }
    // 面板和键盘一样高:记下见过的键盘高度(在导航栏之上的那段),没见过时用默认高度
    var keyboardPx by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(ime, nav, density) {
        snapshotFlow { ime.getBottom(density) - nav.getBottom(density) }.collect { if (it > keyboardPx) keyboardPx = it }
    }
    // 输入框聚焦时长按留给系统的选字、粘贴(悬浮、分体、实体键盘也一样);没聚焦时输入框上盖一层按住说话的手势
    val voiceGesture = vh != null && (!fieldFocused || voiceHolding)
    // 键盘从弹着到收起(返回键、键盘自己的收起键):输入框跟着失焦,又能按住说话。只看键盘的变化,实体键盘(从不弹出)不受影响
    LaunchedEffect(ime, density, vh != null) {
        if (vh == null) return@LaunchedEffect
        var wasUp = false
        snapshotFlow { ime.getBottom(density) > 0 }.collect { up ->
            if (wasUp && !up && fieldFocused) focus.clearFocus()
            wasUp = up
        }
    }
    // 输入框外面的字一变(说完填进来、点了示例),光标放到末尾,接着说或接着打都在后面
    var fieldValue by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    // 快速输入时外面传回来的常是前几次的旧字:认出是旧回声就不动输入框,不然刚打进去的字被吞(见 ComposerEcho)
    val echo = remember { ComposerEcho(text) }
    val shownValue = if (!echo.adopt(fieldValue.text, text)) fieldValue else TextFieldValue(text, TextRange(text.length))
    val micContext = LocalContext.current
    var micFeedback by remember { mutableIntStateOf(0) }
    val tapVoice = rememberComposerDictation(voice, shownValue, onValue = { value ->
        fieldValue = value
        echo.sent(value.text)
        onText(value.text)
    }, onStart = {
        vh?.abort()
        panel = Panel.Closed
        field.requestFocus()
        keyboard?.hide()
    })
    LaunchedEffect(voiceListening, tapVoice?.dictation?.listening) {
        onVoiceListening(voiceListening || tapVoice?.dictation?.listening == true)
    }
    val panelPx = with(density) {
        if (keyboardPx > 0) keyboardPx.coerceIn(PanelMin.roundToPx(), PanelMax.roundToPx()) else PanelDefault.roundToPx()
    }
    LaunchedEffect(attachPanel == null) { if (attachPanel == null) panel = Panel.Closed }
    LaunchedEffect(panel) { onPanelOpen(panel != Panel.Closed) }
    BackHandler(enabled = panel == Panel.Open) { panel = Panel.Closed }
    // 让给键盘:等键盘升到差不多面板高(没有键盘弹出来时最多等一会儿)再关
    LaunchedEffect(panel, panelPx) {
        if (panel != Panel.Yielding) return@LaunchedEffect
        withTimeoutOrNull(YIELD_MS) {
            snapshotFlow { ime.getBottom(density) - nav.getBottom(density) }.first { it >= panelPx * 9 / 10 }
        }
        panel = Panel.Closed
    }
    val togglePanel: () -> Unit = {
        if (panel == Panel.Open) {
            panel = Panel.Yielding
            field.requestFocus()
            keyboard?.show()
        } else {
            focus.clearFocus()
            keyboard?.hide()
            panel = Panel.Open
        }
    }
    val panelHeight = androidx.compose.animation.core.animateIntAsState(
        targetValue = if (panel != Panel.Closed && attachPanel != null) panelPx else 0,
        animationSpec = if (reduceMotion) snap() else tween(260,
            easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "attachment-panel-height",
    )
    val turn = animateFloatAsState(if (panel == Panel.Open) 45f else 0f, if (reduceMotion) snap() else tween(260), label = "plus")
    Box(
        modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            // 上 11 = 输入栏和对话视口之间的安全距离(衬底的上沿)
            .padding(start = 12.dp, end = 12.dp, top = ComposerSafeGap, bottom = 6.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            queueTray?.invoke()
            quote?.let { QuoteChip(it, onRemoveQuote, Modifier.padding(bottom = 6.dp)) }
            if (attachments.isNotEmpty()) PendingTray(attachments, onRemove, Modifier.padding(bottom = 2.dp))
            if (importing || rejected.isNotEmpty() || overLimit > 0) {
                Column(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (importing) Text(AttachCopy.IMPORTING, style = HuangerType.Caption, color = c.ink3)
                    if (rejected.isNotEmpty() || overLimit > 0) {
                        val why = listOfNotNull(
                            rejected.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.chat_attach_rejected, it.joinToString(stringResource(R.string.list_sep))) },
                            overLimit.takeIf { it > 0 }?.let(AttachCopy::overLimit),
                        ).joinToString("\n")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(why, Modifier.weight(1f), style = HuangerType.Caption, color = c.warn)
                            TextLink(stringResource(R.string.ok_got_it), onDismissRejected)
                        }
                    }
                }
            }
            if (vh != null) {
                val title = if (busy && !steerTarget.isNullOrBlank()) stringResource(R.string.voice_steer_to, steerTarget)
                else stringResource(R.string.voice_listening)
                VoiceFloat(vh, vState, title, backdrop, reduceMotion)
            }
            Box(Modifier.fillMaxWidth()) {
            // 首页对话只有一条输入栏:语音文字输入栏 VoiceInputBar(母版 4545:7980),推荐态、空态、对话态、带卡片时都一样
            val converting = voiceSending(vh, vState)
            val ctx = LocalContext.current
            val offHint = stringResource(R.string.voice_unavailable_off)
            VoiceInputBar(
                Modifier.keepsKeyboard(),
                // 应用商店精简包没有语音输入:灰字只说打字,不提「按住说话」;等你回答时换成回答态的灰字(0.7.3.1)
                hint = ChatCopy.composerHint(mode, store = ai.xianhuang.agent.BuildConfig.STORE),
                showHint = VoiceInputBarSpec.showsHint(text, fieldFocused, converting),
                onPlus = attachPanel?.let { togglePanel },
                plusLabel = if (panel == Panel.Open) AttachCopy.CLOSE else AttachCopy.ADD,
                plusEnabled = !importing,
                plusRotation = 0f,
                plusRotationProvider = { turn.value },
                // 单点只听写到草稿；长按仍走原来的发送/取消/编辑手势和动效。
                micGesture = if (vh != null) Modifier.holdToTalk(vh,
                    beforeHold = { tapVoice?.cancel() },
                ) {
                    MicVibration.click(micContext)
                    micFeedback++
                    tapVoice?.begin()
                }
                    else Modifier.pointerInput(Unit) {
                        detectTapGestures(onTap = { Toast.makeText(ctx, offHint, Toast.LENGTH_SHORT).show() },
                            onLongPress = { Toast.makeText(ctx, offHint, Toast.LENGTH_SHORT).show() })
                    },
                busy = busy,
                canSend = AttachTray.canSend(text, attachments, importing),
                stopLabel = stringResource(R.string.chat_stop),
                sendLabel = stringResource(R.string.chat_send),
                onStop = onStop,
                onSend = { tapVoice?.cancel(); panel = Panel.Closed; echo.reset(); onSend() },
                micListening = tapVoice?.dictation?.listening == true,
                micLevel = { tapVoice?.dictation?.level ?: 0f },
                micFeedback = micFeedback,
            ) {
                // 松开后等识别结果：编辑只填草稿，发送识别完发出；已有的字先藏起来
                BasicTextField(
                    shownValue,
                    { v ->
                        // 只有字变了(自己打字、删字)才停单点听写;拿焦点后输入法回传的光标/组合区不算,否则后面听到的字都丢了
                        if (v.text != text) tapVoice?.cancel()
                        fieldValue = v
                        if (v.text != text) { echo.sent(v.text); onText(v.text) }
                    },
                    Modifier.fillMaxWidth().testTag("composer-field").focusRequester(field)
                        // 在输入框里拖光标、拖选区、长按选字时不拉左右抽屉(0.7.3.3,见 ChatSwipeGuard)
                        .chatSwipeExempt()
                        .alpha(if (converting) 0f else 1f)
                        // 面板开着时点输入框:面板让给键盘
                        .onFocusChanged {
                            fieldFocused = it.isFocused
                            if (it.isFocused && panel == Panel.Open) panel = Panel.Yielding
                        },
                    textStyle = HomeComposer.Hint.copy(color = HomeComposer.palette().hint),
                    cursorBrush = SolidColor(c.accent),
                    maxLines = 5,
                )
                if (converting && vh != null) VoiceSending(vh.waitingDestination, Modifier.align(Alignment.CenterStart))
                // 没聚焦时输入框上盖一层:点一下打字,按住说话;聚焦后长按留给系统选字,按住说话用左边的话筒
                if (voiceGesture && vh != null) {
                    Box(Modifier.matchParentSize().testTag(COMPOSER_HOLD)
                        .holdToTalk(vh, beforeHold = { tapVoice?.cancel() }) {
                            tapVoice?.cancel()
                            field.requestFocus()
                            keyboard?.show()
                        })
                }
            }
            if (vh != null) VoiceBarCover(vh, vState, reduceMotion, Modifier.matchParentSize())
            }
            if (vh != null) VoiceSheetHost(vh, onPickSpeech)
            if (tapVoice != null) {
                InlineVoiceNotice(tapVoice)
                VoiceSheetHost(tapVoice.sheet, onDismiss = { tapVoice.sheet = null }, onPickSpeech = onPickSpeech)
            }
            // 面板没打开过就不放内容(0.7.2.7):相册权限等到用户点「＋」才要,不在进对话页时弹
            if (attachPanel != null && (panel != Panel.Closed || panelHeight.value > 0)) {
                // 收起动画结束前保留内容；键盘占用的高度实时扣除，避免双份留白。
                Box(
                    Modifier.fillMaxWidth().clipToBounds().layout { m, cons ->
                        val keyboardNow = (ime.getBottom(this) - nav.getBottom(this)).coerceAtLeast(0)
                        val shown = (panelHeight.value - keyboardNow).coerceAtLeast(0)
                        val p = m.measure(Constraints.fixed(cons.maxWidth, panelPx))
                        layout(cons.maxWidth, shown) { p.place(0, 0) }
                    },
                ) {
                    Box(Modifier.fillMaxSize().padding(top = 4.dp)) { attachPanel() }
                }
            }
        }
    }
}

/** 面板高度:没见过键盘时的默认值,以及跟着键盘时的上下限。 */
private val PanelDefault = 320.dp
private val PanelMin = 280.dp
private val PanelMax = 420.dp
/** 让给键盘时最多等这么久(毫秒)。 */
private const val YIELD_MS = 700L

/** 输入栏右边两个键的测试标签(Compose 测试用;位置固定见 [Composer])。 */
internal const val COMPOSER_SEND = "composer-send"
internal const val COMPOSER_STOP = "composer-stop"
/** 没聚焦时盖在输入框那一块上的「点一下打字、按住说话」手势层。 */
internal const val COMPOSER_HOLD = "composer-hold"

/** 竖线的位置(从左边算起);步骤点、转圈的中心都在这条线上。 */
private val StepRail = 8.dp
/**
 * 输入栏胶囊上沿和对话视口下沿之间的安全距离:这一条以上是对话流,以下到胶囊只露页面底色(衬底)。
 * 05/06 定稿视口下沿 664 → 输入框顶 675 = 11;08 四张(2026-11-12 拉取)视口下沿到输入框顶分别是
 * 8 / 10.4 / 62.4 / 12.4,不一致,统一用 11。
 */
internal val ComposerSafeGap = 11.dp

private val FileTileShape = RoundedCornerShape(10.dp)
private val EmptyLead = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
private val ExampleText = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
private val BubbleText = TextStyle(fontSize = 15.5.sp, lineHeight = 22.5.sp)
/** 回答(含留在正文里的过程文字):信息流正文 [ChatText.Feed]。 */
private val AnswerText = ChatText.Feed
private val NowText = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
private val ClockText = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp, fontFeatureSettings = "tnum")
private val StepText = TextStyle(fontSize = 14.sp, lineHeight = 19.sp)
private val StepCurrentText = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
private val NoteText = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp)
private val DoneText = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
private val NeedTitle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
private val CardBody = TextStyle(fontSize = 14.sp, lineHeight = 21.5.sp)
private val PillText = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
private val FileName = TextStyle(fontSize = 14.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
private val FileMeta = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp)


/**
 * 花钱的操作要你同意:决策卡的确认变体([ConfirmChoice])。[title] 是「要你同意：<动作>」,[body] 是内容,
 * 底下一行是「花钱的操作每次都要你同意。」。[key] 防旧卡:提交时带回去,选择也按它记。
 */
@Composable
internal fun ConfirmDecision(
    title: String, body: String, key: Int, taskName: String?,
    approve: (Int) -> Unit, decline: (Int) -> Unit, note: String? = null, onPause: (() -> Unit)? = null,
    /** 给了(不花钱的删除,见 ExchangeStatus.NeedsConfirmation.taskWide)就多一项「本次任务内都允许」。 */
    approveForTask: ((Int) -> Unit)? = null,
) {
    val options = ConfirmChoice.options(stringResource(R.string.chat_allow_once), stringResource(R.string.chat_refuse),
        approveForTask?.let { stringResource(R.string.confirm_allow_task) })
    DecisionCard(listOf(DecisionItem(
        kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose)),
        question = title,
        detail = body,
        options = options,
        onPick = { picked ->
            when (ConfirmChoice.choice(options, picked)) {
                ai.xianhuang.agent.core.action.ConfirmChoice.Once -> approve(key)
                ai.xianhuang.agent.core.action.ConfirmChoice.Task -> approveForTask?.invoke(key) ?: approve(key)
                ai.xianhuang.agent.core.action.ConfirmChoice.Deny -> decline(key)
                null -> Unit
            }
        },
        onFree = {},
        onPause = onPause,
        freeForm = false,
        note = note ?: ConfirmationCopy.NOTE,
        stateKey = "confirm-$key",
    )), Modifier.testTag("confirm-decision"))
}

/**
 * 任务在跑时来了一件新事、已排到当前任务之后:「09 · 决策卡」单选,先选再「提交决定」。
 * 「做完当前再做(推荐)」在前、「停掉当前去做这个」在后,去向见 [SwitchChoice](和原来两个按钮一样调 resolveSwitch)。
 * 只认这两个去向,不给「其他」和备注;「稍后」只收起卡片,不选就照排队做。
 */
@Composable
internal fun SwitchCard(ask: RelationAsk, onPick: (Boolean) -> Unit, taskName: String? = null) {
    val options = SwitchChoice.options(
        stringResource(R.string.chat_option_recommended, stringResource(R.string.route_switch_later)),
        stringResource(R.string.route_switch_stop),
    )
    DecisionCard(listOf(DecisionItem(
        kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose)),
        question = stringResource(R.string.route_switch_title),
        detail = "「${ChatCopy.plainTitle(ask.text).ifEmpty { ask.text }}」",
        options = options,
        onPick = { picked -> SwitchChoice.stopCurrent(options, picked)?.let(onPick) },
        onFree = {},
        freeForm = false,
        note = stringResource(R.string.route_switch_note),
        stateKey = "switch-${ask.id}",
    )), Modifier.testTag("switch-ask"))
}

/** 上滑提示:窗口要连续拿着焦点这么久才放(盖过启动画面和首启的各种对话框)。 */
private const val HINT_SETTLE_MS = 1500L
/** 提示本身最长的时长(两下冒头 + 间隔),超了就当放完。 */
private const val HINT_TOTAL_MS = 6000L

/**
 * 先问用户关卡(ADR 0030)的确认卡:「09 · 决策卡」确认变体(和花钱确认同一种:没有「其他」「稍后」「备注」)。
 * [prompt] 第一行是标题、其余是说明;三项依次「允许这一次」(标推荐)、「以后都允许〈类别〉」、「不允许」,提交的是原来的选项字;
 * 只有「允许这一次 / 不允许」两项的(清数据、停用 App、打电话……)不标推荐([AskFirstChoiceCopy.shown])。
 */
/** 决策卡上的「暂停」(0.7.1.2):只给你在 App 里发起、有人在场的任务;定时、远程、无人值守的不放这个按钮。 */
private fun pauseAction(vm: ChatViewModel): (() -> Unit)? = if (vm.canPause()) vm::pause else null

@Composable
internal fun AskFirstDecision(
    prompt: String, options: List<String>, taskName: String?, onPick: (String) -> Unit, onPause: (() -> Unit)? = null,
) {
    val (title, detail) = AskFirstChoiceCopy.split(prompt)
    // 单个任务询问的 App(ADR 0063):只有同意 / 不同意两项,都不标推荐,说明行写「只对这一个任务有效」
    val appAsk = AskFirstChoiceCopy.isAppAsk(options, stringResource(R.string.askfirst_app_agree), stringResource(R.string.askfirst_app_decline))
    val shown = if (appAsk) options else AskFirstChoiceCopy.shown(options) { stringResource(R.string.chat_option_recommended, it) }
    DecisionCard(listOf(DecisionItem(
        kind = DecisionCardCopy.kind(stringResource(R.string.decision_kind), taskName, stringResource(R.string.decision_choose)),
        question = title,
        detail = detail,
        options = shown,
        onPick = { picked -> AskFirstChoiceCopy.answer(options, shown, picked)?.let(onPick) },
        onFree = {},
        onPause = onPause,
        freeForm = false,
        // 验证卡(0.7.1.2)的三项是「填写验证码 / 本次读短信 / 以后都读短信」,说明换成验证卡自己的
        note = when {
            appAsk -> R.string.askfirst_app_note
            options.firstOrNull()?.trim() == stringResource(R.string.verify_card_fill) -> R.string.verify_card_note
            AskFirstChoiceCopy.offersAlways(options) -> R.string.askfirst_note
            else -> null
        }?.let { stringResource(it) },
        stateKey = "askfirst-$prompt",
    )), Modifier.testTag("askfirst-decision"))
}

/** 能先看一眼下一个的迭代器(把换任务卡按时刻插进对话行之间用)。 */
private class PeekIterator<T : Any>(private val it: Iterator<T>) : Iterator<T> {
    private var head: T? = null
    fun peek(): T? { if (head == null && it.hasNext()) head = it.next(); return head }
    override fun hasNext(): Boolean = peek() != null
    override fun next(): T = (peek() ?: throw NoSuchElementException()).also { head = null }
}

/** 在自己这一层组合里现读 [read](例如每帧变的 Tab 高度),变化只让这一小块重组。 */
@Composable
private fun ReadNow(read: () -> Int, content: @Composable (Int) -> Unit) = content(read())


/**
 * 吊顶画的那一轮;结束了、界面没跟到步骤([WorkPanel.needsRecordedSteps])时,读这一组的运行记录补上最近几步([WorkPanel.recordedRows])。
 * 读盘在 IO 线程,读到之前先画原样;读不到(记录已清掉、别的设备同步来的)就一直是原样。
 */
@Composable
private fun rememberRecordedSteps(g: WorkPanel.Group): Exchange {
    val ex = g.shown
    if (!WorkPanel.needsRecordedSteps(ex)) return ex
    val context = LocalContext.current
    val rows by produceState<List<StepRow>>(emptyList(), g.records, ex.runId) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val store = ai.xianhuang.agent.record.RunStore(context)
                val ids = g.records.ifEmpty { listOfNotNull(ex.recordedRun) }.distinct()
                WorkPanel.recordedRows(ids.map { RunTimelineViewModel.steps(store.events(it)) })
            }.getOrDefault(emptyList())
        }
    }
    return if (rows.isEmpty()) ex else ex.copy(steps = rows, lastStep = maxOf(ex.lastStep, rows.last().step))
}

/** 应用商店精简包每条回答下的显式 AI 生成标识。 */
internal const val AI_GENERATED_LABEL = "内容由 AI 生成，仅供参考"
internal const val AI_GENERATED_HEAD = "人工智能生成合成"
