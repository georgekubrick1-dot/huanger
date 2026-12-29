package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.shell.HelperRestart
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.capsule.CapsuleMode
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.Problem
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.task.ParallelCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import org.junit.runner.RunWith
import ai.xianhuang.agent.core.cap.phone.OperatingPace

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)

    private fun home(
        status: SystemStatus = ready,
        mainModel: String? = "DeepSeek",
        onProblem: (Problem) -> Unit = {},
        opened: MutableList<String> = mutableListOf(),
    ) {
        compose.setContent {
            SettingsContent(
                status = status, androidRelease = "14", mainModel = mainModel, onBack = {}, onProblem = onProblem,
                onOpenPhoneOps = { opened += "phone" }, onOpenDuringWork = { opened += "work" },
                capsuleMode = CapsuleMode.DuringTasks, onOpenCapsule = { opened += "capsule" }, onOpenNotifications = { opened += "notifications" },
                onOpenLanguage = { opened += "language" },
                onOpenMemory = { opened += "memory" }, onOpenAdvanced = { opened += "advanced" },
                versionName = "0.1.0", onOpenAbout = { opened += "about" },
            )
        }
    }

    /** 页面是一整列滚动内容:先把这一行滚进视口再断言或点击。 */
    private fun scrollTo(text: String) {
        compose.awaitOne(text).performScrollTo()
        compose.waitForIdle()
    }

    /** 0.7.2.1 验收:任务运行页「锁屏后继续」的开关和同组其他开关一样大(都是 HuangerSwitch 44×26)。 */
    @Test
    fun duringWorkSwitchesShareOneSize() {
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = null, onParallelMax = {}, onBack = {},
                confirm = WorkConfirmSettings(true, {}, 600, {}, false, {}))
        }
        val locked = compose.onNodeWithTag("settings-continue-locked-switch").getUnclippedBoundsInRoot()
        val keep = compose.onNodeWithTag("work-keep-screen-on").getUnclippedBoundsInRoot()
        org.junit.Assert.assertEquals(keep.right - keep.left, locked.right - locked.left)
        org.junit.Assert.assertEquals(keep.bottom - keep.top, locked.bottom - locked.top)
    }

    @Test
    fun homeShowsGroupsStatusAndValues() {
        home()
        compose.onNodeWithText("一切就绪").assertIsDisplayed()
        compose.onNodeWithText("常用").assertIsDisplayed()
        // 首页只显示手机操作、通知和版本等常用状态;模型(自定义模型)在专业设置里。
        for (v in listOf("可用", "正常", "0.1.0")) {
            scrollTo(v)
            compose.onNodeWithText(v).assertIsDisplayed()
        }
    }

    @Test
    fun homeRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        home(opened = opened)
        for (t in listOf("手机操作", "任务运行", "悬浮胶囊", "语言与外观", "通知", "专业设置", "关于闲晃")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        assertEquals(listOf("phone", "work", "capsule", "language", "notifications", "advanced", "about"), opened)
        // 0.7.2.1:应用访问搬到 安全中心 › 应用权限,设置首页没有这一行
        compose.onAllNodesWithText("应用访问").assertCountEquals(0)
    }

    /** 0.6.17 & 0.7.0.2:设置首页不再有自定义模型、主动能力、密码箱入口。 */
    @Test
    fun commonGroupHasNoCustomModelProactiveOrVault() {
        home()
        for (t in listOf("模型", "自定义模型", "高级与其他", "主动能力", "密码箱")) {
            compose.onAllNodesWithText(t).assertCountEquals(0)
        }
    }

    /** 0.7.1.2 专业设置:自定义模型在最上面,「功能开关」是开发者模式、过程卡只显示最近 5 步(副屏加速 0.7.1.2 起由运营后台控制,客户端不再有开关),「实验功能」只剩副屏 UHID;删除前先问我等移到了任务运行。 */
    @Test
    fun proSettingsGroupsInOrder() {
        compose.setContent {
            AdvancedSettingsContent(
                onBack = {}, mainModel = "DeepSeek", onOpenModels = {}, proxy = "",
                developerMode = ai.xianhuang.agent.settings.DeveloperAccess.toggle(eligible = true, on = false),
            )
        }
        compose.onNodeWithText("专业设置").assertIsDisplayed()
        compose.onAllNodesWithText("前台模式").assertCountEquals(0)
        compose.onAllNodesWithText("记录详细 Trace").assertCountEquals(0)
        for (gone in listOf("副屏加速", "删除前也先问我", "删除前先问我", "锁屏后继续")) compose.onAllNodesWithText(gone).assertCountEquals(0)
        val items = listOf(
            "自定义模型", "功能开关", "开发者模式", "已结束任务的过程卡只显示最近 5 步", "实验功能", "副屏UHID输入",
            "每个任务的步数上限", "定时任务最长运行时间", "每个任务的 Token 上限",
            "网络与连接", "维护", "运行记录", "Trace 存储上限",
        )
        for (t in items) compose.onAllNodesWithText(t)[0].assertExists()
    }

    /** 专业设置集中放连接、维护和工程入口,各行仍打开原来的子页。 */
    @Test
    fun advancedRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        compose.setContent {
            AdvancedSettingsContent(
                onBack = {}, proxy = "", onOpenProxy = { opened += "proxy" },
                sandbox = SandboxStatus.Ready(network = false), onOpenSandbox = { opened += "sandbox" },
                onOpenRecovery = { opened += "recovery" },
                computerAccess = false, onOpenComputerAccess = { opened += "computer" },
                mcpServersCount = 0, onOpenMcpServers = { opened += "mcp" },
                showDeveloper = true, onOpenDeveloper = { opened += "dev" },
            )
        }
        for (t in listOf("网络代理", "文件与计算环境", "连接电脑", "MCP 服务器", "恢复与修复")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        compose.onNodeWithText("开发者选项").performScrollTo().performClick()
        assertEquals(listOf("proxy", "sandbox", "computer", "mcp", "recovery", "dev"), opened)
    }

    /** 发布版的专业设置里没有开发者选项。 */
    @Test
    fun developerRowHiddenInRelease() {
        compose.setContent { AdvancedSettingsContent(onBack = {}, showDeveloper = false) }
        compose.onAllNodesWithText("开发者选项").assertCountEquals(0)
    }

    /** 有问题时状态卡变成提示,按钮把问题交给 onProblem。 */
    @Test
    fun statusCardTurnsIntoFixPrompt() {
        val clicked = mutableListOf<Problem>()
        home(
            SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true),
            onProblem = { clicked += it },
        )
        compose.onNodeWithText("无线调试关着").assertIsDisplayed()
        compose.onAllNodesWithText("一切就绪").assertCountEquals(0)
        compose.onNodeWithText("需要处理").assertIsDisplayed()
        compose.awaitOne("去打开").performClick()
        assertEquals(listOf<Problem>(Problem.PhoneHelper(BuiltinShellStatus.WirelessDebuggingOff)), clicked)
    }

    @Test
    fun noModelAndOldSystem() {
        home(SystemStatus(29, BuiltinShellStatus.Running, AccessibilityState.EnabledNotRunning, notificationsAllowed = false), mainModel = null)
        compose.onNodeWithText("手机操作不可用").assertIsDisplayed()
        compose.onAllNodesWithText("未设置").assertCountEquals(0) // 模型值只在专业设置
        compose.onNodeWithText("不支持").assertIsDisplayed()
    }

    @Test
    fun phoneOpsPageShowsPermissionRowsAndPairing() {
        var repaired = 0
        compose.setContent {
            PhoneOpsScreen(
                SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true),
                "14", onProblem = {}, onRepair = { repaired++ }, onUnpair = {}, onBack = {},
            )
        }
        compose.onNodeWithText("无障碍服务").assertIsDisplayed()
        compose.onNodeWithText("已开启").assertIsDisplayed()
        compose.onNodeWithText("无线调试已关").assertIsDisplayed()
        compose.onNodeWithText("安卓 14").assertIsDisplayed()
        compose.onNodeWithText("满足").assertIsDisplayed()
        compose.onNodeWithText(PhoneSetupCopy.usageNote(HelperRestart.None)).assertExists()
        compose.onNodeWithText(PhoneSetupCopy.REPAIR).performClick()
        assertEquals(1, repaired)
    }

    /** 通知页:总开关允许、一个频道被调低、进度被关时,各行显示状态,点各行交给 onFix。 */
    @Test
    fun notificationsPageShowsChannelsAndOpensThem() {
        val fixes = mutableListOf<Fix>()
        compose.setContent {
            NotificationsScreen(
                ready.copy(attentionImportance = 4, resultImportance = 2, progressImportance = 0), onFix = { fixes += it }, onBack = {},
            )
        }
        compose.onNodeWithText("已允许").assertIsDisplayed()
        compose.onNodeWithText("需要你接管、确认、回答时").assertIsDisplayed()
        compose.onAllNodesWithText("会弹出").assertCountEquals(2) // 需要你处理 + 安排提醒(还没建,按建立时的会弹出算)
        compose.onNodeWithText("只进通知栏").assertIsDisplayed()
        compose.onNodeWithText("已关闭").assertIsDisplayed()
        compose.onNodeWithText(StatusCopy.NOTIF_FOOTER).assertExists()
        compose.onNodeWithText("需要你处理").performClick()
        compose.onNodeWithText("任务结果").performClick()
        compose.onNodeWithText("任务进度").performClick()
        compose.onNodeWithText("安排提醒").performClick()
        assertEquals(listOf(Fix.OpenAttentionChannel, Fix.OpenResultChannel, Fix.OpenProgressChannel, Fix.OpenAgendaChannel), fixes)
    }

    /** 总开关关着:给「去打开」,三个频道都显示已关闭。 */
    @Test
    fun notificationsPageWhenAppOff() {
        val fixes = mutableListOf<Fix>()
        compose.setContent { NotificationsScreen(ready.copy(notificationsAllowed = false), onFix = { fixes += it }, onBack = {}) }
        compose.onAllNodesWithText("已关闭").assertCountEquals(4)
        compose.onNodeWithText("去打开").performClick()
        assertEquals(listOf(Fix.AllowNotifications), fixes)
    }

    @Test
    fun unpairAsksFirst() {
        var unpaired = 0
        compose.setContent { PhoneOpsScreen(ready, "14", onProblem = {}, onRepair = {}, onUnpair = { unpaired++ }, onBack = {}) }
        compose.onNodeWithText(PhoneSetupCopy.UNPAIR).performClick()
        assertEquals(0, unpaired)
        compose.clickInDialog(PhoneSetupCopy.UNPAIR_CONFIRM)
        assertEquals(1, unpaired)
    }

    /** 并行开关打开、但设备不支持时:这一行灰掉,写明原因,不给加减。 */
    @Test
    fun parallelDisabledShowsReason() {
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(2, ParallelCapability.detect(33, lowRam = false, userMax = 2, secondDisplayFailed = false)),
                onParallelMax = {}, onBack = {},
            )
        }
        scrollTo("同时启动的后台屏")
        compose.onNodeWithText("同时启动的后台屏").assertIsDisplayed()
        compose.onNodeWithText("安卓 14 以上才支持同时启动多块后台屏").assertIsDisplayed()
        compose.onNodeWithText("1 块").assertIsDisplayed()
        compose.onNodeWithText("+").assertDoesNotExist()
    }

    @Test
    fun parallelMaxAdjustable() {
        val picked = mutableListOf<Int>()
        var max by mutableStateOf(2)
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(max, ParallelCapability.detect(34, lowRam = false, userMax = max, secondDisplayFailed = false)),
                onParallelMax = { max = it; picked += it }, onBack = {},
            )
        }
        compose.onNodeWithText("屏幕保持常亮").assertIsDisplayed()
        scrollTo("2 块")
        compose.onNodeWithText("2 块").assertIsDisplayed()
        compose.onNodeWithText("+").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("3 块").assertIsDisplayed()
        compose.onNodeWithText("−").performClick()
        assertEquals(listOf(3, 2), picked)
    }

    @Test
    fun duringWorkWithoutParallelHasNoParallelRow() {
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = null, onParallelMax = {}, onBack = {})
        }
        compose.onNodeWithText("被操作的 App 静音").assertIsDisplayed()
        compose.onAllNodesWithText("同时进行的任务").assertCountEquals(0)
    }

    /** 「干活时」两项默认开着,用户可以关:点了开关回调新值。 */
    @Test
    fun duringWorkTogglesCanBeTurnedOff() {
        val changes = mutableListOf<String>()
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = { changes += "screen:$it" },
                muteTarget = true, onMuteTarget = { changes += "mute:$it" },
                parallel = null, onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("work-keep-screen-on").performClick()
        compose.onNodeWithTag("work-mute-target").performClick()
        assertEquals(listOf("screen:false", "mute:false"), changes)
    }

    /** 干活时 › 操作节奏:快、标准(默认)、像人三选一,点了回调新值。 */
    @Test
    fun operatingPaceIsOneChoiceOfThree() {
        val picked = mutableListOf<OperatingPace>()
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = null, onParallelMax = {}, onBack = {}, onOperatingPace = { picked += it })
        }
        scrollTo("操作节奏")
        compose.onNodeWithText("操作节奏").assertIsDisplayed()
        compose.onNodeWithText("快（默认）").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("标准").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("像人").performScrollTo().performClick()
        compose.onNodeWithText("快（默认）").performScrollTo().performClick()
        assertEquals(listOf(OperatingPace.HUMAN, OperatingPace.FAST), picked)
    }

    /** 操作节奏下有「按应用设置」一行,点了进按应用列表。 */
    @Test
    fun operatingPaceHasPerAppEntry() {
        var opened = 0
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = null, onParallelMax = {}, onBack = {}, onOpenAppPace = { opened++ })
        }
        scrollTo("按应用设置")
        compose.onNodeWithText("按应用设置").performClick()
        assertEquals(1, opened)
    }

    /** 首页「悬浮胶囊」一行写着当前的选择。 */
    @Test
    fun capsuleRowShowsCurrentChoice() {
        compose.setContent {
            SettingsContent(status = ready, androidRelease = "14", mainModel = "m", onBack = {}, onProblem = {}, capsuleMode = CapsuleMode.Always)
        }
        compose.awaitOne("一直显示").assertIsDisplayed()
    }

    /** 悬浮胶囊子页三选一,选了回调新值;页脚说明用的是无障碍服务。 */
    @Test
    fun capsulePageOffersThreeChoices() {
        var mode by mutableStateOf(CapsuleMode.DuringTasks)
        val picked = mutableListOf<CapsuleMode>()
        compose.setContent { CapsuleScreen(mode, onMode = { picked += it; mode = it }, onBack = {}) }
        compose.awaitOne("有任务时显示").assertIsDisplayed()
        compose.onNodeWithText("关闭").performScrollTo().assertIsDisplayed()
        // 脚注在三个选项下面,矮屏或大字号时要滚一下才看得到
        compose.onNodeWithText("无障碍服务", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("一直显示").performScrollTo().performClick()
        compose.onNodeWithText("关闭").performScrollTo().performClick()
        assertEquals(listOf(CapsuleMode.Always, CapsuleMode.Off), picked)
    }

    /** 开发者选项:八个开关分速度、实验两组,点一下打开对应那一项。 */
    @Test
    fun developerOptionsHasTwoGroupsAndToggles() {
        val changed = mutableListOf<SpeedFlags>()
        var flags by mutableStateOf(SpeedFlags.OFF)
        val replayPicked = mutableListOf<ai.xianhuang.agent.core.replay.ReplayLocal>()
        compose.setContent { DeveloperOptionsScreen(flags, onSpeed = { flags = it; changed += it }, onBack = {},
            replayLocal = ai.xianhuang.agent.core.replay.ReplayLocal.Auto, onReplayLocal = { replayPicked += it }) }
        compose.onNodeWithText("速度").assertIsDisplayed()
        for (t in listOf("先读元素，必要时看图", "操作后带回屏幕变化", "有把握时连做几步", "直接打开要去的页面", "简单步骤交给轻量模型")) {
            scrollTo(t)
            compose.onNodeWithText(t).assertIsDisplayed()
        }
        scrollTo("实验")
        compose.onNodeWithText("实验").assertIsDisplayed()
        scrollTo("本机所有 App 都照路线做")
        compose.onNodeWithText("本机所有 App 都照路线做").performClick()
        assertEquals(listOf(ai.xianhuang.agent.core.replay.ReplayLocal.On), replayPicked)
        scrollTo("不同对话同时进行")
        compose.onNodeWithText("不同对话同时进行").performClick()
        assertEquals(listOf(SpeedFlags(parallelTasks = true)), changed)
        scrollTo("不同对话同时进行")
        scrollTo("长任务的摘要分条写")
        compose.onNodeWithText("长任务的摘要分条写").assertIsDisplayed()
    }

    /** 0.7.0.2:「任务运行」不再包含自主模式与任务上限,它们分别移到了安全中心和专业设置。 */
    @Test
    fun duringWorkHasOnlyRemainingItems() {
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = null, onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithText("屏幕保持常亮").assertIsDisplayed()
        compose.onNodeWithText("被操作的 App 静音").assertIsDisplayed()
        for (moved in listOf("自主模式", "每个任务的步数上限", "定时任务最长运行时间", "每个任务的 Token 上限")) {
            compose.onAllNodesWithText(moved).assertCountEquals(0)
        }
    }

    /** 0.7.1.2:付款保护的「帮你下单」「推进到付款」和「副屏隔离(合并前台模式)」在安全中心里作为开关切换;「自主模式」不再出现。 */
    @Test
    fun safetyCenterSwitchesPayProtectionAndIsolation() {
        val orderToggles = mutableListOf<Boolean>()
        val payToggles = mutableListOf<Boolean>()
        val isolationToggles = mutableListOf<Boolean>()
        var placeOrder by mutableStateOf(true)
        var advanceToPay by mutableStateOf(true)
        var foreground by mutableStateOf(false)
        compose.setContent {
            HuangerTheme {
                SafetyCenterScreen(
                    facts = ai.xianhuang.agent.safety.SafetyCenter.Facts(placeOrder = placeOrder, advanceToPay = advanceToPay, foregroundPhone = foreground),
                    onBack = {}, onFix = {},
                    onPlaceOrder = { orderToggles += it; placeOrder = it },
                    onAdvanceToPay = { payToggles += it; advanceToPay = it },
                    onIsolation = { isolationToggles += it; foreground = !it },
                )
            }
        }
        compose.onNodeWithTag("safety-pay-intro").assertIsDisplayed()
        compose.onAllNodesWithText("自主模式").assertCountEquals(0)
        compose.onNodeWithTag("safety-switch-PlaceOrder").assertIsOn().performClick()
        compose.onNodeWithTag("safety-switch-PlaceOrder").assertIsOff()
        compose.onNodeWithTag("safety-switch-AdvancePay").assertIsOn().performClick()
        compose.onNodeWithTag("safety-switch-AdvancePay").assertIsOff()
        compose.onNodeWithTag("safety-switch-Isolation").assertIsOn().performClick()
        compose.onNodeWithTag("safety-switch-Isolation").assertIsOff()
        assertEquals(listOf(false), orderToggles)
        assertEquals(listOf(false), payToggles)
        assertEquals(listOf(false), isolationToggles)
    }

    /** 「看图定位已验证」挪到开发者选项:有看图模型才出现,点了切换。 */
    @Test
    fun groundingSwitchShowsOnlyWithVisionModel() {
        val toggled = mutableListOf<Boolean>()
        var grounding by mutableStateOf<GroundingSetting?>(null)
        compose.setContent {
            DeveloperOptionsScreen(SpeedFlags.OFF, onSpeed = {}, onBack = {}, grounding = grounding, onGrounding = { toggled += it })
        }
        compose.onNodeWithText(GroundingCopy.TITLE).assertDoesNotExist()
        grounding = GroundingSetting("qwen-vl-max", verified = false)
        scrollTo(GroundingCopy.TITLE)
        compose.onNodeWithText(GroundingCopy.TITLE).performClick()
        assertEquals(listOf(true), toggled)
    }

    private class Calls { var reset = 0; val network = mutableListOf<Boolean>() }

    private fun advanced(status: SandboxStatus, network: Boolean = false, isolationIssue: Boolean = false): Calls {
        val c = Calls()
        compose.setContent {
            Column {
                AdvancedSection(
                    status = status, networkAllowed = network, isolationIssue = isolationIssue,
                    onNetworkChange = { c.network += it }, onReset = { c.reset++ },
                )
            }
        }
        return c
    }

    @Test
    fun unsupportedHidesAdvanced() {
        advanced(SandboxStatus.Unsupported("此设备不支持(需要 arm64)"))
        compose.onAllNodesWithText(SandboxCopy.NETWORK_TITLE).assertCountEquals(0)
        compose.onAllNodesWithText("重置运行环境").assertCountEquals(0)
    }

    @Test
    fun advancedHasNoInstallOrSandboxWording() {
        advanced(SandboxStatus.NotInstalled)
        compose.onNodeWithText(SandboxCopy.NETWORK_TITLE).assertIsDisplayed()
        compose.onNodeWithText("重置运行环境").assertIsDisplayed()
        for (t in listOf("沙箱", "安装沙箱", "软件源", "清空工作区")) compose.onAllNodesWithText(t, substring = true).assertCountEquals(0)
    }

    @Test
    fun resetAsksFirst() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithText("重置运行环境").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText(SandboxCopy.RESET_BODY).assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText("重置运行环境").performClick()
        compose.onNodeWithText("重置").performClick()
        assertEquals(1, c.reset)
    }

    @Test
    fun isolationIssueShown() {
        advanced(SandboxStatus.Ready(network = true), network = true, isolationIssue = true)
        compose.onNodeWithText(SandboxCopy.NETWORK_EXPLAIN).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.ISOLATION_UNAVAILABLE).assertIsDisplayed()
    }

    @Test
    fun networkToggleReportsChange() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithTag("sandbox-network").performClick()
        assertTrue(c.network == listOf(true))
    }

    /** 已用空间:每个对话的工作区一行;有任务在跑的写明不能清、点不动;清理先确认,确认后才回调。 */
    @Test
    fun usageClearsAWorkspaceOnlyAfterConfirming() {
        val usage = ai.xianhuang.agent.cap.sandbox.SandboxUsage(
            runtime = 300L shl 20, skills = 2L shl 20,
            workspaces = listOf(
                ai.xianhuang.agent.cap.sandbox.WorkspaceUsage("c-a", "a", "查快递", 5L shl 20, busy = true),
                ai.xianhuang.agent.cap.sandbox.WorkspaceUsage("c-b", "b", "整理表格", 1L shl 20, busy = false),
                ai.xianhuang.agent.cap.sandbox.WorkspaceUsage("c-gone", null, null, 1024, busy = false),
            ),
        )
        val cleared = mutableListOf<String>()
        var all = 0
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AdvancedSection(
                    status = SandboxStatus.Ready(network = false), networkAllowed = false, isolationIssue = false,
                    onNetworkChange = {}, onReset = {}, usage = usage,
                    onClearWorkspace = { cleared += it.dirName }, onClearAll = { all++ },
                )
            }
        }
        compose.onNodeWithText(SandboxCopy.USAGE_TITLE).assertExists()
        compose.onNodeWithText("已删除的对话").assertExists()
        compose.onNodeWithText("这个对话有任务在跑，暂时不能清理").assertExists()
        compose.onNodeWithText("查快递").performScrollTo().performClick()
        compose.onAllNodesWithText(SandboxCopy.CLEAR_TITLE).assertCountEquals(0)
        compose.onNodeWithText("整理表格").performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.CLEAR_TITLE).assertIsDisplayed()
        assertEquals(emptyList<String>(), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(listOf("c-b"), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL).performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL_BODY).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(1, all)
    }
}

