package ai.xianhuang.agent.cap.phone.a11y

import android.view.accessibility.AccessibilityEvent
import ai.xianhuang.agent.cap.phone.a11y.MainScreenSpill.Cause
import ai.xianhuang.agent.cap.phone.a11y.MainScreenSpill.InUse
import ai.xianhuang.agent.cap.phone.a11y.MainScreenSpill.PullBack
import ai.xianhuang.agent.cap.phone.a11y.MainScreenSpill.Source
import ai.xianhuang.agent.cap.phone.a11y.MainScreenSpill.Unattributed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenSpillTest {
    private val since = 10_000L
    private val window = 6_000L
    private val launchers = setOf("com.home")
    private val home = launchers + "ai.xianhuang.agent"

    private fun arrival(
        task: Int = 7, pkg: String? = "com.chat", at: Long = since + 500, from: Int = MainScreenSpill.NEW,
        sameTask: Boolean = false, standard: Boolean = true, now: Int = MainScreenSpill.MAIN, user: Int = 0,
    ) = MainScreenSpill.Arrival(task, pkg, user, at, from, sameTask, standard, now)

    /** 默认:冒出来的页面由晃儿正在操作的 App 打开(有因果证据);判「用户自己开的」那几条另给 [cause]。 */
    private fun decide(
        vararg a: MainScreenSpill.Arrival, topBefore: Int = 3, taps: List<MainScreenSpill.Tap> = emptyList(),
        switches: List<MainScreenSpill.Tap> = emptyList(), outward: Boolean = false, launching: String? = null,
        userActiveBefore: Boolean = false,
        cause: (MainScreenSpill.Arrival) -> Cause = { Cause.Target },
    ) = MainScreenSpill.decide(a.toList(), since, window, topBefore, home, taps, launchers, switches, outward, launching, userActiveBefore, cause)

    @Test fun userActivityJustBeforeTheActionKeepsUnprovenArrivalsOnTheMainScreen() {
        // Mika #798:两次动作之间用户在主屏点开了 App(只有计数、没有时刻),来源读不出时不认是这一步开的、不拉走
        val a = arrival(at = since + 900)
        assertEquals(listOf(Unattributed(a)), decide(a, outward = true, userActiveBefore = true, cause = { Cause.Unknown }))
        assertEquals(listOf(Unattributed(a)), decide(a, launching = a.packageName, userActiveBefore = true, cause = { Cause.Unknown }))
        // 没动过手:照旧按往外跳的动作挪回
        assertEquals(listOf(PullBack(a)), decide(a, outward = true, cause = { Cause.Unknown }))
        // 来源明确是晃儿这边开的:就算用户之前动过手也照常挪回
        assertEquals(listOf(PullBack(a)), decide(a, userActiveBefore = true, cause = { Cause.Target }))
    }

    private val target = "com.game"
    private val agent = setOf(target, "ai.xianhuang.agent", "com.android.shell")

    @Test fun newTaskOnTheMainScreenRightAfterTheActionIsPulledBack() {
        assertEquals(listOf(PullBack(arrival())), decide(arrival()))
    }

    @Test fun backgroundTaskOnTheMainScreenBroughtToFrontIsPulledBackToo() {
        // 系统把那个 App 已有的后台任务拉到前台,不新建任务
        val a = arrival(from = MainScreenSpill.MAIN)
        assertEquals(listOf(PullBack(a)), decide(a))
    }

    /**
     * 0.7.1.2 13R 美团:晃儿在副屏打开美团,美团进程自己带 NEW_TASK 起身份核实跳板页,系统把主屏后台的旧美团任务(「我的」页)
     * 拉到用户眼前;跳板页随即关掉,读不到新页面的来源。打开的就是这个包:挪回。别的包、用户在主屏换过界面:不算。
     */
    @Test fun ownOldTaskBroughtToFrontWhileLaunchingThatAppIsPulledBack() {
        val mt = arrival(task = 820, pkg = "com.sankuai.meituan", from = MainScreenSpill.MAIN, at = since + 4_000)
        assertEquals(listOf(PullBack(mt)), decide(mt, topBefore = 825, launching = "com.sankuai.meituan", cause = { Cause.Unknown }))
        // 不是这一步打开的包:照旧当用户自己开的
        assertEquals(listOf(Unattributed(mt)), decide(mt, topBefore = 825, launching = "com.taobao.taobao", cause = { Cause.Unknown }))
        assertEquals(listOf(Unattributed(mt)), decide(mt, topBefore = 825, cause = { Cause.Unknown }))
        // 主屏上先有别的窗口切换(用户在换 App):不算
        val shade = MainScreenSpill.Tap(since + 1_000, "com.android.systemui")
        assertEquals(listOf(Unattributed(mt)), decide(mt, topBefore = 825, switches = listOf(shade), launching = "com.sankuai.meituan", cause = { Cause.Unknown }))
        // 用户在主屏点过:不算
        val tap = MainScreenSpill.Tap(since + 2_000, "com.home")
        assertTrue(decide(mt, topBefore = 825, taps = listOf(tap), launching = "com.sankuai.meituan", cause = { Cause.Unknown }).isEmpty())
        // 明确是别人开的(桌面图标):不算
        assertEquals(listOf(Unattributed(mt)), decide(mt, topBefore = 825, launching = "com.sankuai.meituan", cause = { Cause.Other }))
    }

    /**
     * 0.7.2.0 S23 美团规则流:phone_open_link(imeituan://…)在副屏打开美团,Yoda 跳板带 NEW_TASK 把主屏旧任务 #589 拉到前台。
     * openLink 和 openApp 一样盯主屏、按打开的包判:挪回。
     */
    @Test fun openLinkSpillOfOwnOldTaskIsPulledBack() {
        val mt = arrival(task = 589, pkg = "com.sankuai.meituan", from = MainScreenSpill.MAIN, at = since + 1_300)
        assertEquals(listOf(PullBack(mt)), decide(mt, topBefore = 600, launching = "com.sankuai.meituan", cause = { Cause.Unknown }))
    }

    /** openLink 启动前后都要盯主屏(armSpillWatch + takeSpill),和 open() 同一写法;源码层面守住,免得再漏。 */
    @Test fun openLinkArmsTheSpillWatchLikeOpenApp() {
        val src = java.io.File("src/main/java/ai/xianhuang/agent/cap/phone/a11y/AndroidScreen.kt").readText()
        val body = src.substringAfter("override suspend fun openLink(").substringBefore("\n    }\n")
        val arm = body.indexOf("armSpillWatch(launching = early)")
        val start = body.indexOf("shell.startView(")
        assertTrue("openLink 启动前要 armSpillWatch(launching = …)", arm in 0 until start)
        assertTrue("openLink 落地后要 takeSpill 并把结果交给 ok()", body.contains("takeSpill(w)") && body.contains("spill = spill)"))
        assertTrue("落地后续盯一段交给 lateSpill", body.contains("armSpillWatch(launching = launched)"))
    }

    /**
     * 0.7.2.0 S23 复测:挪回的旧任务 #589 落在副屏最上面,压住了 openLink 刚开的目标任务 #616。
     * 挪回旧任务后,目标任务还在 Huanger 屏上就要放回顶部。
     */
    @Test fun targetGoesBackOnTopAfterOwnOldTaskIsPulledBack() {
        val old = arrival(task = 589, pkg = "com.sankuai.meituan", from = MainScreenSpill.MAIN, at = since + 1_300, now = 148)
        assertTrue(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", 616, "com.sankuai.meituan", listOf(old), 148, 148, agentTop = 589))
        // 同一个包新建出来的(跳板另起的新任务)也一样压着目标
        val fresh = arrival(task = 620, pkg = "com.sankuai.meituan", from = MainScreenSpill.NEW, at = since + 1_300)
        assertTrue(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", 616, "com.sankuai.meituan", listOf(fresh), 148, 148, agentTop = 620))
    }

    @Test fun targetIsLeftAloneWhenGoneAlreadyOnTopOrItWasThePulledTask() {
        val old = arrival(task = 589, pkg = "com.sankuai.meituan", from = MainScreenSpill.MAIN, at = since + 1_300)
        // 目标任务已经不在 Huanger 屏上(没了、或去了别处):保持现状
        assertFalse(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", 616, "com.sankuai.meituan", listOf(old), -1, 148, agentTop = 589))
        assertFalse(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", 616, "com.sankuai.meituan", listOf(old), 0, 148, agentTop = 589))
        // 没落地
        assertFalse(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", -1, "com.sankuai.meituan", listOf(old), 148, 148, agentTop = 589))
        // 已经在顶上
        assertFalse(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", 616, "com.sankuai.meituan", listOf(old), 148, 148, agentTop = 616))
        // 挪回来的就是目标任务本身(open 场景常见)
        val self = arrival(task = 616, pkg = "com.sankuai.meituan", from = MainScreenSpill.MAIN)
        assertFalse(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", 616, "com.sankuai.meituan", listOf(self), 148, 148, agentTop = 616))
        // 不是打开这一步(点按开出来的):挪回的就是该看的那一页
        assertFalse(MainScreenSpill.raiseTargetAfterPullBack(null, 616, "com.sankuai.meituan", listOf(old), 148, 148, agentTop = 589))
        // 打开后新冒出来的别的 App(登录、跳转):那是下一步要处理的,不压下去
        val login = arrival(task = 700, pkg = "com.tencent.mm", from = MainScreenSpill.NEW)
        assertFalse(MainScreenSpill.raiseTargetAfterPullBack("com.sankuai.meituan", 616, "com.sankuai.meituan", listOf(login), 148, 148, agentTop = 700))
    }

    /** 源码守住:takeSpill 挪回后放回目标任务;只动 Huanger 屏的顺序(raiseTask),不往主屏挪。 */
    @Test fun takeSpillRaisesTheTargetAfterPullingBack() {
        val src = java.io.File("src/main/java/ai/xianhuang/agent/cap/phone/a11y/AndroidScreen.kt").readText()
        val take = src.substringAfter("private suspend fun takeSpill(").substringBefore("\n    }\n")
        assertTrue("pullBack 成功的要记下", take.contains("pullBack(a, pkg)?.also { pulled += a }"))
        val pull = take.indexOf("pullBack(a, pkg)")
        val raise = take.indexOf("raiseTargetAfterPullBack(w, pulled)")
        assertTrue("挪回之后放回目标任务", raise > pull && pull >= 0)
        val body = src.substringAfter("private suspend fun raiseTargetAfterPullBack(").substringBefore("\n    }\n")
        assertTrue(body.contains("MainScreenSpill.raiseTargetAfterPullBack("))
        assertTrue(body.contains("shell.raiseTask(agent, target.taskId)"))
        assertFalse("不能往主屏挪", body.contains("moveTask") || body.contains("DEFAULT_DISPLAY"))
        val shellSrc = java.io.File("src/main/java/ai/xianhuang/agent/cap/phone/shell/ShellService.kt").readText()
        val raiseTask = shellSrc.substringAfter("override fun raiseTask(").substringBefore("\n    }\n")
        assertTrue("只认 Huanger 自己屏上的任务", raiseTask.contains("!ownDisplay(displayId) || displayOfTask(taskId) != displayId"))
        assertFalse(raiseTask.contains("moveTask(taskId"))
    }

    @Test fun outsideTheWindowIsNotThisAction() {
        assertTrue(decide(arrival(at = since - 1)).isEmpty())
        assertTrue(decide(arrival(at = since + window + 1)).isEmpty())
    }

    @Test fun launcherHuangerAndNonStandardPagesAreNotSpills() {
        assertTrue(decide(arrival(pkg = "com.home")).isEmpty())
        assertTrue(decide(arrival(pkg = "ai.xianhuang.agent")).isEmpty())
        assertTrue(decide(arrival(standard = false)).isEmpty())
        assertTrue(decide(arrival(pkg = null)).isEmpty())
    }

    @Test fun taskMovedFromAnotherDisplayIsATakeoverNotASpill() {
        // 接管(本任务或别的任务)是把任务从闲晃的屏挪到主屏
        assertTrue(decide(arrival(from = 5)).isEmpty())
    }

    @Test fun taskNoLongerOnTheMainScreenIsLeftAlone() {
        assertTrue(decide(arrival(now = 5)).isEmpty())
        assertTrue(decide(arrival(now = -1)).isEmpty())
    }

    @Test fun userTappingTheMainScreenMeansTheUserOpenedIt() {
        val other = MainScreenSpill.Tap(since + 400, "com.other")
        assertTrue(decide(arrival(at = since + 900), taps = listOf(other)).isEmpty())
        // 动作之前的点按不算
        assertEquals(1, decide(arrival(at = since + 900), taps = listOf(MainScreenSpill.Tap(since - 100, "com.other"))).size)
    }

    @Test fun systemTouchWithoutASemanticClickKeepsTheUsersAppOnTheMainScreen() {
        // 系统若投递触摸事件，它是控件点击之外的补充证据
        assertTrue(MainScreenSpill.isUserTap(AccessibilityEvent.TYPE_TOUCH_INTERACTION_START))
        assertFalse(MainScreenSpill.isUserTap(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        val touch = MainScreenSpill.Tap(since + 400, null)
        assertTrue(decide(arrival(at = since + 900), taps = listOf(touch)).isEmpty())
    }

    @Test fun returningHomeBeforeOpeningAnAppKeepsTheUsersAppOnTheMainScreen() {
        val desktop = arrival(task = 2, pkg = "com.home", at = since + 200, from = MainScreenSpill.MAIN)
        val opened = arrival(at = since + 900)
        // 桌面和通知栏入口不发控件点击时，先有回桌面的主屏导航也足以证明是用户入口
        assertTrue(decide(desktop, opened).isEmpty())
        // Huanger 自己的主屏页面不是桌面，不能把 Agent 的真实外溢当成用户操作
        val mika = arrival(task = 2, pkg = "ai.xianhuang.agent", at = since + 200, from = MainScreenSpill.MAIN)
        assertEquals(listOf(PullBack(opened)), decide(mika, opened))
    }

    // 以下三条移植自 Mika #950
    @Test fun switchingViaRecentsOrNonStandardNavKeepsTheUsersAppOnTheMainScreen() {
        // 最近任务由独立系统组件承载(不在 homePackages 里)时,standard=false 同样证明用户在主屏切换应用
        val recents = arrival(task = 2, pkg = "com.android.systemui", at = since + 200, from = MainScreenSpill.MAIN, standard = false)
        val opened = arrival(at = since + 900)
        assertTrue(decide(recents, opened).isEmpty())
        // 从虚拟屏挪来的非标准页面不算用户在主屏导航
        val fromVirtual = arrival(task = 2, pkg = "com.android.systemui", at = since + 200, from = 5, standard = false)
        assertEquals(listOf(PullBack(opened)), decide(fromVirtual, opened))
    }

    @Test fun typingInTheArrivedAppKeepsItOnTheMainScreen() {
        assertTrue(MainScreenSpill.isUserTap(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED))
        val a = arrival(pkg = "com.tencent.mm", at = since + 900)
        val typing = MainScreenSpill.Tap(since + 1_200, "com.tencent.mm")
        assertEquals(listOf(InUse(a)), decide(a, taps = listOf(typing)))
    }

    @Test fun userActiveDetectsMainScreenInteractionsAfterArming() {
        // 没有基线(-1)且动作前未活跃:不误判
        assertFalse(MainScreenSpill.userActive(userActiveBefore = false, baselineInteractions = -1L, currentInteractions = 5L))
        // 计数未变:保持未活跃
        assertFalse(MainScreenSpill.userActive(userActiveBefore = false, baselineInteractions = 5L, currentInteractions = 5L))
        // lateSpill 期间主屏交互计数增加:立刻按用户活跃保守处理,不再沿用冻结的 false
        assertTrue(MainScreenSpill.userActive(userActiveBefore = false, baselineInteractions = 5L, currentInteractions = 6L))
        // 原本就活跃时始终保持 true
        assertTrue(MainScreenSpill.userActive(userActiveBefore = true, baselineInteractions = 5L, currentInteractions = 5L))
    }

    @Test fun userTappingThePopupItselfLeavesItThere() {
        // 弹窗冒出来之后用户就点在上面(在屏幕上点确认):用户在用它,不挪
        val a = arrival(at = since + 900)
        assertEquals(listOf(InUse(a)), decide(a, taps = listOf(MainScreenSpill.Tap(since + 1_500, "com.chat"))))
        // 点的是别的 App 的窗口:说不清,照常挪回
        assertEquals(1, decide(a, taps = listOf(MainScreenSpill.Tap(since + 1_500, "com.other"))).size)
    }

    @Test fun previousTopComingBackIsNotASpill() {
        // 挪走开出来的那个之后,原来最上面的又露出来
        assertTrue(decide(arrival(task = 3, from = MainScreenSpill.MAIN), topBefore = 3).isEmpty())
    }

    @Test fun newPageInTheAppTheUserIsUsingIsReportedNotMoved() {
        val a = arrival(task = 3, sameTask = true, from = MainScreenSpill.MAIN)
        assertEquals(listOf(InUse(a)), decide(a, topBefore = 3))
    }

    @Test fun systemQuestionIsLeftForTheUserAndNothingElseIs() {
        val leave = MainScreenSpill.Handling.LeaveForUser
        val move = MainScreenSpill.Handling.Move
        // 系统的选择器,或系统包的窗口里的选项对得上装了两份的 App:留给用户选,从不挪、从不重开
        assertEquals(leave, MainScreenSpill.handling(systemPackage = true, systemPicker = true, optionsMatch = false))
        assertEquals(leave, MainScreenSpill.handling(systemPackage = true, systemPicker = false, optionsMatch = true))
        // 系统设置一类的普通系统页面、普通 App:挪回
        assertEquals(move, MainScreenSpill.handling(systemPackage = true, systemPicker = false, optionsMatch = false))
        assertEquals(move, MainScreenSpill.handling(systemPackage = false, systemPicker = false, optionsMatch = true))
    }

    @Test fun appPickedByTheUserIsWhatCameUpAfterTheQuestionClosed() {
        val gone = since + 20_000
        val chooser = arrival(task = 8, pkg = "android", at = since + 300)
        val picked = arrival(task = 9, at = gone - 200)
        val pick = { list: List<MainScreenSpill.Arrival> -> MainScreenSpill.picked(list, 8, gone, 1_000, 3_000, 3, home) }
        assertEquals(picked, pick(listOf(chooser, picked)))
        // 用户刚点过选项也算(那一下就是选)
        assertEquals(picked, MainScreenSpill.picked(listOf(picked), 8, gone, 1_000, 3_000, 3, home))
        // 关掉选择框后露出来的原来那个不算:用户把问题关了
        assertEquals(null, pick(listOf(chooser, arrival(task = 3, at = gone, from = MainScreenSpill.MAIN))))
        // 选择框关掉很久之前冒出来的不是选出来的
        assertEquals(null, pick(listOf(arrival(task = 9, at = gone - 5_000))))
        // 本来就在主屏后台的那个 App 被拉到前台:就是选中的那份
        val existing = arrival(task = 12, at = gone + 400, from = MainScreenSpill.MAIN, user = 128)
        assertEquals(existing, pick(listOf(chooser, existing)))
    }

    @Test fun pickedAppNeedsTheUserForAPasswordOrASecureUnreadablePage() {
        assertTrue(MainScreenSpill.needsUser(passwordField = true, readable = true, secureWindow = false))
        assertTrue(MainScreenSpill.needsUser(passwordField = false, readable = false, secureWindow = true))
        // 树本来就读不出东西的 App 不算要用户处理,照常挪回
        assertEquals(false, MainScreenSpill.needsUser(passwordField = false, readable = false, secureWindow = false))
        assertEquals(false, MainScreenSpill.needsUser(passwordField = false, readable = true, secureWindow = false))
    }

    @Test fun accountServiceWithoutLauncherIsAUserStep() {
        val auth = setOf("com.example.accounts", "com.example.chat")
        // 系统的账号登录服务:登记了认证器、没有桌面图标,冒到主屏上的加账号、验证码页整屏、没有密码框也留给用户
        assertTrue(MainScreenSpill.authenticatorUi("com.example.accounts", auth, hasLauncher = false))
    }

    @Test fun authenticatorAppWithLauncherIsMovedBackAsBefore() {
        val auth = setOf("com.example.accounts", "com.example.chat")
        // 聊天 App 为同步联系人登记了认证器,但它有桌面图标:会话、分享页冒到主屏上照常挪回,不因认证器留下
        assertFalse(MainScreenSpill.authenticatorUi("com.example.chat", auth, hasLauncher = true))
        // 不是认证器的包,没有桌面图标也不算
        assertFalse(MainScreenSpill.authenticatorUi("com.example.helper", auth, hasLauncher = false))
    }

    @Test fun oneVerdictPerTaskInOrder() {
        val chooser = arrival(task = 8, pkg = "android", at = since + 300)
        val first = arrival(task = 7, at = since + 200)
        val again = arrival(task = 7, at = since + 600, sameTask = true, from = MainScreenSpill.MAIN)
        assertEquals(listOf(PullBack(chooser), PullBack(again)), decide(again, first, chooser))
    }

    // ---------- 2026-11-10 用户反馈:晃儿在副屏领游戏福利,用户自己在主屏打开钉钉,被说成晃儿误打开 ----------

    @Test fun appSwitchedToFromRecentsOrGestureWithoutAnyTapIsTheUsers() {
        // 从最近任务、全面屏手势切回已有的钉钉任务:没有点击事件,任务里也没有新建的页面(页面都是很早以前建的)
        val dingtalk = arrival(task = 40, pkg = "com.alibaba.android.rimet", from = MainScreenSpill.MAIN)
        val old = listOf(Source("com.home", since - 3_600_000), Source("com.alibaba.android.rimet", since - 3_000_000))
        val cause = MainScreenSpill.launchCause(old, since, agent)
        assertEquals(Cause.Unknown, cause)
        // 点的是游戏里的按钮(不是往外跳的动作):不挪、不报
        assertEquals(listOf(Unattributed(dingtalk)), decide(dingtalk, cause = { cause }))
        // 用户之后点进了钉钉,也还是用户的:不能报成「这个动作开到了用户正用着的 App」
        assertEquals(listOf(Unattributed(dingtalk)), decide(dingtalk, taps = listOf(MainScreenSpill.Tap(since + 1_500, "com.alibaba.android.rimet")), cause = { cause }))
    }

    @Test fun appOpenedFromTheLauncherOrSideBarIsTheUsers() {
        // 桌面、侧边栏、负一屏开的:新页面是那个包开的,不是晃儿这边
        val fresh = listOf(Source("com.home", since + 400))
        assertEquals(Cause.Other, MainScreenSpill.launchCause(fresh, since, agent))
        val a = arrival(pkg = "com.alibaba.android.rimet")
        assertEquals(listOf(Unattributed(a)), decide(a, cause = { Cause.Other }))
        // 即便这一步是往外跳的动作,来源明确是别人的也不算
        assertEquals(listOf(Unattributed(a)), decide(a, outward = true, cause = { Cause.Other }))
    }

    @Test fun appOpenedFromTheNotificationShadeIsTheUsers() {
        // 通知栏里点钉钉的消息:页面由钉钉自己的 PendingIntent 打开,launchedFromPackage 是钉钉;没有控件点击事件
        val ding = "com.alibaba.android.rimet"
        assertEquals(Cause.Other, MainScreenSpill.launchCause(listOf(Source(ding, since + 600)), since, agent))
        val a = arrival(pkg = ding, at = since + 900)
        assertEquals(listOf(Unattributed(a)), decide(a, cause = { Cause.Other }))
        // 来源读不到时:主屏上先有通知栏的窗口切换,而这一步也不是往外跳的,当作用户的
        val shade = MainScreenSpill.Tap(since + 300, "com.android.systemui")
        assertEquals(listOf(Unattributed(a)), decide(a, switches = listOf(shade), cause = { Cause.Unknown }))
        // 就算这一步是系统动作(往外跳),主屏上先有别的窗口切换也不算
        assertEquals(listOf(Unattributed(a)), decide(a, switches = listOf(shade), outward = true, cause = { Cause.Unknown }))
    }

    @Test fun withoutCausalEvidenceNothingIsMovedOrReported() {
        val a = arrival()
        assertEquals(listOf(Unattributed(a)), decide(a, cause = { Cause.Unknown }))
        // 读不到来源时,往外跳的动作(系统动作交给别的 App 办)而主屏上没有别的切换:仍按开出来的挪回
        assertEquals(listOf(PullBack(a)), decide(a, outward = true, cause = { Cause.Unknown }))
        // 冒出来的那个 App 自己的窗口切换不算用户在换界面
        assertEquals(listOf(PullBack(a)), decide(a, switches = listOf(MainScreenSpill.Tap(since + 600, "com.chat")), outward = true, cause = { Cause.Unknown }))
        // 原来最上面的那个 App 里换了页面、没有因果证据:也不报成「开在了用户正用着的 App 里」
        val same = arrival(task = 3, sameTask = true, from = MainScreenSpill.MAIN)
        assertEquals(listOf(Unattributed(same)), decide(same, topBefore = 3, cause = { Cause.Unknown }))
    }

    @Test fun shareFromTheTargetAppThatOpensAnotherAppIsStillPulledBack() {
        // 晃儿在游戏里点了「分享」:游戏从后台(服务)把聊天 App 的分享页开到了主屏,页面由游戏打开
        val chat = "com.tencent.mm"
        val sources = listOf(Source(target, since + 700))
        assertEquals(Cause.Target, MainScreenSpill.launchCause(sources, since, agent))
        val a = arrival(pkg = chat, at = since + 900)
        assertEquals(listOf(PullBack(a)), decide(a, cause = { MainScreenSpill.launchCause(sources, since, agent) }))
        // 主屏上同时有别的窗口变化也照样挪回:有因果证据
        assertEquals(listOf(PullBack(a)), decide(a, switches = listOf(MainScreenSpill.Tap(since + 300, "com.android.systemui")),
            cause = { Cause.Target }))
        // 跳板页:游戏先开了聊天 App 的跳板页,跳板页再开分享页;最上面那页由聊天 App 自己开,下面那页由游戏开
        val trampoline = listOf(Source(chat, since + 800), Source(target, since + 700))
        assertEquals(Cause.Target, MainScreenSpill.launchCause(trampoline, since, agent))
        // 分享经 Huanger 屏上的系统分享面板选的:选择器在晃儿这边时算晃儿开的(见 AndroidScreen.agentPackages)
        assertEquals(Cause.Target, MainScreenSpill.launchCause(listOf(Source("android", since + 700)), since, agent + "android"))
    }

    @Test fun launchCauseOnlyLooksAtPagesBuiltAfterTheActionStarted() {
        // 任务底下的旧页面是很早以前由游戏打开的,但这一次只是切回来:不算
        val old = listOf(Source("com.chat", since - 50_000), Source(target, since - 60_000))
        assertEquals(Cause.Unknown, MainScreenSpill.launchCause(old, since, agent))
        // 读不到任何时刻时全看
        assertEquals(Cause.Target, MainScreenSpill.launchCause(listOf(Source(target, null)), since, agent))
        assertEquals(Cause.Unknown, MainScreenSpill.launchCause(listOf(Source(null, since + 100)), since, agent))
        assertEquals(Cause.Unknown, MainScreenSpill.launchCause(null, since, agent))
        assertEquals(Cause.Unknown, MainScreenSpill.launchCause(emptyList(), since, agent))
    }

    @Test fun mainScreenWindowAndFocusChangesCountAsSwitches() {
        assertTrue(MainScreenSpill.isWindowSwitch(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 0))
        assertTrue(MainScreenSpill.isWindowSwitch(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_ACTIVE))
        assertTrue(MainScreenSpill.isWindowSwitch(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_FOCUSED))
        assertFalse(MainScreenSpill.isWindowSwitch(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS))
        assertFalse(MainScreenSpill.isWindowSwitch(AccessibilityEvent.TYPE_VIEW_SCROLLED, 0))
        // 动作开始之前的切换不算
        val a = arrival(at = since + 900)
        assertEquals(listOf(PullBack(a)), decide(a, switches = listOf(MainScreenSpill.Tap(since - 100, "com.android.systemui")),
            outward = true, cause = { Cause.Unknown }))
    }

    private fun starter(pkg: String, from: String) = """
ACTIVITY MANAGER STARTER (dumpsys activity starter)
mLastHomeActivityStartRecord:
  packageName=com.home processName=com.home
  launchedFromUid=0 launchedFromPackage=null launchedFromFeature=null userId=0
mLastStarter:
  mCurrentUser=0
  mStartActivity:
    packageName=$pkg processName=$pkg
    launchedFromUid=10100 launchedFromPackage=$from launchedFromFeature=null userId=0
    Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] cmp=$pkg/.Main bnds=[10,20][30,40] }
"""

    // Mika #1071:用户从桌面、通知栏打开的,系统记的最后一次启动就是证据,不往回拉
    @Test
    fun appTheUserOpenedFromALaunchSurfaceIsNotPulledBack() {
        val surfaces = launchers + "com.android.systemui"
        assertTrue(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.chat", "com.home")), surfaces))
        assertTrue(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.chat", "com.android.systemui")), surfaces))
        // 任务(助手、别的 App)启动的、最后一次启动不是它的、读不出的:照旧按动作开的算
        assertFalse(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.chat", "com.android.shell")), surfaces))
        assertFalse(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart(starter("com.mail", "com.home")), surfaces))
        assertFalse(MainScreenSpill.userLaunched("com.chat", MainScreenSpill.lastStart("no starter"), surfaces))
    }

    /**
     * N2(0.7.3.7,OPPO 健康睡眠卡):目标任务从晃儿的副屏(屏号 1010)跑到主屏,紧跟晃儿自己的点按、用户没动、任务里新开的页面
     * 是 App 自己开的,才算 App 自己跳的(挪回、不暂停);少一条证据都按用户拉走暂停。
     */
    @Test fun anAppJumpingToTheMainScreenByItselfIsToldApartFromTheUserPullingIt() {
        val agent = 1010
        val health = "com.heytap.health"
        val jump = arrival(task = 14727, pkg = health, at = since + 800, from = agent)
        fun jumped(
            vararg a: MainScreenSpill.Arrival, taps: List<MainScreenSpill.Tap> = emptyList(),
            cause: Cause = Cause.Target, userLaunched: Boolean = false,
        ) = MainScreenSpill.appJumped(14727, a.toList(), since, window, taps, launchers, { cause }, { userLaunched })

        assertTrue("紧跟点按、用户没动、新页面是 OPPO 健康自己开的", jumped(jump))
        // 用户在主屏上点过、打过字(动作开始以后任何时候):说不清,暂停
        assertFalse(jumped(jump, taps = listOf(MainScreenSpill.Tap(since + 300, "com.android.systemui"))))
        assertFalse(jumped(jump, taps = listOf(MainScreenSpill.Tap(since + 1_500, health))))
        // 用户从最近任务、拖拽拉过去:任务里没有新开的页面,来源说不清
        assertFalse(jumped(jump, cause = Cause.Unknown))
        assertFalse(jumped(jump, cause = Cause.Other))
        // 先回了桌面再打开的、或系统记的最后一次启动是用户从桌面打开它
        assertFalse(jumped(arrival(task = 2, pkg = "com.home", at = since + 400), jump))
        assertFalse(jumped(jump, userLaunched = true))
        // 不是从别的屏挪过来的(新建的、本来就在主屏上的),或不在这次动作的时间段里
        assertFalse(jumped(jump.copy(from = MainScreenSpill.NEW)))
        assertFalse(jumped(jump.copy(from = MainScreenSpill.MAIN)))
        assertFalse(jumped(jump.copy(at = since - 100)))
        assertFalse(jumped(jump.copy(at = since + window + 1)))
        // 主屏记录里没有这个任务:说不清
        assertFalse(jumped(arrival(task = 99, pkg = health, from = agent)))
    }
}
