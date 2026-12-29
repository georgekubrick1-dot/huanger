package ai.xianhuang.agent.about

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.cap.phone.a11y.AppCopyReader
import ai.xianhuang.agent.cap.phone.a11y.launchableApps
import ai.xianhuang.agent.cap.phone.shell.ShellService
import ai.xianhuang.agent.cap.phone.shell.adb.AndroidAdb
import ai.xianhuang.agent.cap.phone.setup.DeveloperSettings
import ai.xianhuang.agent.cap.phone.setup.PairingChannel
import ai.xianhuang.agent.cap.sandbox.SandboxState
import ai.xianhuang.agent.core.shell.KeyInjection
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.shell.PairingDiscovery
import ai.xianhuang.agent.core.shell.PermissionCommands
import ai.xianhuang.agent.core.shell.SetupInputs
import ai.xianhuang.agent.core.shell.SetupStep
import ai.xianhuang.agent.i18n.AppLanguage
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.voice.SpeechChoice
import ai.xianhuang.agent.voice.SystemSpeech

/** 引导页的输入:由系统状态加上引导页自己记的几项(用户确认过的、跳过的、回头重做的)组成。引导页和诊断信息共用这一份。 */
fun SystemStatus.setupInputs(
    discovery: PairingDiscovery,
    repair: Boolean,
    accessibilityPassed: Boolean = false,
    confirmed: Set<SetupStep> = emptySet(),
    revisit: SetupStep? = null,
    stalledMs: Long = 0L,
    usbAsked: Boolean = false,
) = SetupInputs(
    developerOptions = developerOptions, wirelessDebugging = wirelessDebugging,
    status = builtinShell, discovery = discovery, notificationsAllowed = notificationsAllowed,
    pairingChannel = pairingChannel, repair = repair,
    usbDebugging = usbDebugging, accessibility = accessibility == AccessibilityState.On,
    accessibilityPassed = accessibilityPassed, restrictedSettings = restrictedSettings,
    confirmed = confirmed, revisit = revisit,
    wirelessMissing = wirelessDebuggingMissing, stalledMs = stalledMs, usbAsked = usbAsked,
    restart = helperRestart, developerSettingsMissing = developerSettingsMissing,
    wirelessPageMissing = wirelessDebuggingPageMissing,
)

/**
 * 从 App 里各处现成的状态收一份 [DiagnosticsSnapshot]:系统状态、内置助手、自动恢复、模型配置、运行记录、检查更新。
 * 要读盘(运行记录),在后台线程调。[setup] 是引导页此刻的输入;不在引导页时按系统状态现建一份(没有用户确认过的步骤)。
 */
object DiagnosticsCollector {
    private const val RECENT_RUNS = 3

    fun collect(context: Context, status: SystemStatus, setup: SetupInputs? = null): DiagnosticsSnapshot {
        val app = context.applicationContext as HuangerApp
        val phone = PhoneServices.of(app)
        val inputs = setup ?: status.setupInputs(phone.shellControl.pairingDiscovery.value, phone.pairing.repairing.value)
        return DiagnosticsSnapshot(
            generatedAtMs = System.currentTimeMillis(),
            app = DiagnosticsSnapshot.App(BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH, installer(app), language(app)),
            device = DiagnosticsSnapshot.Device(
                Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList(),
                sandbox(SandboxState.get(app).status.value),
                rom = ai.xianhuang.agent.device.DeviceProfiles.current.rom,
            ),
            setup = inputs,
            phone = DiagnosticsSnapshot.Phone(
                accessibility = status.accessibility,
                wirelessDebuggingSetting = runCatching {
                    Settings.Global.getString(app.contentResolver, DeveloperSettings.ADB_WIFI_ENABLED)?.let { it == "1" }
                }.getOrNull(),
                connect = phone.shellManager.lastConnectCandidates,
                pairingChannels = PairingChannel.IDS.mapNotNull { id -> channel(app, id)?.let { id to it } }.toMap(),
                attentionChannelImportance = channel(app, TaskService.CHANNEL_ATTENTION),
                wifiConnected = wifi(app),
                lastError = phone.shellManager.engine.lastError,
                appCopies = appCopies(app, phone),
                adbKey = adbKey(app),
                appsAfterTask = ai.xianhuang.agent.task.AppsAfterTaskEnd.lastLine,
                keyInjection = KeyInjection.diagnostics(phone.hub.shell.value?.let { runCatching { it.keyInjectState() }.getOrNull() }),
            ),
            recovery = DiagnosticsSnapshot.Recovery(
                consent = phone.recoverySettings.consent.value,
                writeSecureSettings = app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED,
                ignoringBatteryOptimizations = runCatching {
                    app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName)
                }.getOrNull(),
                lastRestore = phone.recoverySettings.lastRestore.value?.name,
                lastUpdateRestore = phone.recoverySettings.lastUpdateRestore.value?.name,
                helperRestores = phone.hub.restores.value,
                lastA11yLoss = phone.recoverySettings.lastA11yLoss.value,
                autoFailures = phone.recovery.permissions.autoFailed.value,
                lastRepair = phone.recovery.accessibilityRepair.last.value,
                autoOnBlocked = phone.shellManager.wirelessAutoOn.let { a ->
                    a.blocked.value?.let { b -> b.name + a.refusal?.let { " ($it)" }.orEmpty() }
                },
            ),
            models = models(app),
            runs = runs(app),
            update = app.updates.state.value.let { u ->
                DiagnosticsSnapshot.Update(u.status.name, u.latest?.version, u.update?.version)
            },
            speech = speech(app),
            startup = StartupReport.last,
            lastSignOut = runCatching { app.account.lastServerSignOut() }.getOrNull(),
        )
    }

    /** 内置助手连着时问它每份别的用户的判定,再数能打开的另一份有几个(只数,不列包名);问不到为 null。 */
    private fun appCopies(app: HuangerApp, phone: PhoneServices): String? = runCatching {
        val shell = phone.hub.shell.value ?: return null
        val summary = shell.appCopyUsers()?.getString(ShellService.KEY_COPY_SUMMARY) ?: return null
        val copies = AppCopyReader.read(shell, launchableApps(app.packageManager, app.packageName))
        "$summary; ${copies?.size ?: "?"} app copies"
    }.getOrNull()

    private fun installer(context: Context): String? = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }
    }.getOrNull()

    private fun language(context: Context): String {
        val shown = context.resources.configuration.locales.takeUnless { it.isEmpty }?.get(0)?.toLanguageTag() ?: "?"
        return "${AppLanguage.current(context).name} ($shown)"
    }

    private fun sandbox(s: SandboxStatus): String = when (s) {
        is SandboxStatus.Unsupported -> "Unsupported: ${s.reason}"
        is SandboxStatus.Installing -> "Installing ${s.percent}%"
        is SandboxStatus.Ready -> "Ready"
        is SandboxStatus.Broken -> "Broken: ${s.reason}"
        SandboxStatus.NotInstalled -> "NotInstalled"
    }

    private fun channel(context: Context, id: String): Int? =
        runCatching { context.getSystemService(NotificationManager::class.java).getNotificationChannel(id)?.importance }.getOrNull()

    /** 只看状况,不为了诊断去读钥匙。 */
    private fun adbKey(context: Context): String? = runCatching {
        val src = AndroidAdb.identities(context)
        src.state.name + (src.problem?.let { " ($it)" } ?: "")
    }.getOrNull()

    private fun wifi(context: Context): Boolean? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }.getOrNull()

    private fun models(app: HuangerApp): DiagnosticsSnapshot.Models {
        val store = app.providers
        fun role(r: ModelRole) = store.configFor(r)?.let { DiagnosticsSnapshot.RoleModel(it.model, it.baseUrl) }
        val chatGpt = store.chatGptProvider()
        return DiagnosticsSnapshot.Models(
            providers = store.providers.value.map { DiagnosticsSnapshot.Provider(it.kind.name, it.baseUrl, it.models?.size) },
            main = role(ModelRole.Main),
            vision = role(ModelRole.Vision),
            light = role(ModelRole.Light),
            chatGptSignedIn = chatGpt != null && store.hasKey(chatGpt.id),
            chatGptLastFailure = app.chatGptSignIn.lastFailure,
            accountLastFailure = app.chatGptSignIn.lastAccountFailure,
        )
    }

    /** 语音转文字:选择、手机自带识别的能力和记号、手机上登记的识别服务(组件名、开不开放、要的权限)。 */
    private fun speech(app: HuangerApp): DiagnosticsSnapshot.Speech? = runCatching {
        val settings = app.speech
        val cap = SystemSpeech.capability(app, settings.systemSilent.value)
        val choice = when (val c = settings.choice.value) {
            SpeechChoice.Auto -> "auto"
            SpeechChoice.Huanger -> "huanger"
            SpeechChoice.System -> "system"
            SpeechChoice.Off -> "off"
            is SpeechChoice.Doubao -> "doubao-asr-2.0 / ${c.resourceId}"
            is SpeechChoice.Provider -> c.model + (app.providers.providers.value.firstOrNull { it.id == c.providerId }?.let { " @ ${Diagnostics.host(it.baseUrl)}" } ?: " (provider removed)")
        }
        DiagnosticsSnapshot.Speech(
            choice = choice,
            systemAvailable = cap.available,
            onDevice = cap.onDevice,
            silent = settings.systemSilent.value,
            remembered = settings.systemService,
            services = SystemSpeech.services(app).map { svc ->
                svc.component + (if (svc.open) "" else " (not exported)") + (svc.permission?.let { " needs $it" } ?: "")
            },
            lastAsrError = ai.xianhuang.agent.voice.HuangerAsr.lastErrorSummary,
        )
    }.getOrNull()

    /** 最近几次运行:结局和步数取小结,模型取概要;目标、回答、失败原话都不取。 */
    private fun runs(app: HuangerApp): List<DiagnosticsSnapshot.Run> = runCatching {
        val store = RunStore(app)
        val models = store.list().take(RECENT_RUNS * 2).associate { it.id to it.model }
        store.metrics.recent(RECENT_RUNS).reversed().map { m ->
            DiagnosticsSnapshot.Run(m.startedAtMs, m.outcome, m.failKind, m.judged, m.steps, models[m.runId])
        }
    }.getOrDefault(emptyList())
}
