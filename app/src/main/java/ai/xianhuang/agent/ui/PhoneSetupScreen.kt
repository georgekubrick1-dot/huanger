package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import androidx.compose.ui.res.stringResource
import ai.xianhuang.agent.ui.components.keepsKeyboard
import ai.xianhuang.agent.about.Diagnostics
import ai.xianhuang.agent.about.DiagnosticsCollector
import ai.xianhuang.agent.about.setupInputs
import ai.xianhuang.agent.account.ClientTelemetry
import ai.xianhuang.agent.account.ClientTelemetry.Action
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import ai.xianhuang.agent.core.shell.BuiltinShellFailure
import ai.xianhuang.agent.core.shell.BuiltinShellFix
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.HelperRestart
import ai.xianhuang.agent.core.shell.PairingCode
import ai.xianhuang.agent.core.shell.PairingNotifyIssue
import ai.xianhuang.agent.core.shell.PhoneSetupFlow
import ai.xianhuang.agent.core.shell.SetupPhase
import ai.xianhuang.agent.core.shell.SetupStep
import ai.xianhuang.agent.core.shell.SetupView
import ai.xianhuang.agent.core.shell.StepMark
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.cap.phone.setup.DeveloperSettings
import ai.xianhuang.agent.cap.phone.setup.HonorSystem
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.TopBar
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.components.TileTone
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.cardSurface
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.ProgressDots
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.ui.theme.HuangerShapes
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 用户确认做好的几步,转屏、进后台后还在。 */
private val StepSetSaver = Saver<Set<SetupStep>, String>(
    save = { set -> set.joinToString(",") { it.name } },
    restore = { s -> s.split(',').mapNotNull { n -> SetupStep.entries.firstOrNull { it.name == n } }.toSet() },
)

/** 荣耀要留在系统无线调试页完成配对,离开 USB/无线步骤前就备好读码和通知。 */
internal fun SetupStep?.watchesPairingOnLeave(honor: Boolean): Boolean =
    this == SetupStep.PairingCode || (honor && (this == SetupStep.UsbDebugging || this == SetupStep.WirelessDebugging))

internal fun openPhoneSetupStep(step: SetupStep, honor: Boolean, beginPairing: () -> Unit, onFix: (Fix) -> Unit) {
    if (step.watchesPairingOnLeave(honor)) beginPairing()
    when (step) {
        SetupStep.DeveloperOptions -> onFix(Fix.OpenAboutPhone)
        SetupStep.UsbDebugging -> onFix(Fix.OpenUsbDebugging)
        SetupStep.Accessibility -> onFix(Fix.OpenAccessibility)
        SetupStep.WirelessDebugging -> onFix(Fix.OpenDeveloperOptions)
        SetupStep.PairingCode -> onFix(Fix.OpenWirelessDebugging)
        SetupStep.Connect -> Unit
    }
}

/**
 * 「设置手机操作」引导页:接上实时状态。每一步按系统开关自动打勾,读不到或读不准时用户点「我已经打开了,下一步」;
 * 点清单里前面的某一步可以回去重做。停在配对一步时开始找配对窗口:无障碍开着就由 Huanger 自己读配对码,否则发带输入框的通知。
 * [repair] 是从设置页「重新配对」进来的。
 */
@Composable
fun PhoneSetupScreen(status: SystemStatus, repair: Boolean, onFix: (Fix) -> Unit, onboarding: Boolean = false, onClose: () -> Unit) =
    SetupLook { ai.xianhuang.agent.ui.xh.XhPage { PhoneSetupBody(status, repair, onFix, onboarding, onClose) } }

/** [PhoneSetupScreen] 的内容;外面套了上手页的暖色([SetupLook])。 */
@Composable
private fun PhoneSetupBody(status: SystemStatus, repair: Boolean, onFix: (Fix) -> Unit, onboarding: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val phone = remember { PhoneServices.of(context) }
    fun track(action: Action) = ClientTelemetry.action(context, action)
    var localTcp by rememberSaveable { mutableStateOf(false) }
    var wirelessSelected by rememberSaveable { mutableStateOf(false) }
    if (status.sdkInt < 31 || (status.helperRestart == HelperRestart.LocalTcp && !wirelessSelected) || localTcp) {
        LocalTcpSetup(status, onFix, { track(Action.SetupClose); onClose() }, onWireless = if (status.sdkInt >= 31) ({
            track(Action.SetupUseWireless)
            phone.pairing.scope.launch {
                phone.pairing.end()
                phone.recovery.unpair()
                localTcp = false
                wirelessSelected = true
            }
        }) else null) { port ->
            track(Action.SetupConnectLocal)
            phone.pairing.scope.launch {
                phone.pairing.end()
                phone.sharedShell.reconnect()
                phone.shellManager.connectLocalTcp(port)
            }
        }
        return
    }
    val pairing = phone.pairing
    val discovery by phone.shellControl.pairingDiscovery.collectAsState()
    val scanning by phone.shellManager.scanningPorts.collectAsState()
    val shell = status.builtinShell
    var repairStarted by rememberSaveable { mutableStateOf(false) }
    if (repair && !repairStarted) { repairStarted = true; pairing.startRepair() }
    val repairing by pairing.repairing.collectAsState()
    var confirmed by rememberSaveable(stateSaver = StepSetSaver) { mutableStateOf(emptySet<SetupStep>()) }
    var revisit by rememberSaveable { mutableStateOf<SetupStep?>(null) }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    var accessibilityPassed by rememberSaveable { mutableStateOf(false) }

    var diagnosticsOpen by rememberSaveable { mutableStateOf(false) }
    var usbAsked by rememberSaveable { mutableStateOf(false) }
    var stalledMs by remember { mutableLongStateOf(0L) }

    // 点「我已经打开了」时当场再读一次无线调试开关(不只等系统通知变化):读到关着就不打勾,留在这一步说还没检测到。
    // 当场读到的值只用到系统状态下一次变化为止
    var wirelessReadNow by remember(status.wirelessDebugging) { mutableStateOf<Boolean?>(null) }
    val inputs = status.setupInputs(discovery, repairing, accessibilityPassed, confirmed, revisit, stalledMs, usbAsked)
        .let { i -> wirelessReadNow?.let { i.copy(wirelessDebugging = it) } ?: i }
    val view = PhoneSetupFlow.view(inputs)
    // 停在同一处没有进展时计时,换了地方从头算;到了时限就不用再数
    val stallPoint = PhoneSetupFlow.stallPoint(view)
    LaunchedEffect(stallPoint) {
        stalledMs = 0L
        if (stallPoint == null) return@LaunchedEffect
        val start = SystemClock.elapsedRealtime()
        while (stalledMs < PhoneSetupFlow.STALL_MS) {
            delay(1_000L)
            stalledMs = SystemClock.elapsedRealtime() - start
        }
    }
    // 自定义端口出现过就留着，不因为又开始连接而收回
    LaunchedEffect(view.usbFallback) { if (view.usbFallback) usbAsked = true }
    // 回去重做的那一步:读到它从关着变成开着,就自动回到原来的步骤,不用再点
    val revisitDetected = revisit?.let { PhoneSetupFlow.detected(it, inputs) }
    var revisitSawOff by rememberSaveable(revisit) { mutableStateOf(false) }
    LaunchedEffect(revisit, revisitDetected) {
        if (revisitDetected == false) revisitSawOff = true
        else if (revisitDetected == true && revisitSawOff) revisit = null
    }
    // 开始连接或已经成功:以助手为准,不再停在回头的那一步
    LaunchedEffect(view.phase) { if (view.phase == SetupPhase.Working || view.phase == SetupPhase.Success) revisit = null }
    // 到了配对一步:开始找配对窗口;通知没允许就在这时请求(配对码要填在通知里)。
    // 「配对」通知被关掉要去系统设置里开,不自动跳过去,页面上给按钮
    LaunchedEffect(view.current) {
        if (view.current == SetupStep.PairingCode) pairing.begin()
    }
    // 手动切去系统设置也要备好读码/通知;荣耀可能在 USB/无线步骤就一路留在系统页。
    // begin 幂等且只延长现有的 10 分钟时限;关闭引导仍由 close 撤掉,配好后 coordinator 自行结束。
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (view.current.watchesPairingOnLeave(HonorSystem.isHonor)) pairing.begin()
    }
    // 走到配对一步后无障碍被系统断开:不退回无障碍一步,
    // 留在配对一步、改说在通知里填(先过横幅通知关卡);又连上了照样自己读
    LaunchedEffect(view.current) {
        if (view.current == SetupStep.PairingCode) accessibilityPassed = true
    }
    val notificationsOff = view.notifyIssue == PairingNotifyIssue.NotificationsOff
    // 走到配对一步自己要一次通知权限:只弹系统的权限框。用户拒了、系统不肯再弹都留在这一页(下面有「允许通知」按钮),不跳系统设置页
    LaunchedEffect(notificationsOff) {
        if (notificationsOff && !askedNotifications) {
            askedNotifications = true
            onFix(Fix.AskNotifications)
        }
    }
    LaunchedEffect(view.phase) { if (view.phase == SetupPhase.Success) phone.setupPrompt.clear() }
    // 没配好就不设置了:撤掉配对通知、不再找配对窗口(填码通知一到配对一步就放进通知栏,不撤会挂着;end 也结束重新配对)。
    // 正在配对、连接时让它做完,配好了留着「配对成功」
    val close = {
        track(Action.SetupClose)
        if (view.phase == SetupPhase.Guide || view.phase == SetupPhase.Failed) pairing.end() else pairing.cancelRepair()
        onClose()
    }
    BackHandler(onBack = close)
    PhoneSetupContent(
        view = view,
        onStepAction = { step -> openPhoneSetupStep(step, HonorSystem.isHonor, pairing::begin, onFix) },
        onFailureFix = { fix ->
            when (fix) {
                BuiltinShellFix.Retry -> onFix(Fix.RetryPhoneHelper)
                BuiltinShellFix.RePair -> { pairing.begin(); onFix(Fix.OpenWirelessDebugging) }
                BuiltinShellFix.OpenWifi -> onFix(Fix.OpenWifi)
                BuiltinShellFix.OpenWirelessDebugging -> onFix(Fix.OpenWirelessDebugging)
                BuiltinShellFix.RunUsbCommand -> { pairing.end(); localTcp = true }
            }
        },
        onAllowNotifications = { onFix(Fix.AllowNotifications) },
        onOpenPairingChannel = { onFix(Fix.OpenPairingChannel) },
        headsUpLowered = status.notificationsAllowed && (status.attentionLowered || status.resultLowered),
        onOpenHeadsUp = { onFix(if (status.attentionLowered) Fix.OpenAttentionChannel else Fix.OpenResultChannel) },
        onConfirmStep = { step ->
            track(Action.SetupConfirmStep)
            if (step == SetupStep.WirelessDebugging) wirelessReadNow = runCatching { DeveloperSettings.wirelessDebugging(context.contentResolver) }.getOrNull()
            confirmed = confirmed + step; revisit = null
        },
        onSubmit = { code, port -> track(Action.SetupSubmitPairing); pairing.submit(code, port) },
        onClose = close,
        onAppInfo = { onFix(Fix.OpenAppInfo) },
        onRevisit = { step -> track(Action.SetupRevisitStep); revisit = step },
        onboarding = onboarding,
        onDiagnostics = { track(Action.SetupDiagnostics); diagnosticsOpen = true },
        scanning = scanning,
        onConnectPort = { port ->
            track(Action.SetupConnectPort)
            phone.pairing.scope.launch {
                phone.sharedShell.reconnect()
                phone.shellManager.connectWithPort(port)
            }
        },
        onLocalTcp = { track(Action.SetupUseLocalTcp); phone.pairing.end(); localTcp = true },
        onAskUsb = { track(Action.SetupShowUsb); usbAsked = true },
    )
    // 各步骤都能导出诊断信息用于反馈:使用引导页当前输入,包含用户确认过的步骤
    if (diagnosticsOpen) {
        DiagnosticsSheet(load = { Diagnostics.render(DiagnosticsCollector.collect(context, status, inputs)) }, onDismiss = { diagnosticsOpen = false })
    }
}

/** 已激活本机 TCP 的独立流程;没有无线配对或外部 helper 启动命令。 */
@Composable
internal fun LocalTcpSetup(status: SystemStatus, onFix: (Fix) -> Unit, onClose: () -> Unit, onWireless: (() -> Unit)?, onConnect: (Int) -> Unit) {
    var port by rememberSaveable { mutableStateOf("5555") }
    var invalid by remember { mutableStateOf(false) }
    val connecting = status.builtinShell == BuiltinShellStatus.Connecting
    PageScaffold(stringResource(R.string.phone_local_tcp_title), onClose) {
        GroupCard {
            Column(Modifier.padding(16.dp).testTag("setup-local-tcp")) {
                Text(stringResource(R.string.phone_local_tcp_body), style = HuangerType.Body)
                OutlinedTextField(
                    port, { port = ConnectPortInput.digits(it); invalid = false }, Modifier.fillMaxWidth().padding(top = 10.dp).testTag("setup-local-tcp-port"),
                    label = { Text(stringResource(R.string.phone_local_tcp_port)) },
                    singleLine = true, isError = invalid, enabled = !connecting,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (invalid) Text(PhoneSetupCopy.PORT_OUT_OF_RANGE, color = HuangerTheme.colors.bad)
                if (connecting) WorkingLine(false)
                else if (status.builtinShell == BuiltinShellStatus.Running)
                    Text(stringResource(R.string.phone_local_tcp_ready), color = HuangerTheme.colors.ok)
                else if (status.builtinShell is BuiltinShellStatus.Failed)
                    Text(stringResource(R.string.phone_local_tcp_rejected), color = HuangerTheme.colors.bad)
                if (!connecting) PillButton(stringResource(R.string.phone_local_tcp_connect), primary = true, tag = "setup-local-tcp-connect") {
                    val parsed = ConnectPortInput.parse(port)
                    invalid = parsed == null
                    if (parsed != null) onConnect(parsed)
                }
                if (status.accessibility != AccessibilityState.On)
                    PillButton(stringResource(R.string.settings_a11y), primary = false) { onFix(Fix.OpenAccessibility) }
            }
        }
        FooterNote(stringResource(R.string.phone_local_tcp_note))
        onWireless?.let { PillButton(stringResource(R.string.phone_local_tcp_use_wireless), primary = false, tag = "setup-use-wireless", onClick = it) }
        HuangerButton(stringResource(R.string.done), onClose, Modifier.fillMaxWidth())
    }
}

/**
 * 不带状态的引导页,便于测试。步骤是一张编号清单:做完的打勾,当前一步亮起并带按钮,后面的变灰。
 * 读开关的几步都有 [onConfirmStep](「我已经打开了,下一步」);做完的步骤可以点,[onRevisit] 回去重做,传 null 是回到原来的步骤。
 * [onboarding] 为真时是首次上手的最后一步,底部多一排分页点。[onSubmit] 收到的码已经校验过是 6 位数字。
 * 配对一步通知发不出来时([SetupView.needsNotifications]),先修通知是主按钮:[onAllowNotifications] 或 [onOpenPairingChannel]。
 * [onDiagnostics] 不为空时底部总有「复制诊断信息」,失败时出错的那一步里也有一个。
 * 除了成功,哪个阶段底部都有「稍后再说」,返回也总能离开:不把用户困在这一页。
 * [scanning] 为真时连接一步说明正在本机找端口;连不上时 [onConnectPort] 收用户填的无线调试端口(已校验 1–65535)。
 * 无线调试步骤的自定义 TLS 端口由 [onConnectPort] 提供，[onAskUsb] 只展开端口输入。
 * [usbCommand] 和 [onCopyUsbCommand] 仅保留源码兼容，不展示或执行电脑启动命令。
 * [SetupPhase.Unavailable] 时这个环境设置不了手机操作:只有一张说明卡片和「知道了」,不列步骤。
 */
@Composable
fun PhoneSetupContent(
    view: SetupView,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (code: String, port: Int?) -> Unit,
    onClose: () -> Unit,
    headsUpLowered: Boolean = false,
    onOpenHeadsUp: () -> Unit = {},
    onAppInfo: () -> Unit = {},
    onRevisit: (SetupStep?) -> Unit = {},
    onboarding: Boolean = false,
    onOpenPairingChannel: () -> Unit = {},
    onDiagnostics: (() -> Unit)? = null,
    scanning: Boolean = false,
    onConnectPort: ((Int) -> Unit)? = null,
    onLocalTcp: (() -> Unit)? = null,
    usbCommand: String? = null,
    onAskUsb: () -> Unit = {},
    onCopyUsbCommand: () -> Unit = {},
) = ai.xianhuang.agent.ui.xh.XhPage {
    val canRevisit = view.phase == SetupPhase.Guide || view.phase == SetupPhase.Failed
    fun revisitable(step: SetupStep) = canRevisit && step != view.current && step in PhoneSetupFlow.REVISITABLE &&
        view.marks.getValue(step) in setOf(StepMark.Done, StepMark.Skipped, StepMark.Failed)
    val c = HuangerTheme.colors
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
            TopBar(PhoneSetupCopy.BAR_TITLE, HuangerIcons.Back, onClose, stringResource(R.string.back))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                if (view.phase == SetupPhase.Unavailable) {
                    // 这个环境没有能起助手的路:只说明,不列走不通的步骤
                    GroupCard {
                        Column(Modifier.padding(16.dp).testTag("setup-unavailable")) {
                            Text(PhoneSetupCopy.UNAVAILABLE, style = HuangerType.Body, fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(
                                PhoneSetupCopy.UNAVAILABLE_REASON, Modifier.padding(top = 8.dp),
                                fontSize = 14.5.sp, lineHeight = 23.sp, color = c.ink2,
                            )
                        }
                    }
                } else {
                    if (view.phase == SetupPhase.Success) {
                        Text(
                            PhoneSetupCopy.SUCCESS_LINE, Modifier.padding(top = 4.dp, bottom = 16.dp).testTag("setup-success"),
                            style = ai.xianhuang.agent.ui.xh.XhType.Title14, color = c.ok,
                        )
                    } else {
                        Text(
                            PhoneSetupCopy.INTRO, Modifier.padding(top = 4.dp, bottom = 16.dp),
                            fontSize = 14.5.sp, lineHeight = 23.sp, color = c.ink2,
                        )
                    }
                    GroupCard {
                        SetupStep.entries.forEach { step ->
                            StepRow(
                                step, view.marks.getValue(step), current = step == view.current, first = step.ordinal == 0,
                                onClick = if (revisitable(step)) ({ onRevisit(step) }) else null,
                            ) {
                                if (step == view.current) CurrentStepBody(
                                    step, view, onStepAction, onFailureFix, onAllowNotifications, onOpenPairingChannel, headsUpLowered, onOpenHeadsUp,
                                    onConfirmStep, onSubmit, onAppInfo, onRevisit, onDiagnostics, onConnectPort,
                                )
                                val working = step == SetupStep.Connect && view.phase == SetupPhase.Working
                                if (working) WorkingLine(scanning)
                                if (onConnectPort != null && (step == view.current || working)) {
                                    if (view.usbFallback) {
                                        onConnectPort?.let { ConnectPort(it) }
                                    }
                                    else if (step == SetupStep.WirelessDebugging) LinkText(PhoneSetupCopy.USB_ASK, "setup-usb-ask", onAskUsb)
                                }
                                // 这台手机多半没有无线调试:替代办法就放在这一步里,不用翻到页底找
                                if (step == SetupStep.WirelessDebugging && step == view.current && view.wirelessUnavailable) {
                                    onLocalTcp?.let { PillButton(stringResource(R.string.phone_local_tcp_title), primary = false, tag = "setup-wireless-local-tcp", onClick = it) }
                                }
                            }
                        }
                    }
                    if (SetupStep.entries.any(::revisitable)) FooterNote(PhoneSetupCopy.REVISIT_NOTE)
                    if (view.phase != SetupPhase.Success) FooterNote(PhoneSetupCopy.SKIP_NOTE)
                }
                onLocalTcp?.let { LinkText(stringResource(R.string.phone_local_tcp_title), "setup-open-local-tcp", it) }
            }
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                if (view.phase == SetupPhase.Success) {
                    Text(
                        PhoneSetupCopy.successNote(view.restart), Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        style = HuangerType.Caption, color = c.ink3, textAlign = TextAlign.Center,
                    )
                }
                when (view.phase) {
                    SetupPhase.Success -> HuangerButton(
                        if (onboarding) PhoneSetupCopy.START_USING else PhoneSetupCopy.SUCCESS_DONE, onClose,
                        Modifier.fillMaxWidth().testTag("setup-done"),
                    )
                    SetupPhase.Unavailable -> HuangerButton(stringResource(R.string.ok_got_it), onClose, Modifier.fillMaxWidth().testTag("setup-got-it"))
                    // 正在连接、连不上时也能先离开,之后在设置里接着弄
                    SetupPhase.Guide, SetupPhase.Working, SetupPhase.Failed -> HuangerButton(
                        PhoneSetupCopy.LATER, onClose, Modifier.fillMaxWidth().testTag("setup-later"),
                        kind = ButtonKind.Text, size = ButtonSize.Medium,
                    )
                }
                onDiagnostics?.let {
                    HuangerButton(
                        PhoneSetupCopy.DIAGNOSTICS, it, Modifier.fillMaxWidth().testTag("setup-diagnostics"),
                        kind = ButtonKind.Text, size = ButtonSize.Small,
                    )
                }
            }
        }
    }
}

/**
 * 另一条路:用电脑经 USB 数据线起助手。放在当前这一步里,和这一步的其他提示一样是一块浅色底:标题、一句说明、命令和复制按钮。
 * 助手本来就是这样起的([HelperRestart.UsbCommand])时,标题说「再运行一次」。
 */
@Composable
private fun UsbStartCard(restart: HelperRestart, command: String, onCopy: () -> Unit) {
    val c = HuangerTheme.colors
    val (title, body) = PhoneSetupCopy.usbCard(restart)
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().background(c.accentSoft, RoundedCornerShape(12.dp)).padding(12.dp).testTag("setup-usb")) {
        Text(title, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
        Text(body, Modifier.padding(top = 2.dp), fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2)
        Text(
            command, Modifier.padding(top = 8.dp).fillMaxWidth().background(c.fill, RoundedCornerShape(10.dp)).padding(10.dp).testTag("setup-usb-command"),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, color = c.ink,
        )
        PillButton(PhoneSetupCopy.USB_COPY, primary = false, tag = "setup-usb-copy", onClick = onCopy)
    }
}

/**
 * 经典「IP 地址 + 端口」:电脑经数据线跑一次 `adb tcpip 5555`,之后闲晃连本机 5555,手机上点一次「允许 USB 调试」。
 * 不用无线调试和配对码,适合没有无线调试或配不上对的手机;手机重启后要在电脑上再跑一次。
 */
@Composable
private fun TcpipCard(onConnect: (Int) -> Unit) {
    val c = HuangerTheme.colors
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().background(c.accentSoft, RoundedCornerShape(12.dp)).padding(12.dp).testTag("setup-tcpip")) {
        Text(PhoneSetupCopy.TCPIP_TITLE, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
        Text(PhoneSetupCopy.TCPIP_BODY, Modifier.padding(top = 2.dp), fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2)
        Text(
            "adb tcpip $TCPIP_PORT", Modifier.padding(top = 8.dp).fillMaxWidth().background(c.fill, RoundedCornerShape(10.dp)).padding(10.dp),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, color = c.ink,
        )
        PillButton(PhoneSetupCopy.TCPIP_CONNECT, primary = false, tag = "setup-tcpip-connect") { onConnect(TCPIP_PORT) }
    }
}

private const val TCPIP_PORT = 5555

@Composable
private fun StepRow(step: SetupStep, mark: StepMark, current: Boolean, first: Boolean, onClick: (() -> Unit)?, body: @Composable () -> Unit) {
    val copy = PhoneSetupCopy.step(step)
    val c = HuangerTheme.colors
    Box(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).testTag("setup-step-${step.name}")) {
        if (!first) Box(Modifier.padding(start = 62.dp).fillMaxWidth().height(0.5.dp).background(c.hair))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StepBadge(step.ordinal + 1, mark)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        copy.title, Modifier.weight(1f),
                        style = if (mark == StepMark.Current || mark == StepMark.Failed) ai.xianhuang.agent.ui.xh.XhType.Title14 else ai.xianhuang.agent.ui.xh.XhType.Body14,
                        color = if (mark == StepMark.Todo || mark == StepMark.Skipped) c.ink3 else c.ink,
                    )
                    if (mark == StepMark.Done) RowValue(copy.done, ValueTone.Ok)
                    if (mark == StepMark.Skipped) RowValue(PhoneSetupCopy.STEP_NOT_NEEDED)
                }
                if (!current) Text(copy.brief, Modifier.padding(top = 2.dp), style = HuangerType.Caption, color = if (mark == StepMark.Todo) c.ink3 else c.ink2)
                body()
            }
        }
    }
}

@Composable
private fun StepBadge(n: Int, mark: StepMark) {
    val c = HuangerTheme.colors
    val bg = when (mark) {
        StepMark.Done -> c.okSoft
        StepMark.Current -> c.accent
        StepMark.Failed -> c.badSoft
        // 原型 35-agent-pair:没轮到的步骤是品牌橙浅底的圆角方块
        StepMark.Todo, StepMark.Skipped -> c.accentSoft
    }
    Box(Modifier.size(32.dp).background(bg, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        when (mark) {
            StepMark.Done -> SetupCheckIcon()
            StepMark.Failed -> ai.xianhuang.agent.ui.xh.XhIconImage(ai.xianhuang.agent.ui.xh.XhIcon.Warning)
            else -> Text("$n", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (mark == StepMark.Todo || mark == StepMark.Skipped) c.accent else c.onAccent)
        }
    }
}

@Composable
private fun CurrentStepBody(
    step: SetupStep,
    view: SetupView,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onOpenPairingChannel: () -> Unit,
    headsUpLowered: Boolean,
    onOpenHeadsUp: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (String, Int?) -> Unit,
    onAppInfo: () -> Unit,
    onRevisit: (SetupStep?) -> Unit,
    onDiagnostics: (() -> Unit)?,
    onConnectPort: ((Int) -> Unit)?,
) {
    val copy = PhoneSetupCopy.step(step)
    // 打开无障碍这一步:长文字换成三张图(只在副屏干活、付款交给你、随时一键停下),小米系的特别说明照旧在后面
    if (step == SetupStep.Accessibility) {
        A11ySafetyGuide(Modifier.padding(top = 4.dp))
        if (ai.xianhuang.agent.cap.phone.setup.XiaomiSystem.isXiaomi) Text(copy.body, Modifier.padding(top = 8.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink2)
    } else Text(copy.body, Modifier.padding(top = 2.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink2)
    // 无线调试一步:说了开着却读到关着,不打勾、照实说;这台手机多半没有无线调试时说清楚,替代办法在下面(自定义端口、本机 ADB 端口)
    if (step == SetupStep.WirelessDebugging && view.wirelessNotDetected) {
        Text(
            PhoneSetupCopy.WIRELESS_NOT_DETECTED, Modifier.padding(top = 8.dp).testTag("setup-wireless-not-detected"),
            fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = HuangerTheme.colors.warn,
        )
    }
    if (step == SetupStep.WirelessDebugging && view.wirelessUnavailable) WarnNote(PhoneSetupCopy.WIRELESS_UNAVAILABLE, "setup-wireless-unavailable")
    val gate = view.bannerGate
    view.failure?.let { f ->
        val fc = PhoneSetupCopy.failure(f.reason)
        Column(
            Modifier.padding(top = 10.dp).fillMaxWidth().background(HuangerTheme.colors.badSoft, RoundedCornerShape(12.dp)).padding(12.dp),
        ) {
            Text(fc.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = HuangerTheme.colors.bad)
            Text(fc.body, Modifier.padding(top = 2.dp), fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.ink2)
        }
        // 要再运行 USB 命令时,下面的卡片里就有命令和复制按钮,不再重复一个
        // 关卡开着时不给「重新配对」「打开无线调试」:先修通知再去(下面的关卡卡片给按钮)
        val toWireless = f.fix == BuiltinShellFix.RePair || f.fix == BuiltinShellFix.OpenWirelessDebugging
        if ((f.fix != BuiltinShellFix.RunUsbCommand || !view.usbFallback) && !(gate != null && toWireless)) {
            PillButton(PhoneSetupCopy.fixLabel(f.fix), primary = true, tag = "setup-fix") { onFailureFix(f.fix) }
        }
        // 自动找不到端口:让用户照着「无线调试」页面填
        if (step == SetupStep.Connect && f.reason == BuiltinShellFailure.ConnectFailed && !view.usbFallback) onConnectPort?.let { ConnectPort(it) }
        if (view.phase == SetupPhase.Failed) onDiagnostics?.let { LinkText(PhoneSetupCopy.DIAGNOSTICS, "setup-diagnostics-failed", it) }
    }
    // 没成功时最可能的原因在前面哪一步:说清楚,给回去的按钮
    view.suspect?.let { s ->
        Text(
            PhoneSetupCopy.suspect(s),
            Modifier.padding(top = 10.dp).fillMaxWidth().background(HuangerTheme.colors.warnSoft, RoundedCornerShape(12.dp)).padding(12.dp)
                .testTag("setup-suspect"),
            fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.ink,
        )
        PillButton(PhoneSetupCopy.goBackTo(s.step), primary = view.failure == null, tag = "setup-suspect-back") { onRevisit(s.step) }
    }
    // 没有无障碍时配对码只能填在弹出的通知里:通知发不出来、或不会在屏幕顶部弹出(横幅),先拦住「打开无线调试」,
    // 说清原因、给去系统设置的按钮;回到 App 时 monitor.refresh 重读开关,好了这张卡自己撤掉、按钮回来
    val fixNotificationsFirst = step == SetupStep.PairingCode && view.needsNotifications && !view.autoRead
    if (gate != null) {
        BannerGate(gate, onOpen = { if (gate == PairingNotifyIssue.NotificationsOff) onAllowNotifications() else onOpenPairingChannel() }) {
            onConfirmStep(SetupStep.PairingCode)
        }
    } else if (step == SetupStep.PairingCode) {
        when (view.notifyIssue) {
            PairingNotifyIssue.NotificationsOff -> {
                Text(PhoneSetupCopy.NEED_NOTIFICATIONS, Modifier.padding(top = 8.dp), fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.warn)
                PillButton(PhoneSetupCopy.ALLOW_NOTIFICATIONS, primary = fixNotificationsFirst, tag = "setup-notify-fix") { onAllowNotifications() }
            }
            PairingNotifyIssue.ChannelOff -> {
                Text(PhoneSetupCopy.PAIRING_CHANNEL_OFF, Modifier.padding(top = 8.dp), fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.warn)
                PillButton(PhoneSetupCopy.OPEN_PAIRING_CHANNEL, primary = fixNotificationsFirst, tag = "setup-notify-fix") { onOpenPairingChannel() }
            }
            // 不弹出也能下拉去填:只提醒,不抢主按钮。无障碍开着时这是兜底(读码失败才用得上通知):同样只提醒、不拦
            PairingNotifyIssue.NotHeadsUp -> {
                Text(
                    if (view.autoRead) PhoneSetupCopy.AUTO_READ_BANNER_FALLBACK else PhoneSetupCopy.PAIRING_LOWERED,
                    Modifier.padding(top = 10.dp).fillMaxWidth().background(HuangerTheme.colors.warnSoft, RoundedCornerShape(12.dp)).padding(12.dp)
                        .testTag("setup-pairing-lowered"),
                    fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.ink,
                )
                PillButton(PhoneSetupCopy.OPEN_HEADS_UP, primary = false, tag = "setup-pairing-lowered-open") { onOpenPairingChannel() }
            }
            null -> Unit
        }
    }
    if (step == SetupStep.PairingCode) {
        if (headsUpLowered && !view.needsNotifications && gate == null) {
            Column(
                Modifier.padding(top = 10.dp).fillMaxWidth().background(HuangerTheme.colors.warnSoft, RoundedCornerShape(12.dp)).padding(12.dp)
                    .testTag("setup-heads-up"),
            ) {
                Text(PhoneSetupCopy.HEADS_UP_LOWERED, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = HuangerTheme.colors.warn)
            }
            PillButton(PhoneSetupCopy.OPEN_HEADS_UP, primary = false, tag = "setup-heads-up-open") { onOpenHeadsUp() }
        }
        if (view.autoRead) AutoReadHint() else NotifyGuide()
        if (!view.autoRead && ai.xianhuang.agent.cap.phone.setup.XiaomiSystem.isXiaomi) WarnNote(PhoneSetupCopy.XIAOMI_PAIR_HINT, "setup-xiaomi-pair")
        if (view.portFound && !view.autoRead) Text(PhoneSetupCopy.PORT_FOUND, Modifier.padding(top = 8.dp), fontSize = 13.sp, color = HuangerTheme.colors.ok)
    }
    // 无障碍一步推荐跳过:配对后 Huanger 自己打开,也不会被「受限制的设置」拦住。
    // 小米系例外:通知里填不了码、配对后也打不开(要「USB 调试(安全设置)」),推荐先去打开
    val a11y = step == SetupStep.Accessibility
    val xiaomi = ai.xianhuang.agent.cap.phone.setup.XiaomiSystem.isXiaomi
    // 小米系:正式包用备案签名,系统不再拦「受限制的设置」,直接去无障碍;只有系统确实拦着(侧载的测试包等,
    // view.showAppInfo)才多一步先去应用信息放开权限,否则无障碍开关是灰的
    if (a11y && xiaomi) {
        if (view.showAppInfo) {
            WarnNote(PhoneSetupCopy.XIAOMI_APP_INFO_FIRST, "setup-xiaomi-app-info")
            PillButton(PhoneSetupCopy.XIAOMI_APP_INFO_BUTTON, primary = true, tag = "setup-xiaomi-app-info-open", onClick = onAppInfo)
        }
        WarnNote(PhoneSetupCopy.XIAOMI_SECURE_HINT, "setup-xiaomi-secure")
    }
    if (view.failure == null && copy.action != null && gate == null) {
        PillButton(copy.action, primary = !fixNotificationsFirst, tag = "setup-action") { onStepAction(step) }
    }
    // 无障碍必须打开(不能跳过)。安卓 13 起侧载的 App 会被「受限制的设置」拦住:说清三步(先试着打开一次被拦下、
    // 去应用信息右上角菜单允许、回来再开),按钮直达本 App 的应用详情页;回到 App 时重读,放开了这段就撤掉
    if (a11y && view.showAppInfo && !xiaomi) {
        WarnNote(PhoneSetupCopy.RESTRICTED_GUIDE, "setup-restricted-guide")
        PillButton(PhoneSetupCopy.APP_INFO, primary = false, tag = "setup-app-info", onClick = onAppInfo)
    }
    // 读到的开关只是参考:用户说打开了就往下走,哪一步都不会卡死
    if (step in PhoneSetupFlow.CONFIRMABLE) PillButton(PhoneSetupCopy.TURNED_ON_NEXT, primary = false, tag = "setup-confirm") { onConfirmStep(step) }
    if (step == SetupStep.PairingCode) ManualCode(askPort = !view.portFound, onSubmit = onSubmit)
    if (view.revisiting) LinkText(PhoneSetupCopy.REVISIT_BACK, "setup-revisit-back") { onRevisit(null) }
}

/** 去无线调试填配对码前的关卡:为什么要先开横幅通知,和直达系统设置页的主按钮;回来后自动重查。 */
@Composable
private fun BannerGate(issue: PairingNotifyIssue, onOpen: () -> Unit, onWaive: () -> Unit) {
    val c = HuangerTheme.colors
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().background(c.warnSoft, RoundedCornerShape(12.dp)).padding(12.dp).testTag("setup-banner-gate")) {
        Text(PhoneSetupCopy.BANNER_GATE_TITLE, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.warn)
        Text(PhoneSetupCopy.bannerGateBody(issue), Modifier.padding(top = 2.dp), fontSize = 13.sp, lineHeight = 18.sp, color = c.ink)
        Text(PhoneSetupCopy.BANNER_GATE_RECHECK, Modifier.padding(top = 6.dp), fontSize = 12.sp, lineHeight = 17.sp, color = c.ink2)
    }
    PillButton(PhoneSetupCopy.bannerGateAction(issue), primary = true, tag = "setup-notify-fix", onClick = onOpen)
    // 读不准时(厂商另有读不到的横幅开关)不卡死:用户说已经打开了就放行
    LinkText(PhoneSetupCopy.BANNER_GATE_WAIVE, "setup-banner-gate-waive", onWaive)
}

@Composable
private fun WarnNote(text: String, tag: String) {
    // 提示用中性灰底:原来的 warnSoft 在深色下偏棕,和主按钮底(#4B3329)分不清(小明 12-03)
    val bg = if (HuangerTheme.colors.isDark) ai.xianhuang.agent.ui.xh.XhTokens.Dark.card else HuangerTheme.colors.fill
    Text(
        text, Modifier.padding(top = 10.dp).fillMaxWidth().background(bg, RoundedCornerShape(12.dp)).padding(12.dp).testTag(tag),
        fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.ink,
    )
}

@Composable
private fun LinkText(text: String, tag: String?, onClick: () -> Unit) {
    Text(
        text, Modifier.padding(top = 6.dp).clickable(onClick = onClick).padding(vertical = 4.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        fontSize = 13.sp, color = HuangerTheme.colors.accent,
    )
}

/** 无障碍开着:去系统设置前说一句,Huanger 会自己读配对码。 */
@Composable
private fun AutoReadHint() {
    val c = HuangerTheme.colors
    Row(
        Modifier.padding(top = 10.dp).fillMaxWidth().background(c.okSoft, RoundedCornerShape(12.dp))
            .padding(12.dp).testTag("setup-pairing-hint"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ai.xianhuang.agent.ui.xh.XhIconImage(ai.xianhuang.agent.ui.xh.XhIcon.CheckCircle, size = 24.dp)
        Column {
            Text(PhoneSetupCopy.AUTO_READ_HINT, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
            // 有的系统一进设置就停掉 Huanger 的无障碍、冻结后台:读不到时填码通知已经在通知栏里了
            Text(PhoneSetupCopy.AUTO_READ_FALLBACK, Modifier.padding(top = 4.dp), fontSize = 13.sp, lineHeight = 18.sp, color = c.ink2)
        }
    }
}

/** 无障碍没开:用三行编号小图示说清楚配对码怎么填进通知,不用离开配对窗口。 */
@Composable
private fun NotifyGuide() {
    val c = HuangerTheme.colors
    val icons = listOf(HuangerIcons.Phone, HuangerIcons.Bell, HuangerIcons.Key)
    Column(
        Modifier.padding(top = 10.dp).fillMaxWidth().background(c.accentSoft, RoundedCornerShape(12.dp))
            .padding(12.dp).testTag("setup-pairing-guide"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PhoneSetupCopy.NOTIFY_GUIDE.forEachIndexed { i, line ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(22.dp).background(c.accent, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.onAccent)
                }
                Icon(icons[i], null, Modifier.size(18.dp), tint = c.accent)
                Text(line, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = c.ink)
            }
        }
    }
}

/** 通知没弹出来时的兜底:在 App 里直接填码(找不到配对窗口时连带填端口)。 */
@Composable
private fun ManualCode(askPort: Boolean, onSubmit: (String, Int?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Text(
        PhoneSetupCopy.MANUAL_TOGGLE, Modifier.padding(top = 8.dp).clickable { open = !open }.padding(vertical = 4.dp).testTag("setup-manual"),
        fontSize = 13.sp, color = HuangerTheme.colors.accent,
    )
    if (!open) return
    Text(PhoneSetupCopy.MANUAL_HINT, fontSize = 12.5.sp, lineHeight = 17.sp, color = HuangerTheme.colors.ink3)
    OutlinedTextField(
        code, { code = it; error = null }, Modifier.fillMaxWidth().padding(top = 6.dp).keepsKeyboard().testTag("setup-code"),
        label = { Text(PhoneSetupCopy.CODE_LABEL) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
    if (askPort) {
        OutlinedTextField(
            port, { port = it; error = null }, Modifier.fillMaxWidth().padding(top = 6.dp).keepsKeyboard().testTag("setup-port"),
            label = { Text(PhoneSetupCopy.PORT_LABEL) }, supportingText = { Text(PhoneSetupCopy.PORT_HINT) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
    error?.let { Text(it, Modifier.padding(top = 4.dp), fontSize = 12.5.sp, color = HuangerTheme.colors.bad) }
    PillButton(PhoneSetupCopy.SUBMIT, primary = true, tag = "setup-submit") {
        val c = PairingCode.normalize(code)
        val p = if (askPort && port.isNotBlank()) PairingCode.port(port) else null
        error = when {
            c == null -> PhoneSetupCopy.CODE_INVALID
            askPort && port.isNotBlank() && p == null -> PhoneSetupCopy.PORT_INVALID
            else -> null
        }
        if (error == null && c != null) onSubmit(c, p)
    }
}

/** 用户填的无线调试端口:可能整段粘了「IP 地址和端口」(取最后一个冒号后面)、带空格或全角数字;不在 1–65535 为 null。 */
internal object ConnectPortInput {
    fun parse(text: String): Int? {
        val tail = text.substringAfterLast(':').substringAfterLast('：')
        val digits = tail.filterNot { it.isWhitespace() }.map { c -> if (c in '０'..'９') '0' + (c - '０') else c }.joinToString("")
        return PairingCode.port(digits)
    }

    /**
     * 端口框里实际留下的字:只留数字(全角数字换成半角),最多 5 位;字母、符号、空格打不进去(0.6.14 RC0 Reno10:能打进 ab12x)。
     * 整段粘了「IP 地址和端口」时只留最后一个冒号后面的端口。范围(1–65535)在点连接时由 [parse] 核对。
     */
    fun digits(text: String): String {
        val tail = text.substringAfterLast(':').substringAfterLast('：')
        return tail.map { c -> if (c in '０'..'９') '0' + (c - '０') else c }.filter { it in '0'..'9' }.take(MAX_DIGITS).joinToString("")
    }

    private const val MAX_DIGITS = 5
}

/** 连不上时的兜底:填「无线调试」页面上的端口,点「连接」。 */
@Composable
private fun ConnectPort(onConnect: (Int) -> Unit) {
    var port by rememberSaveable { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    OutlinedTextField(
        port, { port = ConnectPortInput.digits(it); invalid = false }, Modifier.fillMaxWidth().padding(top = 10.dp).keepsKeyboard().testTag("setup-connect-port"),
        label = { Text(PhoneSetupCopy.CONNECT_PORT_LABEL) },
        supportingText = { Text(if (invalid) PhoneSetupCopy.PORT_OUT_OF_RANGE else PhoneSetupCopy.CONNECT_PORT_HINT, color = if (invalid) HuangerTheme.colors.bad else HuangerTheme.colors.ink3) },
        singleLine = true, isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    PillButton(PhoneSetupCopy.CONNECT_PORT_SUBMIT, primary = false, tag = "setup-connect-port-submit") {
        val p = ConnectPortInput.parse(port)
        invalid = p == null
        if (p != null) onConnect(p)
    }
}

@Composable
private fun WorkingLine(scanning: Boolean) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), color = HuangerTheme.colors.accent, strokeWidth = 2.dp)
        Text(
            if (scanning) PhoneSetupCopy.SCANNING_PORTS else PhoneSetupCopy.WORKING, Modifier.testTag("setup-working"),
            fontSize = 13.5.sp, color = HuangerTheme.colors.ink2,
        )
    }
}

@Composable
private fun PillButton(text: String, primary: Boolean, tag: String? = null, onClick: () -> Unit) {
    HuangerButton(
        text, onClick, Modifier.padding(top = 10.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        kind = if (primary) ButtonKind.Primary else ButtonKind.Tonal, size = ButtonSize.Small,
    )
}

// ---------- 设置页「高级」 ----------

/** 「高级」分组里内置助手的三行:状态、重新配对、解除配对(要确认)。没配对过时不能解除。 */
@Composable
fun PhoneHelperSection(status: BuiltinShellStatus, onRepair: () -> Unit, onUnpair: () -> Unit, usbDebugging: Boolean = true) {
    var confirming by remember { mutableStateOf(false) }
    GroupCard {
        val (value, tone) = PhoneSetupCopy.statusValue(status)
        ListRow(HuangerIcons.Phone, PhoneSetupCopy.ROW_TITLE, PhoneSetupCopy.statusLine(status, usbDebugging), first = true) {
            RowValue(value, tone)
        }
        ListRow(HuangerIcons.Link, PhoneSetupCopy.REPAIR, PhoneSetupCopy.REPAIR_SUBTITLE, onClick = onRepair) {
            RowChevron()
        }
        val paired = status != BuiltinShellStatus.NotPaired
        ListRow(
            HuangerIcons.Close, PhoneSetupCopy.UNPAIR, PhoneSetupCopy.UNPAIR_SUBTITLE,
            titleColor = if (paired) HuangerTheme.colors.bad else HuangerTheme.colors.ink3, tone = if (paired) TileTone.Bad else TileTone.Neutral, onClick = if (paired) ({ confirming = true }) else null,
        )
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(PhoneSetupCopy.UNPAIR_TITLE) },
            text = { Text(PhoneSetupCopy.UNPAIR_BODY) },
            confirmButton = { TextButton({ confirming = false; onUnpair() }) { Text(PhoneSetupCopy.UNPAIR_CONFIRM, color = HuangerTheme.colors.bad) } },
            dismissButton = { TextButton({ confirming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---------- 对话页 ----------

/** 任务要用手机而手机操作没准备好时,任务卡片下面的一行。 */
@Composable
fun PhoneSetupLine(onOpen: () -> Unit) {
    val shape = HuangerShapes.Card
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).cardSurface(HuangerTheme.colors, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(PhoneSetupCopy.DEGRADED_LINE, Modifier.weight(1f), fontSize = 13.sp, lineHeight = 18.sp, color = HuangerTheme.colors.ink2)
        Text(
            PhoneSetupCopy.DEGRADED_ACTION, Modifier.clickable(onClick = onOpen).padding(4.dp).testTag("phone-setup-open"),
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = HuangerTheme.colors.accent,
        )
    }
}
