package ai.xianhuang.agent

import ai.xianhuang.agent.record.DetailedTraces
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.ResourceTexts
import ai.xianhuang.agent.i18n.UiText
import ai.xianhuang.agent.i18n.AppLanguage
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.ChatCopy
import android.app.Application
import android.net.Uri
import android.util.Log
import ai.xianhuang.agent.chat.AndroidBranchWorkspace
import ai.xianhuang.agent.chat.AutoArchive
import ai.xianhuang.agent.chat.ConversationDeleter
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.CurrentChat
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.cap.sandbox.openPerPreference
import ai.xianhuang.agent.cap.sandbox.AndroidSandbox
import ai.xianhuang.agent.cap.sandbox.Attachments
import ai.xianhuang.agent.ui.AttachFiles
import ai.xianhuang.agent.cap.sandbox.ShareExporter
import ai.xianhuang.agent.cap.web.WebFiles
import ai.xianhuang.agent.cap.sandbox.RuntimePreparer
import ai.xianhuang.agent.cap.sandbox.SandboxDirs
import ai.xianhuang.agent.cap.sandbox.SandboxState
import ai.xianhuang.agent.cap.sandbox.SkillsSync
import ai.xianhuang.agent.capsule.AppForeground
import ai.xianhuang.agent.capsule.CapsuleController
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.memory.AppLearningActions
import ai.xianhuang.agent.memory.MemoryRuntime
import ai.xianhuang.agent.settings.ApprovalControl
import ai.xianhuang.agent.settings.ApprovalStore
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.replay.FilePlaywayStore
import ai.xianhuang.agent.settings.ProviderStore
import ai.xianhuang.agent.core.run.Outbox
import ai.xianhuang.agent.core.run.RunStore
import ai.xianhuang.agent.core.usage.UsageLedger
import ai.xianhuang.agent.task.FileOutboxStore
import ai.xianhuang.agent.task.FileRunStateStore
import ai.xianhuang.agent.task.LocalChannel
import ai.xianhuang.agent.task.RunRecovery
import ai.xianhuang.agent.task.TaskRecovery
import ai.xianhuang.agent.task.TriggerOutcomes
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.task.TaskCenterState
import ai.xianhuang.agent.ui.ChatViewModel
import ai.xianhuang.agent.ui.TaskActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import ai.xianhuang.agent.cap.web.cdp.WebDevtools
import ai.xianhuang.agent.cap.web.WebOwner
import ai.xianhuang.agent.cap.web.SiteRegistry
import ai.xianhuang.agent.cap.sandbox.SandboxOwner
import ai.xianhuang.agent.core.workspace.SandboxTree
import ai.xianhuang.agent.task.TaskEnvironment
import ai.xianhuang.agent.task.ResourceScheduler
import ai.xianhuang.agent.task.RemoteTaskHub
import ai.xianhuang.agent.task.FileChildRunStore
import ai.xianhuang.agent.task.TriggerRuntime

/**
 * App 容器:进程里共用的服务都在这里建一份,经各自的 Owner 接口交给安卓入口(界面、服务、广播、provider),
 * 其余代码经构造参数拿到。助手进程(HelperMain、ShellService)没有这个对象,不用这里的任何服务。
 */
class HuangerApp : Application(), WebOwner, SandboxOwner, TaskEnvironment.Owner, PhoneServices.Owner,
    MemoryRuntime.Owner, ProviderStore.Owner, FilePlaywayStore.Owner, ai.xianhuang.agent.lushu.Lushus.Owner, TaskRecovery.Owner,
    ai.xianhuang.agent.account.HuangerAccount.Owner, ai.xianhuang.agent.account.StarterStore.Owner, ai.xianhuang.agent.biz.Biz.Owner, ai.xianhuang.agent.task.SidePeek.Owner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 手机能力的服务:内置助手、共用的 shell 连接、配对、「去设置」提示。 */
    override val phone: PhoneServices by lazy { PhoneServices(this) }

    /** 网页标签的 DevTools 会话入口:整个进程一份;连不上时经内置助手代连。 */
    override val webDevtools: WebDevtools by lazy { WebDevtools(phone.hub::openDevtoolsSocket) }

    /** 各任务的标签池共用的标签总数上限。 */
    val resources = ResourceScheduler()
    /** 高级 › 副屏输入方式:UHID(实验);默认关,关着时不调助手。 */
    val uhidInput by lazy { ai.xianhuang.agent.cap.phone.setup.UhidInputSync(phone.hub, FeatureFlags.get(this).uhidInputChanges()) }
    val detailedTraces by lazy { DetailedTraces(this) }

    val remoteTasks by lazy { RemoteTaskHub(this) }

    /**
     * 电脑连接(MCP):开关、访问令牌(和服务商的 Key 一样加密存)、监听。局域网那种默认关着;
     * USB 那种由电脑经 adb 打开,只到这次关机为止(开机编号和 shell 里 `settings get global boot_count` 读到的一样)。
     */
    val mcp by lazy {
        val settingsDir = java.io.File(filesDir, "settings")
        val mcpSettings = ai.xianhuang.agent.settings.McpSettings(settingsDir, ai.xianhuang.agent.settings.KeystoreKeyCipher("huanger-mcp-token"))
        ai.xianhuang.agent.mcp.McpRuntime(this, mcpSettings,
            ai.xianhuang.agent.settings.McpUsbSettings(settingsDir,
                bootId = { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.BOOT_COUNT) ?: "null" },
                infoFile = { getExternalFilesDir(null)?.let { java.io.File(it, ai.xianhuang.agent.core.mcp.McpUsb.INFO_FILE) } }),
            remoteTasks, ai.xianhuang.agent.device.AndroidDeviceAccess(this) { phone.hub.shell.value },
            ai.xianhuang.agent.settings.RelaySettings(settingsDir, ai.xianhuang.agent.settings.KeystoreKeyCipher("huanger-remote-relay")),
            ai.xianhuang.agent.settings.DeveloperModeSettings(settingsDir),
            history = ai.xianhuang.agent.task.PhoneHistory({ conversations }, { ai.xianhuang.agent.record.RunStore(this) }, { detailedTraces.store },
                enabledNow = { mcpSettings.historyEnabled.value }))
    }
    val childRuns by lazy { FileChildRunStore(java.io.File(filesDir, "children-v3.json")) }

    /** 「连接应用」目录:打包的一份,后端下发修订号更高的就换上。 */
    val connectorCatalog by lazy {
        ai.xianhuang.agent.settings.ConnectorCatalogStore(
            java.io.File(filesDir, "settings/connectors-catalog.json"),
            baseUrl = { ai.xianhuang.agent.account.HuangerAccount.base() },
        )
    }

    /**
     * 副屏加速(页面规则):内置一份规则,后端下发修订号更高的就换上(见 docs/dev/page-rules.md)。
     * 随规则下发的按 App 开关(`accel`)每次 200 都收下、存在本机;拉不到用上次的,从没拉到过全开。
     */
    val pageRules: ai.xianhuang.agent.settings.PageRuleStore by lazy {
        ai.xianhuang.agent.settings.PageRuleStore(
            java.io.File(filesDir, "settings/page-rules.json"),
            baseUrl = { ai.xianhuang.agent.account.HuangerAccount.base() },
            onControls = { c ->
                FeatureFlags.get(this).setPageRulesServer(c.defaultOn, c.cardsMode?.wire, c.accel, c.replay)
                serverSwitches.accept(c)
                ruleHits.resume()
                loopRuleStats.resume()
                usageStats.resume()
                decisionStats.resume()
                replayStats.resume()
                screenTraces.resume()
            },
        )
    }

    /**
     * [pageRules] 现用的那份规则,按本机品牌和各 App 已装版本收窄(规则文件里写了版本范围或品牌、且文件开了 `evidence.gate` 才会滤,
     * 见 docs/dev/rule-standard.md)。闸关着时就是 `pageRules.current()` 本身。已装版本每分钟最多查一次。
     */
    val scopedPageRules: () -> ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet by lazy {
        ai.xianhuang.agent.core.cap.phone.pagerule.EvidenceGate.scoped(
            { pageRules.current() }, { ruleContext },
        )
    }

    /** 服务端按范围下发的提速开关表和命中上报开关(0.7.2.2 起),存在本机;取开关的地方用 `serverSwitches.speedOverrides`。 */
    val serverSwitches by lazy { ai.xianhuang.agent.settings.ServerSwitchStore.get(this) }

    /**
     * 规则命中上报(0.7.2.2):服务端下发 `report.hits = true` 才报,默认不报、一个请求都不发。只报编号、原因码和次数。
     * 令牌用本账号缓存的那个,不走会刷新重试的拦截器(和 ClientTelemetry 一样)。
     */
    /** 主循环规则级统计上报(0.7.2.12,`POST /loop-rules/stats`):服务端下发 loopRules.report = true 才报。 */
    val loopRuleStats: ai.xianhuang.agent.settings.LoopRuleStatsReporter by lazy {
        ai.xianhuang.agent.settings.LoopRuleStatsReporter(
            CoroutineScope(SupervisorJob() + Dispatchers.IO), enabled = { serverSwitches.reportLoopRules() },
            collect = { runId ->
                val absence = serverSwitches.reportAbsence()
                ai.xianhuang.agent.core.rules.LoopRuleStats.body(settledEvents(runId, wait = absence),
                    ruleContext.brand, BuildConfig.VERSION_CODE.toLong(), ai.xianhuang.agent.core.assembly.knownTools()::verb, absence)
            },
            post = { body ->
                val user = account.user.value
                val token = user?.let { account.telemetryToken(it) }
                if (token == null) null else {
                    val base = ai.xianhuang.agent.account.HuangerAccount.base()
                    ai.xianhuang.agent.account.HuangerApi({ base }, { token },
                        { mapOf("User-Agent" to ai.xianhuang.agent.account.HuangerAccount.USER_AGENT) },
                        ai.xianhuang.agent.account.HuangerAccount.telemetryHttp).post("/loop-rules/stats", body)
                }
            },
        )
    }

    /**
     * 使用统计上报(12-10 产品拍板,`POST /loop-rules/usage`):这次任务用到的 App 知识、
     * 技能(只报内置条目名,个人技能并成一行不带名字)和模型调用的工具名及成败次数。和规则统计同一个开关(`loopRules.report`),
     * 服务端还要声明收(`loopRules.usage`)才报;接口和停报各管各的,这一份出错(404 / 400 / 不记)不会停掉规则统计。
     * 服务端另声明收第二版(`loopRules.usage2`,TM-4)时多报 /assist 路线提示、骨架(按所属内置 App 知识条目名,不报包名)、
     * 引擎照着点走完 / 中断和本机回放(full / partial / miss / none)。
     */
    val usageStats: ai.xianhuang.agent.settings.LoopRuleStatsReporter by lazy {
        val catalog by lazy { ai.xianhuang.agent.core.knowledge.GuideCatalog.loadBundled() }
        val apps by lazy { ai.xianhuang.agent.core.rules.UsageStats.appIndex(ai.xianhuang.agent.core.knowledge.KnowledgeStore.loadBundled()) }
        ai.xianhuang.agent.settings.LoopRuleStatsReporter(
            CoroutineScope(SupervisorJob() + Dispatchers.IO), enabled = { serverSwitches.reportUsage() },
            collect = { runId ->
                val absence = serverSwitches.reportAbsence()
                ai.xianhuang.agent.core.rules.UsageStats.body(settledEvents(runId, wait = absence),
                    ruleContext.brand, BuildConfig.VERSION_CODE.toLong(), catalog::isBundled,
                    v2 = serverSwitches.reportUsage2(), appOf = { apps(it) }, absence = absence)
            },
            post = { body ->
                val user = account.user.value
                val token = user?.let { account.telemetryToken(it) }
                if (token == null) null else {
                    val base = ai.xianhuang.agent.account.HuangerAccount.base()
                    ai.xianhuang.agent.account.HuangerApi({ base }, { token },
                        { mapOf("User-Agent" to ai.xianhuang.agent.account.HuangerAccount.USER_AGENT) },
                        ai.xianhuang.agent.account.HuangerAccount.telemetryHttp).post("/loop-rules/usage", body)
                }
            },
            alsoOnTaskEnd = { runId -> decisionStats.taskEnded(runId); replayStats.taskEnded(runId) },
        )
    }

    /**
     * 「用没用回放 × 办没办成」按 App 上报(0.7.3.7 K5,`POST /replay/usage`):
     * 每个 App 只报内置 App 知识条目名(没有条目的并成 other,不报包名)、回放 full / partial / miss / none、停在第几步、花了多久,
     * 和整个任务的结局。服务端 `loopRules.report` 和 `replay.report` 都开着才报;结局要判的等判完(至多 2 分钟)。
     * 任务结束经 [usageStats] 挂上(TaskService 只调那一份),停报各管各的。
     */
    val replayStats: ai.xianhuang.agent.settings.LoopRuleStatsReporter by lazy {
        val apps by lazy { ai.xianhuang.agent.core.rules.UsageStats.appIndex(ai.xianhuang.agent.core.knowledge.KnowledgeStore.loadBundled()) }
        ai.xianhuang.agent.settings.LoopRuleStatsReporter(
            CoroutineScope(SupervisorJob() + Dispatchers.IO), enabled = { serverSwitches.reportReplay() },
            collect = { runId ->
                ai.xianhuang.agent.core.rules.ReplayStats.body(settledEvents(runId, wait = true), ruleContext.brand, BuildConfig.VERSION_CODE.toLong(),
                    serverSwitches.reportAbsence()) { apps(it) }
            },
            post = { body -> telemetryPost(ai.xianhuang.agent.core.rules.ReplayStats.PATH, body) },
        )
    }

    /**
     * 决策模型遥测(TM-3,0.7.3.6,`POST /decision/usage`,见 core 的 DecisionStats):任务结束时按「场景 × 档」报这次运行的
     * 问答次数、超时、出错、有把握、会被采用、真采用、和大模型一致、高把握不一致、耗时分档。
     * 只有场景名、档和计数,不带账号、设备。服务端声明收使用统计第二版(`loopRules.usage2`)才报,停报各管各的。
     * 任务结束经 [usageStats] 挂上(TaskService 只调那一份)。
     */
    val decisionStats: ai.xianhuang.agent.settings.LoopRuleStatsReporter by lazy {
        ai.xianhuang.agent.settings.LoopRuleStatsReporter(
            CoroutineScope(SupervisorJob() + Dispatchers.IO), enabled = { serverSwitches.reportUsage2() },
            collect = { runId ->
                // 影子档的比对在后台收尾,等它们写进记录再读
                kotlinx.coroutines.delay(ai.xianhuang.agent.core.decision.DecisionStats.SETTLE_MS)
                val absence = serverSwitches.reportAbsence()
                ai.xianhuang.agent.core.decision.DecisionStats.body(settledEvents(runId, wait = absence),
                    ruleContext.brand, BuildConfig.VERSION_CODE.toLong(), absence)
            },
            post = { body -> telemetryPost(ai.xianhuang.agent.core.decision.DecisionStats.PATH, body) },
        )
    }

    /**
     * 统计类上报读的运行记录。[wait] 为 true 时等结局判完(至多 2 分钟,见 core 的 ReplayStats.ready):回放上报一直这样;
     * 其余三份只在服务端收结局 absence(`loopRules.absence`)时等,因为「如实答没有」要判完才知道,没开时照旧任务一结束就读。
     */
    private suspend fun settledEvents(runId: String, wait: Boolean): List<ai.xianhuang.agent.core.record.RunEvent> {
        val store = ai.xianhuang.agent.record.RunStore(this@HuangerApp)
        val started = System.currentTimeMillis()
        var events = store.events(runId)
        while (wait && !ai.xianhuang.agent.core.rules.ReplayStats.ready(events) &&
            System.currentTimeMillis() - started < ai.xianhuang.agent.core.rules.ReplayStats.SETTLE_LIMIT_MS) {
            kotlinx.coroutines.delay(ai.xianhuang.agent.core.rules.ReplayStats.SETTLE_POLL_MS)
            events = store.events(runId)
        }
        return events
    }

    /** 统计类上报的请求:用遥测令牌和遥测客户端;没登录返回 null(不发)。 */
    private suspend fun telemetryPost(path: String, body: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject? {
        val user = account.user.value
        val token = user?.let { account.telemetryToken(it) } ?: return null
        val base = ai.xianhuang.agent.account.HuangerAccount.base()
        return ai.xianhuang.agent.account.HuangerApi({ base }, { token },
            { mapOf("User-Agent" to ai.xianhuang.agent.account.HuangerAccount.USER_AGENT) },
            ai.xianhuang.agent.account.HuangerAccount.telemetryHttp).post(path, body)
    }

    val ruleHits: ai.xianhuang.agent.settings.RuleHitReporter by lazy {
        ai.xianhuang.agent.settings.RuleHitReporter(
            scope, enabled = { serverSwitches.reportHits() }, brand = { ruleContext.brand },
            collect = { runId, cancelled ->
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val set = pageRules.current()
                    val flows = set.flows.associate { it.id to it.packageName }
                    val known by lazy { routes.all().associate { it.id to it.packages.firstOrNull() } }
                    ai.xianhuang.agent.core.cap.phone.pagerule.RuleHit.of(
                        ai.xianhuang.agent.record.RunStore(this@HuangerApp).events(runId),
                        flowPackage = flows::get, rulePackage = { set.byId(it)?.packageName },
                        routePackage = { known[it] }, versionOf = ruleContext.versionOf, cancelled = cancelled,
                    )
                }
            },
            post = { body ->
                val user = account.user.value
                val token = user?.let { account.telemetryToken(it) }
                if (token == null) null else {
                    val base = ai.xianhuang.agent.account.HuangerAccount.base()
                    ai.xianhuang.agent.account.HuangerApi({ base }, { token },
                        { mapOf("User-Agent" to ai.xianhuang.agent.account.HuangerAccount.USER_AGENT) },
                        ai.xianhuang.agent.account.HuangerAccount.telemetryHttp).post("/page-rules/hits", body)
                }
            },
        )
    }

    /**
     * 屏图原料上传(0.7.2.2):服务端下发 `report.traces = true` 才传,默认不传、一个请求都不发。只在不计流量的 Wi-Fi 下、
     * 任务结束后在后台传本机存的去隐私骨架和动作日志(docs/dev/screen-trace.md)。令牌的用法和 [ruleHits] 一样。
     */
    val screenTraces: ai.xianhuang.agent.settings.ScreenTraceUploader by lazy {
        ai.xianhuang.agent.settings.ScreenTraceUploader(
            CoroutineScope(SupervisorJob() + Dispatchers.IO), enabled = { serverSwitches.reportTraces() },
            unmetered = { ai.xianhuang.agent.settings.ScreenTraceHost.unmeteredWifi(this) },
            store = { ai.xianhuang.agent.settings.ScreenTraceHost.store(this) },
            stateFile = java.io.File(filesDir, "settings/" + ai.xianhuang.agent.settings.ScreenTraceUploader.STATE_FILE),
            brand = { ruleContext.brand }, model = { android.os.Build.MODEL?.takeIf { it.isNotBlank() } }, sdk = { android.os.Build.VERSION.SDK_INT },
            post = { path, body ->
                val user = account.user.value
                val token = user?.let { account.telemetryToken(it) }
                if (token == null) null else {
                    val base = ai.xianhuang.agent.account.HuangerAccount.base()
                    ai.xianhuang.agent.account.HuangerApi({ base }, { token },
                        { mapOf("User-Agent" to ai.xianhuang.agent.account.HuangerAccount.USER_AGENT) },
                        ai.xianhuang.agent.account.HuangerAccount.telemetryHttp).post(path, body)
                }
            },
        )
    }

    /** 本机环境(品牌、已装 App 版本号):按范围下发的开关按它判命中。 */
    val ruleContext by lazy { ai.xianhuang.agent.settings.ServerSwitchStore.ruleContext(this) }

    /**
     * 四步法材料(路书提示、骨架):打包一份 assets/assist/,后端 `GET /assist` 下发修订号更高的就整份换上(见 docs/dev/assist-materials.md)。
     * 和页面规则同时拉(启动、回前台、每 30 分钟)。
     */
    val assistMaterials: ai.xianhuang.agent.settings.AssistStore by lazy {
        ai.xianhuang.agent.settings.AssistStore(
            java.io.File(filesDir, "settings/assist.json"),
            baseUrl = { ai.xianhuang.agent.account.HuangerAccount.base() },
            bundledRevision = ai.xianhuang.agent.core.assist.AssistBundle.bundledRevision(
                runCatching { assets.open("assist/manifest.json").use { it.readBytes().decodeToString() } }.getOrNull()),
            // 按账号灰度:登录了带登录头,材料与 ETag 按账号分开(见 AssistStore)
            accountId = { account.user.value?.accountId },
            accessToken = { account.assistToken() },
        )
    }

    /**
     * 服务端下发的 App 知识(0.7.3.7):包里那份兜底,`GET /knowledge` 校验通过的整份落盘,开任务时叠在包里那份上
     * (见 docs/dev/knowledge-format.md「服务端下发」)。冷启动距上次检查超过 5 分钟查一次,回前台、每 30 分钟同页面规则。
     */
    val remoteKnowledge: ai.xianhuang.agent.settings.RemoteKnowledgeStore by lazy {
        ai.xianhuang.agent.settings.RemoteKnowledgeStore(
            java.io.File(filesDir, "settings/knowledge.json"),
            baseUrl = { ai.xianhuang.agent.account.HuangerAccount.base() },
            bundledRevision = ai.xianhuang.agent.core.knowledge.RemoteKnowledge.bundledRevision(),
            // 按账号灰度:登录了带登录头,落盘的那份与 ETag 按账号分开(令牌取法同 /assist)
            accountId = { account.user.value?.accountId },
            accessToken = { account.assistToken() },
        )
    }

    /**
     * 状态栏上「约几步、约多久」的估算表和本机学到的快慢(0.7.3.20,见 [ai.xianhuang.agent.settings.EtaStore]):包里那份兜底,
     * 服务端有更新的一份就用它。冷启动查一次,回前台、定时器到点时距上次满 6 小时再查。
     */
    val etaStore: ai.xianhuang.agent.settings.EtaStore by lazy {
        ai.xianhuang.agent.settings.EtaStore(
            java.io.File(filesDir, "settings/eta-table.json"), java.io.File(filesDir, "settings/eta-device.json"),
            baseUrl = { ai.xianhuang.agent.account.HuangerAccount.base() },
        )
    }

    /** 副屏加速每次点击的本地记录(规则 id、包名、按钮字、时间),只留本机。 */
    val pageRuleHits by lazy { ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleHitLog(java.io.File(filesDir, "page-rules/hits.jsonl")) }

    /**
     * 给一个任务的副屏建一个副屏加速;总开关、单条开关每次现读。清障(L1 关弹窗)不看按 App 开关:关掉的 App 照样关弹窗,
     * 只是引擎不接管(卡片、页面流、直达链接,见 [pageCardsPort])。
     */
    fun pageRuleRunner(
        a11y: ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility, displayId: () -> Int, paused: () -> Boolean, screenWidth: Int,
        onClaimRefused: (String) -> Unit = {},
        onClear: (String, String) -> Unit = { _, _ -> },
    ): ai.xianhuang.agent.cap.phone.a11y.PageRuleRunner {
        val flags = FeatureFlags.get(this)
        return ai.xianhuang.agent.cap.phone.a11y.PageRuleRunner(
            a11y, displayId, rules = scopedPageRules, enabled = flags::pageRules,
            ruleOn = { it.id !in flags.pageRulesOff() }, log = pageRuleHits, paused = paused, screenWidth = screenWidth,
            onClaimRefused = onClaimRefused, onClear = onClear,
        )
    }

    /**
     * 副屏加速的页面卡片(认页面、读屏提示、规则点击):规则文件同 [pageRules](服务端下发,内置兜底),
     * 再按运营后台的按 App 开关收窄([PageRuleSet.gated]:关着的 App 没有卡片、页面流、直达链接,禁点卡留着)。
     * 档位每次现算:评测覆盖关掉总闸时为 off;评测给了 [override] 用它,否则用服务端随规则下发的 `cards.mode`
     * (运营后台的运行时设置,不看规则修订号),再没有退回规则文件里的。
     */
    fun pageCardsPort(
        onClaimRefused: (String) -> Unit = {},
        override: () -> ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode? = { null },
        flowsOn: () -> Set<String> = { emptySet() },
    ): ai.xianhuang.agent.core.cap.phone.pagerule.PageCardsPort {
        val flags = FeatureFlags.get(this)
        return ai.xianhuang.agent.core.cap.phone.pagerule.PageCardsPort(
            set = ai.xianhuang.agent.core.cap.phone.pagerule.PageCardsPort.gatedSet(
                { scopedPageRules().withFlowsOn(flowsOn()) }, flags::pageAccel, { ruleContext }),
            mode = { flags.pageCardsMode(override(), pageRules.current().cardsMode) },
            onClaimRefused = onClaimRefused,
        )
    }

    /** 外部 MCP server 的设置(与「连接电脑」的 inbound 设置分开)。 */
    val mcpServers by lazy {
        ai.xianhuang.agent.settings.McpServerStore(
            java.io.File(filesDir, "settings"),
            ai.xianhuang.agent.settings.KeystoreKeyCipher("huanger-mcp-servers"),
            // 应用商店精简包没有沙箱:不给 stdio 启动器(本地进程的 MCP 一律不连),目录只认官方条目
            stdio = if (BuildConfig.STORE) null else ai.xianhuang.agent.core.cap.mcp.McpStdioLauncher { workspace, argv ->
                val process = AndroidSandbox(this, SandboxState.get(this)).openPerPreference(workspace, argv, null)
                object : ai.xianhuang.agent.core.cap.mcp.McpStdioProcess {
                    override val stdin get() = process.stdin
                    override val stdout get() = process.stdout
                    override val stderr get() = process.stderr
                    override fun close() = process.close()
                }
            },
            catalogSource = { connectorCatalog.current() },
            officialOnly = BuildConfig.STORE,
        )
    }
    override val tabBudget get() = resources.tabBudget

    /** 任务结束后留在后台接着运行的那一页;关掉时在来源对话那一轮记下原因(对话页那一轮下面显示「后台网页已关闭」)。 */
    override val pageKeeper: ai.xianhuang.agent.cap.web.PageKeeper by lazy {
        ai.xianhuang.agent.cap.web.PageKeeper(this, tabBudget).also { k ->
            k.onClosed = { p, reason ->
                p.runId?.let { runId ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { conversations.updateTurn(p.conversationId, runId) { it.copy(keptPageClosed = reason.wire) } }
                            .onFailure { android.util.Log.w("HuangerApp", "could not note the kept page closing", it) }
                    }
                }
            }
        }
    }

    /** 记忆、个人技能、开关与结果卡片提示。 */
    override val memory: MemoryRuntime by lazy { MemoryRuntime(this) }

    /** 本机的 token 用量账本:经模型配置建出的每个模型的每次调用都记在这里。 */
    val usage: UsageLedger by lazy { UsageLedger(java.io.File(filesDir, "usage-v1.json")) }

    /** 模型配置与 Key;建出的模型都套上计量,记到 [usage]。 */
    override val providers: ProviderStore by lazy {
        ProviderStore.create(this, usage, "Huanger/${BuildConfig.VERSION_NAME}", usage::providerTokensToday,
            proactiveUsage = usage::proactiveTokensToday, proactiveLimit = { FeatureFlags.get(this).proactiveDailyTokenBudget() },
            proactiveCalls = usage::proactiveCallsToday)
    }

    /** 闲晃账号:登录后由闲晃提供模型和语音识别,记忆与技能同步到闲晃服务器(对话只在本机)。 */
    /** 运营后台配的新对话示例与引导语。 */
    override val starters: ai.xianhuang.agent.account.StarterStore by lazy {
        ai.xianhuang.agent.account.StarterStore(this) { account.signedIn }
    }
    override val account: ai.xianhuang.agent.account.HuangerAccount by lazy { ai.xianhuang.agent.account.HuangerAccount(this) { providers } }

    /** 业务接口、远程业务工具与对话里的卡片。 */
    override val biz: ai.xianhuang.agent.biz.Biz by lazy { ai.xianhuang.agent.biz.Biz(this, account) }

    val recordCloud: ai.xianhuang.agent.account.RecordCloud by lazy {
        ai.xianhuang.agent.account.RecordCloud(this).also { it.start() }
    }

    /** 路书:接口(基址 HUANGER_API)与按账号的「路书分享」开关(默认开,见 ADR 0056)。 */
    val lushu: ai.xianhuang.agent.account.LushuClient by lazy { ai.xianhuang.agent.account.LushuClient(account) }
    val lushuConsent: ai.xianhuang.agent.account.LushuConsent by lazy { ai.xianhuang.agent.account.LushuConsent(this, account) { ai.xianhuang.agent.lushu.ShareAskPolicy(this).optedOut } }
    /** 路书的界面状态:结果卡片上的分享流程、问不问的规则、勋章升级、本机开关。 */
    val lushuUi: ai.xianhuang.agent.lushu.LushuUi by lazy { ai.xianhuang.agent.lushu.LushuUi(this) }
    /** 录制路书(用户亲手示范一遍,记成路书草稿);见 docs/dev/route-recording.md。 */

    /** 记忆与技能同步到闲晃服务器;对话备份另行授权。 */
    val cloudSync: ai.xianhuang.agent.account.CloudSync by lazy {
        recordCloud.start()
        ai.xianhuang.agent.account.CloudSync(account, { conversations }, { memory }, java.io.File(filesDir, "huanger"),
            inbox = { id -> runCatching { java.io.File(ai.xianhuang.agent.cap.sandbox.SandboxDirs(this).workspace(id), "inbox") }.getOrNull() },
            askFirst = { askFirst }, e2e = e2eSync, syncOn = { recordCloud.enabled }, schema3Done = { recordCloud.schema3Complete(it) },
            vault = { runCatching { ai.xianhuang.agent.vault.Vault.get(this).store }.getOrNull() })
    }

    /** 云端同步的端到端加密钥匙(ADR 0048):账号同步钥 K 用 `huanger-sync` 密钥库钥匙包着缓存在 no_backup。 */
    val e2eSync: ai.xianhuang.agent.account.E2eSync by lazy {
        ai.xianhuang.agent.account.E2eSync({ ai.xianhuang.agent.account.HuangerAccount.http }, ai.xianhuang.agent.account.HuangerAccount.endpoints::huanger,
            ai.xianhuang.agent.account.HuangerAccount.USER_AGENT,
            ai.xianhuang.agent.account.SyncKeyCache(java.io.File(noBackupFilesDir, ai.xianhuang.agent.account.SyncKeyCache.DIR),
                ai.xianhuang.agent.settings.KeystoreKeyCipher(ai.xianhuang.agent.account.SyncKeyCache.ALIAS)))
    }

    /** 语音转文字的选择:整个进程一份,设置页改了输入框立刻看得到(两份实例互相看不到对方的 set)。 */
    /** AI 电话(外呼)的运行时;商店包不提供入口,也不登记它的服务。 */
    val calls: ai.xianhuang.agent.calls.CallRuntime by lazy { ai.xianhuang.agent.calls.CallRuntime(this) }

    val speech: ai.xianhuang.agent.voice.SpeechSettings by lazy { ai.xianhuang.agent.voice.SpeechSettings.get(this) }

    /** 语音输入的入口,输入框和悬浮胶囊共用。 */
    val voice: ai.xianhuang.agent.voice.VoiceInput by lazy { ai.xianhuang.agent.voice.VoiceInput(this, speech, providers) }

    /** 用 ChatGPT 登录:跑在 App 的作用域里,期间开前台服务撑住进程(见 [ai.xianhuang.agent.settings.ChatGptSignIns])。 */
    val chatGptSignIn by lazy {
        ai.xianhuang.agent.settings.ChatGptSignIns(scope,
            keepAlive = { ai.xianhuang.agent.settings.ChatGptSignInService.start(this) },
            log = { msg, e -> Log.w("HuangerChatGpt", msg, e) })
    }

    /** 「安排」页上晃儿记下的事(订的票、约的车、要记着的时间):files/agenda.json,对话里的 plan_add 和安排页共用这一份。 */
    val agenda: ai.xianhuang.agent.task.FileAgendaStore by lazy {
        val id = account.user.value?.accountId
        val trusted = id != null && runCatching {
            ai.xianhuang.agent.account.AccountData.vault(this).plainBelongsTo(ai.xianhuang.agent.core.account.AccountVault.hash(id))
        }.getOrDefault(false)
        ai.xianhuang.agent.task.FileAgendaStore(java.io.File(filesDir, ai.xianhuang.agent.task.FileAgendaStore.FILE), id, trusted)
    }

    /** 超级日程本机扩展状态(生理节律档案、群消息待确认收件箱、已隐藏系统日历项):files/super-agenda-v1.json。 */
    val superAgenda: ai.xianhuang.agent.task.SuperAgendaStore by lazy {
        val id = account.user.value?.accountId
        val trusted = id != null && runCatching {
            ai.xianhuang.agent.account.AccountData.vault(this).plainBelongsTo(ai.xianhuang.agent.core.account.AccountVault.hash(id))
        }.getOrDefault(false)
        ai.xianhuang.agent.task.SuperAgendaStore(java.io.File(filesDir, ai.xianhuang.agent.task.SuperAgendaStore.FILE), id, trusted)
    }

    private val agendaCloudSync by lazy {
        val owner = { account.user.value?.accountId.takeIf {
            account.session.signedIn && ai.xianhuang.agent.account.AccountData.plainIsOurs(this, it)
        } }
        ai.xianhuang.agent.task.AgendaCloudSync(agenda,
            ai.xianhuang.agent.task.HttpAgendaRemote(biz.api.http, owner, account.session::accountAccessToken), owner)
    }

    internal suspend fun syncAgendaNow() {
        agendaCloudSync.sync()
    }

    private fun startAgendaSync() {
        scope.launch(Dispatchers.IO) {
            account.user.map { it?.accountId }.distinctUntilChanged().collect { id ->
                runCatching { agenda.switchAccount(id) }.onFailure { Log.w("AgendaSync", "account cache switch failed") }
                runCatching { superAgenda.switchAccount(id) }.onFailure { Log.w("SuperAgenda", "account cache switch failed") }
                // 升级后第一次拿到这个账号的档案:旧推算排的经期关怀提醒按新算法重算一次(0.7.1.2,6300 跳月)
                recomputeCycleCare()
            }
        }
        scope.launch(Dispatchers.IO) {
            while (true) { agendaCloudSync.sync(); kotlinx.coroutines.delay(30_000) }
        }
    }

    /** 经期关怀开着、提醒是旧版推算排的:按新算法重算一次(见 [ai.xianhuang.agent.core.agenda.CycleCareControl.recomputeIfStale])。 */
    internal fun recomputeCycleCare() {
        runCatching {
            if (ai.xianhuang.agent.core.agenda.CycleCareControl.recomputeIfStale(ai.xianhuang.agent.task.CycleCareHost(this), System.currentTimeMillis()))
                Log.i("SuperAgenda", "cycle care reminders recomputed after upgrade")
        }.onFailure { Log.w("SuperAgenda", "cycle care recompute failed", it) }
    }

    /** 经验路线。 */
    override val routes: FilePlaywayStore by lazy { FilePlaywayStore.create(this) }

    /**
     * 共享路书:按包名取(带 6 小时缓存)与回报结局,网络走 [lushu](LushuClient,基址 HUANGER_API)。
     * 未登录时 TaskRun 不取共享路书,只用本机自己的路线。
     */
    override val lushus: ai.xianhuang.agent.lushu.Lushus by lazy {
        ai.xianhuang.agent.lushu.Lushus(filesDir,
            fetch = { pkgs -> ai.xianhuang.agent.account.LushuClient.booksJson(lushu.download(pkgs)) },
            upload = { id, path, ok, steps -> lushu.report(id, path, ok, steps) },
            warn = { m, e -> Log.w("HuangerLushu", m, e) })
    }

    /** 异常退出后留下的系统改动的恢复;在跑的任务登记在这里。 */
    override val taskRecovery: TaskRecovery by lazy { TaskRecovery(this, phone.sharedShell) }

    /** 运行账本与送达账本:整个进程一份,任务服务和启动时的恢复共用(同一个文件不能有两份实例)。 */
    val runStore: RunStore by lazy { FileRunStateStore(java.io.File(filesDir, "runs-v3.json")) }
    // 送达账本裁剪时留着还没了结的运行善后要查的回执(见 RunRecovery.receiptsToKeep)
    val outbox: Outbox by lazy {
        Outbox(FileOutboxStore(java.io.File(filesDir, "outbox-v3.json"), kept = { RunRecovery.receiptsToKeep(runStore.all()) }))
    }

    /** 「后台屏」页的占用记录(哪个任务用哪个 App、几点到几点):只存本机,最近 [ai.xianhuang.agent.task.ScreenLog.LIMIT] 条。 */
    val screenLog: ai.xianhuang.agent.task.ScreenLog by lazy { ai.xianhuang.agent.task.ScreenLog(java.io.File(filesDir, "screen-log-v1.json")) }

    /** 没结束的运行的善后(标中断、补送、告知):进程里只做一次,App 启动和任务服务启动都调它。 */
    val runRecovery: RunRecovery by lazy {
        val app = this
        RunRecovery(runStore, outbox, LocalChannel { _, delivery ->
            TaskService.ensureChannels(app)
            TaskService.notifyDelivery(app, delivery, TaskService.nextResultId())
        }, object : TriggerOutcomes {
            override fun interrupted(key: String, reason: String) = TriggerRuntime.interrupted(app, key, reason)
            override fun delivered(key: String) = TriggerRuntime.delivered(app, key)
            override fun actionFailed(key: String, reason: String) = TriggerRuntime.actionFailed(app, key, reason)
        }, conversations, scope, records = ai.xianhuang.agent.record.RunStore(app).reader(),
            label = ai.xianhuang.agent.ui.ToolLabels(ai.xianhuang.agent.core.assembly.knownTools())::label,
            appLabel = { ai.xianhuang.agent.confirm.ConfirmationNotifier.appLabel(app, it) })
    }

    /** 站点登记表(登录过的网站等):设置页和标签池共用。 */
    override val webSites: SiteRegistry by lazy { SiteRegistry(java.io.File(filesDir, "web")) }

    /** `files/sandbox/` 的树锁:安装、重置、命令、下载、附件都在它的许可里写。 */
    override val sandboxTree = SandboxTree()

    /** 任务从 App 拿的模型来源、评测钩子、屏幕画面的开关。 */
    override val tasks = TaskEnvironment().also { env ->
        env.screenTrace = { screenTraceRecorder }
        env.speedOverrides = { serverSwitches.speedOverrides }
        // 主循环规则的档位覆盖(服务端 loopRules.rules;没下发全按登记表默认档)。评估用的测试包再叠上这个账号的
        // loopTiers(只认试用规则,正式包恒为空,见 DecisionAccess.accountLoopTiers);安全边界键在 Rules.tier 里永远 on
        ai.xianhuang.agent.core.rules.Rules.overrides = {
            ai.xianhuang.agent.account.DecisionAccess.loopOverrides(serverSwitches.loopRuleTiers(), account.evalLoopTiers())
        }
    }

    /**
     * 屏图原料记录器(docs/dev/screen-trace.md):存在本机;传不传看 [screenTraces](默认不传)。开关 `screenTrace` 开着的任务才会来取(默认开,发行包也记)。
     */
    val screenTraceRecorder by lazy {
        ai.xianhuang.agent.settings.ScreenTraceHost.create(
            this, enabled = { ai.xianhuang.agent.settings.ScreenTraceHost.allowed(BuildConfig.DEV_INSTALL) }, rules = scopedPageRules)
    }

    /** 沙箱状态:安装服务更新的,设置页与 Agent 看到的是同一份。 */
    override val sandboxState: SandboxState by lazy { SandboxState(this) }

    /** 对话记录:整个进程一份,任务服务、聊天界面、结果卡片的按钮共用。 */
    /** 人格(只在本机):内置风格、自己写的、新对话默认用哪个;对话绑定在 [conversations] 的 `<id>.persona`。 */
    val personas: ai.xianhuang.agent.settings.PersonaStore by lazy {
        ai.xianhuang.agent.settings.PersonaStore(java.io.File(filesDir, "settings"))
    }
    val conversations: ConversationStore by lazy { ConversationStore(this) { account.user.value?.accountId } }

    /** 删对话(侧栏长按):连带它的任务和工作区;挂在它上面的未来安排默认保留,用户选「一起删除」时才删。 */
    val conversationDeleter: ConversationDeleter by lazy {
        val app = this
        ConversationDeleter(
            conversations, taskState.activeConversations,
            forgetRemoteTasks = { id ->
                runCatching { screenLog.forget(id) }
                runCatching { reactions.forget(id) }
                if (ai.xianhuang.agent.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            futurePlansOf = { id -> ai.xianhuang.agent.chat.FuturePlans.of(id, TriggerRuntime.list(app), agenda.all(), System.currentTimeMillis()) },
            removePlans = { plans -> ai.xianhuang.agent.chat.FuturePlans.remove(plans, { TriggerRuntime.remove(app, it) }, agenda) },
            deleteWorkspace = { id ->
                // 工作区里有附件、用户发来的屏幕、任务写的文件;沙箱里的命令碰得到这里,和命令、导入、重置互斥着删
                SandboxDirs(app).deleteWorkspace(id)
            },
        )
    }

    /**
     * 晃儿给用户每句话点的表情(0.7.2.12):按对话存在 files/conversations-reactions/;用轻量模型挑(没有轻量模型用主模型),
     * 在 IO 线程里做,不挡任务、不进对话上下文。开关在 设置 › 人格与朗读。
     * 0.7.3.4–0.7.3.5 曾接决策模型(场景 message_react),0.7.3.6 删了:不论决策模型开在哪一档都只问大模型。
     */
    val reactions: ai.xianhuang.agent.chat.ReactionBook by lazy {
        val app = this
        val flags = FeatureFlags.get(app)
        ai.xianhuang.agent.chat.ReactionBook(
            java.io.File(filesDir, "conversations-reactions"), CoroutineScope(SupervisorJob() + Dispatchers.IO),
            pick = { id, text ->
                val env = ai.xianhuang.agent.task.TaskEnvironment.of(app)
                val session = ai.xianhuang.agent.core.model.ModelSession.of(id)
                val model = runCatching { env.lightModelFactory(app, session) ?: env.modelFactory(app, session) }.getOrNull()
                ai.xianhuang.agent.core.react.MessageReaction.pick(model, text)
            },
            initiallyEnabled = flags.messageReactions(),
            saveEnabled = flags::setMessageReactions,
        )
    }

    /** 用户发来的屏幕(跟着各自的对话存在工作区里)。 */
    val userScreens: ai.xianhuang.agent.chat.UserScreenFiles by lazy { ai.xianhuang.agent.chat.UserScreenFiles(this) }

    /** 全局的询问 / 自主:整个进程一份,设置页和各任务共用。 */
    val approvals: ApprovalStore by lazy { ApprovalStore(java.io.File(filesDir, "approvals.json")) }

    /** 先问用户关卡里用户选过「以后都允许」的类别(ADR 0030):各任务共用,设置页能撤销;开了云端同步时随同步加密上云(ADR 0048)。 */
    val askFirst: ai.xianhuang.agent.settings.AskFirstStore by lazy {
        ai.xianhuang.agent.settings.AskFirstStore(java.io.File(filesDir, "ask-first.json"))
    }

    /** 主动能力(实验):通知白名单、监听与本机收件箱。 */
    val proactive by lazy {
        ai.xianhuang.agent.proactive.ProactiveRuntime.create(this,
            { ai.xianhuang.agent.proactive.AppGate.of(appAccess.current()) },
            appAccess.state.map { ai.xianhuang.agent.proactive.AppGate.of(it) }.distinctUntilChanged(),
            ai.xianhuang.agent.proactive.TriageHooks(
            target = { providers.proactiveTarget() }, model = { call -> providers.proactiveTargeted(call) },
            tokensToday = { usage.proactiveTokensToday() }, callsToday = { usage.proactiveCallsToday() },
            usageVersion = { usage.version }, busy = taskState.busy,
        )) { phone.shellManager.commandRunner }
    }

    val appAccess: ai.xianhuang.agent.settings.AppAccessStore by lazy {
        ai.xianhuang.agent.settings.AppAccessStore(java.io.File(filesDir, "app-access.json")).also { s ->
            s.defaultDenyEnabled = { FeatureFlags.remoteOn(serverSwitches.speedOverrides.current(), FeatureFlags.APP_ACCESS_DEFAULT_DENY_REMOTE) }
        }
    }

    /** 发给各任务的审批设置;安全中心 › 付款保护的两个开关经它改。 */
    val approvalControl: ApprovalControl by lazy { ApprovalControl(approvals) }

    /** 各 Run 的队列与展示状态跟 App 进程走，Service 重建时继续使用同一份。 */
    val taskState = TaskCenterState()
    /** 同一对话里排到下一件的话(判断为另一件事的插话),落盘;任务收尾时由服务依次开始。 */
    val followUps by lazy { ai.xianhuang.agent.task.FollowUpQueue(ai.xianhuang.agent.task.FileFollowUpQueueStore(java.io.File(filesDir, "follow-ups-v1.json"))) }

    /** Huanger 自己的界面此刻看不看得见。 */
    val foreground = AppForeground()

    /**
     * 实时连接与私聊需要的登录态。占位:业务令牌(F1a)合入时换成基于 BizSession 的实现,见 F-CONTRACT「实时」§7。
     */
    val realtimeAuth: ai.xianhuang.agent.realtime.RealtimeAuth by lazy { ai.xianhuang.agent.realtime.BizRealtimeAuth(account, scope) }

    /** 私聊仓库:会话、历史、发送、实时合并(给私聊页、会话列表用)。 */
    val chatRepository: ai.xianhuang.agent.im.ChatRepository by lazy {
        val http = ai.xianhuang.agent.core.net.NetProxy.shared.client(okhttp3.OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS).readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .addInterceptor(ai.xianhuang.agent.account.HuangerAccount.friendlyNetworkErrors)
            .addInterceptor(ai.xianhuang.agent.account.HuangerAccount.upgradeWatch)
            .addInterceptor(ai.xianhuang.agent.account.HuangerAccount.deviceInterceptor))
        ai.xianhuang.agent.im.ChatRepository(
            ai.xianhuang.agent.im.HttpImBackend(http, realtimeAuth) { realtimeAuth.accountId.value },
            ai.xianhuang.agent.im.JuggleImLink(this), scope, ai.xianhuang.agent.im.AndroidImageSource(this),
        ) { e -> ai.xianhuang.agent.im.ChatErrors.describe(e) }
    }

    /** 后端 WebSocket(/ws)常驻连接、App 内事件广播与私聊通知。 */
    val realtime: ai.xianhuang.agent.realtime.RealtimeHub by lazy {
        val http = ai.xianhuang.agent.core.net.NetProxy.shared.client(okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .addInterceptor(ai.xianhuang.agent.account.HuangerAccount.friendlyNetworkErrors)
            .addInterceptor(ai.xianhuang.agent.account.HuangerAccount.upgradeWatch)
            .addInterceptor(ai.xianhuang.agent.account.HuangerAccount.deviceInterceptor))
        ai.xianhuang.agent.realtime.RealtimeHub(
            this, realtimeAuth,
            ai.xianhuang.agent.realtime.RealtimeClient(http, realtimeAuth, scope, log = { Log.i("HuangerRealtime", it) },
                handshakeHeaders = ai.xianhuang.agent.realtime.RealtimeHub.handshakeHeaders()),
            chatRepository, ai.xianhuang.agent.realtime.ImNotifier(this), foreground.visible, scope,
            checkUpdates = { updates.checkInBackground() },
            readySyncKid = { (e2eSync.state.value as? ai.xianhuang.agent.account.E2eSync.State.Ready)?.kid },
        )
    }

    /** 检查更新:查到的新版本跟进程走,侧栏、设置首页、关于页的红点看同一份。 */
    val updates: ai.xianhuang.agent.about.UpdateChecker by lazy {
        val legacy = ai.xianhuang.agent.about.PackageMigration.isLegacy(packageName)
        ai.xianhuang.agent.about.UpdateChecker(java.io.File(filesDir, if (legacy) "update-migrate.json" else "update-v1.json"), BuildConfig.VERSION_NAME,
            // 应用商店精简包:问 ?channel=store 的清单,有新版只跳应用商店 / 官网,不在 App 里下载安装
            releaseApi = if (BuildConfig.STORE) ai.xianhuang.agent.about.HuangerLinks.STORE_LATEST_API
                else ai.xianhuang.agent.about.PackageMigration.releaseApi(packageName),
            storePackage = packageName.takeIf { BuildConfig.STORE },
            deviceAbis = android.os.Build.SUPPORTED_ABIS.toList(), migration = legacy,
            // 新版已经装上(且不比线上旧)就不再提示「有新版」,改由迁移提示引导打开新版、卸载旧版
            migratedVersion = { ai.xianhuang.agent.about.PackageMigration.installedVersionName(this, ai.xianhuang.agent.about.PackageMigration.NEW_PACKAGE) })
    }

    /** 浮在别的 App 上的悬浮胶囊。 */
    val capsule: CapsuleController by lazy { CapsuleController(this, taskState, foreground, resources.takeoverQueue) }

    /** 点回答里的信源卡:在副屏上打开那个 App,小窗拉满给用户自己看(见 SidePeek);有任务开始时自己收掉。 */
    override val sidePeek: ai.xianhuang.agent.task.SidePeek by lazy { ai.xianhuang.agent.task.SidePeek(this, phone, taskState.busy, scope) }

    /** 对话页的状态跟进程走:界面关了再打开,正在跑的任务的步骤还在。 */
    val chat: ChatViewModel by lazy {
        val app = this
        ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            taskState.state,
            taskState.takeoverStage,
            object : TaskActions {
                override fun start(goal: String, conversationId: String) = TaskService.start(app, goal, conversationId)
                override fun startCard(goal: String, conversationId: String, card: String, useId: String) =
                    TaskService.start(app, goal, conversationId, card = card, cardUseId = useId)
                override fun steer(conversationId: String, messageId: String, text: String) = TaskService.start(app, text, conversationId, messageId)
                override fun steerNew(conversationId: String, messageId: String, text: String) =
                    TaskService.start(app, text, conversationId, messageId, separate = true)
                override fun steerAside(conversationId: String, messageId: String, text: String) =
                    TaskService.start(app, text, conversationId, messageId, aside = true)
                override fun cancel() = TaskService.cancel(app)
                override fun resume() = TaskService.resume(app)
                override fun pause() = TaskService.pause(app)
                override fun takeOver() = TaskService.takeOver(app)
                override fun handBack() = TaskService.handBack(app)
                override fun finishedMyself() = TaskService.finishedMyself(app)
                override fun skip() = TaskService.skip(app)
                override fun answer(text: String) = TaskService.answer(app, text)
                override fun answerUnsure(text: String) = TaskService.answer(app, text, unsure = true)
                override fun approve(key: Int) = TaskService.approve(app, key)
                override fun approveForTask(key: Int) = TaskService.approveForTask(app, key)
                override fun decline(key: Int) = TaskService.decline(app, key)
                override fun show(conversationId: String) = taskState.show(conversationId)

                // 按下那一刻就换成该对话任务的编号:之后切了对话、或那个任务换了,动作也不会落到别的任务上
                private fun key(conversationId: String) = taskState.run(conversationId)?.key
                override fun cancelIn(conversationId: String) { key(conversationId)?.let { TaskService.cancel(app, it) } }
                override fun resumeIn(conversationId: String) { key(conversationId)?.let { TaskService.resume(app, it) } }
                override fun pauseIn(conversationId: String) { key(conversationId)?.let { TaskService.pause(app, it) } }
                override fun takeOverIn(conversationId: String) { key(conversationId)?.let { TaskService.takeOver(app, runKey = it) } }
                override fun grabIn(conversationId: String) { key(conversationId)?.let { TaskService.grab(app, runKey = it) } }
                // 接管和触摸要跟手:直接调本进程里的任务,不经服务的 Intent
                override fun handControlIn(conversationId: String, on: Boolean) { taskState.run(conversationId)?.handControl(on) }
                override fun touchIn(conversationId: String, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
                    taskState.run(conversationId)?.touch(action, x, y, downTime, eventTime)
                }
                override fun screenControlIn(conversationId: String, displayId: Int, on: Boolean) { taskState.run(conversationId)?.screenControl(displayId, on) }
                override fun screenTouchIn(conversationId: String, displayId: Int, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
                    taskState.run(conversationId)?.screenTouch(displayId, action, x, y, downTime, eventTime)
                }
                override fun screenGrabIn(conversationId: String, displayId: Int) { taskState.run(conversationId)?.screenGrab(displayId) }
                override fun handBackIn(conversationId: String) { key(conversationId)?.let { TaskService.handBack(app, runKey = it) } }
                override fun finishedMyselfIn(conversationId: String) { key(conversationId)?.let { TaskService.finishedMyself(app, runKey = it) } }
                override fun skipIn(conversationId: String) { key(conversationId)?.let { TaskService.skip(app, runKey = it) } }
                override fun answerIn(conversationId: String, text: String) { key(conversationId)?.let { TaskService.answer(app, text, it) } }
                override fun answerUnsureIn(conversationId: String, text: String) { key(conversationId)?.let { TaskService.answer(app, text, it, unsure = true) } }
                override fun approveIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.approve(app, key, it) } }
                override fun approveForTaskIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.approveForTask(app, key, it) } }
                override fun declineIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.decline(app, key, it) } }
            },
            conversations,
            taskState.busy,
            appLabel = { ConfirmationNotifier.appLabel(app, it) },
            // 虚拟屏上打开过 App,或在用内置浏览器:画中画才有画面可看(只建了空屏的不算)
            screenOpen = tasks.previewOpen
                .stateIn(scope, SharingStarted.Eagerly, tasks.agentAppShown.value || tasks.webScreenOpen.value),
            endedRunId = taskState.endedRunId,
            takeoverPage = taskState.takeoverPage,
            takeoverNote = taskState.takeoverNote,
            takeoverInPlace = taskState.takeoverInPlace,
            takeoverWeb = taskState.takeoverWeb,
            // 按对话取它自己的任务,不用服务对外那一份(并行时那是显示中的别的任务)
            liveRunId = { taskState.run(it)?.runId?.value },
            liveRunGroup = { taskState.run(it)?.let { r -> r.parentRunKey?.let { p -> p to r.key } } },
            liveRunSystem = { taskState.run(it)?.let { r -> r.systemNote != null || r.provenance.origin == ai.xianhuang.agent.core.run.RunOrigin.Trigger } == true },
            livePausable = { id ->
                taskState.run(id)?.let { r ->
                    ai.xianhuang.agent.task.PauseRule.allowed(r.provenance, r.state.value, r.conditionCheck)
                } == true
            },
            endedRunIds = taskState.endedRunIds,
            parallelFlag = { FeatureFlags.get(app).speedFlags().parallelTasks },
            shownTask = taskState.shownTask,
            activeConversations = taskState.activeConversations,
            runGoal = { taskState.run(it)?.let { r -> r.systemNote ?: r.goal } },
            runStartedAt = { taskState.run(it)?.startedAt },
            runState = { taskState.run(it)?.state },
            runNotes = memory.notes,
            learning = AppLearningActions(app, memory),
            memoryItems = memory.items(),
            // 附件进对话的工作区,不需要运行环境已准备好:设备支持就给附件按钮
            sandboxReady = SandboxState.get(app).status.map { it !is SandboxStatus.Unsupported }
                .stateIn(scope, SharingStarted.Eagerly, SandboxState.get(app).status.value !is SandboxStatus.Unsupported),
            sharedFiles = taskState.sharedFiles,
            activities = taskState.activities,
            eta = taskState.eta,
            steers = taskState.steers,
            interactions = taskState.interactions,
            replies = taskState.replies,
            safety = taskState.safety,
            summarizing = taskState.summarizing,
            importAttachments = { id, uris ->
                val sandbox = AndroidSandbox(app, SandboxState.get(app))
                val dirs = SandboxDirs(app)
                Attachments.importInto(app, uris.map(Uri::parse), dirs.workspace(id), dirs.gate, dirs.tree, sandbox::freeBytes) { sandbox.workspaceBytes(id) }
            },
            describeAttachments = { uris -> AttachFiles.describe(app, uris) },
            deletionImpact = conversationDeleter::impact,
            removeConversation = conversationDeleter::delete,
            removeFuturePlans = { conversationDeleter.removeFuturePlans(it) },
            keptPage = pageKeeper.page,
            closeKept = { pageKeeper.close(ai.xianhuang.agent.core.cap.web.KeptPageClose.User) },
            branchWorkspace = AndroidBranchWorkspace(app),
            // 标题后面加当前界面语言的「分支」后缀;源标题太长时先截短,后缀留着
            branchTitle = { base -> ChatCopy.branchTitle(base, tr(R.string.chat_branch_title_suffix)) },
            followUps = followUps,
            // 任务还开着时打的字先分流(回答 / 补充当前任务 / 新的事):轻量模型判断,主模型兜底;限时在对话页那边。
            // 决策模型按那次运行的模式接(见 docs/dev/decision-model.md「已接入的判断」)
            routeMessage = { id, task, question, options, message ->
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val env = ai.xianhuang.agent.task.TaskEnvironment.of(app)
                    val session = ai.xianhuang.agent.core.model.ModelSession.of(id)
                    ai.xianhuang.agent.core.agent.MessageRouter.route(task, question, options, message,
                        listOfNotNull(env.lightModelFactory(app, session), env.modelFactory(app, session)),
                        decider = taskState.run(id)?.decider ?: ai.xianhuang.agent.core.decision.Decider.NONE)
                }
            },
            // 输入草稿按对话存在 files/chat_drafts/;分享进来的文件复制成那里的私有副本
            draftStore = chatDrafts,
            canRead = { AttachFiles.readable(app, it) },
            keepAccess = { AttachFiles.keepAccess(app, it) },
            dropAccess = { AttachFiles.dropAccess(app, it) },
            stashShared = { uris -> AttachFiles.stashShared(app, chatDrafts, uris) },
            newChatPersona = { personas.defaultId.value },
            reactions = reactions,
        )
    }

    /** 对话页的输入草稿(按对话,跨进程)。 */
    val chatDrafts: ai.xianhuang.agent.chat.ChatDraftStore by lazy { ai.xianhuang.agent.chat.ChatDraftStore(java.io.File(filesDir, "chat_drafts")) }

    /** 登录的账号之前在本机没有归属的旧记录(0.6.10 升级上来、当时没登录):对话页弹窗问归入还是删除。 */
    val legacyPrompt = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** 冷启动计时(见 [ai.xianhuang.agent.about.StartupTimer]):onCreate 起,启动步骤走完时收尾并置空。只在主线程读写。 */
    private var startupTimer: ai.xianhuang.agent.about.StartupTimer? = null

    /** 量一步启动工作;计时已收尾(如商店包同意隐私协议后补起)时直接执行。 */
    private inline fun <T> startupStep(name: String, crossinline block: () -> T): T {
        val t = startupTimer ?: return block()
        return t.step(name) { block() }
    }

    /** 启动步骤走完:算总耗时和距进程启动的时长,留给诊断信息并打一行日志(只有步骤名和毫秒数)。 */
    private fun finishStartup() {
        val t = startupTimer ?: return
        startupTimer = null
        val sinceProcessStart = runCatching {
            android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
        }.getOrNull()
        ai.xianhuang.agent.about.StartupReport.last = t.finish(sinceProcessStart).also { Log.i("HuangerStartup", it.summary()) }
    }

    override fun onCreate() {
        super.onCreate()
        // 重启跳板进程(AccountData.restart)里什么服务都不起
        if (getProcessName().endsWith(ai.xianhuang.agent.account.RestartActivity.PROCESS_SUFFIX)) return
        // 冷启动度量:主线程上每一步的耗时,走完记进诊断信息(移植自上游 Mika 278a9bcc2)
        startupTimer = ai.xianhuang.agent.about.StartupTimer()
        // 插桩 / 评测进程(am instrument):实时连接的前台服务不自动起(0.7.1.2 后台起前台服务 am_anr)
        if (isInstrumentedProcess()) ai.xianhuang.agent.realtime.RealtimeService.markInstrumented()
        // 前台计数不读存储,先登记:启动时「正在准备」那一页重建成正常界面也算在内
        registerActivityLifecycleCallbacks(foreground)
        // 按账号封存的个人数据:退出登录后封存、登录后解开,都在任何存储读进内存之前做(见 AccountData)。
        // 有活时在后台线程做(0.7.2.8 大封存包解包 ANR),其余启动步骤等它做完再在主线程接着走
        // 有封存活时在后台做,这一步只量主线程上的那一截;总耗时含等它做完
        startupStep("account data") { ai.xianhuang.agent.account.AccountData.onProcessStart(this) { account.user.value?.accountId } }
        ai.xianhuang.agent.account.AccountData.continueAppOnMain { continueCreate() }
    }

    /** onCreate 里依赖个人数据的部分:启动时的封存/解开做完后才走(没活时当场走)。 */
    private fun continueCreate() {
        // 0.7.2.12 路书改名 lushu、做法改名 playway:本机旧文件一次搬到新名字(在任何 prefs 读进内存之前;封存包解开后也要再查)
        startupStep("lushu migration") {
            runCatching { ai.xianhuang.agent.lushu.LushuMigration.run(java.io.File(applicationInfo.dataDir), cacheDir) }
                .onSuccess { if (it.changed) android.util.Log.i("LushuMigration", "migrated: $it") }
                .onFailure { android.util.Log.e("LushuMigration", "failed", it) }
        }
        // 0732 修法 E1:判定的显示方式(见 VerdictView)
        startupStep("feature flags") {
            runCatching { ai.xianhuang.agent.ui.VerdictView.mode = FeatureFlags.get(this).verdictMode(serverSwitches.speedOverrides.current()) }
        }
        account.onSignedOut = { _, seal -> onAccountSignedOut(seal) }
        account.onVaultAction = { id, action ->
            when (action) {
                ai.xianhuang.agent.core.account.AccountVault.AfterLogin.AskClaim -> legacyPrompt.value = id
                ai.xianhuang.agent.core.account.AccountVault.AfterLogin.Restart -> restartForAccountData()
                else -> Unit
            }
        }
        // 闲晃:下单、去支付直接做,只在支付密码 / 指纹 / 面容 / 验证码页交给用户
        ai.xianhuang.agent.core.action.PaymentAuth.DIRECT_PAY = true
        // 闲晃官方网关:每次调模型带上这台手机此刻的状态,云端据此预设运行环境说明
        ProviderStore.providerHeaders = { p -> ai.xianhuang.agent.account.DeviceContext.headersFor(this, p) }
        // 官方模型的请求带业务访问令牌(过期时串行刷新);账号先建好,拦截器才有令牌可取
        startupStep("account session") { account.session }
        ProviderStore.officialAuth = ai.xianhuang.agent.account.HuangerAccount.authInterceptor
        ProviderStore.providerRoleHeader = { p -> ai.xianhuang.agent.account.DeviceContext.roleHeaderFor(p) }
        // 应用商店精简包:首次运行先弹「用户协议与隐私政策」(PrivacyConsent),同意之前不发任何网络请求;同意后 MainActivity 调 startAfterConsent
        if (ai.xianhuang.agent.ui.PrivacyConsent.needed(this)) {
            AppLanguage.applyDefaultLocale(this)
            UiText.source = ResourceTexts { AppLanguage.resources(this) }
            finishStartup()
            return
        }
        startNetworked()
    }

    private val networkedStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 同意隐私政策了没有(商店包点了弹窗「同意」、官网包登录后为 true;见 [ai.xianhuang.agent.account.PrivacyGate])。 */
    private val privacyGranted: kotlinx.coroutines.flow.Flow<Boolean> by lazy { ai.xianhuang.agent.account.PrivacyGate.flow(this, account.user) }

    /** 商店包首次运行用户在隐私弹窗点了「同意」:补起 onCreate 里因未同意跳过的那部分(只起一次)。 */
    fun startAfterConsent() {
        if (networkedStarted.get()) return
        ai.xianhuang.agent.ui.PrivacyConsent.agree(this)
        startNetworked(registerLifecycle = false)
    }

    private fun startNetworked(registerLifecycle: Boolean = true) {
        if (!networkedStarted.compareAndSet(false, true)) return
        startupStep("remote config refresh") {
            starters.refresh()
            connectorCatalog.refresh()
            FeatureFlags.deviceContext = { ruleContext }
            pageRules.refresh()
            assistMaterials.refresh()
            remoteKnowledge.refreshOnColdStart()
            etaStore.refreshOnColdStart()
        }
        // 规则和开关除了启动拉一次,回到前台(距上次满 10 分钟)和每 30 分钟再拉:后台关掉一个 App 不用等用户重启才生效
        scope.launch {
            foreground.visible.collect {
                if (it) runCatching { pageRules.refreshIfStale() }; runCatching { assistMaterials.refreshIfStale() }
                if (it) runCatching { remoteKnowledge.refreshIfStale() }
                if (it) runCatching { etaStore.refreshIfStale() }
            }
        }
        // 登录、退出、换账号:四步法材料按新账号马上再拉(按账号灰度;上个账号的不再用,拉到之前用打包的)
        scope.launch {
            account.user.map { it?.accountId }.distinctUntilChanged().drop(1).collect {
                runCatching { assistMaterials.refresh() }
                runCatching { remoteKnowledge.refresh() }
            }
        }
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(ai.xianhuang.agent.settings.PageRuleStore.PERIODIC_REFRESH_MS)
                runCatching { pageRules.refreshIfStale() }; runCatching { assistMaterials.refreshIfStale() }
                runCatching { remoteKnowledge.refreshIfStale() }
                runCatching { etaStore.refreshIfStale() }
            }
        }
        // 0.7.2.7:新开通手机操作的用户,应用访问默认不授权(老用户已开通的不动,见 AppAccessDefaults)
        scope.launch {
            val defaults = ai.xianhuang.agent.settings.AppAccessDefaults(this@HuangerApp, appAccess)
            phone.shellControl.status.collect { st ->
                runCatching { defaults.observe(phone.shellControl.paired, st == ai.xianhuang.agent.core.shell.BuiltinShellStatus.Running) }
            }
        }
        // 对话列表摘要先读进内存(0.7.0.0 侧栏性能):打开历史记录时不再逐个读对话文件
        scope.launch(Dispatchers.IO) { runCatching { conversations.warm() } }
        // 已登录时确认模型都指向闲晃;对话与记忆后台同步
        scope.launch(Dispatchers.IO) {
            runCatching { account.ensureModels() }.onFailure { Log.w("HuangerAccount", "ensure models failed", it) }
            runCatching { account.ensureDataKey() }
            cloudSync.start()
            runCatching { lushuUi.startSettingSync() }
            // 退出登录或换账号:上一个账号的对话不再列出;「当前对话」是它的就回到新对话页
            launch {
                account.user.map { it?.accountId }.distinctUntilChanged().drop(1).collect { conversations.forgetForeignCurrent() }
            }
            // 远程业务工具的清单:冷启动问一次后端变了没有(没变 304)
            biz.start()
            // 商店包没有安排页、定时任务
            if (!BuildConfig.STORE) startAgendaSync()
            // 定期整理(懂你):按开关排上或取消系统周期任务;开关一变就重排。同意隐私政策(官网包是登录)之前不排,同意那一刻补排
            runCatching { memory.dream.reschedule() }
            launch { memory.settings().switches.map { it.useMemory && it.dream }.distinctUntilChanged().drop(1).collect { runCatching { memory.dream.reschedule() } } }
            launch { privacyGranted.drop(1).collect { runCatching { memory.dream.reschedule() } } }
        }
        // 官网包:登录页勾了协议才登得上,登录成功就记下已同意隐私政策(退出登录后也算,见 PrivacyGate)
        scope.launch { account.user.collect { if (it != null) ai.xianhuang.agent.account.PrivacyGate.recordLoginAgreement(this@HuangerApp) } }
        // 连接电脑只给开了开发者模式的畅享会员:刷新点数、登录/退出/换账号后对一次资格,失去就关(商店包没有电脑连接)
        if (!BuildConfig.STORE) scope.launch(Dispatchers.IO) {
            var lastAccount: String? = account.user.value?.accountId
            combine(account.user, account.points) { u, p -> u to p }.collect { (u, p) ->
                runCatching {
                    // 换了账号:先按上一个账号的资格作废,等新账号的点数到了再算
                    if (u?.accountId != lastAccount) { lastAccount = u?.accountId; mcp.onMembershipChanged(false, null) }
                    mcp.onMembershipChanged(u != null, p)
                }.onFailure { Log.w("HuangerMcp", "cannot check developer mode eligibility", it) }
            }
        }
        // 会员在 App 开着时到期:每 10 分钟对一次
        if (!BuildConfig.STORE) scope.launch(Dispatchers.IO) {
            while (true) {
                kotlinx.coroutines.delay(10 * 60_000L)
                runCatching { if (mcp.developer.enabled.value && !mcp.allowed()) { mcp.developer.revokeIfExpired(); mcp.retire() } }
            }
        }
        // 决策模型(见 docs/dev/decision-model.md):启动、登录、切回官方模型后各问一次后端开没开
        scope.launch(Dispatchers.IO) {
            combine(account.user, account.ownModels) { u, own -> u?.accountId.takeIf { !own } }
                .distinctUntilChanged()
                .collect { if (it != null) runCatching { account.refreshDecisionStatus() } }
        }
        // 回到前台时距上次取到满 30 分钟就重取(APP-3):后端按账号改档后不用等重启;开任务时的重取见 DecisionAccess.forRun
        scope.launch(Dispatchers.IO) {
            foreground.visible.collect {
                if (it) runCatching { account.refreshDecisionStatusIfStale() }
            }
        }
        // 限额(含联网搜索开关 webSearch):启动、登录后各取一次。以前只在抽屉、账号页取,新装或没打开过抽屉时
        // 存的限额是空的,webSearch 按 false,纯聊天里没有 web_search,事实题只能凭旧知识答(0.6.17「iPhone 没有折叠屏」)
        scope.launch(Dispatchers.IO) {
            account.user.map { it?.accountId }.distinctUntilChanged()
                .collect { if (it != null) runCatching { account.refreshLimits() } }
        }
        // 界面以外的文字(通知、服务、悬浮胶囊)按 App 语言取
        startupStep("app language") { AppLanguage.applyDefaultLocale(this) }
        UiText.source = ResourceTexts { AppLanguage.resources(this) }
        // core 的任务失败、停止原因按失败码取当前语言的文案(移植 Mika 3442bc68c)
        ai.xianhuang.agent.core.agent.FailureTexts.localized = { ai.xianhuang.agent.task.failureText(it) }
        // 设置 › 网络代理:Huanger 自己的连接从第一个请求起就按它走;SOCKS 代理的账号密码经全进程的认证器给
        startupStep("net proxy") {
            ai.xianhuang.agent.settings.NetProxyStore.get(this)
            ai.xianhuang.agent.core.net.NetProxy.shared.installSocksAuth()
        }
        ai.xianhuang.agent.core.net.NetProxy.networkErrors = ai.xianhuang.agent.account.HuangerAccount.friendlyNetworkErrors
        // 内置浏览器:设了代理才给 WebView 设上(读设置要解密,放到后台;没设代理不为此加载 WebView)
        scope.launch(Dispatchers.IO) { runCatching { ai.xianhuang.agent.cap.web.WebProxy.apply(this@HuangerApp) } }
        // 应用商店精简包:只有登录和对话。悬浮胶囊、私聊与实时连接、手机操作助手、定时、电脑连接、沙箱、自更新、主动能力都不起
        if (BuildConfig.STORE) {
            startupStep("run recovery") { runRecovery.recover() }
            finishStartup()
            return
        }
        startupStep("capsule") { capsule.start() }
        // 登录着就连上后端 WebSocket 与 JuggleIM(收私聊),退出登录自动断开
        startupStep("realtime") { realtime.start() }
        // 会员升级的实时推送:排进庆祝弹窗
        scope.launch {
            realtime.events.collect { e ->
                if (e is ai.xianhuang.agent.realtime.RealtimeEvent.MembershipUpgraded) {
                    biz.membership.onRealtime(e.upgrades.map { u ->
                        ai.xianhuang.agent.ui.biz.UpgradeItem(u.code.ifBlank { null }, ai.xianhuang.agent.ui.biz.TrackNames.display(u.code, u.name).ifBlank { if (u.kind == "TOTAL") "总等级" else u.code }, u.toLevel)
                    })
                }
            }
        }
        // 内置助手的真实现,并开始看着助手(Huanger 进程起来后,还活着的助手会自己交接 Binder)
        startupStep("shell manager") { phone.shellManager.start() }
        // 连接一可用就补上默认打开的几项能力、无障碍没在运行就自动打开:同意隐私政策(官网包是登录)之后才开始看(见 PrivacyGate)
        startupStep("phone recovery") {
            ai.xianhuang.agent.account.PrivacyGate.launchWhenGranted(scope, privacyGranted) { runCatching { phone.recovery.start() } }
        }
        // 告诉内置助手:Huanger 被杀后要不要把它拉起来(胶囊一直显示或有任务在跑时才要)
        startupStep("restore wish") {
            ai.xianhuang.agent.cap.phone.setup.RestoreWishSync(
                phone.hub, FeatureFlags.get(this).capsuleModeChanges(), taskState.busy, phone.recoverySettings.consent, phone.recovery.accessibility,
            ).start()
        }
        startupStep("uhid input") { uhidInput.start() }
        // 上次异常退出时留下的改动(App 被静音)在这里恢复
        scope.launch { taskRecovery.recover() }
        // 上次进程被杀时没结束的运行:现在就标为中断并告知,不等任务服务起来
        startupStep("run recovery") { runRecovery.recover() }.let { if (it.isNotEmpty()) Log.w("HuangerTask", "${it.size} runs interrupted by process restart") }
        // 先对一下设备时区:没记过就记下当前的(升级上来的用户也有基线),和记下的不同就重算当地时间计划(关着时改了时区也补上)
        scope.launch(Dispatchers.IO) { runCatching { TriggerRuntime.syncTimeZone(this@HuangerApp); TriggerRuntime.rearm(this@HuangerApp) } }
        // 自动归档:太久没新消息的对话收进归档(设置里开着才跑)
        startupStep("auto archive") { autoArchiveNow() }
        // 主动能力已下线:默认关闭、不启用 ProactiveRuntime、不监听通知;升级上来以前开过的也关掉并恢复监听组件为默认停用
        startupStep("proactive off") {
            if (FeatureFlags.get(this).proactive()) FeatureFlags.get(this).setProactive(false)
            runCatching {
                packageManager.setComponentEnabledSetting(
                    android.content.ComponentName(this, ai.xianhuang.agent.proactive.NoticeListenerService::class.java),
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    android.content.pm.PackageManager.DONT_KILL_APP,
                )
            }
        }
        // 给电脑跑的「经 USB 连接」脚本;顺带清掉上次开机留下的 USB 连接信息
        // 电脑连接只给开了开发者模式的畅享会员:没资格就关掉,有资格才写脚本
        scope.launch(Dispatchers.IO) { runCatching { mcp.startup() }.onFailure { Log.w("HuangerMcp", "cannot prepare computer access", it) } }
        // 上次导出写到一半被杀留下的空壳条目
        scope.launch { runCatching { ShareExporter(this@HuangerApp).cleanPending() } }
        // 上次进程留下的网页上传副本
        scope.launch { runCatching { WebFiles.clearStale(this@HuangerApp, SandboxDirs(this@HuangerApp).gate) } }
        // 更新已经装上后,关于页下好的安装包
        scope.launch(Dispatchers.IO) { runCatching { ai.xianhuang.agent.about.ApkUpdater(this@HuangerApp).dropInstalled() } }
        // 运行环境没准备好(首次启动、Huanger 升级后)就在后台准备,不联网、对用户不可见
        startupStep("runtime preparer") { RuntimePreparer.ensure(this) }
        // 沙箱就绪(启动时已就绪,或刚装好)就把技能目录核对一次:App 更新带来的脚本马上能用
        scope.launch {
            SandboxState.get(this@HuangerApp).status.first { it is SandboxStatus.Ready }
            val state = SandboxState.get(this@HuangerApp)
            runCatching { SkillsSync.sync(SandboxDirs(this@HuangerApp)) { state.status.value is SandboxStatus.Ready } }
        }
        finishStartup()
    }

    /** 本进程是被 `am instrument` 拉起的(真机评测、插桩测试):androidx.test 只打进测试包,正式包里找不到。 */
    private fun isInstrumentedProcess(): Boolean =
        ai.xianhuang.agent.realtime.InstrumentationProbe.isInstrumented(classLoader) ||
            runCatching { android.app.ActivityManager.isRunningInUserTestHarness() }.getOrDefault(false)

    /**
     * 按设置把太久没有新消息的对话收进归档:启动时、回到前台时、设置里改了天数时各跑一次。
     * 正在跑任务的对话和用户此刻在看的对话不动;之后再有新的一轮写进来会自动取消归档。移植自上游 642ff694c / bbc46eaa6。
     */
    fun autoArchiveNow() {
        val days = FeatureFlags.get(this).autoArchiveDays()
        if (days <= 0) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                AutoArchive.run(
                    conversations, days,
                    running = taskState.activeConversations.value,
                    currentId = (conversations.currentChat() as? CurrentChat.Open)?.id,
                    isRunning = { it in taskState.activeConversations.value },
                )
            }.onFailure { Log.w("HuangerChat", "could not auto archive conversations", it) }
        }
    }

    /** 退出登录后:停任务、撤闹钟、清网页登录态(网站 Cookie、网页存储);要封存时重启进程完成。 */
    private fun onAccountSignedOut(seal: Boolean) {
        runCatching { ai.xianhuang.agent.rn.RnCache.clearAll(ai.xianhuang.agent.rn.RnCache.root(this)) }
        // 业务页、路书页的内存缓存(上次取到的样子)一起丢掉,下个账号进来看不到
        runCatching { ai.xianhuang.agent.ui.biz.BizMemo.clear() }
        runCatching { ai.xianhuang.agent.ui.biz.NetImages.clear(this) }
        runCatching { lushuUi.mineCache.clearMemory(); lushuUi.tracksCache.clearMemory(); lushuUi.pendingMemo.value = emptyList(); lushuUi.plazaMemo.clear() }
        runCatching { TriggerRuntime.suspendAlarms(this) }
        runCatching { taskState.runs.value.forEach { ai.xianhuang.agent.task.TaskService.cancel(this, it.key) } }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { ai.xianhuang.agent.cap.web.WebSites.logoutAll(this) }.onFailure { Log.w("AccountData", "web logout failed", it) }
            if (seal) restartForAccountData()
        }
    }

    /**
     * 正要重启进程封存或解开个人数据(登录后这个账号有封存包、退出后要封存):界面盖一层「正在恢复记录」,
     * 不再往下走欢迎页,免得用户刚看到欢迎页就突然黑屏、重启后又直接进了对话。
     */
    val restartingForAccountData = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** 给任务收尾和网页数据落盘留一点时间,再重启进程完成封存或解开。 */
    fun restartForAccountData() {
        restartingForAccountData.value = true
        runCatching { taskState.runs.value.forEach { ai.xianhuang.agent.task.TaskService.cancel(this, it.key) } }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            runCatching { android.webkit.CookieManager.getInstance().flush() }
            ai.xianhuang.agent.account.AccountData.restart(this)
        }, 1_500)
    }
}
