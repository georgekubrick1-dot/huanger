package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.MyRoutes
import ai.xianhuang.agent.account.MyRoutesSummary
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaItem
import ai.xianhuang.agent.account.PlazaPage
import ai.xianhuang.agent.account.PlazaSort
import ai.xianhuang.agent.account.PlazaStep
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteRecorder
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.Selector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareAskPolicyTest {
    private var now = 1_700_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val p = ShareAskPolicy(MemStore()) { now }

    @Test fun atMostTwoRunsADaySameRunStaysAsked() {
        assertTrue(p.mayAsk("a"))
        assertTrue(p.mayAsk("a"))
        assertTrue(p.mayAsk("b"))
        assertFalse(p.mayAsk("c"))
        assertTrue(p.mayAsk("b"))
        now += day
        assertTrue(p.mayAsk("c"))
    }

    @Test fun threeDismissalsSnoozeThirtyDays() {
        repeat(3) { p.dismissed() }
        assertFalse(p.mayAsk("a"))
        now += 29 * day
        assertFalse(p.mayAsk("a"))
        now += 2 * day
        assertTrue(p.mayAsk("a"))
    }

    @Test fun sharingResetsDismissCount() {
        p.dismissed(); p.dismissed(); p.shared(); p.dismissed()
        assertTrue(p.mayAsk("a"))
    }

    @Test fun optOutStopsAskingUntilTurnedBackOn() {
        repeat(3) { p.dismissed() }
        p.setOptedOut(true)
        assertTrue(p.optedOut)
        assertFalse(p.mayAsk("a"))
        p.setOptedOut(false)
        // 重新打开也清掉了「不了」的歇息
        assertTrue(p.mayAsk("a"))
    }
}

class RouteShareOfferTest {
    private fun route(steps: Int, pkg: String) = Route("r", "t", 0, listOf(pkg), emptyMap(),
        List(steps) { RouteStep("tap", "{}", Selector("button", "下一步", null, listOf(0, 800, 999, 900), 0), ai.xianhuang.agent.core.replay.Anchors(pkg, emptyList()), ai.xianhuang.agent.core.replay.Anchors(pkg, emptyList())) }, lastUsedMs = 0)

    @Test fun shortOrBlockedAppsAreNotOffered() {
        assertTrue(RouteShareOffer.eligible(route(3, "com.example.app")))
        assertFalse(RouteShareOffer.eligible(route(2, "com.example.app")))
        assertTrue("任何 App 都能分享", RouteShareOffer.eligible(route(8, "com.tencent.mm")))
    }

    /** 金铲铲之战:几乎每步都点整屏的 Game view(SurfaceView,前后没有文字)。0.7.0 起照常给入口,不再说不分享。 */
    @Test fun blindGameRouteIsOffered() {
        val chess = "com.tencent.jkchess"
        val none = ai.xianhuang.agent.core.replay.Anchors(chess, emptyList())
        val game = Route("r", "领取每日游戏福利", 0, listOf(chess), emptyMap(),
            listOf(RouteStep("phone_launch_app", """{"package":"$chess"}""", null, ai.xianhuang.agent.core.replay.Anchors(null, emptyList()), none)) +
                List(12) { RouteStep("phone_tap", """{"x":${100 + it},"y":500}""", Selector("SurfaceView", "Game view", null, listOf(0, 0, 999, 999), 0), none, none) },
            lastUsedMs = 0)
        assertTrue(RouteShareOffer.eligible(game))
        assertNull(RouteShareOffer.blocked(game, "领取每日游戏福利", ai.xianhuang.agent.core.routebook.RouteSharer(null, appLabel = { "金铲铲之战" })))
        // 没有运行记录(没法提炼)也照常给入口
        assertEquals(RouteShareOffer.Decision.Offer, RouteShareOffer.decide(game, emptyList(), tools, null))
        // 普通路线:能进预览,不拦
        assertNull(RouteShareOffer.blocked(route(4, "com.example.app"), "t", ai.xianhuang.agent.core.routebook.RouteSharer(null)))
    }

    // ---------- 直达工具(闹钟):不给入口、说一句不用路书;失败后手点办成的照常给 ----------
    private val clock = "com.android.deskclock"
    private val goal = "明早7点叫我起床"
    private val tools = ai.xianhuang.agent.core.assembly.recordedTools()
    private fun act(i: Int, tool: String, args: String, name: String? = null) = RunEvent.ActionTarget(
        i.toLong(), i, tool, args, name?.let { Selector("button", it, null, listOf(0, 0, 100, 100), 0) },
        Anchors(clock, listOf("闹钟")), Anchors(clock, listOf("新建闹钟")), true, "c$i")
    private fun alarm(ok: Boolean) = RunEvent.ToolResult(1, 1, "phone_set_alarm",
        if (ok) """{"ok":true,"handledBy":"$clock","requested":{"time":"07:00"}}""" else """{"ok":false,"error":"not_supported"}""", null, null, callId = "a1")
    private fun run(vararg mid: RunEvent) = listOf(RunEvent.TaskStarted(0, goal, "m")) + mid.toList() + RunEvent.TaskEnded(99, "succeeded", "好了")
    private fun recorded(events: List<RunEvent>) = RouteRecorder.record(goal, events, 0, tools)

    @Test fun alarmToolOnlyRunSaysOneStepAndOffersNothing() {
        val events = run(alarm(ok = true))
        // 直达工具不是 routable:不进路线
        assertNull(recorded(events))
        assertEquals(RouteShareOffer.Decision.OneStep, RouteShareOffer.decide(null, events, tools))
        // 闹钟设好后又打开时钟看了一眼、点开那个闹钟:界面步数仍不够,也是一步办成
        val peek = run(alarm(ok = true), act(2, "phone_launch_app", """{"package":"$clock"}"""), act(3, "phone_tap", "{}", "闹钟"), act(4, "phone_back", "{}"))
        assertEquals(RouteShareOffer.Decision.OneStep, RouteShareOffer.decide(recorded(peek), peek, tools))
        // 什么都没办(没有直达工具、也没路线):不放任何东西
        assertEquals(RouteShareOffer.Decision.None, RouteShareOffer.decide(null, run(), tools))
    }

    @Test fun failedDirectToolThenFourTapsIsShareable() {
        val manual = arrayOf(alarm(ok = false),
            act(2, "phone_launch_app", """{"package":"$clock"}"""), act(3, "phone_tap", "{}", "添加闹钟"),
            act(4, "phone_tap", "{}", "上午"), act(5, "phone_tap", "{}", "重复"), act(6, "phone_tap", "{}", "保存"), act(7, "phone_back", "{}"))
        val events = run(*manual)
        val r = recorded(events)!!
        assertEquals(6, r.steps.size)
        assertEquals(4, ai.xianhuang.agent.core.routebook.UiSteps.count(r))
        assertEquals(RouteShareOffer.Decision.Offer, RouteShareOffer.decide(r, events, tools))
        // 直达工具成功了、之后又在界面上点够了 3 步:界面步数达标,照常给入口
        val both = run(alarm(ok = true), *manual.drop(1).toTypedArray())
        assertEquals(RouteShareOffer.Decision.Offer, RouteShareOffer.decide(recorded(both), both, tools))
    }

    /**
     * 0727 第二轮(用户定 publishMinSteps 保持 6):界面步数够 3 步、整条只有 5 步的办成任务不给上传入口,
     * 改说一句「步骤太少，暂不能发布成路书」(belowPublish → Blocked/TooShort);不假装能分享。
     */
    @Test fun underPublishThresholdSaysTooShortInsteadOfOffering() {
        val five = run(act(1, "phone_launch_app", """{"package":"$clock"}"""), act(2, "phone_tap", "{}", "添加闹钟"),
            act(3, "phone_tap", "{}", "上午"), act(4, "phone_tap", "{}", "保存"), act(5, "phone_back", "{}"))
        val r = recorded(five)!!
        assertEquals(5, r.steps.size)
        assertTrue(RouteShareOffer.eligible(r))
        val sharer = ai.xianhuang.agent.core.routebook.RouteSharer(null)
        val block = RouteShareOffer.belowPublish(r, five, tools, sharer)!!
        assertEquals(ai.xianhuang.agent.core.routebook.ShareBlock.TooShort, block.block)
        assertEquals("步骤太少，暂不能发布成路书。", block.block.sentence(null))
        assertEquals(RouteShareOffer.Decision.Blocked, RouteShareOffer.decide(r, five, tools, block.block))
        assertEquals(RouteShareOffer.Decision.None, RouteShareOffer.decide(r, five, tools))
        // 直达工具办成、之后看了几眼:说一句一步就能办,不判步骤太少
        val withAlarm = run(alarm(ok = true), *five.drop(1).dropLast(1).toTypedArray())
        assertNull(RouteShareOffer.belowPublish(recorded(withAlarm), withAlarm, tools, sharer))
        assertEquals(RouteShareOffer.Decision.OneStep, RouteShareOffer.decide(recorded(withAlarm), withAlarm, tools))
        // 够 6 步的照常给入口
        val six = run(*five.dropLast(1).toTypedArray(), act(5, "phone_tap", "{}", "确定"), act(6, "phone_tap", "{}", "完成"))
        val r6 = recorded(six)!!
        if (r6.steps.size >= 6) {
            assertNull(RouteShareOffer.belowPublish(r6, six, tools, sharer))
            assertEquals(RouteShareOffer.Decision.Offer, RouteShareOffer.decide(r6, six, tools))
        }
    }

    @Test fun launchPlusTwoTapsIsNotOffered() {
        val events = run(act(1, "phone_launch_app", """{"package":"$clock"}"""), act(2, "phone_tap", "{}", "添加闹钟"), act(3, "phone_tap", "{}", "保存"))
        val r = recorded(events)!!
        assertEquals(3, r.steps.size)
        assertFalse(RouteShareOffer.eligible(r))
        assertEquals(RouteShareOffer.Decision.None, RouteShareOffer.decide(r, events, tools))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MyRoutesViewModelTest {
    private val backend = FakeBackend()
    private val consent = FakeConsent(initial = true)
    private var seenLevel = 0
    private var vmRef: MyRoutesViewModel? = null

    @Test fun loadsAndMarksLevelSeen() = runTest(UnconfinedTestDispatcher()) {
        backend.mineResult = { MyRoutes(listOf(share("rs_1")), MyRoutesSummary(total = 1, shared = 1), ai.xianhuang.agent.account.PioneerLevel("ROUTE_PIONEER", "开路人", 2, 7.0)) }
        val pending = listOf(PendingShare("c1", "r9", "route-9", "查快递", 5))
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true }, LevelTracker({ seenLevel }, { seenLevel = it }), { pending })
        vm.load()
        val s = vm.state.value as Load.Ready
        assertEquals(1, s.data.summary.shared)
        assertEquals(2, seenLevel)
        assertEquals(pending, vm.pendingShares.value)
    }

    @Test fun levelTrackerCelebratesOnlyUpgrades() {
        val t = LevelTracker({ seenLevel }, { seenLevel = it })
        val l2 = ai.xianhuang.agent.account.PioneerLevel(level = 2)
        assertEquals(l2, t.levelUp(l2))
        assertNull(t.levelUp(l2))
        assertNull(t.levelUp(ai.xianhuang.agent.account.PioneerLevel(level = 1)))
        assertNull(t.levelUp(ai.xianhuang.agent.account.PioneerLevel(name = "开路人")))
        assertNull(t.levelUp(null))
        assertEquals(2, seenLevel)
    }

    @Test fun signedOutAndErrors() = runTest(UnconfinedTestDispatcher()) {
        val out = MyRoutesViewModel(backgroundScope, backend, consent, { false })
        out.load()
        assertEquals(Load.Error(null, signedOut = true), out.state.value)
        backend.mineResult = { throw HuangerError(500, "服务器忙") }
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true })
        vm.load()
        assertEquals(Load.Error("服务器忙", false), vm.state.value)
    }

    @Test fun refreshFailureKeepsOldDataAndTellsUser() = runTest(UnconfinedTestDispatcher()) {
        backend.mineResult = { MyRoutes(listOf(share("rs_1"))) }
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyRoutesViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        vm.load()
        backend.mineResult = { throw RuntimeException("timeout") }
        vm.load()
        assertEquals(listOf("rs_1"), (vm.state.value as Load.Ready).data.items.map { it.id })
        // 进页面的后台重取失败不打扰;只有用户自己下拉刷新失败才提示
        assertEquals(emptyList<MyRoutesViewModel.Notice>(), notices)
        vm.load(pull = true)
        assertEquals(listOf("rs_1"), (vm.state.value as Load.Ready).data.items.map { it.id })
        assertEquals(listOf(MyRoutesViewModel.Notice.Failed("timeout")), notices)
    }

    /** 进页面先摆上次的(等级不闪占位、不先出「加载中」),后台取到新的再换;换号后读不到别人的。 */
    @Test fun cachedSnapshotShownFirstThenReplaced() = runTest(UnconfinedTestDispatcher()) {
        val root = kotlin.io.path.createTempDirectory("rbcache").toFile()
        var account: String? = "acct_a"
        val cache = AccountSnapshot({ root }, { account }, "routebook-mine", MyRoutes.serializer())
        val lv4 = ai.xianhuang.agent.account.PioneerLevel("ROUTE_PIONEER", "开路人", 4, 40.0)
        cache.write(MyRoutes(listOf(share("rs_old")), MyRoutesSummary(shared = 1), lv4))
        cache.clearMemory()
        // 文件里的(App 重开后):内存没有,load 时先读文件,再换成后端的
        val fresh = MyRoutes(listOf(share("rs_new")), MyRoutesSummary(shared = 2), lv4.copy(level = 5))
        var seen: MyRoutes? = null
        backend.mineResult = { seen = (vmRef!!.state.value as? Load.Ready)?.data; fresh }
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true }, cache = cache, io = kotlinx.coroutines.Dispatchers.Unconfined)
        vmRef = vm
        assertEquals(Load.Loading, vm.state.value)
        vm.load()
        assertEquals(listOf("rs_old"), seen?.items?.map { it.id })
        val s = vm.state.value as Load.Ready
        assertEquals(5, s.data.pioneerLevel?.level)
        assertFalse(s.refreshing)
        // 第二次进页面:内存里有,首帧就是 Ready(不经过 Loading)
        val again = MyRoutesViewModel(backgroundScope, backend, consent, { true }, cache = cache)
        assertEquals(listOf("rs_new"), (again.state.value as Load.Ready).data.items.map { it.id })
        // 换号:读不到上一个账号的
        account = "acct_b"
        assertNull(cache.peek())
        assertNull(cache.read())
        root.deleteRecursively()
    }

    // 0.7.1:路书页开路人 / 修路人的会员成长线落盘,App 重开(内存清空)后仍按账号读得到,换号读不到
    @Test fun memberTracksSurviveColdStartPerAccount() {
        val root = kotlin.io.path.createTempDirectory("rbtracks").toFile()
        var account: String? = "acct_a"
        val ser = kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.ui.biz.TrackInfo.serializer())
        val cache = AccountSnapshot({ root }, { account }, "routebook-tracks", ser)
        val t = listOf(ai.xianhuang.agent.ui.biz.TrackInfo("ROUTE_FIXER", "修路人", 0, 0, "L0", 1, thresholds = listOf(1, 5, 12)))
        cache.write(t)
        // 冷启动:新进程里新建一份,内存是空的
        val cold = AccountSnapshot({ root }, { account }, "routebook-tracks", ser)
        assertNull(cold.peek())
        assertEquals(t, cold.read())
        // 预读之后首帧同步可用
        assertEquals(t, cold.peek())
        account = "acct_b"
        assertNull(cold.peek())
        assertNull(cold.read())
        root.deleteRecursively()
    }

    @Test fun cachedSnapshotStaysWhenBackgroundRefreshFails() = runTest(UnconfinedTestDispatcher()) {
        val root = kotlin.io.path.createTempDirectory("rbcache").toFile()
        val cache = AccountSnapshot({ root }, { "acct_a" }, "routebook-mine", MyRoutes.serializer())
        cache.write(MyRoutes(listOf(share("rs_old"))))
        backend.mineResult = { throw RuntimeException("timeout") }
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true }, cache = cache)
        vm.load()
        assertEquals(listOf("rs_old"), (vm.state.value as Load.Ready).data.items.map { it.id })
        root.deleteRecursively()
    }

    @Test fun withdrawAllCancellationIsNotReportedAsSuccessOrFailure() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyRoutesViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        backend.withdrawResult = { throw kotlinx.coroutines.CancellationException("cancelled") }
        vm.withdrawAll()
        assertEquals(listOf("*"), backend.withdrawn)
        assertTrue(notices.isEmpty())
        assertTrue(consent.granted.value)
        assertEquals(0, consent.revoked)
    }

    @Test fun withdrawAllFailureCanRetryWithoutRevokingConsent() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyRoutesViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        backend.withdrawResult = { throw RuntimeException("retry please") }
        vm.withdrawAll()
        assertEquals(listOf(MyRoutesViewModel.Notice.Failed("retry please")), notices)
        assertTrue(consent.granted.value)
        assertEquals(0, consent.revoked)
        backend.withdrawResult = { 3 }
        vm.withdrawAll()
        assertEquals(listOf("*", "*"), backend.withdrawn)
        assertEquals(MyRoutesViewModel.Notice.Withdrawn(3), notices.last())
        assertTrue(consent.granted.value)
        assertEquals(0, consent.revoked)
    }

    @Test fun sharePendingAndAlreadySharedConflict() = runTest(UnconfinedTestDispatcher()) {
        backend.mineResult = { MyRoutes(listOf(share("rs_1", status = "pending"), share("rs_2", status = "pending"))) }
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyRoutesViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        vm.load()
        // 分享成功:服务端给回分享后的那条
        backend.shareMineResult = { share(it, status = "shared") }
        backend.mineResult = { MyRoutes(listOf(share("rs_1", status = "shared"), share("rs_2", status = "pending"))) }
        vm.share(share("rs_1", status = "pending"))
        assertEquals(MyRoutesViewModel.Notice.Shared, notices.last())
        assertTrue((vm.state.value as Load.Ready).data.items.first { it.id == "rs_1" }.shared)
        // 409 not_pending:已经分享过,说一句,不当失败
        backend.shareMineResult = { throw ai.xianhuang.agent.account.HuangerError(409, "已经分享过了", code = RouteShareFlow.NOT_PENDING) }
        vm.share(share("rs_2", status = "pending"))
        assertEquals(MyRoutesViewModel.Notice.AlreadyShared, notices.last())
        assertEquals(listOf("rs_1", "rs_2"), backend.sharedMine)
        // 其它错误:失败提示
        backend.shareMineResult = { throw ai.xianhuang.agent.account.HuangerError(500, "服务器忙") }
        vm.share(share("rs_2", status = "pending"))
        assertEquals(MyRoutesViewModel.Notice.Failed("服务器忙"), notices.last())
    }

    @Test fun withdrawOneAndAll() = runTest(UnconfinedTestDispatcher()) {
        var items = listOf(share("rs_1"), share("rs_2"))
        backend.mineResult = { MyRoutes(items) }
        val vm = MyRoutesViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyRoutesViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        vm.load()
        items = listOf(share("rs_1", status = "withdrawn"), share("rs_2"))
        vm.withdraw(share("rs_1"))
        assertEquals(listOf("rs_1"), backend.withdrawn)
        assertEquals("withdrawn", (vm.state.value as Load.Ready).data.items.first().status)
        assertFalse(MyRoutesViewModel.canWithdraw((vm.state.value as Load.Ready).data.items.first()))
        consent.grant()
        vm.withdrawAll()
        assertEquals(listOf("rs_1", "*"), backend.withdrawn)
        assertEquals(0, consent.revoked)
        assertTrue(consent.granted.value)
        assertEquals(listOf(MyRoutesViewModel.Notice.Withdrawn(1), MyRoutesViewModel.Notice.Withdrawn(3)), notices)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlazaViewModelTest {
    private val backend = FakeBackend()

    @Test fun signedOutShowsLogin() = runTest(UnconfinedTestDispatcher()) {
        val vm = PlazaViewModel(backgroundScope, backend) { false }
        vm.start()
        assertTrue((vm.ui.value.items as Load.Error).signedOut)
        assertTrue(backend.plazaCalls.isEmpty())
    }

    @Test fun tabsSearchFilterAndPaging() = runTest(UnconfinedTestDispatcher()) {
        backend.plazaResult = { cursor ->
            if (cursor == null) PlazaPage(listOf(PlazaItem("rb_1", "查车票", "com.a", "铁路 App"), PlazaItem("rb_2", "查快递", "com.b")), next = "c2")
            else PlazaPage(listOf(PlazaItem("rb_2", "查快递", "com.b"), PlazaItem("rb_3", "比价")), next = null)
        }
        val vm = PlazaViewModel(backgroundScope, backend) { true }
        vm.start()
        assertEquals(Triple<String?, String?, Pair<PlazaSort, String?>>(null, null, PlazaSort.Hot to null), backend.plazaCalls.last())
        assertEquals(mapOf("com.a" to "铁路 App", "com.b" to "com.b"), vm.ui.value.apps)
        vm.more()
        assertEquals(listOf("rb_1", "rb_2", "rb_3"), (vm.ui.value.items as Load.Ready).data.map { it.id })
        assertNull(vm.ui.value.next)
        vm.select(PlazaTab.New)
        vm.search("  车票 ")
        vm.submitSearch()
        vm.filterApp("com.a")
        assertEquals(Triple<String?, String?, Pair<PlazaSort, String?>>("com.a", "车票", PlazaSort.New to null), backend.plazaCalls.last())
        // 换了筛选,App 列表不缩
        assertTrue("com.b" in vm.ui.value.apps)
    }

    @Test fun plazaShowsLastPageFirstAndKeepsItOnFailure() = runTest(UnconfinedTestDispatcher()) {
        var who: String? = "a1"
        val memo = PlazaMemo { who }
        backend.plazaResult = { PlazaPage(listOf(PlazaItem("rb_1", "查车票"))) }
        PlazaViewModel(backgroundScope, backend, memo = memo) { true }.start()
        // 第二次进来:首帧就是上次的第一页,不是加载中;后台重取失败也留着
        backend.plazaResult = { throw RuntimeException("timeout") }
        val again = PlazaViewModel(backgroundScope, backend, memo = memo) { true }
        assertEquals(listOf("rb_1"), (again.ui.value.items as Load.Ready).data.map { it.id })
        again.start()
        assertEquals(listOf("rb_1"), (again.ui.value.items as Load.Ready).data.map { it.id })
        // 换了号:不摆上个账号的
        who = "b2"
        assertEquals(Load.Loading, PlazaViewModel(backgroundScope, backend, memo = memo) { true }.ui.value.items)
        who = "a1"
        memo.clear()
        assertEquals(Load.Loading, PlazaViewModel(backgroundScope, backend, memo = memo) { true }.ui.value.items)
    }

    @Test fun appFilterIsOneChipPerDisplayName() = runTest(UnconfinedTestDispatcher()) {
        // 各品牌系统组件服务器都叫「系统设置」:筛选只出一个
        backend.plazaResult = { cursor ->
            if (cursor == null) PlazaPage(listOf(PlazaItem("rb_1", "关广告", "com.android.settings", "系统设置"), PlazaItem("rb_2", "关推荐", "com.miui.securitycenter", "系统设置")), next = "c2")
            else PlazaPage(listOf(PlazaItem("rb_3", "关推荐", "com.coloros.phonemanager", "系统设置"), PlazaItem("rb_4", "查天气", "com.miui.weather2", "小米天气")), next = null)
        }
        val vm = PlazaViewModel(backgroundScope, backend) { true }
        vm.start()
        vm.more()
        assertEquals(mapOf("com.android.settings" to "系统设置", "com.miui.weather2" to "小米天气"), vm.ui.value.apps)
    }

    @Test fun detailDegradesGracefully() = runTest(UnconfinedTestDispatcher()) {
        val vm = PlazaViewModel(backgroundScope, backend) { true }
        assertEquals(listOf(PlazaSort.Hot, PlazaSort.New, PlazaSort.Likes), PlazaTab.entries.map { it.sort })
        assertEquals("likes", PlazaTab.Likes.sort.wire)
        // 详情接口没好时退回列表里那条的摘要
        val item = PlazaItem("rb_9", "查余票", steps = 7)
        vm.open(item)
        assertEquals(PlazaDetail(item), (vm.ui.value.detail as Load.Ready).data)
        backend.detailResult = { PlazaDetail(item, listOf(PlazaStep("点击", "点击『查询』"))) }
        vm.open(item)
        assertEquals(1, (vm.ui.value.detail as Load.Ready).data.steps.size)
        vm.closeDetail()
        assertNull(vm.ui.value.detail)
    }

    @Test fun likeIsOptimisticAndRollsBack() = runTest(UnconfinedTestDispatcher()) {
        val item = PlazaItem("rb_1", "点奶茶", likeCount = 4)
        backend.plazaResult = { PlazaPage(listOf(item)) }
        backend.detailResult = { PlazaDetail(item) }
        val vm = PlazaViewModel(backgroundScope, backend) { true }
        vm.start(); vm.open(item)
        backend.likeResult = { _, on -> ai.xianhuang.agent.account.LikeState(if (on) 5 else 4, on) }
        vm.toggleLike()
        val b = (vm.ui.value.detail as Load.Ready).data.book
        assertEquals(5 to true, b.likeCount to b.likedByMe)
        assertEquals(5, (vm.ui.value.items as Load.Ready).data.single().likeCount)
        assertEquals(listOf("rb_1" to true), backend.likes)
        // 失败退回原样
        backend.likeResult = { _, _ -> throw HuangerError(500, "x") }
        vm.toggleLike()
        val back = (vm.ui.value.detail as Load.Ready).data.book
        assertEquals(5 to true, back.likeCount to back.likedByMe)
    }

    @Test fun errorCanBeRetried() = runTest(UnconfinedTestDispatcher()) {
        backend.plazaResult = { throw HuangerError(404, "没有这个接口") }
        val vm = PlazaViewModel(backgroundScope, backend) { true }
        vm.start()
        assertEquals(Load.Error("没有这个接口", false), vm.ui.value.items)
        backend.plazaResult = { PlazaPage() }
        vm.refresh()
        assertEquals(Load.Ready(emptyList<PlazaItem>()), vm.ui.value.items)
    }

    /** 0.6.15:可选品牌本机排最前;默认全部品牌;选了品牌带 brand 参数;老服务端(没有 brands 接口)不显示筛选。 */
    @Test fun brandFilterLocalFirstAndDegrades() = runTest(UnconfinedTestDispatcher()) {
        backend.brandsResult = { listOf(ai.xianhuang.agent.account.PlazaBrand("vivo", "vivo", 3), ai.xianhuang.agent.account.PlazaBrand("honor", "荣耀", 1), ai.xianhuang.agent.account.PlazaBrand("unknown", "未知品牌", 2)) }
        backend.plazaResult = { PlazaPage(listOf(PlazaItem("rb_1", "关广告", brand = "honor"))) }
        val vm = PlazaViewModel(backgroundScope, backend, "honor") { true }
        vm.start()
        assertEquals(listOf("honor", "vivo", "unknown"), vm.ui.value.brands!!.map { it.brand })
        assertNull(vm.ui.value.brand)
        assertNull(backend.plazaBrandsSent.last())
        vm.filterBrand("honor")
        assertEquals("honor", backend.plazaBrandsSent.last())
        assertFalse(vm.ui.value.brandIgnored)
        // 服务端没认 brand(返回的书不带品牌字段):提示筛选没生效
        backend.plazaResult = { PlazaPage(listOf(PlazaItem("rb_2", "关推荐"))) }
        vm.filterBrand("vivo")
        assertTrue(vm.ui.value.brandIgnored)
        vm.filterBrand(null)
        assertFalse(vm.ui.value.brandIgnored)

        val old = FakeBackend()
        val vm2 = PlazaViewModel(backgroundScope, old, "honor") { true }
        vm2.start()
        assertNull(vm2.ui.value.brands)
        old.brandsResult = { error("boom") }
        PlazaViewModel(backgroundScope, old, null) { true }.also { it.start(); assertNull(it.ui.value.brands) }
    }

    @Test fun deviceBrandNormalize() {
        assertEquals("honor", DeviceBrand.normalize("HONOR"))
        assertEquals("xiaomi", DeviceBrand.normalize("Redmi"))
        assertEquals("vivo", DeviceBrand.normalize("iQOO"))
        assertEquals("oneplus", DeviceBrand.normalize(" One-Plus "))
        assertEquals("unknown", DeviceBrand.normalize(null))
        assertEquals("nothing", DeviceBrand.normalize("Nothing"))
        assertEquals("荣耀", DeviceBrand.label("honor"))
        assertEquals("未知品牌", DeviceBrand.label("unknown"))
    }
}

class PendingSharesTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day
    private fun turn(run: String, at: Long, status: String = "succeeded", route: String? = "route-$run", state: String? = null) =
        ai.xianhuang.agent.core.agent.Turn("做 $run", "好了", status, runId = run, shareRoute = route, shareState = state, endedAt = at)

    @Test fun lastSevenDaysDoneShareableNotYetShared() {
        val list = PendingShares.from(listOf(
            "c1" to listOf(turn("a", now - day), turn("b", now - 8 * day), turn("c", now - day, status = "failed")),
            "c2" to listOf(turn("d", now - 2 * day, route = null).copy(result = "not_possible"), turn("e", now - 3 * day, state = ShareState.SHARED),
                turn("f", now - 3 * day, state = ShareState.DISMISSED), turn("g", now - 1000)),
        ), now)
        assertEquals(listOf("g", "a"), list.map { it.runId })
        assertEquals(ShareTarget("c2", "g", "route-g", "做 g"), list.first().target())
    }

    @Test fun doneTurnsWithoutRouteAreListedWithAnswersMergedIntoGoal() {
        val asked = ai.xianhuang.agent.core.agent.Turn("汉口火车站打车费用", "26.9–119.1 元", "succeeded", runId = "h", endedAt = now - 1000,
            interactions = listOf(ai.xianhuang.agent.core.agent.Interaction("ask", "从哪出发？", answer = "天源公馆1号楼")))
        val partial = turn("p", now - 2000, route = null).copy(result = "partial")
        val unjudged = turn("u", now - 3000, route = null)
        val impossible = turn("x", now - 4000, route = null).copy(result = "not_possible")
        val list = PendingShares.from(listOf("c" to listOf(asked, partial, unjudged, impossible)), now)
        // 只办了一部分的也列;办不成的不列
        assertEquals(listOf("h", "p", "u"), list.map { it.runId })
        assertEquals(ShareTarget("c", "h", null, "汉口火车站打车费用（天源公馆1号楼）"), list.first().target())
        assertEquals("汉口火车站打车费用", list.first().title)
    }

    /** 结果卡片按并上回答的原话记下底稿(0.6.10):列表、点开时用同一句,草稿才对得上模板。 */
    @Test fun recordedRoutesOfAskedTurnsUseTheSameMergedGoal() {
        val asked = ai.xianhuang.agent.core.agent.Turn("在设置里搜一下", "好了", "succeeded", runId = "s", shareRoute = "route-s", endedAt = now - 1000,
            interactions = listOf(ai.xianhuang.agent.core.agent.Interaction("ask", "搜什么?", answer = "蓝牙")))
        val list = PendingShares.from(listOf("c" to listOf(asked)), now)
        assertEquals(ShareTarget("c", "s", "route-s", "在设置里搜一下（蓝牙）"), list.single().target())
        assertEquals(ai.xianhuang.agent.core.routebook.ShareGoal.of(asked.userText, asked.interactions), list.single().goal)
    }
}

class RoutebookPrefsTest {
    private val store = object : RoutebookPrefs.Store {
        val m = mutableMapOf<String, Any>()
        override fun getBoolean(key: String, default: Boolean) = m[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { m[key] = value }
        override fun getLong(key: String, default: Long) = m[key] as? Long ?: default
        override fun putLong(key: String, value: Long) { m[key] = value }
    }
    private var account: String? = "acc1"

    @Test fun referenceDefaultsOnAutoShareDefaultsOffPerAccount() {
        val p = RoutebookPrefs(store, { account })
        assertTrue(p.referenceShared.value)
        p.setReferenceShared(false)
        assertFalse(RoutebookPrefs(store, { account }).referenceShared.value)
        assertFalse(p.autoShare.enabled)
        p.autoShare.set(true)
        assertTrue(p.autoShare.enabled)
        account = "acc2"
        assertFalse(p.autoShare.enabled)
        account = null
        p.autoShare.set(true)
        assertFalse(p.autoShare.enabled)
    }

    private class FakeRemote(var on: Boolean? = null, var at: Long = 0, var active: Boolean = false) : AutoShareRemote {
        val puts = mutableListOf<Triple<Boolean, Long, Boolean>>()
        override suspend fun get() = on to at
        override suspend fun put(on: Boolean, updatedAt: Long, confirmVoid: Boolean): Pair<Boolean?, Long> {
            puts += Triple(on, updatedAt, confirmVoid)
            if (!on && active && !confirmVoid) throw ai.xianhuang.agent.account.HuangerError(409, "报名中", AutoShareRemote.ENROLLMENT_ACTIVE)
            if (updatedAt >= at) { this.on = on; this.at = updatedAt }
            return this.on to this.at
        }
    }

    @Test fun serverWinsWhenNotDirtyAndLocalChangeIsReportedWithItsTime() = kotlinx.coroutines.test.runTest {
        val remote = FakeRemote(on = true, at = 50)
        var now = 100L
        val p = RoutebookPrefs(store, { account }, remote, this, { now })
        p.autoShare.reconcile()
        assertTrue(p.autoShare.enabled)
        assertTrue(p.autoShare.flow.value)
        assertTrue(remote.puts.isEmpty())
        // 别的设备后来关了:不脏时采用服务端的
        remote.on = false; remote.at = 80
        p.autoShare.reconcile()
        assertFalse(p.autoShare.enabled)
        // 本机打开:带改动时刻报上去(后写赢)
        now = 200
        assertEquals(AutoShareChange.Done, p.autoShare.change(true))
        assertEquals(Triple(true, 200L, false), remote.puts.last())
        assertTrue(p.autoShare.enabled)
    }

    @Test fun turningOffWithActiveEnrollmentNeedsVoidConfirm() = kotlinx.coroutines.test.runTest {
        val remote = FakeRemote(on = true, at = 50, active = true)
        val p = RoutebookPrefs(store, { account }, remote, this, { 100L })
        p.autoShare.reconcile()
        assertEquals(AutoShareChange.NeedsVoidConfirm, p.autoShare.change(false))
        assertTrue("服务端没关,本机也不关", p.autoShare.enabled)
        assertEquals(AutoShareChange.Done, p.autoShare.change(false, confirmVoid = true))
        assertEquals(Triple(false, 100L, true), remote.puts.last())
        assertFalse(p.autoShare.enabled)
    }

    @Test fun neverSetOnServerUploadsLocalValue() = kotlinx.coroutines.test.runTest {
        store.putBoolean("autoShare:acc1", true)
        val remote = FakeRemote(on = null)
        val p = RoutebookPrefs(store, { account }, remote, this, { 300L })
        p.autoShare.reconcile()
        assertEquals(true, remote.on)
        assertTrue(p.autoShare.enabled)
    }
}

/** 0.6.19.0:本机拒绝过的轮不列进「待分享」(没有「无法分享」)。 */
class UnshareableListTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day
    private fun turn(run: String, at: Long, reject: String? = null) =
        ai.xianhuang.agent.core.agent.Turn("做 $run", "好了", "succeeded", runId = run, shareRoute = "route-$run", endedAt = at,
            shareReject = reject, shareRejectNote = reject?.let { "原因 $it" })

    @Test fun rejectedTurnsAreLeftOut() {
        val checked = mutableListOf<String>()
        val list = PendingShares.from(listOf("c" to listOf(
            turn("ok", now - 1000),
            turn("second", now - 2000),
            turn("privacy", now - 3000, reject = "label_personal"),
            turn("goal", now - 4000, reject = RouteShareFlow.NOT_ACHIEVED),
            turn("short", now - 5000),
        )), now) { p -> checked += p.runId; p.runId != "short" }
        assertEquals(listOf("ok", "second"), list.map { it.runId })
        // 已经记着拒绝原因的轮不再预判
        assertEquals(listOf("ok", "second", "short"), checked)
    }
}
