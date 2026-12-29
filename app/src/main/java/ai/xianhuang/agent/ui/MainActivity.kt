package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.ClientTelemetry.PermissionRequest
import ai.xianhuang.agent.i18n.AppLanguage
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import ai.xianhuang.agent.ui.components.KeyboardDismissArea
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.memory.MemoryRuntime
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import ai.xianhuang.agent.ui.components.BackStackKeys
import ai.xianhuang.agent.ui.components.BackStackStates
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.ui.platform.LocalContext
import ai.xianhuang.agent.cap.web.WebHandover
import ai.xianhuang.agent.cap.web.WebSites
import ai.xianhuang.agent.browser.UserBrowser
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.about.Diagnostics
import ai.xianhuang.agent.about.DiagnosticsCollector
import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.task.TriggerRuntime
import ai.xianhuang.agent.settings.SettingsJumper
import ai.xianhuang.agent.settings.SettingsSpot
import ai.xianhuang.agent.settings.SettingsSpots
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.ModelReadiness
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.settings.ProviderStore
import ai.xianhuang.agent.settings.SystemStatusMonitor
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.cap.phone.setup.DeveloperSettings
import ai.xianhuang.agent.cap.phone.setup.PairingNotifier
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.animationsOff
import ai.xianhuang.agent.ui.theme.appearanceDark
import ai.xianhuang.agent.ui.theme.systemBarsFor
import ai.xianhuang.agent.ui.theme.windowBackgroundFor

/** 进 App 后多久(再等主线程空闲)预热 RN 业务页。 */
private const val RN_PREWARM_DELAY_MS = 1_500L

class MainActivity : ComponentActivity() {
    private lateinit var monitor: SystemStatusMonitor
    /** 这个实例是启动时「正在准备」的占位(个人数据还在后台解开):生命周期回调里什么都不做。 */
    private var preparing = false
    private var requestedConversation by mutableStateOf<String?>(null)
    /** 通知带来的定位串(见 [ChatFocus]):打开 [requestedConversation] 后滚到那条消息并闪烁。 */
    private var requestedFocus: String? = null
    /** 通知等从外面点进来要打开的闲晃页面(`BizPage.encode` 的一行字);私聊通知的会话 id 也转成它。 */
    private var requestedBiz by mutableStateOf<String?>(null)
    /** 点了新版本通知:进「关于」并检查更新。 */
    private var requestedAbout by mutableStateOf(false)
    /** 点了「有新手机请求授权」通知:进「安全中心」核对配对码。 */
    private var requestedSafety by mutableStateOf(false)
    /** 别的 App 分享进来的内容,交给对话页填进输入框后清掉。 */
    private var incomingShare by mutableStateOf<ShareIn?>(null)

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionResult(PermissionRequest.Notifications, granted)
        // 用户选过「不再询问」时系统不再弹窗,只能去设置里打开
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) openNotificationSettings()
        monitor.refresh()
    }

    private val calendarPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.isNotEmpty()) permissionResult(PermissionRequest.Calendar, result.values.all { it })
        // 选过「不再询问」时系统不再弹窗,只能去应用信息页里打开
        if (!result.values.all { it } && !shouldShowRequestPermissionRationale(Manifest.permission.WRITE_CALENDAR)) {
            openFirst(listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))), SettingsSpots.calendar)
        }
        monitor.refresh()
    }
    /** 安排悬浮通知的说明卡:上次「去开启」做的是哪一步,回来后据此决定要不要接着说下一步(见 AgendaHeadsUpRule.askAgainAfterReturn)。 */
    private var headsUpStep: ai.xianhuang.agent.settings.HeadsUpStep? = null
    /** 系统里读到的安排提醒能不能弹出;回到前台时重读。 */
    private var headsUp by mutableStateOf<ai.xianhuang.agent.settings.AgendaHeadsUp.Snapshot?>(null)
    private val agendaNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionResult(PermissionRequest.AgendaNotifications, granted)
        // 选过「不再询问」时系统不再弹窗,只能去应用通知页里打开
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) openNotificationSettings()
        afterHeadsUpStep()
        monitor.refresh()
    }
    /** 私聊通知用的那一次请求:拒了不跳设置页。 */
    private val quietNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionResult(PermissionRequest.ChatNotifications, granted)
        monitor.refresh()
    }
    /** 手机操作引导走到配对一步自己发起的那一次请求([Fix.AskNotifications]):拒了、系统不肯弹框都留在引导页,页面上有「允许通知」按钮。 */
    private val guideNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionResult(PermissionRequest.Notifications, granted)
        monitor.refresh()
    }

    private fun permissionResult(request: PermissionRequest, granted: Boolean) =
        ai.xianhuang.agent.account.ClientTelemetry.permissionResult(this, request, granted)

    // 安卓 12 及以前套上 App 里选的语言;13 起系统自己套
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // 启动时还在后台解开/封存这个账号的记录(0.7.2.8):先只盖「正在准备」,不碰任何存储;做完再重建成正常界面
        if (!ai.xianhuang.agent.account.AccountData.ready) return showPreparing()
        // 首帧前就按外观设置窗口底色,不等 Compose:「一直深色」时换页那一帧不再露出浅色底
        windowBackgroundFor(ai.xianhuang.agent.ui.theme.appearanceDark(this))
        // 完全退出之后用户自己打开:恢复胶囊、定时和助手
        ai.xianhuang.agent.quit.HuangerQuit.resume(this)
        // 只在新打开时认通知/胶囊带来的对话:横竖屏切换重建时 intent 还是上次点进来的那个,
        // 再认一次就会从正在跑的任务切回那个旧对话(0.7.2.2 用户报「竖屏在跑任务,一横屏就换到另一个任务」)
        if (savedInstanceState == null) {
            requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)
            requestedFocus = intent.getStringExtra(EXTRA_FOCUS)
        }
        if (savedInstanceState == null) requestedBiz = bizFrom(intent)
        if (savedInstanceState == null) requestedAbout = aboutFrom(intent)
        if (savedInstanceState == null) requestedSafety = safetyFrom(intent)
        if (savedInstanceState == null && !BuildConfig.STORE) incomingShare = ShareIn.from(intent)
        monitor = SystemStatusMonitor(this, PhoneServices.of(this).shellControl)
        val store = ProviderStore.get(this)
        setContent {
            // 外观按设置来,改了当场换;系统栏图标的深浅跟着界面
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            HuangerTheme(dark = dark, reduceMotion = animationsOff(this)) {
                // 应用商店精简包首次运行:先弹「用户协议与隐私政策」,同意前不画 App 界面、不联网;不同意退出
                var consentNeeded by remember { mutableStateOf(PrivacyConsent.needed(this@MainActivity)) }
                if (consentNeeded) {
                    Box(Modifier.fillMaxSize().background(HuangerTheme.colors.bg))
                    PrivacyConsentDialog(
                        onAgree = { (application as HuangerApp).startAfterConsent(); consentNeeded = false },
                        onDecline = { finishAndRemoveTask() },
                    )
                    return@HuangerTheme
                }
                // 在输入框外面点一下或拖动就收起键盘,全 App 统一
                // 按住业务页底栏晃儿说话:页面换成对话页后手指的移动、松开由根上接着看(HeldVoiceRelay)
                KeyboardDismissArea(Modifier.fillMaxSize().trackHeldVoice(HeldVoice.relay)) {
                    HuangerRoot(store, monitor, ::perform, requestedConversation, { requestedConversation = null; requestedFocus = null },
                        incomingShare, { incomingShare = null }, requestedBiz, { requestedBiz = null },
                        requestedAbout, { requestedAbout = false },
                        requestedSafety = requestedSafety, onSafetyOpened = { requestedSafety = false },
                        requestedFocus = requestedFocus)
                }
                LegacyDataPrompt(application as HuangerApp)
                if (!BuildConfig.STORE) AgendaHeadsUpPrompt()
                // 路书授权升到 lushu-v5(不设步数门槛,短的也自动发到广场)后问一次;服务端开关 lushuReconsent 关着时不问
                if (!BuildConfig.STORE) LushuReconsentPrompt(application as HuangerApp)
                AccountDataRestartCover(application as HuangerApp)
                // 应用商店精简包:更新交给应用商店,不查新版、不弹更新
                if (!BuildConfig.STORE) {
                    // 强制升级:后端说这个版本不能用了,整屏盖住,只留检查更新、下载安装和反馈
                    val upgrade by ai.xianhuang.agent.account.UpgradeGate.required.collectAsState()
                    upgrade?.let { msg -> UpgradeRequiredScreen(msg, (application as HuangerApp).updates) }
                    // 版本更新浮层(0.6.17):新版本通知、晃儿通知、关于页拉起;强制升级时没有「稍后」
                    ReleaseSheetHost((application as HuangerApp).updates, upgradeRequired = upgrade != null)
                }
            }
        }
    }

    /** 启动时个人数据还在后台解开:只显示「正在准备」,做完重建成正常界面。 */
    private fun showPreparing() {
        preparing = true
        setContent { HuangerTheme(dark = false) { AccountDataPreparingCover() } }
        ai.xianhuang.agent.account.AccountData.whenReadyOnMain { if (!isFinishing && !isDestroyed) recreate() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedFocus = intent.getStringExtra(EXTRA_FOCUS)
        requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)
        bizFrom(intent)?.let { requestedBiz = it }
        if (aboutFrom(intent)) requestedAbout = true
        if (safetyFrom(intent)) requestedSafety = true
        if (!BuildConfig.STORE) ShareIn.from(intent)?.let { incomingShare = it }
    }

    private fun safetyFrom(intent: Intent): Boolean =
        intent.getBooleanExtra(ai.xianhuang.agent.realtime.SyncHandoffNotifier.EXTRA_OPEN_SAFETY, false).also {
            if (it) intent.removeExtra(ai.xianhuang.agent.realtime.SyncHandoffNotifier.EXTRA_OPEN_SAFETY)
        }

    /**
     * 新版本通知点进来:0.6.17 起直接拉起版本更新浮层([ai.xianhuang.agent.about.ReleaseSheet],浮层自己会查一次更新);
     * 0.6.16.1 弹的旧通知(只带 EXTRA_OPEN_ABOUT)仍进「关于」并马上检查更新。
     */
    private fun aboutFrom(intent: Intent): Boolean {
        ai.xianhuang.agent.about.ReleaseSheet.fromIntent(intent)?.let { offer ->
            ai.xianhuang.agent.about.ReleaseSheet.open(offer)
            ai.xianhuang.agent.realtime.ReleaseNotifier(this).cancel()
            return false
        }
        return intent.getBooleanExtra(ai.xianhuang.agent.realtime.ReleaseNotifier.EXTRA_OPEN_ABOUT, false).also {
            if (it) {
                intent.removeExtra(ai.xianhuang.agent.realtime.ReleaseNotifier.EXTRA_OPEN_ABOUT)
                (application as HuangerApp).updates.checkInBackground()
            }
        }
    }

    /** 外部入口:`EXTRA_OPEN_BIZ` 直接给页面;私聊通知只给会话 id,转成私聊页;分享链接(`ShareLinks`)转成店铺 / 景区 / 路线页。 */
    private fun bizFrom(intent: Intent): String? =
        intent.getStringExtra(EXTRA_OPEN_BIZ)
            ?: intent.getStringExtra(ai.xianhuang.agent.realtime.ImNotifier.EXTRA_CONVERSATION_ID)
                ?.let { ai.xianhuang.agent.ui.biz.BizPage.encode(ai.xianhuang.agent.ui.biz.BizPage.Conversation(it)) }
            ?: intent.data?.takeIf { intent.action == Intent.ACTION_VIEW }
                ?.let { ai.xianhuang.agent.ui.biz.ShareLinks.parse(it.scheme, it.host, it.path) }
                ?.let(ai.xianhuang.agent.ui.biz.BizPage::encode)

    override fun onStart() {
        super.onStart()
        if (preparing) return
        monitor.start()
        // 应用商店精简包:只悄悄查一次新版(有新版只提示、跳商店 / 官网);没有电脑连接、实时连接、会员活跃日和通知权限
        if (BuildConfig.STORE) {
            // 首次运行还没在隐私弹窗点「同意」:不联网
            if (!PrivacyConsent.needed(this)) (application as HuangerApp).updates.autoCheckInBackground()
            return
        }
        ai.xianhuang.agent.account.ClientTelemetry.record(this, ai.xianhuang.agent.account.ClientTelemetry.Event.Foreground)
        // 每次打开都悄悄查一次新版本(两分钟内连着打开的只查一次),失败不吭声
        (application as HuangerApp).updates.autoCheckInBackground()
        // 强制升级:问一次后端还拦不拦(运营调低最低版本后就放开)
        Thread { ai.xianhuang.agent.account.HuangerAccount.probeUpgrade() }.start()
        // 正版校验:登录着且凭证快过期时后台补取(后端 ADR 0062)
        if (ai.xianhuang.agent.account.HuangerAccount.get(this).signedIn) ai.xianhuang.agent.account.AppAttest.header()
        // 电脑连接开着、服务却不在(被系统停过、从后台没能起来):界面在前台时补起来
        (application as HuangerApp).mcp.ensureRunning()
        // 登录着:实时连接的前台服务被系统停过就补起来;第一次登录后要一次通知权限(私聊要弹通知)
        (application as HuangerApp).realtime.onAppForeground()
        // 会员「闲晃天数」:回到前台计一次活跃日(当天只发一次),顺带补弹离线错过的升级
        (application as HuangerApp).biz.onAppForeground()
    }

    /**
     * 安卓 13 起的通知权限,0.7.2.7 起改成用到时再要:不在启动 / 登录后马上要,而是用户第一次交给晃儿一件事
     * (任务开始跑,做完要通知他)时问一次;拒了不再追问(设置 › 通知里仍能去打开)。见 [NotificationAsk]。
     */
    internal fun askNotificationsOnce(onboarding: Boolean = false) {
        val prefs = getSharedPreferences("realtime", MODE_PRIVATE)
        val granted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val ask = NotificationAsk.shouldAsk(
            sdkInt = Build.VERSION.SDK_INT,
            signedIn = (application as HuangerApp).realtime.signedIn,
            granted = granted,
            askedBefore = prefs.getBoolean("asked_notifications", false),
            foreground = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED),
            onboarding = onboarding,
        )
        if (!ask) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        quietNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onResume() {
        super.onResume()
        if (preparing) return
        foreground = true
        monitor.refresh()
        // 从系统通知设置页回来:重新检测,已授权就不再提示,还差下一步再说一次
        afterHeadsUpStep()
        // 回到前台时按最新设置查一次自动归档(启动时也查过,这里照顾长期不退出的进程)
        (application as HuangerApp).autoArchiveNow()
    }

    override fun onStop() {
        if (preparing) return super.onStop()
        foreground = false
        monitor.stop()
        // 退到后台:输入草稿马上落盘,之后进程被收掉也还在
        (application as HuangerApp).chat.flushDrafts()
        super.onStop()
    }

    private val phone get() = PhoneServices.of(this)

    private fun perform(fix: Fix) {
        when (fix) {
            Fix.OpenAccessibility -> {
                // 这次授权一连上就把闲晃拉回前台(见 GrantReturn)
                ai.xianhuang.agent.cap.phone.a11y.GrantReturn.arm(this)
                openAccessibilitySettings()
            }
            Fix.OpenAppInfo -> openAppPermissions()
            Fix.AllowNotifications, Fix.AskNotifications -> {
                val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                // 用户自己点的,系统不再弹框才去设置页;页面自己发起的只弹框,不跳设置页
                when (NotificationAsk.step(byUser = fix == Fix.AllowNotifications, sdkInt = Build.VERSION.SDK_INT, granted = granted)) {
                    NotificationAsk.Step.AskThenSettings -> notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    NotificationAsk.Step.AskQuietly -> guideNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    NotificationAsk.Step.OpenSettings -> openNotificationSettings()
                    NotificationAsk.Step.Nothing -> Unit
                }
            }
            Fix.AllowCalendar -> calendarPermission.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
            Fix.OpenAttentionChannel -> openChannelSettings(TaskService.CHANNEL_ATTENTION)
            Fix.OpenResultChannel -> openChannelSettings(TaskService.CHANNEL_RESULT)
            Fix.OpenProgressChannel -> openChannelSettings(TaskService.CHANNEL_PROGRESS)
            Fix.OpenAgendaChannel -> { TaskService.ensureChannels(this); openChannelSettings(TaskService.CHANNEL_AGENDA) }
            Fix.OpenPairingChannel -> openChannelSettings(PairingNotifier.ensureChannel(this).id)
            Fix.AddModel, Fix.RepairOfficialModel -> Unit // 设置页、对话页自己处理
            // 换页由 HuangerRoot 处理
            Fix.OpenPhoneSetup, Fix.RepairPhoneHelper -> Unit
            Fix.RetryPhoneHelper -> phone.pairing.scope.launch {
                phone.sharedShell.reconnect()
                phone.shellControl.retry()
            }
            Fix.UnpairPhoneHelper -> phone.pairing.scope.launch { phone.recovery.unpair() }
            Fix.OpenAboutPhone -> openFirst(DeveloperSettings.aboutPhone(), SettingsSpots.aboutPhone)
            // 引导页「无线调试」一步跳的开发者选项页:要点的是「无线调试」
            Fix.OpenDeveloperOptions -> openFirst(DeveloperSettings.developerOptionsPage(), SettingsSpots.wirelessDebugging)
            Fix.OpenUsbDebugging -> openFirst(DeveloperSettings.usbDebuggingPage(), SettingsSpots.usbDebugging)
            Fix.OpenWirelessDebugging -> openFirst(DeveloperSettings.wirelessDebuggingPage(), SettingsSpots.wirelessDebugging)
            // Wi-Fi 页上要连哪个网络说不准,不画
            Fix.OpenWifi -> openFirst(DeveloperSettings.wifiPage())
        }
    }

    /**
     * 生成安排后的说明卡:按此刻实际缺的那一步说(通知权限、总开关、闹钟和提醒、频道、读不到的品牌开关)。
     * 有任务在跑或排队时先不弹,免得盖住任务界面(0.7.3.8 用户报:外卖下单途中弹出来),任务都结束了再弹;
     * 已授权(从系统页回来检测到)、或只剩去过一次的品牌页,就直接收起。
     */
    @Composable
    private fun AgendaHeadsUpPrompt() {
        val pending by ai.xianhuang.agent.settings.AgendaHeadsUp.pending.collectAsState()
        val runs by (application as HuangerApp).taskState.runs.collectAsState()
        val tasksRunning = runs.isNotEmpty()
        LaunchedEffect(Unit) { ai.xianhuang.agent.settings.AgendaHeadsUp.load(this@MainActivity) }
        // 等到这一轮任务都结束了才按此刻的系统状态读一次(任务途中用户可能已经从系统通知里开好了)
        LaunchedEffect(pending, tasksRunning) {
            if (pending && !tasksRunning) headsUp = ai.xianhuang.agent.settings.AgendaHeadsUp.read(this@MainActivity)
        }
        if (!pending) return
        val snap = headsUp ?: return
        val step = snap.step
        when (ai.xianhuang.agent.settings.AgendaHeadsUp.display(this, tasksRunning, step)) {
            ai.xianhuang.agent.settings.AgendaHeadsUpRule.Display.Wait -> return
            ai.xianhuang.agent.settings.AgendaHeadsUpRule.Display.Drop -> {
                LaunchedEffect(snap) { ai.xianhuang.agent.settings.AgendaHeadsUp.dismiss(this@MainActivity) }
                return
            }
            ai.xianhuang.agent.settings.AgendaHeadsUpRule.Display.Show -> Unit
        }
        if (step == null) return
        AgendaHeadsUpDialog(step, snap.switch, onGo = {
            ai.xianhuang.agent.settings.AgendaHeadsUp.went(this@MainActivity, step)
            headsUpStep = step
            openHeadsUpStep(step, snap.switch, snap.channelImportance)
        }, onLater = { ai.xianhuang.agent.settings.AgendaHeadsUp.dismiss(this@MainActivity) })
    }

    /** 说明卡「去开启」:按缺的那一步跳,并高亮那一页上要点的那一项(见 SettingsSpots.headsUp)。 */
    private fun openHeadsUpStep(step: ai.xianhuang.agent.settings.HeadsUpStep, switch: ai.xianhuang.agent.settings.HeadsUpSwitch, importance: Int?) {
        val spot = SettingsSpots.headsUp(step, switch, importance, appName())
        when (step) {
            ai.xianhuang.agent.settings.HeadsUpStep.RequestPermission -> agendaNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            ai.xianhuang.agent.settings.HeadsUpStep.OpenAppNotifications -> openFirst(listOf(appNotificationSettings()), spot)
            // 「闹钟和提醒」自己的授权页(和系统通知点进去的是同一页)
            ai.xianhuang.agent.settings.HeadsUpStep.OpenExactAlarm -> openFirst(listOf(TriggerRuntime.exactAlarmSettings(this)), spot)
            ai.xianhuang.agent.settings.HeadsUpStep.OpenChannel -> {
                TaskService.ensureChannels(this)
                openChannelSettings(TaskService.CHANNEL_AGENDA)
            }
            // 品牌 ROM 的悬浮 / 横幅开关在本 App 的通知设置页(各家自己的那一页);打不开退回应用信息页
            ai.xianhuang.agent.settings.HeadsUpStep.OpenBrandSwitch -> openFirst(listOf(appNotificationSettings(),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))), spot)
        }
    }

    private fun appName() = applicationInfo.loadLabel(packageManager).toString()

    /** 去过系统页(或系统权限框)回来:重读;换到了下一步才再弹一次说明。 */
    private fun afterHeadsUpStep() {
        val snap = runCatching { ai.xianhuang.agent.settings.AgendaHeadsUp.read(this) }.getOrNull() ?: return
        headsUp = snap
        val previous = headsUpStep ?: return
        headsUpStep = null
        ai.xianhuang.agent.settings.AgendaHeadsUp.returned(this, previous, snap.step)
    }

    private fun appNotificationSettings() =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)

    private fun openNotificationSettings() = openFirst(listOf(appNotificationSettings()), SettingsSpots.appNotifications(appName()))

    /**
     * 直接打开某个通知频道的设置页,高亮会弹出的那个开关(频道被关了高亮频道开关);
     * 频道里的弹出开关受应用级总开关管的机型(小米,或这台手机上见过频道页没有那一行的)先去应用通知页,一步步指过去(见 SettingsSpots.channelRoute);
     * 系统没有这个页面时退回应用通知总页,高亮总开关。
     */
    private fun openChannelSettings(channelId: String) {
        val channelPage = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        val channel = runCatching { getSystemService(android.app.NotificationManager::class.java)?.getNotificationChannel(channelId) }.getOrNull()
        val route = SettingsSpots.channelRoute(ai.xianhuang.agent.settings.AgendaHeadsUp.switch, channel?.importance, channel?.name?.toString().orEmpty(),
            gateSeen = ai.xianhuang.agent.settings.AgendaHeadsUp.gateSeen(this))
        if (route.viaAppPage && openFirst(listOf(appNotificationSettings()), route.spot)) return
        if (!openFirst(listOf(channelPage), if (route.viaAppPage) SettingsSpots.channel(ai.xianhuang.agent.settings.AgendaHeadsUp.switch, channel?.importance) else route.spot))
            openNotificationSettings()
    }

    /**
     * 依次试,第一个真正打开的就用:各家设置页不一定都认同一个入口。
     * 不能只看 resolveActivity:荣耀等机型查得到开发者选项页,真去打开却抛 SecurityException(页面没导出),
     * 以前只认 ActivityNotFoundException,一抛就停在原地。现在打开失败(任何异常)就换下一个。
     */
    private fun openFirst(intents: List<Intent>, spot: SettingsSpot? = null): Boolean = openSettingsFirst(intents, spot)

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no activity for ${intent.action}", e)
        }
    }

    companion object {
        const val EXTRA_OPEN_CONVERSATION = "open_conversation"
        /**
         * 和 [EXTRA_OPEN_CONVERSATION] 一起:打开后定位到哪条消息并闪烁(定位串,见 [ChatFocus])。
         * 定时提醒/定时任务/结果通知、晃儿通知列表都走这一个;运行编号用 `ChatFocus.run` 包成 `run:<key>`。
         */
        const val EXTRA_FOCUS = "open_conversation_focus"
        /** 打开闲晃的某一页(私聊、消息盒子、路线……):值是 `BizPage.encode` 的结果,见 `BizLinks`。 */
        const val EXTRA_OPEN_BIZ = "open_biz"
        private const val TAG = "HuangerMain"

        /** 主界面(对话)此刻是否在前台可见:onResume 起、onStop 止。任务完成时据此决定弹不弹完成通知(移植上游 Mika 29774152d)。 */
        @Volatile var foreground: Boolean = false
            internal set
    }
}

/** 用系统浏览器打开外部链接(GitHub、X 等);没有浏览器时提示一句。 */
internal fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, AboutCopy.NO_BROWSER, Toast.LENGTH_SHORT).show()
    }
}

/**
 * 依次试,第一个真正打开的就用:各家设置页不一定都认同一个入口。
 * 不能只看 resolveActivity:荣耀等机型查得到开发者选项页,真去打开却抛 SecurityException(页面没导出);
 * 小米 HyperOS 的无障碍详情页要系统权限,同样抛 SecurityException。打开失败(任何异常)就换下一个。
 */
internal fun Context.openSettingsFirst(intents: List<Intent>, spot: SettingsSpot? = null): Boolean = SettingsJumper.open(this, intents, spot)

/** 去打开闲晃的无障碍:先直达闲晃自己的开关页,打不开再退回无障碍设置(高亮「已下载的应用」),见 AccessibilityPage。 */
internal fun Context.openAccessibilitySettings(): Boolean = openSettingsFirst(
    ai.xianhuang.agent.cap.phone.setup.AccessibilityPage.intents(Build.VERSION.SDK_INT,
        android.content.ComponentName(this, ai.xianhuang.agent.a11y.HuangerAccessibilityService::class.java)),
)

/** 去放开「受限制的设置」:小米直达本 App 的「权限管理」页,打不开或别的手机进应用信息页,见 AppPermissionPage。 */
internal fun Context.openAppPermissions(): Boolean = openSettingsFirst(
    ai.xianhuang.agent.cap.phone.setup.AppPermissionPage.intents(ai.xianhuang.agent.cap.phone.setup.XiaomiSystem.isXiaomi, packageName),
)

/** 依次试 [candidates],第一个 [start] 成功的就停;都不行返回 false。系统设置页各家不一定都有,靠这个退回通用页。 */
internal fun <T> firstThatStarts(candidates: List<T>, start: (T) -> Boolean): Boolean = candidates.any(start)

/**
 * 页面切换:对话页是根,侧栏和设置等入口把页面压进 [NavStack],返回键和页面上的返回按钮都走 [NavStack.back]。
 * 各页面只通过回调进出,不知道彼此。
 */
@Composable
private fun HuangerRoot(store: ProviderStore, monitor: SystemStatusMonitor, activityFix: (Fix) -> Unit,
    requestedConversation: String?, onConversationOpened: () -> Unit,
    share: ShareIn? = null, onShareTaken: () -> Unit = {},
    requestedBiz: String? = null, onBizOpened: () -> Unit = {},
    requestedAbout: Boolean = false, onAboutOpened: () -> Unit = {},
    requestedSafety: Boolean = false, onSafetyOpened: () -> Unit = {},
    /** 和 [requestedConversation] 一起从通知来的定位串(见 [ChatFocus]);没有为 null。 */
    requestedFocus: String? = null) {
    val status by monitor.status.collectAsState()
    val context = LocalContext.current
    val app = context.applicationContext as HuangerApp
    val phoneSetup = remember { PhoneServices.of(context).setupPrompt }
    // 第一次打开:欢迎 → 配置模型 → 手机操作;配过模型的跳过前两步,手机操作已就绪或看过引导的跳过最后一步
    // 0.7.2.7 起只剩登录一步:欢迎页和开场手机操作引导去掉,手机操作权限第一次用到时由询问卡引过去
    fun onboardingInputs() = Onboarding.Inputs(signedIn = app.account.ready())
    // 冷启动第一帧就按登录态定好起始页(0.7.1 X60 / 0.7.0.3 V2357A):以前页面栈初值是对话页,
    // 上手第一步要等 LaunchedEffect 才压上去,没登录时偶尔先画出一帧完整主页再跳登录页。
    // 登录态是同步从本机读的(HuangerAccount.load),这里只是把原来首帧后的同一次判断挪到首帧前,已登录的不多做事。
    val firstStep = remember { Onboarding.start(onboardingInputs()) }
    val nav = rememberNavStack(Onboarding.initialStack(firstStep))
    // 闲晃二级页面自己的页面栈;整个容器在 nav 里只占一层 Route.Biz
    val bizNav = androidx.compose.runtime.saveable.rememberSaveable(saver = ai.xianhuang.agent.ui.biz.BizNavigator.Saver) { ai.xianhuang.agent.ui.biz.BizNavigator() }
    // 对话页的底 Tab 状态放在这里:从业务页点「晃儿」回来时还在,接着放收起动画
    val chatTabs = remember { ChatTabs() }
    /** [overCurrent]:业务页正显示着时压在当前页上(返回回到原来那页),不换掉整个业务页栈。 */
    fun openBiz(page: ai.xianhuang.agent.ui.biz.BizPage, overCurrent: Boolean = false) {
        // 「闲晃有新版本」不是页面:只拉起版本更新浮层(BizNavigator.start 里处理),不进业务页
        if (page is ai.xianhuang.agent.ui.biz.BizPage.Release) { bizNav.start(page); return }
        bizNav.enter(page, showing = overCurrent && nav.current == Route.Biz)
        nav.push(Route.Biz)
    }
    // 从设置页「重新配对」进来时先回到配对一步
    var setupRepair by rememberSaveable { mutableStateOf(false) }
    // 首次上手正在走哪一步;为空时不在上手流程里。配置模型页从哪儿来就回哪儿去
    var onboarding by rememberSaveable { mutableStateOf(firstStep) }
    val roles by store.roles.collectAsState()
    val accountUser by app.account.user.collectAsState()
    val visibleRoute = nav.current
    val telemetryAccount = accountUser?.accountId
    val visibleBiz = bizNav.current.takeIf { visibleRoute == Route.Biz }
    LaunchedEffect(visibleRoute, telemetryAccount) {
        if (telemetryAccount != null) ai.xianhuang.agent.account.ClientTelemetry.screen(context, visibleRoute)
    }
    LaunchedEffect(visibleBiz, telemetryAccount) {
        if (telemetryAccount != null && visibleBiz != null) {
            ai.xianhuang.agent.account.BizTelemetryPage.of(visibleBiz)?.let {
                ai.xianhuang.agent.account.ClientTelemetry.bizScreen(context, it)
            }
        }
    }
    val ownModels by app.account.ownModels.collectAsState()
    val hasMain = ModelReadiness.hasMainModel(roles)
    val officialModels = ModelReadiness.official(accountUser != null, ownModels)
    // 发送前、设置首页、手机操作页同一个判断(#24)
    val check = Prerequisites.check(status, hasMain, officialModels)
    val repairScope = rememberCoroutineScope()
    // 官方模型模式下缺主模型:先自己接一次;接不上(登录已失效)ensureModels 会退出本机,下面的登录态监听带回登录页
    fun repairOfficialModel(userAsked: Boolean) = repairScope.launch {
        val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.account.ensureModels() }.getOrDefault(HuangerAccount.Ensure.Failed) }
        when (r) {
            HuangerAccount.Ensure.SignedOut -> Toast.makeText(context, context.getString(ai.xianhuang.agent.R.string.official_model_signed_out), Toast.LENGTH_LONG).show()
            HuangerAccount.Ensure.Failed -> if (userAsked) Toast.makeText(context, context.getString(ai.xianhuang.agent.R.string.official_model_failed), Toast.LENGTH_LONG).show()
            else -> Unit
        }
    }
    LaunchedEffect(officialModels, hasMain) { if (officialModels && !hasMain) repairOfficialModel(userAsked = false) }
    val onFix: (Fix) -> Unit = { fix ->
        ai.xianhuang.agent.account.ClientTelemetry.fix(context, fix)
        when (fix) {
            Fix.AddModel -> nav.push(Route.Models)
            Fix.RepairOfficialModel -> repairOfficialModel(userAsked = true)
            Fix.OpenPhoneSetup, Fix.RepairPhoneHelper -> {
                setupRepair = fix == Fix.RepairPhoneHelper
                nav.push(Route.PhoneSetup)
            }
            else -> activityFix(fix)
        }
    }
    var runId by rememberSaveable { mutableStateOf<String?>(null) }
    /** 下一次进「安全中心 › 应用权限」时先打开哪一页(旧的 设置 › 应用访问 入口重定向用);进去后还原成菜单。 */
    var appPermStart by remember { mutableStateOf(AppPermPage.Menu) }
    val openAppPermissions: (AppPermPage) -> Unit = { p -> appPermStart = p; nav.push(Route.AppPermissions) }
    // 应用权限里撤销「始终 / 使用期间允许」:新开一段对话,话替用户写好,用户看过再发
    val askHuanger: (String) -> Unit = { text -> app.chat.newConversation(); app.chat.input(text); nav.reset() }
    var sourceRunId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceLegacyText by rememberSaveable { mutableStateOf<String?>(null) }
    // 查到的新版本:侧栏、设置首页、关于页的红点都看它
    val updateState by app.updates.state.collectAsState()
    var safetyAutoReview by rememberSaveable { mutableStateOf(false) }
    // 点了新版本通知:进「关于 › 检查更新」(检查已在 aboutFrom 里发起)
    LaunchedEffect(requestedAbout) {
        if (requestedAbout) {
            nav.reset()
            nav.push(Route.About)
            onAboutOpened()
        }
    }
    // 点了「有新手机请求授权」通知:进「安全中心」并直接拉起核对配对码弹窗
    LaunchedEffect(requestedSafety) {
        if (requestedSafety) {
            safetyAutoReview = true
            nav.reset()
            nav.push(Route.Safety)
            onSafetyOpened()
        }
    }
    LaunchedEffect(requestedConversation) {
        if (requestedConversation != null) {
            app.chat.openConversation(requestedConversation)
            // 晃儿通知点进来(0.6.17):滚到那条消息并闪烁;找不到就照常停在末尾
            app.chat.focusMessage(requestedConversation, requestedFocus)
            nav.reset()
            onConversationOpened()
        }
    }
    // 分享进来:放进一个新对话的输入草稿(当前对话有任务在跑时也不打断它,别的对话的草稿不动),等用户补一句再发
    LaunchedEffect(share) {
        val s = share ?: return@LaunchedEffect
        nav.reset()
        app.chat.receiveShare(s)
        onShareTaken()
    }
    // 定时任务开始了:用户此刻没在跟别的任务、也没在打字时,把那个对话前置显示(看得到它的副屏小窗);
    // 正在别的对话里做事时不抢,侧栏「进行中」和通知里都能点过去
    val triggerStarted by app.taskState.triggerStarted.collectAsState()
    LaunchedEffect(triggerStarted) {
        val id = triggerStarted ?: return@LaunchedEffect
        app.taskState._triggerStarted.value = null
        val chat = app.chat.ui.value
        if (chat.conversationId != id && !app.chat.busy() && chat.input.isBlank() && chat.attachments.isEmpty() && chat.quote == null) {
            app.chat.openConversation(id)
            nav.reset()
        }
    }
    val release = remember { Build.VERSION.RELEASE }
    // 结果卡片上点了「看看」(学到的技能草稿):打开技能页
    val memoryRuntime = remember { MemoryRuntime.of(context) }
    val openMemory by memoryRuntime.openRequest.collectAsState()
    LaunchedEffect(openMemory) { if (openMemory != null) nav.push(Route.Skills) }
    val introScope = rememberCoroutineScope()
    fun goOnboarding(step: OnboardingStep?) {
        onboarding = step
        // 上手的每一步都直接放在对话页上面一层,做完回到对话页
        when (val route = Onboarding.route(step)) {
            null -> nav.reset()
            else -> nav.show(route)
        }
    }
    LaunchedEffect(Unit) {
        if (onboarding == null) Onboarding.start(onboardingInputs())?.let(::goOnboarding)
    }
    // 网关会话失效(过期、在别处退出)时回到登录页
    val signedInUser by app.account.user.collectAsState()
    LaunchedEffect(signedInUser) { if (signedInUser == null && onboarding != OnboardingStep.Login) goOnboarding(OnboardingStep.Login) }
    val phoneSetupNeeded by phoneSetup.needed.collectAsState()
    // 闲晃业务:只在闲晃账号登录、基础层装上时有(侧栏四个入口、对话里的卡片、二级页面)
    // 应用商店精简包:没有业务页(发现、安排、晃友、我的、私聊、会员)
    val bizPages = remember(signedInUser) { if (signedInUser == null || BuildConfig.STORE) null else ai.xianhuang.agent.ui.biz.BizWiring.pages(context) }
    LaunchedEffect(requestedBiz, bizPages) {
        val page = requestedBiz?.let(ai.xianhuang.agent.ui.biz.BizPage::decode)
        // 点系统通知进来时正在业务页(如晃儿通知列表)上:压在上面,返回回到那一页(XH8-023)
        if (page != null && bizPages != null) { openBiz(page, overCurrent = true); onBizOpened() }
    }
    // 业务页走 RN 时:进 App 后等主线程空下来(首屏画完、没在动),预热 RN 引擎并预渲染「我的」,
    // 第一次点进去不再整页空一下(RnHost.prewarm)。一个进程只做一次。
    LaunchedEffect(bizPages) {
        if (bizPages == null || !ai.xianhuang.agent.settings.FeatureFlags.get(context).rnBizPages()) return@LaunchedEffect
        kotlinx.coroutines.delay(RN_PREWARM_DELAY_MS)
        android.os.Looper.myQueue().addIdleHandler {
            ai.xianhuang.agent.rn.RnHost.prewarm(context, listOf("XhMe"))
            false
        }
    }
    var bizFeedback by rememberSaveable { mutableStateOf(false) }
    if (bizFeedback) HuangerFeedbackDialog(BuildConfig.VERSION_NAME, onDismiss = { bizFeedback = false })
    // 侧栏「晃友群」:群二维码浮层(HyGroupSheet),换群改 HyGroup
    var hyGroup by rememberSaveable { mutableStateOf(false) }
    if (hyGroup) HyGroupSheet(onDismiss = { hyGroup = false })
    // 会员升级庆祝(实时推送、活跃日、离线补弹);「去看看」进会员中心
    val celebrations by app.biz.membership.celebrations.pending.collectAsState()
    // 0727:等结果卡展示完再弹(CelebrationGate):任务在跑、正在自动分享时不弹;结果卡刚出来或分享状态刚变,先停留一会儿
    val chatUi by app.chat.ui.collectAsState()
    val lastEx = chatUi.exchanges.lastOrNull()
    val celebrationBusy = chatUi.exchanges.any { ex ->
        ex.status !is ExchangeStatus.Done && ex.status !is ExchangeStatus.Failed &&
            ex.status !is ExchangeStatus.Cancelled && ex.status !is ExchangeStatus.Elsewhere
    } || lastEx?.share?.state == ai.xianhuang.agent.lushu.ShareState.AUTO
    val cardKey = lastEx?.let { listOf(it.runId, it.status::class.simpleName, it.share?.state, it.share?.lifecycle, it.share?.shareId) }
    var cardChangedAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(cardKey) { if (cardKey != null) cardChangedAt = System.currentTimeMillis() }
    var celebrationReady by remember { mutableStateOf(false) }
    LaunchedEffect(celebrations.isNotEmpty(), celebrationBusy, cardChangedAt) {
        celebrationReady = false
        if (celebrations.isEmpty()) return@LaunchedEffect
        val wait = ai.xianhuang.agent.ui.biz.CelebrationGate.waitMs(celebrationBusy, cardChangedAt, System.currentTimeMillis()) ?: return@LaunchedEffect
        if (wait > 0) kotlinx.coroutines.delay(wait)
        celebrationReady = true
    }
    if (bizPages != null && celebrationReady) ai.xianhuang.agent.ui.biz.CelebrationDialog(celebrations, app.biz.membership.celebrations::shown) {
        // 在晃儿通知等业务页上弹出时「去看看」压在当前页上:返回回到原来那页,不整个退回首页(XH8-023)
        openBiz(ai.xianhuang.agent.ui.biz.BizPage.Membership, overCurrent = true)
    }
    // 页面有自己的返回处理时(设置页里的子页、侧栏)由它们先接;这里只管退回上一页
    // 没登录停在登录页时返回键退出 App(不弹掉登录页露出对话页,g1-D1)
    BackHandler(enabled = nav.canGoBack) {
        if (nav.backLeavesApp(signedInUser != null)) (context as? android.app.Activity)?.finish() else nav.back()
    }
    val back: () -> Unit = { nav.back() }
    // 左侧栏:对话页和业务页(发现、安排、晃友、我的及其子页面)用同一个(0.6.16.1 业务页也能左边缘右滑打开)
    @Composable
    fun AppDrawer(overPage: Boolean, content: @Composable (openDrawer: () -> Unit, openHistory: () -> Unit) -> Unit) = ChatWithDrawer(
            vm = app.chat,
            check = check,
            reduceMotion = HuangerTheme.reduceMotion,
            conversations = { ConversationStore.shared(context).list() },
            archivedConversations = { ConversationStore.shared(context).list(includeArchived = true) },
            conversationChanges = ConversationStore.shared(context).changes,
            conversationTitle = { ConversationStore.shared(context).title(it) },
            search = ConversationStore.shared(context).search,
            onMemory = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerMemory); nav.enterFromDrawer { nav.push(Route.Memory) } },
            onSkills = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerSkills); nav.enterFromDrawer { nav.push(Route.Skills) } },
            onSettings = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerSettings); nav.enterFromDrawer { nav.push(Route.Settings) } },
            onSafety = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerSafety); nav.enterFromDrawer { nav.push(Route.Safety) } },
            onBrowser = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerBrowser); nav.enterFromDrawer { nav.push(Route.Browser) } },
            onScreens = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerScreens); nav.enterFromDrawer { nav.push(Route.Screens) } },
            // 0.6.5 侧栏:Agent 状态卡进账号页;用户卡进「我的」(带底栏);路书大卡进合并后的路书页
            onAccount = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerAccount); nav.enterFromDrawer { nav.push(Route.Account) } },
            onProfile = { if (bizPages != null) nav.enterFromDrawer { openBiz(ai.xianhuang.agent.ui.biz.BizPage.Tab(ai.xianhuang.agent.ui.biz.BizTab.Me)) } else goOnboarding(OnboardingStep.Login) },
            onLushu = { ai.xianhuang.agent.account.ClientTelemetry.action(context, ai.xianhuang.agent.account.ClientTelemetry.Action.DrawerLushu); nav.enterFromDrawer { nav.push(Route.MyLushu) } },
            onGroup = { hyGroup = true },
            // 活动横幅里的 App 内链接(xianhuang://page/<页面码>):认得出才进;要登录的业务页没登录时先去登录
            onEventPage = { code ->
                val page = ai.xianhuang.agent.ui.biz.BizPage.decode(code)
                when {
                    page == null -> Unit
                    bizPages != null -> nav.enterFromDrawer { openBiz(page) }
                    else -> goOnboarding(OnboardingStep.Login)
                }
            },
            // AI Phone Use 大赛入口:进 RN 活动页(要登录;没登录先去登录)
            onCampaign = {
                if (bizPages != null) nav.enterFromDrawer { openBiz(ai.xianhuang.agent.ui.biz.BizPage.Rn("XhCampaign")) }
                else goOnboarding(OnboardingStep.Login)
            },
            // 没主模型时先去配模型,否则去手机操作设置
            onPrepare = { nav.enterFromDrawer { onFix(if (check.problems.any { it is ai.xianhuang.agent.settings.Problem.NoModel }) Fix.AddModel else Fix.OpenPhoneSetup) } },
            // 从侧栏进去的页面(含 RN 业务页经 nav.back 退出)一路退回来时侧栏重新打开
            // 业务页上的侧栏不参与「从侧栏进去再退回来重新打开」,也不管返回(返回仍回上一级)
            reopen = !overPage && nav.reopenDrawer,
            onReopened = nav::drawerReopened,
            // 从安排、晃儿提醒、后台屏打开的对话:系统返回回到来源页;没有来源时返回打开侧栏
            onBack = if (!overPage && nav.chatHasSource) back else null,
            updateAvailable = AboutCopy.drawerDot(updateState),
            // 业务页上的侧栏:新开 / 点开对话后回对话页
            overPage = overPage,
            onShowChat = { nav.reset() },
            // 副屏接管期间(你在小窗里亲手操作)横滑不拉侧栏,交回后恢复(0.7.2.7,见 TakeoverSwipeLock)
            userOperatingPip = TakeoverSwipeLock.userOperating(
                handControl = app.taskState.handControl.collectAsState().value,
                screenHandControl = ComparisonHandsUi.anyHandControl(app.taskState.comparisonScreens.collectAsState().value),
                payOnPip = app.taskState.payOnPip.collectAsState().value,
            ),
            content = content,
        )
    // 每一层页面的界面状态挂在页面栈上(0.6.17):进下一页再返回,列表回到进去时的位置(设置、账号与会员……都是);
    // 对话页不论压在第几层都共用一份(列表位置和输入内容)。退出去的那层状态丢掉,下次进来从顶上开始。
    BackStackStates(BackStackKeys.of(nav.stack, Route::name, shared = { it == Route.Chat })) { _ ->
    when (nav.current) {
        Route.PhoneSetup -> PhoneSetupScreen(status, setupRepair, onFix) {
            phoneSetup.markGuideSeen()
            phoneSetup.closed()
            nav.back()
        }
        Route.Welcome -> LoginScreen(
            // 登录后这个账号有封存的记录要解开:App 马上重启进程,这里不再往下走欢迎页(否则欢迎页闪一下就黑屏,
            // 重启后欢迎页「看过」的记录随封存包回来,直接进了对话);由 AccountDataRestartCover 盖住等重启
            onDone = {
                if (!app.restartingForAccountData.value) {
                    ai.xianhuang.agent.account.ClientTelemetry.record(context, ai.xianhuang.agent.account.ClientTelemetry.Event.Foreground)
                    goOnboarding(Onboarding.next(OnboardingStep.Login, onboardingInputs()))
                }
            },
        )
        // 欢迎页(晃儿交代三件事)0.7.2.7 起不再出现;旧版保存下来的页面栈里若还有它,直接回对话页
        Route.Intro -> LaunchedEffect(Unit) { goOnboarding(null) }
        Route.Chat -> {
            // 对话页重新看得见(回到前台、从别的页面回来):补上别处存进来的轮次,接上别处开始的任务
            LifecycleStartEffect(Unit) {
                app.chat.refresh()
                onStopOrDispose {}
            }
            // 包名迁移:旧包提示装新版、新版装好后卸旧版;新包发现旧包还在时提示卸载
            if (!BuildConfig.STORE) {
                PackageMigrationPrompt(updateState)
                // 注册送会员已到账(0.6.16 起后端自动发放):登录后第一次进对话页弹一次;「去看看会员权益」进账号与会员页
                SignupWelcomePrompt(onOpenBenefits = { nav.push(Route.Account) })
                // 登录了已加密的账号、这台手机还没有同步钥匙:主动引导输入恢复码或用旧手机授权(0.7.0.3)
                SyncUnlockPrompt()
            }
            // 通知权限用到时再要(0.7.2.7):第一次交给晃儿一件事、任务开始跑时问一次(做完 / 要你拍板时靠通知叫你)
            val chatUi by app.chat.ui.collectAsState()
            val taskStarted = chatUi.composer != ComposerMode.Idle
            LaunchedEffect(taskStarted) {
                if (taskStarted && !BuildConfig.STORE) (context as? MainActivity)?.askNotificationsOnce()
            }
            // 询问卡(0.7.2.7)上「跳到 App 里某一页」的按钮去哪
            val inquiryNav: (String) -> Unit = { target ->
                when (target) {
                    ai.xianhuang.agent.core.inquiry.InquiryAction.PHONE_SETUP -> onFix(Fix.OpenPhoneSetup)
                    ai.xianhuang.agent.core.inquiry.InquiryAction.SAFETY_CENTER -> nav.push(Route.Safety)
                    ai.xianhuang.agent.core.inquiry.InquiryAction.APP_ACCESS -> openAppPermissions(AppPermPage.Access)
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalInquiryNavigator provides inquiryNav) {
            AppDrawer(overPage = false) { openDrawer, openHistory ->
                ChatScreen(
                    vm = app.chat,
                    check = check,
                    // 0.6.5 底 Tab:登录且业务层装上时才有;点别的 Tab 进对应页面(那边底栏一样)
                    tabs = if (bizPages != null) chatTabs else null,
                    onTab = { tab -> openBiz(ai.xianhuang.agent.ui.biz.BizPage.Tab(tab)) },
                    unread = bizPages?.unreadTotal?.collectAsState()?.value ?: 0,
                    frames = app.taskState.frames,
                    secureAppFlow = app.taskState.secureApp,
                    noPictureFlow = app.taskState.noPicture,
                    selfOnMainFlow = app.taskState.selfOnMain,
                    blockedAppFlow = app.taskState.blockedApp,
                    handControlFlow = app.taskState.handControl,
                    payOnPipFlow = app.taskState.payOnPip,
                    recordingStepsFlow = app.taskState.recordingSteps,
                    comparisonScreensFlow = app.taskState.comparisonScreens,
                    shownTaskFlow = app.taskState.shownTask,
                    onHdPreview = { app.taskState.hdPreview.value = it },
                    webOpen = app.tasks.webScreenOpen,
                    reduceMotion = HuangerTheme.reduceMotion,
                    onOpenDrawer = openDrawer,
                    openSettings = { nav.push(Route.Settings) },
                    openRun = { runId = it; nav.push(Route.Run) },
                    phoneSetupNeeded = phoneSetupNeeded && status.builtinShell != BuiltinShellStatus.Running,
                    openPhoneSetup = { onFix(Fix.OpenPhoneSetup) },
                    loadSource = { id ->
                        withContext(Dispatchers.IO) { evidenceSource(RunStore(context).events(id)) { ConfirmationNotifier.appLabel(context, it) } }
                    },
                    openSource = { id, legacy ->
                        sourceRunId = id
                        sourceLegacyText = legacy
                        nav.push(Route.Source)
                    },
                    // 应用商店精简包没有语音输入
                    voice = if (BuildConfig.STORE) null else app.voice,
                    openSpeechModel = { nav.push(Route.SpeechModel) },
                    onOpenHistory = openHistory,
                    routeShare = if (BuildConfig.STORE) null else remember { LushuShareHost(app.lushuUi.share, app.lushuUi::mayOffer, app.lushuUi.recordedSkill, autoShare = app.lushuUi.prefs.autoShare, optedOut = { app.lushuUi.policy.optedOut }) },
                    onSignIn = { goOnboarding(OnboardingStep.Login) },
                    turnCards = remember(bizPages) { ai.xianhuang.agent.ui.biz.turnCardsHost(bizPages) { openBiz(it) } },
                    // 应用商店精简包:有新版时标题下提示一行,点「更新」跳应用商店 / 官网(不在 App 里下载安装)
                    updateNotice = if (BuildConfig.STORE) updateState.update?.let { r -> { StoreUpdateNotice(r) } } else null,
                )
            }
            }
        }
        Route.Settings -> {
            // 0.7.2.1:安全中心不再有「运行记录」一行,设置总是从首页进
            SettingsScreen(store, status, release, onFix, onBack = back, onOpenMemory = { nav.push(Route.Memory) }, check = check,
                onOpenModels = { nav.push(Route.Models) },
                updateVersion = updateState.update?.version, updateMigrate = updateState.migrate, onOpenAbout = { nav.push(Route.About) },
                mcpServers = app.mcpServers, onOpenAccount = { nav.push(Route.Account) },
                onOpenLushu = { nav.push(Route.MyLushu) },
                onOpenRun = { runId = it; nav.push(Route.Run) },
                onAskHuanger = askHuanger,
                // 0.7.2.1:应用访问、应用权限都在 安全中心 › 应用权限;旧入口跳过去
                onOpenAppPermissions = openAppPermissions,
                // 组件画廊是一张 RN 业务页(rn/src/pages/gallery),不看「业务页用 React Native」开关;要登录(业务页容器要账号)
                onOpenRnGallery = if (bizPages != null) ({ openBiz(ai.xianhuang.agent.ui.biz.BizPage.Rn(ai.xianhuang.agent.ui.biz.RnBizPages.GALLERY)) }) else null)
        }
        Route.Account -> AccountScreen(onBack = back, onInvoices = { nav.push(Route.Invoices) })
        Route.Invoices -> InvoiceScreen(onBack = back)
        Route.MyLushu -> {
            val scope = rememberCoroutineScope()
            val rb = app.lushuUi
            val vm = remember(scope) {
                ai.xianhuang.agent.lushu.MyLushuViewModel(scope, rb.backend, rb.consent, { app.account.user.value != null }, rb.levels, rb::pending,
                    cache = rb.mineCache, pendingMemo = rb.pendingMemo)
            }
            // 补分享走结果卡片同一套弹层;分享完重读补分享列表和我的路书
            LushuShareSheetHost(rb.share) { goOnboarding(OnboardingStep.Login) }
            LaunchedEffect(vm) { rb.share.events.collect { if (it is ai.xianhuang.agent.lushu.ShareEvent.Shared) vm.load() } }
            // 点开、重新检查后这一轮可能挪到「无法分享」或回到「待分享」:弹层关掉时重读本机列表
            val sheet by rb.share.sheet.collectAsState()
            LaunchedEffect(sheet) { if (sheet is ai.xianhuang.agent.lushu.ShareSheet.Hidden || sheet is ai.xianhuang.agent.lushu.ShareSheet.Rejected || sheet is ai.xianhuang.agent.lushu.ShareSheet.Preview) vm.refreshPending() }
            val plaza = remember(scope) { ai.xianhuang.agent.lushu.PlazaViewModel(scope, rb.backend, ai.xianhuang.agent.lushu.DeviceBrand.normalize(android.os.Build.MANUFACTURER), memo = rb.plazaMemo) { app.account.user.value != null } }
            val signedIn = { app.account.user.value != null }
            val cards = remember(scope) { ai.xianhuang.agent.lushu.CardPlazaViewModel(scope, rb.cardBackend, signedIn) }
            val myCards = remember(scope) { ai.xianhuang.agent.lushu.MyCardsViewModel(scope, rb.cardBackend, signedIn) }
            LushuScreen(vm, plaza, appLabel = { ConfirmationNotifier.appLabel(context, it) }, onBack = back,
                onSignIn = { goOnboarding(OnboardingStep.Login) },
                cards = cards, myCards = myCards,
                // 「用这个」:先记一次使用(拿到最新步骤和 useId),再新开对话把卡片发进去。
                // TODO(072-core):卡片消息类型和带 useId 的发卡接口在 app-core 线程,合入后换成 app.chat.sendCard(use);
                // 现在先把卡片标题当用户的话发出去,晃儿按标题去广场匹配同一张卡
                onUseCard = { card ->
                    scope.launch {
                        val use = runCatching { rb.cardBackend.use(card.shareId) }.getOrNull()
                        val c = use?.card?.takeIf { it.shareId.isNotBlank() } ?: card
                        if (use != null && use.state == "removed") {
                            Toast.makeText(context, context.getString(ai.xianhuang.agent.R.string.rbc_removed), Toast.LENGTH_SHORT).show(); return@launch
                        }
                        app.chat.newConversation()
                        if (app.chat.busy()) Toast.makeText(context, context.getString(ai.xianhuang.agent.R.string.rec_notice_busy), Toast.LENGTH_SHORT).show()
                        // 发出去的是整张卡(卡片消息,带使用号),不是标题文字;卡片不能执行(版本不认得、没有步骤)时退回发标题
                        else {
                            nav.reset()
                            val sent = use?.useId?.takeIf { it.isNotBlank() }?.let { id -> app.chat.sendCard(c, id, check) } == true
                            if (!sent) app.chat.send(c.title, check)
                        }
                    }
                },
                onSharePending = { rb.share.open(it.target()) },
                autoShare = if (app.account.user.value != null) rb.prefs.autoShare else null,
                // 点顶上的开路人勋章:进这枚勋章的详情(业务页容器;要闲晃账号,没登录不可点)。
                // 从会员中心 › 分享路书进来时业务页还压在下面:详情另起一层,返回回路书页,再返回还是会员中心
                onBadge = if (bizPages != null) { code ->
                    val page = ai.xianhuang.agent.ui.biz.BizPage.Badge(code)
                    if (Route.Biz in nav.stack) bizNav.overlay(page) else bizNav.start(page)
                    nav.push(Route.Biz)
                } else null,
                // 开路人卡的等级、进度取会员成长线(和勋章详情同一口径);没登录不取
                memberTracks = bizPages?.let { p -> suspend { runCatching { p.membership().tracks }.getOrNull() } },
                trackCache = rb.tracksCache)
        }
        Route.Plaza -> {
            val scope = rememberCoroutineScope()
            val vm = remember(scope) { ai.xianhuang.agent.lushu.PlazaViewModel(scope, app.lushuUi.backend, ai.xianhuang.agent.lushu.DeviceBrand.normalize(android.os.Build.MANUFACTURER), memo = app.lushuUi.plazaMemo) { app.account.user.value != null } }
            PlazaScreen(vm, appLabel = { ConfirmationNotifier.appLabel(context, it) }, onBack = back,
                onSignIn = { goOnboarding(OnboardingStep.Login) })
        }
        // ModelSetup 是旧版「配置模型」那一页:保存下来的页面栈里若还有它,就是模型页
        Route.Models, Route.ModelSetup -> ai.xianhuang.agent.ui.components.SettingsLookScope { ModelsScreen(store, onBack = back, onOpenSpeech = { nav.push(Route.SpeechModel) }, onOpenUsage = { nav.push(Route.Usage) }) }
        Route.Usage -> ai.xianhuang.agent.ui.components.SettingsLookScope { UsageScreen(app.usage, store.providers, onBack = back) }
        Route.SpeechModel -> ai.xianhuang.agent.ui.components.SettingsLookScope { SpeechModelScreen(store, onBack = back) }
        Route.About -> ai.xianhuang.agent.ui.components.SettingsLookScope { AboutScreen(
            versionName = BuildConfig.VERSION_NAME, build = BuildConfig.GIT_HASH, beta = BuildConfig.BETA,
            update = updateState,
            issueUrl = remember {
                HuangerLinks.issueUrl(
                    HuangerLinks.Device(
                        Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
                        BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH,
                    ),
                )
            },
            onCheck = app.updates::checkInBackground,
            onOpenUrl = { openInBrowser(context, it) },
            onBack = back,
            diagnostics = {
                Diagnostics.render(DiagnosticsCollector.collect(context, status))
            },
            onOpenHelp = { nav.push(Route.Help) },
            onOpenLicense = { nav.push(Route.License) },
        ) }
        Route.Help -> HelpScreen(
            versionName = BuildConfig.VERSION_NAME,
            onOpenUrl = { openInBrowser(context, it) },
            onBack = back,
            diagnostics = { Diagnostics.render(DiagnosticsCollector.collect(context, status)) },
        )
        Route.License -> LicensesScreen(onBack = back)
        Route.Safety -> {
            // 首帧立刻摆上上次缓存或骨架占位,后台在 IO 线程先读本机状态、再限时探测端到端加密(见 SafetyCenterState);
            // 付款保护两个开关与副屏隔离开关在此页直接切换,切换后即时反映并刷新事实
            val safetyScope = rememberCoroutineScope()
            val safetyState = remember(safetyScope) { ai.xianhuang.agent.safety.SafetyCenterState.of(app, safetyScope) }
            val facts by safetyState.facts.collectAsState()
            val paySwitches by app.approvals.pay.collectAsState()
            val e2eState by app.e2eSync.state.collectAsState()
            val flags = remember { ai.xianhuang.agent.settings.FeatureFlags.get(context) }
            var foregroundPhone by remember { mutableStateOf(flags.foregroundPhone()) }
            var askBeforeDelete by remember { mutableStateOf(flags.askBeforeDelete()) }
            var otpAllowed by remember { mutableStateOf(flags.unlocks().secrets) }
            LaunchedEffect(safetyState, e2eState) { safetyState.refresh() }
            // 新手机请求授权的卡片要实时出现:盯着实时事件、重连补刷和兜底轮询(HandoffWatch),不用退出再进
            val handoffWatch = remember {
                ai.xianhuang.agent.account.HandoffWatch(fetch = { runCatching { withContext(Dispatchers.IO) { app.e2eSync.pendingHandoff() } } })
            }
            val pendingHandoff by handoffWatch.pending.collectAsState()
            var reviewingHandoff by remember { mutableStateOf(false) }
            LaunchedEffect(e2eState) {
                if (e2eState !is ai.xianhuang.agent.account.E2eSync.State.Ready) {
                    handoffWatch.clear()
                    reviewingHandoff = false
                } else handoffWatch.run(app.realtime.events)
            }
            LaunchedEffect(pendingHandoff) {
                if (pendingHandoff == null) reviewingHandoff = false
                else if (safetyAutoReview) { safetyAutoReview = false; reviewingHandoff = true }
            }
            androidx.compose.runtime.DisposableEffect(Unit) { onDispose { safetyAutoReview = false } }
            val activePending = pendingHandoff
            if (reviewingHandoff && activePending != null) {
                HandoffApproveDialog(
                    pending = activePending,
                    onDismiss = { reviewingHandoff = false },
                    onRejected = {
                        reviewingHandoff = false
                        handoffWatch.clear()
                        Toast.makeText(context, "已拒绝新手机的授权请求", Toast.LENGTH_SHORT).show()
                    },
                    onApproved = {
                        reviewingHandoff = false
                        handoffWatch.clear()
                        Toast.makeText(context, "已向新手机发送同步钥匙", Toast.LENGTH_SHORT).show()
                    },
                )
            }
            val loaded = facts
            if (loaded == null) SafetyCenterPlaceholder(onBack = back)
            else SafetyCenterScreen(
                loaded.copy(
                    placeOrder = paySwitches.placeOrder,
                    advanceToPay = paySwitches.advanceToPay,
                    foregroundPhone = foregroundPhone,
                    askBeforeDelete = askBeforeDelete,
                    e2eReady = e2eState is ai.xianhuang.agent.account.E2eSync.State.Ready,
                ),
                onBack = back,
                onFix = { fix ->
                    when (fix) {
                        ai.xianhuang.agent.safety.SafetyCenter.Fix.Account -> nav.push(Route.Account)
                    }
                },
                onPlaceOrder = app.approvalControl::setPlaceOrder,
                onAdvanceToPay = app.approvalControl::setAdvanceToPay,
                onIsolation = { isolationOn ->
                    val fg = !isolationOn
                    flags.setForegroundPhone(fg)
                    foregroundPhone = fg
                },
                onRefresh = { safetyState.refresh() },
                // 0.7.2.1:删除前也先问我从 设置 › 任务运行 搬到 操作安全,存储和打点照旧
                onAskBeforeDelete = { on ->
                    flags.setAskBeforeDelete(on); askBeforeDelete = on
                    ai.xianhuang.agent.account.ClientTelemetry.settingChanged(context, ai.xianhuang.agent.account.ClientTelemetry.Setting.AskBeforeDelete, on)
                },
                pendingHandoff = activePending,
                onReviewHandoff = { if (activePending != null) reviewingHandoff = true },
                // 0.7.2.1:运行记录不在安全中心列(入口只在设置);应用权限进二级菜单(应用系统授权、以后都允许、应用访问)
                onOpenAppPermissions = { openAppPermissions(AppPermPage.Menu) },
                otpAllowed = otpAllowed,
                onOtpAllowed = { on -> val u = flags.unlocks().copy(secrets = on); flags.setUnlocks(u); otpAllowed = on },
            )
        }
        Route.AppPermissions -> {
            val start = remember { appPermStart.also { appPermStart = AppPermPage.Menu } }
            val taskRunning = app.taskState.activeConversations.collectAsState().value.isNotEmpty()
            AppPermissionsScreen(onBack = back, start = start, onAskHuanger = askHuanger, taskRunning = taskRunning)
        }
        Route.Browser -> BrowserScreen(remember { UserBrowser.of(context) }, onBack = back)
        Route.Memory -> {
            val registry = remember { WebSites.registry(context) }
            val sites by registry.entries.collectAsState()
            val webSites = WebSitesState(
                sites = sites,
                onOpenLogin = { WebHandover.showLogin(context, it) },
                onLogout = { WebSites.login(context).logout(it) },
                onLogoutAll = { WebSites.logoutAll(context) },
            )
            // 第一次取记忆要读盘解密,放到后台线程;页面的协程跟着这一屏走
            val vmScope = rememberCoroutineScope()
            val vm by produceState<MemoryViewModel?>(null) {
                value = withContext(Dispatchers.IO) { memoryViewModel(memoryRuntime, vmScope, app.recordCloud.enabledFlow) }
            }
            vm?.let { m ->
                MemoryDataScreen(m, webSites, onBack = { nav.back() })
            }
        }
        Route.Skills -> {
            val vmScope = rememberCoroutineScope()
            val vm by produceState<MemoryViewModel?>(null) { value = withContext(Dispatchers.IO) { memoryViewModel(memoryRuntime, vmScope) } }
            vm?.let { m ->
                // 从结果卡片的「看看」进来:直接看待确认的技能草稿
                LaunchedEffect(m) { if (memoryRuntime.openRequest.value != null) m.select(SkillTab.Pending) }
                SkillsScreen(m, onBack = { memoryRuntime.requestOpen(null); nav.back() })
            }
        }
        Route.Run -> {
            val id = runId
            val vm = remember(id) { id?.let { RunTimelineViewModel(
                    RunStore(context), it, appLabel = { pkg -> ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(context, pkg) },
                    resolveMemory = app.chat::usedMemoryTexts,
                    alive = { run -> app.taskState.runs.value.any { r -> r.runId.value == run } },
                    elsewhere = { run -> ai.xianhuang.agent.record.RemoteRuns.origin(context.filesDir, run) },
                    ledger = app.runStore,
                    // 并进这一轮的跟进各段:每次读时按对话里存下的现取(跟进在后面才开始)
                    stages = { runGroupOf(context, it).drop(1) },
                ) } }
            // 用闲晃官方模型时,小结写这一轮花的点数(从网关按这个对话取,再按这一轮的起止时间分),不写 Token
            // 官方模型下永远不写 Token:点数还没取到时写「统计中」;任务还在跑时每 5 秒重取一次
            val official = rememberUsageUnit() != ai.xianhuang.agent.settings.ModelReadiness.UsageUnit.Tokens
            val runPoints by androidx.compose.runtime.produceState<String?>(if (official) PointsCopy.pending() else null, id) {
                if (id == null) return@produceState
                while (true) {
                    val record = vm?.runId ?: id
                    val live = app.taskState.runs.value.firstOrNull { r -> r.runId.value == record }
                    runPointsLabel(context, record, live?.conversationId)?.let { value = it }
                    if (live == null) break
                    kotlinx.coroutines.delay(5_000)
                }
            }
            if (vm != null) RunTimelineScreen(vm, back, runPoints) else LaunchedEffect(Unit) { nav.back() }
        }
        Route.Source -> {
            val vm = remember(sourceRunId, sourceLegacyText) {
                SourceViewModel(RunStore(context), sourceRunId, sourceLegacyText) { ConfirmationNotifier.appLabel(context, it) }
            }
            SourceScreen(vm, back)
        }
        Route.Biz -> {
            val pages = bizPages
            if (pages == null) LaunchedEffect(Unit) { nav.back() }
            // 0.6.16.1:四个业务 Tab 和它们的子页面(含 RN 页)左边缘右滑也打开左侧栏,同对话页那一个侧栏
            else AppDrawer(overPage = true) { _, _ -> ai.xianhuang.agent.ui.biz.BizHost(
                pages, bizNav,
                onExit = { nav.back() },
                // 0.6.5:点「晃儿」回对话页,底 Tab 收拢撒进输入框
                onHuanger = { chatTabs.prepareCollapse(); nav.reset() },
                // 今日路线为空时「让晃儿帮你排一条」:回对话页,把这句填进输入框(已写了别的不覆盖)
                onAskHuanger = { text -> chatTabs.prepareCollapse(); nav.reset(); app.chat.pickExample(text.take(200)) },
                // 本人草稿路线详情「发布」:回对话页替用户直接发出去(同对话路线卡的发布按钮走 ChatViewModel.send);
                // 没准备好等发不出时 send 已在输入框上方提示,话退回填进输入框
                onSendToHuanger = { text ->
                    chatTabs.prepareCollapse(); nav.reset()
                    if (!app.chat.send(text, check)) app.chat.pickExample(text.take(200))
                },
                // 日程页(A1):一律新开对话,不把这句话当成当前对话里的插话或问题卡的回答;原来的任务在后台继续
                onScheduleAsk = { text -> chatTabs.prepareCollapse(); nav.reset(); app.chat.startFromSchedule(text, check, send = false) },
                onScheduleSend = { text -> chatTabs.prepareCollapse(); nav.reset(); app.chat.startFromSchedule(text, check, send = true) },
                // 会员中心「分享路书」:路书页压在业务页上面,返回回到会员中心
                onLushu = { nav.push(Route.MyLushu) },
                // 活动页(邀请榜「找晃儿办事」看邀请码、报名看手机号):「账号与会员」压在业务页上面,返回回到活动页
                onAccount = { nav.push(Route.Account) },
                // 按住底栏晃儿:回对话页新开空对话,手指还按着,由对话页输入栏接着听;换不了对话(并行关着、任务在跑)时只回对话页、不听
                onHuangerHold = { at ->
                    chatTabs.prepareCollapse(); nav.reset()
                    if (app.chat.openBlankConversation()) HeldVoice.relay.arm(at)
                },
                // 情境气泡「要…，按住直接说」:回对话页新开空对话,输入框不带任何字
                onHuangerBlank = { chatTabs.prepareCollapse(); nav.reset(); app.chat.openBlankConversation() },
                me = ai.xianhuang.agent.ui.biz.MeActions(
                    onFeedback = { bizFeedback = true },
                    onSettings = { nav.push(Route.Settings) },
                    onAbout = { nav.push(Route.About) },
                    onSignOut = { introScope.launch { app.account.signOut(); goOnboarding(OnboardingStep.Login) } },
                    versionName = BuildConfig.VERSION_NAME,
                ),
                // 安排「看对话」、晃友›晃儿提醒(Compose 与 RN 页同走这里):对话页压在业务页上面,返回回到业务页
                onOpenConversation = {
                    if (app.chat.openSavedConversation(it)) {
                        nav.openChat()
                    } else {
                        android.widget.Toast.makeText(context, "暂时无法打开这段对话记录：记录不存在或当前任务正在执行", android.widget.Toast.LENGTH_LONG).show()
                    }
                },
                // 晃儿通知、安排点进来(0.6.17):打开后滚到那条消息并闪烁;找不到那条就同上,停在末尾
                onOpenConversationAt = { id, focus ->
                    if (app.chat.openAt(id, focus)) {
                        nav.openChat()
                    } else {
                        android.widget.Toast.makeText(context, "暂时无法打开这段对话记录：记录不存在或当前任务正在执行", android.widget.Toast.LENGTH_LONG).show()
                    }
                },
            ) }
        }
        Route.Screens -> ScreensScreen(app.taskState, onBack = back, onOpenConversation = {
            app.chat.openConversation(it)
            nav.openChat()
        })
    }
    }
}

/**
 * 用闲晃官方模型时用量一律按点数给用户看;[runPointsLabel] 算一次运行花了多少点。
 */
internal object HuangerAccountGate {
    /** 此刻用量按什么单位显示,见 [ai.xianhuang.agent.settings.ModelReadiness.usageUnit]。 */
    fun unit(context: android.content.Context): ai.xianhuang.agent.settings.ModelReadiness.UsageUnit {
        val account = ai.xianhuang.agent.account.HuangerAccount.get(context)
        val store = (context.applicationContext as ai.xianhuang.agent.settings.ProviderStore.Owner).providers
        return ai.xianhuang.agent.settings.ModelReadiness.usageUnit(account.signedIn, account.ownModels.value, mainIsOfficial(store))
    }

    /** 不写 Token(用闲晃官方模型,或分不清时):用量按点数给用户看,取不到点数就先不写。 */
    fun official(context: android.content.Context): Boolean =
        unit(context) != ai.xianhuang.agent.settings.ModelReadiness.UsageUnit.Tokens

    /** 主模型此刻用的是闲晃官方服务商。 */
    fun mainIsOfficial(store: ai.xianhuang.agent.settings.ProviderStore): Boolean {
        val main = store.configFor(ai.xianhuang.agent.core.model.ModelRole.Main) ?: return false
        return store.provider(main.providerId)?.let { ai.xianhuang.agent.account.HuangerAccount.isOfficial(it) } == true
    }
}

/**
 * 一次运行花了多少点(用闲晃官方模型时):找到它属于哪个对话、从网关取这个对话每次调用的点数,
 * 按对话页每一轮那一行同一个分法([PointsCopy.forTurn],按各轮开始时刻分段)取这一轮的,两处的数一样,
 * 各轮加起来就是「本对话共 N 点」。那一轮没记开始时刻(旧记录)时才按这次运行的起止时间算。
 * 没登录、用自己的模型、找不到、取不到时为 null。
 */
internal suspend fun runPointsLabel(context: android.content.Context, runId: String, liveConversation: String? = null): String? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val account = ai.xianhuang.agent.account.HuangerAccount.get(context)
        if (HuangerAccountGate.unit(context) != ai.xianhuang.agent.settings.ModelReadiness.UsageUnit.Points) return@withContext null
        val store = ai.xianhuang.agent.chat.ConversationStore.shared(context)
        fun turnsOf(id: String) = runCatching { store.turns(id, includeRunning = true) }.getOrDefault(emptyList())
        // 还在跑的任务这一轮可能还没写进对话记录:直接用任务自己的对话
        val conversation = liveConversation ?: runCatching { store.list() }.getOrDefault(emptyList())
            .firstOrNull { c -> turnsOf(c.id).any { it.runId == runId } }?.id
            ?: return@withContext null
        // 这一段的记录可能已超过存储上限被清理(旧对话接着说):按轮次分段照样能算,只有兜底的起止时间要它
        val summary = ai.xianhuang.agent.record.RunStore(context).summary(runId)
        val calls = account.conversationPoints(ai.xianhuang.agent.core.model.ModelSession.of(conversation).id) ?: return@withContext null
        val turns = turnsOf(conversation)
        // 在跑的那一轮还没有运行编号:按开始时刻认(它是最后一轮)
        val turn = turns.firstOrNull { it.runId == runId }
            ?: turns.lastOrNull()?.takeIf { liveConversation != null && it.running }
        // 跟进、同一任务里接着说的各轮并进这一组:点数是这一组各轮加起来的(和对话页顶部那一行同一个数)
        val topics = runCatching { store.topics(conversation).map { it.start } }.getOrNull()
        val owners = runCatching { store.owners(conversation, turns.size) }.getOrNull()
        val group = turn?.let { t -> RunGroups.rootTurn(turns, runId, topics, owners)?.let { RunGroups.memberTurns(turns, it, topics, owners) } ?: listOf(t) }
        val byTurn = group?.mapNotNull { t -> PointsCopy.forTurn(turns.map { it.at }, t.at, calls) }?.takeIf { it.isNotEmpty() }?.sum()
        (byTurn ?: run {
            if (summary == null) return@withContext null
            val end = summary.endedAtMs ?: System.currentTimeMillis()
            calls.filter { it.first >= summary.startedAtMs - 2_000 && it.first <= end + 2_000 }.sumOf { it.second }
        }).let(PointsCopy::amount)
    }

/**
 * 运行记录 [runId] 所在那一个「运行过程」的全部记录编号(它自己在前,见 [RunGroups]);认不出时只有它自己。
 * 在后台线程调。
 */
internal fun runGroupOf(context: android.content.Context, runId: String): List<String> = runCatching {
    val store = ai.xianhuang.agent.chat.ConversationStore.shared(context)
    val (id, turns) = store.list().asSequence().map { it.id to store.turns(it.id, includeRunning = true) }
        .firstOrNull { (_, ts) -> ts.any { it.runId == runId || runId in it.stageRuns } } ?: return listOf(runId)
    // 同一话题里接着说的各轮也是这一组(见 RunGroups);对话页打开的总是第一段,其余按先后接在后面
    val topics = runCatching { store.topics(id).map { it.start } }.getOrNull()
    val owners = runCatching { store.owners(id, turns.size) }.getOrNull()
    RunGroups.recordIdsOf(turns, runId, topics, owners).let { ids -> listOf(runId) + ids.filter { it != runId } }
}.getOrDefault(listOf(runId))

/** 记忆页和技能页的状态(第一次取记忆要读盘解密,在后台线程调);[scope] 跟着那一屏走。 */
internal fun memoryViewModel(
    memoryRuntime: MemoryRuntime, scope: kotlinx.coroutines.CoroutineScope,
    cloudSync: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false),
): MemoryViewModel {
    val bundled = GuideCatalog.loadBundled()
    return MemoryViewModel(
        memoryRuntime.store(), memoryRuntime.settings(), memoryRuntime.skills(),
        scope, memoryRuntime.file().brokenNotice,
        wipe = { memoryRuntime.scope.launch(Dispatchers.IO) { memoryRuntime.wipeAll() } },
        onForgotten = { id -> memoryRuntime.scope.launch(Dispatchers.IO) { memoryRuntime.stripMemory(setOf(id)) } },
        runnableScripts = bundled.runnableScripts(),
        appDrafts = memoryRuntime.appKnowledge(),
        builtinSkillNames = bundled.items.map { it.name }.toSet(),
        taskMemory = runCatching { memoryRuntime.taskMemory() }.getOrNull(),
        cloudSync = cloudSync,
        dream = memoryRuntime.dream,
    )
}

