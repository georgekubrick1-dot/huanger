package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.ClientTelemetry
import ai.xianhuang.agent.account.ClientTelemetry.Setting
import ai.xianhuang.agent.i18n.tr
import androidx.compose.ui.res.stringResource
import ai.xianhuang.agent.settings.ProviderConnection
import android.app.ActivityManager
import androidx.activity.compose.BackHandler
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.cap.sandbox.SandboxState
import ai.xianhuang.agent.capsule.CapsuleMode
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.cap.phone.setup.UhidInputAvailability
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.ModelReadiness
import ai.xianhuang.agent.settings.Problem
import ai.xianhuang.agent.settings.ProviderStore
import ai.xianhuang.agent.settings.NetProxyStore
import ai.xianhuang.agent.cap.web.WebProxy
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.settings.notificationOverview
import ai.xianhuang.agent.task.ParallelCapability
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.PillTone
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.ValueTone
import ai.xianhuang.agent.ui.components.StateCard
import ai.xianhuang.agent.ui.components.StatusPill
import ai.xianhuang.agent.ui.components.TileTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.i18n.AppLanguage
import ai.xianhuang.agent.ui.xh.XhIcon
import ai.xianhuang.agent.ui.xh.XhIconImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置里能进入的子页面;[Home] 是设置首页,[Advanced] 是「专业设置」:自定义模型、实验功能、网络、维护、任务上限和工程能力。
 * [AppAccess]、[AskFirst] 是旧入口(0.7.2.1 搬到 安全中心 › 应用权限):还留着名字,进来时转去那里,不在设置里画页面。
 */
enum class SettingsPage { Home, Advanced, AppAccess, AskFirst, PhoneOps, DuringWork, AppPace, Capsule, Language, Notifications, RoutebookSharing, Sandbox, Recovery, SelfCheck, ComputerAccess, Connectors, McpServers, Developer, RunStats, Memory, RunRecords, Persona }

/** 旧的设置子页转到 安全中心 › 应用权限 的哪一页;不是旧入口为 null。 */
internal fun appPermRedirect(page: SettingsPage): AppPermPage? = when (page) {
    SettingsPage.AppAccess -> AppPermPage.Access
    SettingsPage.AskFirst -> AppPermPage.Menu
    else -> null
}

/** 返回时回到哪一页。 */
internal fun SettingsPage.parent(): SettingsPage? = when (this) {
    SettingsPage.Home -> null
    SettingsPage.RunStats -> SettingsPage.Developer
    SettingsPage.SelfCheck -> SettingsPage.Recovery
    SettingsPage.Sandbox, SettingsPage.Recovery, SettingsPage.ComputerAccess,
    SettingsPage.Developer -> SettingsPage.Advanced
    // 应用商店精简包没有专业设置,MCP 服务器挂在设置首页
    SettingsPage.McpServers -> if (BuildConfig.STORE) SettingsPage.Home else SettingsPage.Advanced
    SettingsPage.AppPace -> SettingsPage.DuringWork
    else -> SettingsPage.Home
}

/** 从设置首页走到 [page] 经过的各页(首页在前):每一层的滚动位置挂在这一层上,返回时原样恢复。 */
internal fun settingsPath(page: SettingsPage): List<SettingsPage> =
    generateSequence(page) { it.parent() }.toList().asReversed()

/**
 * 设置页:总状态卡 + 常用 / 我的数据 / 其他。专业设置只增加一层,各子页返回来时的页面。
 * 模型页由 [onOpenModels]、记忆与数据由 [onOpenMemory]、关于页由 [onOpenAbout] 交给 Activity。
 * 修复动作由 [onFix] 交给 Activity 去做(请求权限、跳转系统设置)。
 */
@Composable
fun SettingsScreen(
    store: ProviderStore,
    status: SystemStatus,
    androidRelease: String,
    onFix: (Fix) -> Unit,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenMemory: (() -> Unit)? = null,
    /** 查到的新版本号;有它时「关于 Huanger」一行写「x 可更新」带红点。 */
    updateVersion: String? = null,
    /** 过渡版:updateVersion 是新包名的闲晃,不是更高的版本。 */
    updateMigrate: Boolean = false,
    onOpenAbout: () -> Unit = {},
    /** 外部 MCP server 设置(outbound);为空时不显示入口。 */
    mcpServers: ai.xianhuang.agent.settings.McpServerStore? = null,
    /** 语音转文字的选择页;官方模型下也能直接换成手机自带识别。 */
    onOpenSpeech: () -> Unit = {},
    onOpenAccount: () -> Unit = {},
    /** 「我的路书」。 */
    onOpenRoutebook: () -> Unit = {},
    /** 「运行记录」里点一条:进它的「运行过程」页。 */
    onOpenRun: (String) -> Unit = {},
    /** 开发者选项里的「业务页组件画廊」;null 不显示。 */
    onOpenRnGallery: (() -> Unit)? = null,
    /** 能不能发任务的检查(对话页发送前同一份,#24);null 时按主模型有没有选来算。 */
    check: Prerequisites.Check? = null,
    /** 进来时直接打开哪一页(截图测试用);返回照常回到它的上一页。 */
    startPage: SettingsPage = SettingsPage.Home,
    /** 「应用权限」里撤销系统层授权:开一段新对话,把这句话填进输入框。 */
    onAskHuanger: ((String) -> Unit)? = null,
    /** 旧的 设置 › 应用访问 / 应用权限 入口:转去 安全中心 › 应用权限 的那一页(0.7.2.1)。 */
    onOpenAppPermissions: (AppPermPage) -> Unit = {},
) {
    val configs by store.configs.collectAsState()
    val roles by store.roles.collectAsState()
    val readiness = check ?: Prerequisites.check(status, ModelReadiness.hasMainModel(roles))
    // 开发者选项里的「看图定位已验证」跟着看图模型(看图用主模型时是主模型那条配置)
    val visionConfig = remember(configs, roles) { store.configFor(ModelRole.Vision) }
    var page by rememberSaveable { mutableStateOf(startPage) }
    var explaining by remember { mutableStateOf<Problem?>(null) }

    fun fix(f: Fix) = if (f == Fix.AddModel) onOpenModels() else onFix(f)
    val onProblem: (Problem) -> Unit = { p -> StatusCopy.directFix(p)?.let(::fix) ?: run { explaining = p } }

    // 并行任务的上限只在实验开关 parallelTasks 打开时出现;设备能力按此刻算,第二块屏建失败过就按失败算
    val context = LocalContext.current
    LaunchedEffect(page) { ai.xianhuang.agent.account.ClientTelemetry.settings(context, page) }
    val flags = remember { FeatureFlags.get(context) }
    var uhidInput by remember { mutableStateOf(flags.uhidInput()) }
    var continueWhenLocked by remember { mutableStateOf(flags.continueWhenLocked()) }
    var unlocks by remember { mutableStateOf(flags.unlocks()) }
    var cardWait by remember { mutableIntStateOf(flags.cardWaitSeconds()) }
    var cardWaitCancels by remember { mutableStateOf(flags.cardWaitCancelsTask()) }
    val activeRuns by (context.applicationContext as ai.xianhuang.agent.HuangerApp).taskState.activeConversations.collectAsState()
    val uhidState by (context.applicationContext as ai.xianhuang.agent.HuangerApp).uhidInput.state.collectAsState()
    var parallelMax by remember { mutableIntStateOf(flags.parallelMax()) }
    var keepScreenOn by remember { mutableStateOf(flags.keepScreenOn()) }
    var muteTarget by remember { mutableStateOf(flags.muteTarget()) }
    var operatingPace by remember { mutableStateOf(flags.operatingPace()) }
    var stepLimit by remember { mutableStateOf(flags.taskStepLimit()) }
    var triggerRunMinutes by remember { mutableStateOf(flags.triggerRunMinutes()) }
    var sandboxBudgetMinutes by remember { mutableStateOf(flags.sandboxBudgetMinutes()) }
    var tokenBudget by remember { mutableStateOf(flags.taskTokenBudget()) }
    var selfConfig by remember { mutableStateOf(flags.selfConfig()) }
    var deliveryFollowup by remember { mutableStateOf(flags.deliveryFollowup()) }
    var capsuleMode by remember { mutableStateOf(flags.capsuleMode()) }
    // 换语言时界面会重建,这里每次进来读一次即可
    val language = remember { AppLanguage.current(context) }
    // 外观改了不重建界面:跟着设置走,回到设置页时这一行对得上
    val themeMode by remember(flags) { flags.themeModeChanges() }.collectAsState(flags.themeMode())
    val runtimeLimit by (context.applicationContext as ai.xianhuang.agent.HuangerApp).taskState.parallelLimit.collectAsState()
    var speed by remember { mutableStateOf(flags.speedFlags()) }
    var rnBizPages by remember { mutableStateOf(flags.rnBizPages()) }
    var decisionMode by remember { mutableStateOf(flags.decisionModel()) }
    var replayLocal by remember { mutableStateOf(flags.replayLocal()) }
    var autoArchiveDays by remember { mutableStateOf(flags.autoArchiveDays()) }
    var editingAutoArchive by remember { mutableStateOf(false) }
    // 决策模型只有晃儿官方模型才有(自己的模型没有这个后端),用自己的模型时不显示
    val ownModels by remember { ai.xianhuang.agent.account.HuangerAccount.get(context).ownModels }.collectAsState()
    val scope = rememberCoroutineScope()
    val sandboxStatus by remember { SandboxState.get(context) }.status.collectAsState()
    // 网络代理:只在这里改;读设置要解密、看浏览器支不支持要加载 WebView,都放到后台
    val proxies = remember { NetProxyStore.get(context) }
    var proxy by remember { mutableStateOf<String?>(null) }
    var browserProxy by remember { mutableStateOf<WebProxy.Mode?>(null) }
    var editingProxy by remember { mutableStateOf(false) }
    LaunchedEffect(proxy) {
        if (proxy == null) proxy = withContext(Dispatchers.IO) { proxies.get() }
        browserProxy = withContext(Dispatchers.IO) { WebProxy.mode() }
    }
    val mcp = remember { (context.applicationContext as ai.xianhuang.agent.HuangerApp).mcp }
    val mcpNetworkOn by mcp.settings.enabled.collectAsState()
    val mcpUsbOn by mcp.usb.enabled.collectAsState()
    val mcpOn = mcpNetworkOn || mcpUsbOn
    // 开发者模式(面向用户,和下面 DEBUG/perf 包才有的内部 Developer 页无关):只给畅享会员
    val devModeOn by mcp.developer.enabled.collectAsState()
    val premiumUntil by mcp.developer.premiumUntil.collectAsState()
    val devEligible = premiumUntil?.let { it > System.currentTimeMillis() } ?: false
    val devToggle = ai.xianhuang.agent.settings.DeveloperAccess.toggle(devEligible, devModeOn)
    val parallel = if (!speed.parallelTasks) null else ParallelSetting(
        parallelMax,
        ParallelCapability.detect(
            status.sdkInt, context.getSystemService(ActivityManager::class.java).isLowRamDevice, parallelMax,
            secondDisplayFailed = runtimeLimit.reason == ParallelCapability.SECOND_DISPLAY_FAILED,
            perk = (context.applicationContext as ai.xianhuang.agent.HuangerApp).account.parallelPerk(),
        ),
    )
    // Trace recording is a user feature; it must not expose unrelated experimental controls.
    val showDeveloper = ai.xianhuang.agent.BuildConfig.DEBUG || ai.xianhuang.agent.BuildConfig.BUILD_TYPE == "perf"
    val toHome = { page = SettingsPage.Home }
    val toAdvanced = { page = SettingsPage.Advanced }
    val back = { page = page.parent() ?: SettingsPage.Home }
    val mainModel = roles.main?.let { id -> configs.firstOrNull { it.id == id } }?.let(ProviderConnection::displayName)

    if (page != SettingsPage.Home) BackHandler { back() }

    ai.xianhuang.agent.ui.components.SettingsLookScope {
    val visiblePage = if (!showDeveloper && (page == SettingsPage.Developer || page == SettingsPage.RunStats)) SettingsPage.Home else page
    // 每一层子页的滚动位置挂在这条路径上:点进下一层再返回,停在进去时的位置
    ai.xianhuang.agent.ui.components.BackStackStates(settingsPath(visiblePage).map { it.name }) { _ ->
    when (visiblePage) {
        SettingsPage.Home -> SettingsContent(
            status = status, androidRelease = androidRelease, check = readiness,
            mainModel = mainModel,
            onBack = onBack, onProblem = onProblem,
            onOpenPhoneOps = { page = SettingsPage.PhoneOps },
            onOpenMemorySettings = { page = SettingsPage.Memory },
            onOpenRunRecords = { page = SettingsPage.RunRecords },
            onOpenDuringWork = { page = SettingsPage.DuringWork },
            onOpenPersona = { page = SettingsPage.Persona },
            capsuleMode = capsuleMode, onOpenCapsule = { page = SettingsPage.Capsule },
            onOpenNotifications = { page = SettingsPage.Notifications },
            onOpenRoutebookSharing = { page = SettingsPage.RoutebookSharing },
            language = language, themeMode = themeMode, onOpenLanguage = { page = SettingsPage.Language },
            onOpenMemory = onOpenMemory,
            autoArchiveDays = autoArchiveDays, onOpenAutoArchive = { editingAutoArchive = true },
            onOpenAdvanced = { page = SettingsPage.Advanced },
            versionName = BuildConfig.VERSION_NAME, updateVersion = updateVersion, updateMigrate = updateMigrate, onOpenAbout = onOpenAbout,
            onOpenAccount = onOpenAccount, onOpenRoutebook = onOpenRoutebook,
            connectedApps = mcpServers?.let { s -> s.catalogServers().count { c -> c.connectorId?.let(s.catalog()::byId) != null } }, onOpenConnectedApps = { page = SettingsPage.Connectors },
            customMcpServers = mcpServers?.takeIf { BuildConfig.STORE }?.let { it.manualServers().size }, onOpenCustomMcpServers = { page = SettingsPage.McpServers },
        )
        SettingsPage.Advanced -> AdvancedSettingsContent(
            mainModel = mainModel, onOpenModels = onOpenModels, onOpenSpeech = onOpenSpeech,
            uhidInput = uhidInput, uhidState = uhidState,
            onUhidInput = {
                flags.setUhidInput(it); uhidInput = it
                ClientTelemetry.settingChanged(context, Setting.UhidInput, it)
            },
            proxy = proxy, proxyNote = proxy?.let { NetProxyCopy.subtitle(it, browserProxy) }, onOpenProxy = { editingProxy = true },
            sandbox = sandboxStatus, onOpenSandbox = { page = SettingsPage.Sandbox },
            showRecovery = status.sdkInt >= Prerequisites.MIN_SDK, onOpenRecovery = { page = SettingsPage.Recovery },
            developerMode = devToggle,
            onDeveloperMode = { on -> scope.launch(Dispatchers.IO) {
                if (mcp.setDeveloperMode(on)) ClientTelemetry.settingChanged(context, Setting.DeveloperMode, on)
            } },
            // 连接电脑只在开发者模式开着且有畅享资格时出现;远程网关这一期不开放
            computerAccess = mcpOn.takeIf { devToggle.checked }, onOpenComputerAccess = { page = SettingsPage.ComputerAccess },
            mcpServersCount = mcpServers?.let { it.manualServers().size }, onOpenMcpServers = { page = SettingsPage.McpServers },
            stepLimit = stepLimit, onStepLimit = { flags.setTaskStepLimit(it); stepLimit = it },
            triggerRunMinutes = triggerRunMinutes, onTriggerRunMinutes = { flags.setTriggerRunMinutes(it); triggerRunMinutes = it },
            sandboxBudgetMinutes = sandboxBudgetMinutes, onSandboxBudgetMinutes = { flags.setSandboxBudgetMinutes(it); sandboxBudgetMinutes = it },
            tokenBudget = tokenBudget, onTokenBudget = { flags.setTaskTokenBudget(it); tokenBudget = it },
            showDeveloper = showDeveloper, onOpenDeveloper = { page = SettingsPage.Developer },
            onBack = back,
        )
        SettingsPage.Persona -> {
            val readAloud = remember { ai.xianhuang.agent.voice.ReadAloud.get(context) }
            val autoRead by readAloud.enabled.collectAsState()
            PersonaScreen((context.applicationContext as ai.xianhuang.agent.HuangerApp).personas, autoRead, onAutoRead = readAloud::setEnabled, onBack = toHome)
        }
        // 旧入口重定向:应用访问、应用权限在 安全中心 › 应用权限;设置这边回到首页,返回时从那页回到设置首页
        SettingsPage.AppAccess, SettingsPage.AskFirst -> LaunchedEffect(visiblePage) {
            page = SettingsPage.Home
            onOpenAppPermissions(appPermRedirect(visiblePage) ?: AppPermPage.Menu)
        }
        SettingsPage.Memory -> MemorySettingsScreen(onBack = toHome)
        SettingsPage.RunRecords -> RunRecordsScreen(onBack = toHome, onOpenRun = onOpenRun)
        SettingsPage.PhoneOps -> PhoneOpsScreen(
            status, androidRelease, onProblem, check = readiness,
            onRepair = { onFix(Fix.RepairPhoneHelper) }, onUnpair = { onFix(Fix.UnpairPhoneHelper) }, onBack = toHome,
            onAllowCalendar = { onFix(Fix.AllowCalendar) },
        )
        SettingsPage.Notifications -> NotificationsScreen(status, onFix = ::fix, onBack = back)
        SettingsPage.DuringWork -> DuringWorkScreen(
            keepScreenOn, onKeepScreenOn = { flags.setKeepScreenOn(it); keepScreenOn = it },
            muteTarget, onMuteTarget = { flags.setMuteTarget(it); muteTarget = it },
            parallel, onParallelMax = { flags.setParallelMax(it); parallelMax = it }, onBack = toHome,
            operatingPace = operatingPace, onOperatingPace = { flags.setOperatingPace(it); operatingPace = it },
            selfConfig = selfConfig, onSelfConfig = { flags.setSelfConfig(it); selfConfig = it; unlocks = flags.unlocks() },
            taskRunning = activeRuns.isNotEmpty(),
            deliveryFollowup = deliveryFollowup, onDeliveryFollowup = { on ->
                deliveryFollowup = on
                // 关掉时撤掉全部 delivery: 组(读写计划文件,放后台),撤了几条提示一下
                scope.launch {
                    val removed = withContext(Dispatchers.IO) { ai.xianhuang.agent.task.DeliveryFollowupHost.setEnabled(context, on) }
                    if (!on) android.widget.Toast.makeText(context,
                        ai.xianhuang.agent.i18n.tr(R.string.settings_delivery_followup_removed, removed), android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onOpenAppPace = { page = SettingsPage.AppPace },
            confirm = WorkConfirmSettings(
                continueWhenLocked = continueWhenLocked, onContinueWhenLocked = { flags.setContinueWhenLocked(it); continueWhenLocked = it; ClientTelemetry.settingChanged(context, Setting.ContinueWhenLocked, it) },
                cardWaitSeconds = cardWait, onCardWaitSeconds = { flags.setCardWaitSeconds(it); cardWait = it },
                cardWaitCancelsTask = cardWaitCancels, onCardWaitCancelsTask = { flags.setCardWaitCancelsTask(it); cardWaitCancels = it },
            ),
        )
        SettingsPage.AppPace -> AppPaceScreen(operatingPace, flags, onBack = back)
        SettingsPage.RoutebookSharing -> RoutebookSharingScreen(onBack = toHome)
        SettingsPage.Language -> LanguageScreen(language, onLanguage = { AppLanguage.set(context, it) }, onBack = toHome)
        SettingsPage.Capsule -> CapsuleScreen(capsuleMode, onMode = { flags.setCapsuleMode(it); capsuleMode = it }, onBack = toHome)
        SettingsPage.Sandbox -> SandboxScreen(onBack = toAdvanced)
        SettingsPage.Recovery -> RecoveryScreen(onBack = toAdvanced, onOpenSelfCheck = { page = SettingsPage.SelfCheck })
        SettingsPage.SelfCheck -> SelfCheckScreen(status, onBack = back)
        SettingsPage.ComputerAccess -> if (devToggle.checked) McpScreen(mcp, onBack = toAdvanced) else LaunchedEffect(Unit) { page = SettingsPage.Advanced }
        SettingsPage.Connectors -> mcpServers?.let { ConnectedAppsScreen(it, onBack = toHome) }
        // 应用商店精简包没有专业设置:MCP 服务器挂在设置首页,返回回首页
        SettingsPage.McpServers -> mcpServers?.let { McpServersScreen(it, onBack = if (BuildConfig.STORE) toHome else toAdvanced) }
        SettingsPage.Developer -> DeveloperOptionsScreen(
            speed, onSpeed = { flags.setSpeed(it); speed = it }, onBack = toAdvanced,
            grounding = visionConfig?.let { GroundingSetting(it.model, it.capabilities.groundingVerified) },
            onGrounding = { verified -> scope.launch { withContext(Dispatchers.IO) { store.setVisionGroundingVerified(verified) } } },
            onOpenRunStats = { page = SettingsPage.RunStats },
            rnBizPages = rnBizPages, onRnBizPages = { flags.setRnBizPages(it); rnBizPages = it },
            onOpenRnGallery = onOpenRnGallery,
            decisionMode = decisionMode.takeIf { !ownModels }, onDecisionMode = { flags.setDecisionModel(it); decisionMode = it },
            replayLocal = replayLocal, onReplayLocal = { flags.setReplayLocal(it); replayLocal = it; speed = flags.speedFlags() },
        )
        SettingsPage.RunStats -> RunStatsScreen(remember { RunStore(context).metrics }, onBack = back)
    }
    }
    }

    if (editingProxy) NetProxyDialog(
        initial = proxy.orEmpty(),
        onDismiss = { editingProxy = false },
        onSave = { v ->
            scope.launch {
                withContext(Dispatchers.IO) { proxies.set(v) }
                proxy = v.trim()
                editingProxy = false
            }
        },
    )

    if (editingAutoArchive) {
        AutoArchiveDialog(
            current = autoArchiveDays,
            onPick = { days ->
                flags.setAutoArchiveDays(days)
                autoArchiveDays = days
                editingAutoArchive = false
                // 选完马上按新设置跑一次,老对话立刻进归档
                (context.applicationContext as? ai.xianhuang.agent.HuangerApp)?.autoArchiveNow()
            },
            onDismiss = { editingAutoArchive = false },
        )
    }

    explaining?.let { p ->
        val e = StatusCopy.explain(p, androidRelease)
        AlertDialog(
            onDismissRequest = { explaining = null },
            title = { Text(e.title) },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text(e.body)
                    e.secondaryAction?.let { (label, destination) ->
                        TextButton(onClick = { explaining = null; fix(destination) }) { Text(label) }
                    }
                }
            },
            confirmButton = {
                if (e.action != null && e.fix != null) {
                    TextButton({ explaining = null; fix(e.fix) }) { Text(e.action) }
                } else {
                    TextButton({ explaining = null }) { Text(stringResource(R.string.ok_got_it)) }
                }
            },
            dismissButton = if (e.fix != null) ({ TextButton({ explaining = null }) { Text(stringResource(R.string.cancel)) } }) else null,
        )
    }
}

/** 不带状态的设置首页,便于测试。首页只列常用入口,高级能力统一从 [onOpenAdvanced] 进入。 */
@Composable
fun SettingsContent(
    status: SystemStatus,
    androidRelease: String,
    /** 当前主模型的名字;没有可用的主模型时为空(只用来算 [check] 的默认值;模型一行在专业设置里)。 */
    mainModel: String?,
    onBack: () -> Unit,
    onProblem: (Problem) -> Unit,
    onOpenPhoneOps: () -> Unit = {},
    onOpenDuringWork: () -> Unit = {},
    /** 「人格与朗读」:晃儿说话的风格(新对话默认)、自己写的人格、自动朗读回复。 */
    onOpenPersona: () -> Unit = {},
    /** 悬浮胶囊此刻的选择,写在「悬浮胶囊」一行的右边。 */
    capsuleMode: CapsuleMode = CapsuleMode.DEFAULT,
    onOpenCapsule: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    /** 「路书分享」二级页:自动分享、参考晃友的路书、删除并撤回全部。 */
    onOpenRoutebookSharing: () -> Unit = {},
    /** 此刻选的界面语言,写在「语言与外观」一行的右边。 */
    language: AppLanguage = AppLanguage.System,
    /** 此刻选的外观(跟随系统、一直浅色、一直深色),和语言一起写在「语言与外观」一行的右边。 */
    themeMode: ai.xianhuang.agent.settings.ThemeMode = ai.xianhuang.agent.settings.ThemeMode.System,
    onOpenLanguage: () -> Unit = {},
    onOpenMemory: (() -> Unit)? = null,
    /** 设置 › 记忆:记忆相关的开关都在这里(含定期整理)。 */
    onOpenMemorySettings: () -> Unit = {},
    /** 设置 › 运行记录(0.7.0.3 起设置主页直接进):最近的运行记录与 Trace 存储上限。 */
    onOpenRunRecords: () -> Unit = {},
    /** 自动归档:多久没有新消息的对话自动归档;0 表示关闭。 */
    autoArchiveDays: Int = 0,
    onOpenAutoArchive: () -> Unit = {},
    onOpenAdvanced: () -> Unit = {},
    versionName: String = "",
    updateVersion: String? = null,
    /** 过渡版:updateVersion 是新包名的闲晃,不是更高的版本。 */
    updateMigrate: Boolean = false,
    onOpenAbout: () -> Unit = {},
    onOpenAccount: () -> Unit = {},
    onOpenRoutebook: () -> Unit = {},
    /** 能不能发任务的检查,和对话页发送前同一个判断;没给时按 [mainModel] 有没有算。 */
    check: Prerequisites.Check = Prerequisites.check(status, hasMainModel = mainModel != null),
    /** 「连接应用」已接入几个;为 null 时不显示这一行(没有 MCP 能力的构建)。 */
    connectedApps: Int? = null,
    onOpenConnectedApps: () -> Unit = {},
    /** 应用商店精简包:手动添加的 MCP 服务器有几个;为 null 时不显示(完整包这一行在专业设置里)。 */
    customMcpServers: Int? = null,
    onOpenCustomMcpServers: () -> Unit = {},
) = ai.xianhuang.agent.ui.components.SettingsLookScope {
    // 应用商店精简包:只留对话用得到的几项(见 docs/dev/store-build.md)
    // 0.7.1.2 设置页外观(SettingsLook):Tokens 配色、无分隔线、橙色点缀图标,字号与下级页一致。原审计 · 设置:Figma Tokens(页面底 bg/page、分组 drawer/card r16)、MenuRow、TopNav 18 Bold、Tag、Button
    if (ai.xianhuang.agent.BuildConfig.STORE) PageScaffold(stringResource(R.string.settings_title), onBack) {
        GroupCard {
            ListRow(HuangerIcons.Phone, "账号", "手机号、退出登录、注销账号", first = true, onClick = onOpenAccount) { RowChevron() }
            ListRow(HuangerIcons.Globe, stringResource(R.string.settings_language_appearance), onClick = onOpenLanguage) {
                RowValue(languageAppearanceValue(languageLabel(language), appearanceLabel(themeMode),
                    bothSystem = language == AppLanguage.System && themeMode == ai.xianhuang.agent.settings.ThemeMode.System))
                RowChevron()
            }
            ListRow(HuangerIcons.Archive, stringResource(R.string.settings_auto_archive), stringResource(R.string.settings_auto_archive_sub),
                onClick = onOpenAutoArchive) {
                RowValue(
                    if (autoArchiveDays <= 0) stringResource(R.string.state_off)
                    else androidx.compose.ui.res.pluralStringResource(R.plurals.settings_auto_archive_days, autoArchiveDays, autoArchiveDays),
                )
                RowChevron()
            }
            ListRow(HuangerIcons.Spark, stringResource(R.string.memory_settings_title), "记忆、学技能的开关", onClick = onOpenMemorySettings) { RowChevron() }
            // 连接应用:商店包只列各 App 官方自己出的 MCP(目录 official=true)
            connectedApps?.let { n ->
                ListRow(HuangerIcons.Link, stringResource(R.string.connectors_title), stringResource(R.string.apps_row_sub),
                    onClick = onOpenConnectedApps) {
                    if (n > 0) RowValue(stringResource(R.string.mcp_servers_count, n))
                    RowChevron()
                }
            }
            // 自定义 MCP 服务器:用户自己填地址接入的远程服务(只有 HTTP 两种,没有 stdio)
            customMcpServers?.let { n ->
                ListRow(HuangerIcons.Link, stringResource(R.string.mcp_servers_title), stringResource(R.string.mcp_servers_empty_sub),
                    onClick = onOpenCustomMcpServers) {
                    if (n > 0) RowValue(stringResource(R.string.mcp_servers_count, n))
                    RowChevron()
                }
            }
        }
        GroupCard {
            ListRow(HuangerIcons.Info, stringResource(R.string.settings_about), first = true, onClick = onOpenAbout) {
                if (updateVersion != null) TrailingValue(AboutCopy.settingsValue(updateVersion, versionName)) else RowValue(versionName)
                RowChevron()
            }
        }
    } else PageScaffold(stringResource(R.string.settings_title), onBack) {
        StatusSummary(check, onProblem)

        GroupLabel(stringResource(R.string.settings_basic))
        GroupCard {
            // 0.6.17:模型(自定义模型)挪到专业设置,常用里第一行是手机操作
            ListRow(null, stringResource(R.string.settings_phone_ops), first = true, leading = xhIcon(XhIcon.Phone), leadingWidth = XhIconSize, onClick = onOpenPhoneOps) {
                PhoneOpsPill(status)
                RowChevron()
            }
            ListRow(null, stringResource(R.string.settings_during_work), stringResource(R.string.settings_during_work_sub), leading = xhIcon(XhIcon.Moon), leadingWidth = XhIconSize, onClick = onOpenDuringWork) { RowChevron() }
            ListRow(HuangerIcons.Speaker, stringResource(R.string.persona_title), stringResource(R.string.persona_settings_sub),
                onClick = onOpenPersona) { RowChevron() }
            ListRow(HuangerIcons.Message, CapsuleSettingsCopy.TITLE, CapsuleSettingsCopy.SUBTITLE, onClick = onOpenCapsule) {
                RowValue(CapsuleSettingsCopy.label(capsuleMode))
                RowChevron()
            }
            ListRow(null, stringResource(R.string.settings_language_appearance), leading = { BrowserIcon28() }, leadingWidth = XhIconSize, onClick = onOpenLanguage) {
                // 这一行管语言和外观两项:右边写两项此刻的设置(0.6.14 S12:原来只写语言,选了一直深色还显示「跟随系统」)
                RowValue(languageAppearanceValue(languageLabel(language), appearanceLabel(themeMode),
                    bothSystem = language == AppLanguage.System && themeMode == ai.xianhuang.agent.settings.ThemeMode.System))
                RowChevron()
            }
            val (notifText, notifTone) = StatusCopy.notificationSummary(status.notificationOverview().summary)
            ListRow(HuangerIcons.Bell, StatusCopy.NOTIFICATIONS, stringResource(R.string.settings_notif_sub), onClick = onOpenNotifications) {
                RowValue(notifText, notifTone)
                RowChevron()
            }
            connectedApps?.let { n ->
                ListRow(HuangerIcons.Link, stringResource(R.string.connectors_title), stringResource(R.string.apps_row_sub),
                    onClick = onOpenConnectedApps) {
                    if (n > 0) RowValue(stringResource(R.string.mcp_servers_count, n))
                    RowChevron()
                }
            }
            ListRow(null, stringResource(R.string.rb_settings_title), stringResource(R.string.rb_sharing_sub),
                leading = xhIcon(XhIcon.Routebook), leadingWidth = XhIconSize, onClick = onOpenRoutebookSharing) { RowChevron() }
            ListRow(null, stringResource(R.string.settings_auto_archive), stringResource(R.string.settings_auto_archive_sub),
                leading = xhIcon(XhIcon.Archive), leadingWidth = XhIconSize, onClick = onOpenAutoArchive) {
                RowValue(
                    if (autoArchiveDays <= 0) stringResource(R.string.state_off)
                    else androidx.compose.ui.res.pluralStringResource(R.plurals.settings_auto_archive_days, autoArchiveDays, autoArchiveDays),
                )
                RowChevron()
            }
        }

        // 0.6.5:闲晃账号挪到侧栏 Agent 状态卡;记忆与数据、路书在侧栏有大卡片入口;云端同步并入账号页的高级会员;0.7.0.2:密码箱移至安全中心
        GroupLabel(stringResource(R.string.settings_privacy))
        GroupCard {
            // 0.7.2.1:应用访问搬到 安全中心 › 应用权限 › 应用访问;运行记录留在这里
            ListRow(null, stringResource(R.string.memory_settings_title), stringResource(R.string.memory_settings_sub), first = true, leading = xhIcon(XhIcon.Memory), leadingWidth = XhIconSize, onClick = onOpenMemorySettings) { RowChevron() }
            ListRow(HuangerIcons.Doc, stringResource(R.string.dev_run_log), stringResource(R.string.safety_log_line), onClick = onOpenRunRecords) { RowChevron() }
        }

        GroupLabel(stringResource(R.string.settings_other))
        GroupCard {
            ListRow(HuangerIcons.Wrench, stringResource(R.string.settings_advanced), stringResource(R.string.settings_advanced_sub), first = true, onClick = onOpenAdvanced) { RowChevron() }
        }
        GroupCard {
            ListRow(HuangerIcons.Info, stringResource(R.string.settings_about), first = true, onClick = onOpenAbout) {
                TrailingValue(AboutCopy.settingsValue(updateVersion, versionName, updateMigrate))
                RowChevron()
            }
        }
        // 完全退出:停掉后台任务、收起胶囊和通知、撤掉定时,直到下次自己打开闲晃
        val quitCtx = androidx.compose.ui.platform.LocalContext.current
        var confirmQuit by remember { mutableStateOf(false) }
        GroupCard {
            ListRow(null, stringResource(R.string.settings_quit), stringResource(R.string.settings_quit_sub), first = true,
                leading = { androidx.compose.foundation.layout.Box(Modifier.size(XhIconSize), contentAlignment = Alignment.Center) { ai.xianhuang.agent.ui.components.AccentIcon(null, glyph = ai.xianhuang.agent.ui.components.AccentPower) } }, leadingWidth = XhIconSize,
                onClick = { confirmQuit = true }) {}
        }
        if (confirmQuit) ai.xianhuang.agent.ui.components.AlertDialog(
            onDismissRequest = { confirmQuit = false },
            title = { Text(stringResource(R.string.settings_quit_confirm_title)) },
            text = { Text(stringResource(R.string.settings_quit_confirm_body)) },
            confirmButton = { TextButton({ confirmQuit = false; ai.xianhuang.agent.quit.HuangerQuit.quit(quitCtx) }) { Text(stringResource(R.string.settings_quit)) } },
            dismissButton = { TextButton({ confirmQuit = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * 专业设置(0.7.0.2 重排),从上到下:自定义模型、实验功能(副屏 UHID 输入、副屏加速、开发者模式;前台模式已与副屏隔离合并至安全中心)、
 * 任务上限(步数上限、定时任务最长运行时间、每个任务的 Token 上限)、网络与连接、维护、运行记录(本地 Trace 存储上限),
 * 调试包另有开发者选项;各能力仍使用原来的完整子页。
 * [onOpenModels] 为 null 时不显示自定义模型一行(只测别的组时)。
 */
@Composable
fun AdvancedSettingsContent(
    onBack: () -> Unit,
    mainModel: String? = null,
    onOpenModels: (() -> Unit)? = null,
    onOpenSpeech: () -> Unit = {},
    uhidInput: Boolean = false,
    uhidState: UhidInputAvailability = UhidInputAvailability.Unknown,
    onUhidInput: (Boolean) -> Unit = {},
    proxy: String? = null,
    proxyNote: String? = null,
    onOpenProxy: () -> Unit = {},
    sandbox: SandboxStatus? = null,
    onOpenSandbox: () -> Unit = {},
    showRecovery: Boolean = true,
    onOpenRecovery: () -> Unit = {},
    developerMode: ai.xianhuang.agent.settings.DeveloperAccess.Toggle? = null,
    onDeveloperMode: (Boolean) -> Unit = {},
    computerAccess: Boolean? = null,
    onOpenComputerAccess: () -> Unit = {},
    mcpServersCount: Int? = null,
    onOpenMcpServers: () -> Unit = {},
    stepLimit: Int? = null,
    onStepLimit: (Int?) -> Unit = {},
    triggerRunMinutes: Int? = null,
    onTriggerRunMinutes: (Int?) -> Unit = {},
    sandboxBudgetMinutes: Int = ai.xianhuang.agent.settings.FeatureFlags.DEFAULT_SANDBOX_BUDGET_MINUTES,
    onSandboxBudgetMinutes: (Int) -> Unit = {},
    tokenBudget: Long? = null,
    onTokenBudget: (Long?) -> Unit = {},
    showDeveloper: Boolean = false,
    onOpenDeveloper: () -> Unit = {},
) {
    PageScaffold(stringResource(R.string.settings_advanced), onBack) {
        if (onOpenModels != null) {
            GroupLabel(stringResource(R.string.settings_custom_model))
            GroupCard { ModelSourceRow(mainModel, onOpenModels, onOpenSpeech, first = true) }
        }
        // 副屏加速 0.7.1.2 起不在客户端设开关:默认开,各 App 由运营后台控制(FeatureFlags.pageRules / page-rules 下发);
        // 0.7.2.1 删掉「已结束任务的过程卡只显示最近 5 步」,功能开关组只剩开发者模式(有资格时)
        developerMode?.let {
            GroupLabel(stringResource(R.string.settings_lab_group))
            GroupCard { DeveloperModeRow(it, onDeveloperMode, first = true) }
        }
        GroupLabel(stringResource(R.string.settings_experiments))
        GroupCard { UhidInputRow(uhidInput, uhidState, onUhidInput, first = true) }
        GroupLabel(stringResource(R.string.settings_during_work))
        TaskLimitRows(
            stepLimit = stepLimit, onStepLimit = onStepLimit,
            triggerRunMinutes = triggerRunMinutes, onTriggerRunMinutes = onTriggerRunMinutes,
            sandboxBudgetMinutes = sandboxBudgetMinutes, onSandboxBudgetMinutes = onSandboxBudgetMinutes,
            tokenBudget = tokenBudget, onTokenBudget = onTokenBudget,
        )
        val sandboxRow = sandbox?.takeIf { it !is SandboxStatus.Unsupported }
        if (proxy != null || sandboxRow != null || computerAccess != null || mcpServersCount != null) {
            GroupLabel(stringResource(R.string.settings_connections))
            GroupCard {
                var first = true
                fun take(): Boolean = first.also { first = false }
                proxy?.let {
                    ListRow(HuangerIcons.Link, NetProxyCopy.TITLE, proxyNote, first = take(), onClick = onOpenProxy) {
                        RowValue(NetProxyCopy.value(it))
                        RowChevron()
                    }
                }
                if (sandboxRow != null) {
                    ListRow(HuangerIcons.Terminal, stringResource(R.string.settings_sandbox), first = take(), onClick = onOpenSandbox) {
                        RowValue(sandboxValue(sandboxRow)); RowChevron()
                    }
                }
                computerAccess?.let { on ->
                    ListRow(HuangerIcons.Desktop, stringResource(R.string.mcp_title), first = take(), onClick = onOpenComputerAccess) {
                        RowValue(stringResource(if (on) R.string.state_on else R.string.state_off)); RowChevron()
                    }
                }
                mcpServersCount?.let { count ->
                    ListRow(HuangerIcons.Link, stringResource(R.string.mcp_servers_title), first = take(), onClick = onOpenMcpServers) {
                        RowValue(stringResource(R.string.mcp_servers_count, count)); RowChevron()
                    }
                }
            }
        }
        if (showRecovery) {
            GroupLabel(stringResource(R.string.settings_maintenance))
            GroupCard {
                ListRow(HuangerIcons.Wrench, stringResource(R.string.settings_recovery), first = true, onClick = onOpenRecovery) { RowChevron() }
            }
        }
        // 详细 Trace 默认在本机记录,这里设存储上限(默认 100 MiB,不依赖云端同步开关)
        GroupLabel(stringResource(R.string.dev_run_log))
        GroupCard { TraceSettingsRows() }
        if (showDeveloper) {
            GroupLabel(stringResource(R.string.settings_developer_group))
            GroupCard {
                ListRow(HuangerIcons.Code, stringResource(R.string.settings_developer), first = true, onClick = onOpenDeveloper) { RowChevron() }
            }
        }
    }
}

/**
 * 专业设置 › 自定义模型(0.6.17 从常用挪来):右边写此刻用的是官方还是自己的主模型;点开选模型来源
 * (官方云端 / 自己的订阅或 Key,后者进模型配置页)和语音转文字。
 */
@Composable
internal fun ModelSourceRow(mainModel: String?, onOpenModels: () -> Unit, onOpenSpeech: () -> Unit, first: Boolean = false) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val account = androidx.compose.runtime.remember { ai.xianhuang.agent.account.HuangerAccount.get(ctx) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val own by account.ownModels.collectAsState()
    var pickSource by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // 语音转文字并入「模型」:不再单独占一行(自己的模型在模型页里有这一项,官方模型在模型来源里)
    val app = ctx.applicationContext as? ai.xianhuang.agent.HuangerApp
    val user by account.user.collectAsState()
    val speechChoice = app?.speech?.choice?.collectAsState()?.value
    val speechLabel = when (speechChoice) {
        ai.xianhuang.agent.voice.SpeechChoice.Huanger -> if (user != null) "闲晃云端" else "闲晃云端（未登录）"
        ai.xianhuang.agent.voice.SpeechChoice.System -> "手机自带"
        ai.xianhuang.agent.voice.SpeechChoice.Off -> "不用"
        is ai.xianhuang.agent.voice.SpeechChoice.Doubao -> "豆包"
        is ai.xianhuang.agent.voice.SpeechChoice.Provider -> speechChoice.model
        else -> if (own) "自动" else "闲晃云端"
    }
    ListRow(HuangerIcons.Spark, stringResource(R.string.settings_custom_model),
        (if (own) "使用自己的订阅或 Key" else "闲晃官方云端模型") + " · 语音转文字:$speechLabel", first = first,
        onClick = { pickSource = true }) {
        RowValue(if (own) (mainModel ?: stringResource(R.string.settings_not_set)) else "官方")
        RowChevron()
    }
    if (pickSource) ai.xianhuang.agent.ui.components.AlertDialog(
        onDismissRequest = { pickSource = false },
        title = { Text("模型来源") },
        text = {
            androidx.compose.foundation.layout.Column {
                @Composable fun option(on: Boolean, title: String, sub: String, tag: String, pick: () -> Unit) =
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().clickable(onClick = pick).padding(vertical = 10.dp).testTag(tag),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = on, onClick = pick)
                        androidx.compose.foundation.layout.Column(Modifier.padding(start = 6.dp)) {
                            Text(title)
                            Text(sub, fontSize = 12.sp, color = HuangerTheme.colors.ink3)
                        }
                    }
                option(!own, "闲晃官方云端模型（推荐）", "不用配置，模型和语音识别由闲晃提供", "model-source-official") {
                    pickSource = false
                    if (own) scope.launch(kotlinx.coroutines.Dispatchers.IO) { account.useOwnModels(false) }
                }
                option(own, "使用自己的订阅或 Key", "进入模型配置页，用你自己的服务商", "model-source-own") {
                    pickSource = false
                    account.useOwnModels(true)
                    onOpenModels()
                }
                androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 6.dp))
                androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth().clickable { pickSource = false; onOpenSpeech() }.padding(vertical = 10.dp).testTag("model-speech"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.layout.Column(Modifier.weight(1f).padding(start = 6.dp)) {
                        Text("语音转文字")
                        Text("当前:$speechLabel；用闲晃云端识别时按时长计入点数", fontSize = 12.sp, color = HuangerTheme.colors.ink3)
                    }
                    RowChevron()
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton({ pickSource = false }) { Text("取消") } },
    )
}

/** 专业设置 › 实验功能里的一个普通开关行(删除前先问、过程卡只显示最近 5 步):点整行或开关都切换,没有额外弹窗。 */
/** 开关行一律用设计库 2.0 的 [ai.xianhuang.agent.ui.components.HuangerSwitch](44×26),不用 Material3 Switch(52×32,同组里会显大)。 */
@Composable
internal fun LabSwitchRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, on: Boolean, onChange: (Boolean) -> Unit, tag: String, first: Boolean = false) {
    ListRow(icon, title, subtitle, first = first, onClick = { onChange(!on) }) {
        ai.xianhuang.agent.ui.components.HuangerSwitch(on, onChange, Modifier.testTag(tag))
    }
}

/**
 * 专业设置 › 实验功能 › 开发者模式:打开后才出现「连接电脑(MCP)」。只给畅享会员:不是时开关置灰点不了,下面写「畅享会员可用」。
 */
@Composable
internal fun DeveloperModeRow(toggle: ai.xianhuang.agent.settings.DeveloperAccess.Toggle, onChange: (Boolean) -> Unit, first: Boolean = false) {
    ListRow(HuangerIcons.Code, stringResource(R.string.settings_dev_mode),
        stringResource(if (toggle.showMemberNote) R.string.settings_dev_mode_premium_only else R.string.settings_dev_mode_detail),
        first = first, onClick = if (toggle.enabled) ({ onChange(!toggle.checked) }) else null) {
        ai.xianhuang.agent.ui.components.HuangerSwitch(
            toggle.checked, onChange, Modifier.testTag("settings-dev-mode-switch"), enabled = toggle.enabled,
        )
    }
}

/**
 * 专业设置 › 实验功能 › 副屏UHID输入(原「副屏输入方式:UHID(实验)」)。默认关;打开前先弹风险说明。助手报不可用(没有 /dev/uhid、SELinux 拒绝、版本不够)时
 * 开关灰掉并写明原因;已经打开的仍可关掉。
 */
@Composable
internal fun UhidInputRow(on: Boolean, state: UhidInputAvailability, onChange: (Boolean) -> Unit, first: Boolean = false) {
    var confirming by remember { mutableStateOf(false) }
    val reason = when (state) {
        UhidInputAvailability.UnsupportedSdk -> R.string.uhid_reason_sdk
        UhidInputAvailability.NotShell -> R.string.uhid_reason_identity
        UhidInputAvailability.NoDevice -> R.string.uhid_reason_missing
        UhidInputAvailability.Denied -> R.string.uhid_reason_denied
        UhidInputAvailability.OldHelper -> R.string.uhid_reason_old_helper
        else -> null
    }
    val unavailable = reason != null && state != UhidInputAvailability.OldHelper
    val subtitle = when {
        reason != null -> stringResource(R.string.settings_uhid_unavailable, stringResource(reason))
        on -> stringResource(R.string.settings_uhid_on)
        else -> stringResource(R.string.settings_uhid_off)
    }
    val request: (Boolean) -> Unit = { want -> if (want) confirming = true else onChange(false) }
    ListRow(HuangerIcons.Hand, stringResource(R.string.settings_uhid), subtitle, first = first,
        onClick = if (unavailable && !on) null else ({ request(!on) })) {
        ai.xianhuang.agent.ui.components.HuangerSwitch(
            on, request, Modifier.testTag("settings-uhid-switch"), enabled = on || !unavailable,
        )
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(R.string.settings_uhid_confirm_title)) },
        text = { Text(stringResource(R.string.settings_uhid_confirm_body)) },
        confirmButton = {
            TextButton({ confirming = false; onChange(true) }, Modifier.testTag("settings-uhid-confirm")) {
                Text(stringResource(R.string.settings_uhid_confirm_ok))
            }
        },
        dismissButton = { TextButton({ confirming = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** 「手机操作」一行尾部的状态胶囊:无障碍和内置助手都就绪才是「可用」。 */
@Composable
private fun PhoneOpsPill(status: SystemStatus) {
    when {
        status.sdkInt < Prerequisites.MIN_SDK -> StatusPill(stringResource(R.string.pill_unsupported), PillTone.Neutral)
        status.builtinShell == BuiltinShellStatus.Running && status.accessibility == AccessibilityState.On -> StatusPill(stringResource(R.string.pill_available), PillTone.Ok)
        else -> StatusPill(stringResource(R.string.pill_needs_attention), PillTone.Warn)
    }
}

/** 03·Icons「图标 · 设置」里有的 28 图标,放在 MenuRow 左边。 */
private val XhIconSize = 28.dp
private fun xhIcon(icon: XhIcon): @Composable () -> Unit = { XhIconImage(icon) }

private fun sandboxValue(s: SandboxStatus): String = when (s) {
    is SandboxStatus.Ready -> tr(R.string.sandbox_ready)
    is SandboxStatus.Installing -> tr(R.string.sandbox_preparing)
    is SandboxStatus.Broken -> tr(R.string.pill_needs_attention)
    else -> tr(R.string.sandbox_not_prepared)
}

/**
 * 页面顶上的总状态:一切正常是「一切就绪」;否则变成第一个问题的提示,带修复按钮。
 * 焦点提醒改不了,只在手机操作页的「系统版本」一行里提示,不占这里。
 */
@Composable
private fun StatusSummary(check: Prerequisites.Check, onProblem: (Problem) -> Unit) {
    val problem = check.problems.firstOrNull { it != Problem.FocusMayLeak }
    if (problem == null) {
        StateCard(HuangerIcons.Check, stringResource(R.string.all_ready), stringResource(R.string.settings_all_ready_detail), TileTone.Ok, Modifier.testTag("settings-status"))
    } else {
        val copy = StatusCopy.banner(problem)
        StateCard(
            HuangerIcons.Exclaim, copy.title, copy.detail,
            if (problem in check.blockers) TileTone.Bad else TileTone.Warn,
            Modifier.testTag("settings-status"),
            leading = xhIcon(XhIcon.Warning),
        ) {
            HuangerButton(copy.link, { onProblem(problem) }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
        }
    }
}
