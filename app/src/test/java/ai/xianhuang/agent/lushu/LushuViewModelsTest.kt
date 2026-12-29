package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.MyLushu
import ai.xianhuang.agent.account.MyLushuSummary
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

class LushuShareOfferTest {
    private fun route(steps: Int, pkg: String) = Route("r", "t", 0, listOf(pkg), emptyMap(),
        List(steps) { RouteStep("tap", "{}", Selector("button", "下一步", null, listOf(0, 800, 999, 900), 0), ai.xianhuang.agent.core.replay.Anchors(pkg, emptyList()), ai.xianhuang.agent.core.replay.Anchors(pkg, emptyList())) }, lastUsedMs = 0)

    /** 0.7.3.9 起不设步数门槛:界面上有一步实际操作就是路书;任何 App 都能分享。 */
    @Test fun anyRouteWithAUiStepIsOffered() {
        assertTrue(LushuShareOffer.eligible(route(1, "com.example.app")))
        assertTrue(LushuShareOffer.eligible(route(2, "com.example.app")))
        assertFalse("没有界面操作", LushuShareOffer.eligible(route(0, "com.example.app")))
        assertTrue("任何 App 都能分享", LushuShareOffer.eligible(route(8, "com.tencent.mm")))
    }

    /** 金铲铲之战:几乎每步都点整屏的 Game view(SurfaceView,前后没有文字)。0.7.0 起照常给入口,不再说不分享。 */
    @Test fun blindGameRouteIsOffered() {
        val chess = "com.tencent.jkchess"
        val none = ai.xianhuang.agent.core.replay.Anchors(chess, emptyList())
        val game = Route("r", "领取每日游戏福利", 0, listOf(chess), emptyMap(),
            listOf(RouteStep("phone_launch_app", """{"package":"$chess"}""", null, ai.xianhuang.agent.core.replay.Anchors(null, emptyList()), none)) +
                List(12) { RouteStep("phone_tap", """{"x":${100 + it},"y":500}""", Selector("SurfaceView", "Game view", null, listOf(0, 0, 999, 999), 0), none, none) },
            lastUsedMs = 0)
        assertTrue(LushuShareOffer.eligible(game))
        assertNull(LushuShareOffer.blocked(game, "领取每日游戏福利", ai.xianhuang.agent.core.lushu.LushuSharer(null, appLabel = { "金铲铲之战" })))
        // 没有运行记录(没法提炼)也照常给入口
        assertEquals(LushuShareOffer.Decision.Offer, LushuShareOffer.decide(game, emptyList(), tools, null))
        // 普通路线:能进预览,不拦
        assertNull(LushuShareOffer.blocked(route(4, "com.example.app"), "t", ai.xianhuang.agent.core.lushu.LushuSharer(null)))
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
        assertEquals(LushuShareOffer.Decision.OneStep, LushuShareOffer.decide(null, events, tools))
        // 闹钟设好后又打开时钟看了一眼、只是回看(没有点击、输入):界面上没有实际操作,也是一步办成
        val peek = run(alarm(ok = true), act(2, "phone_launch_app", """{"package":"$clock"}"""), act(3, "phone_scroll", """{"direction":"down"}"""), act(4, "phone_back", "{}"))
        assertEquals(LushuShareOffer.Decision.OneStep, LushuShareOffer.decide(recorded(peek), peek, tools))
        // 设好后又在时钟里点了一下(界面上一步实际操作):0.7.3.9 起这就是路书,照常给入口(不按步数藏)
        val tap = run(alarm(ok = true), act(2, "phone_launch_app", """{"package":"$clock"}"""), act(3, "phone_tap", "{}", "闹钟"), act(4, "phone_back", "{}"))
        assertEquals(LushuShareOffer.Decision.Offer, LushuShareOffer.decide(recorded(tap), tap, tools))
        // 什么都没办(没有直达工具、也没路线):不放任何东西
        assertEquals(LushuShareOffer.Decision.None, LushuShareOffer.decide(null, run(), tools))
    }

    @Test fun failedDirectToolThenFourTapsIsShareable() {
        val manual = arrayOf(alarm(ok = false),
            act(2, "phone_launch_app", """{"package":"$clock"}"""), act(3, "phone_tap", "{}", "添加闹钟"),
            act(4, "phone_tap", "{}", "上午"), act(5, "phone_tap", "{}", "重复"), act(6, "phone_tap", "{}", "保存"), act(7, "phone_back", "{}"))
        val events = run(*manual)
        val r = recorded(events)!!
        assertEquals(6, r.steps.size)
        assertEquals(4, ai.xianhuang.agent.core.lushu.UiSteps.count(r))
        assertEquals(LushuShareOffer.Decision.Offer, LushuShareOffer.decide(r, events, tools))
        // 直达工具成功了、之后又在界面上点了几步:是路书,照常给入口
        val both = run(alarm(ok = true), *manual.drop(1).toTypedArray())
        assertEquals(LushuShareOffer.Decision.Offer, LushuShareOffer.decide(recorded(both), both, tools))
    }

    /**
     * 0.7.3.9(用户 12-13 定:所有用户都放宽,步数不限):打开 App 再点一下就办成的(界面上 1 步实际操作)给分享入口,
     * 不再说「步骤太少，暂不能发布成路书」;本机拦因照旧说为什么。
     */
    @Test fun oneUiStepDoneIsShareable() {
        val one = run(act(1, "phone_launch_app", """{"package":"$clock"}"""), act(2, "phone_tap", "{}", "开启"))
        val r = recorded(one)!!
        assertEquals(1, ai.xianhuang.agent.core.lushu.UiSteps.count(r))
        assertTrue(LushuShareOffer.eligible(r))
        val sharer = ai.xianhuang.agent.core.lushu.LushuSharer(null)
        assertNull(LushuShareOffer.blocked(r, goal, sharer))
        assertEquals(LushuShareOffer.Decision.Offer, LushuShareOffer.decide(r, one, tools))
        // 运行记录写清 decision、总步数、界面步数;不再写 minPublish / below_publish
        val offerTrace = LushuShareOffer.traceDetail(LushuShareOffer.Decision.Offer, r, null)
        assertTrue(offerTrace, "decision=offer" in offerTrace && "steps=${r.steps.size}" in offerTrace && "uiSteps=1" in offerTrace)
        assertTrue(offerTrace, "minPublish" !in offerTrace && "reason=" !in offerTrace)
        val offline = ai.xianhuang.agent.core.lushu.LushuSharer.DraftResult.Rejected(
            "sensitive", ai.xianhuang.agent.core.lushu.ShareBlock.Personal, "测试", ai.xianhuang.agent.core.lushu.ShareRejectCode.Mismatch)
        assertEquals(LushuShareOffer.Decision.Blocked, LushuShareOffer.decide(r, one, tools, offline.block))
        val offlineTrace = LushuShareOffer.traceDetail(LushuShareOffer.Decision.Blocked, r, offlineBlock = offline)
        assertTrue(offlineTrace, "reason=offline_block" in offlineTrace && "block=sensitive" in offlineTrace && "code=mismatch" in offlineTrace)
        val nonUserTrace = LushuShareOffer.traceDetail(LushuShareOffer.Decision.None, null, null, byUser = false)
        assertTrue(nonUserTrace, "decision=none" in nonUserTrace && "origin=non_user" in nonUserTrace && "route=none" in nonUserTrace)
    }

    /** 单个 App、单段的任务不用跨 App、不用多段,直接按单段路书分享(不拼场景卡)。 */
    @Test fun singleAppSingleSegmentIsShareable() {
        val events = run(act(1, "phone_launch_app", """{"package":"$clock"}"""), act(2, "phone_tap", "{}", "添加闹钟"),
            act(3, "phone_tap", "{}", "保存"), act(4, "phone_back", "{}"))
        val r = recorded(events)!!
        assertEquals(listOf(clock), r.packages)
        assertEquals(LushuShareOffer.Decision.Offer, LushuShareOffer.decide(r, events, tools))
        assertEquals(listOf(r to goal), LushuShareOffer.shareable(listOf(r to goal)))
        // 单段拼不成场景卡(场景卡只在多段、各段单独都不是路书时兜底)
        assertNull(RouteRecorder.recordScene(goal, events, listOf(1 to listOf(clock)), 0, tools))
        // 多段里只要有一段本身是路书,就各自分享,没有界面操作的那段不分享
        val noUi = r.copy(id = "r2", steps = r.steps.take(1))
        assertEquals(listOf(r to "a"), LushuShareOffer.shareable(listOf(noUi to "b", r to "a")))
    }

    /** 界面上 0 步实际操作(只打开 App、只回看):不是路书,不给入口,也不能分享。 */
    @Test fun noUiStepIsNotShareable() {
        val events = run(act(1, "phone_launch_app", """{"package":"$clock"}"""), act(2, "phone_scroll", """{"direction":"down"}"""), act(3, "phone_back", "{}"))
        val r = recorded(events)
        if (r != null) {
            assertEquals(0, ai.xianhuang.agent.core.lushu.UiSteps.count(r))
            assertFalse(LushuShareOffer.eligible(r))
            assertNull("不是路书就不进预览判定", LushuShareOffer.blocked(r, goal, ai.xianhuang.agent.core.lushu.LushuSharer(null)))
            assertEquals(ai.xianhuang.agent.core.lushu.ShareRejectCode.NoUiStep, ai.xianhuang.agent.core.lushu.LushuSharer(null).offlineBlock(r, goal)?.code)
            assertTrue(LushuShareOffer.shareable(listOf(r to goal)).isEmpty())
        }
        assertEquals(LushuShareOffer.Decision.None, LushuShareOffer.decide(r, events, tools))
        // 记下的路线只有打开 App 一步
        val launchOnly = route(0, clock).copy(steps = listOf(RouteStep("phone_launch_app", """{"package":"$clock"}""", null,
            Anchors(null, emptyList()), Anchors(clock, listOf("闹钟")))))
        assertFalse(LushuShareOffer.eligible(launchOnly))
        assertEquals(LushuShareOffer.Decision.None, LushuShareOffer.decide(launchOnly, run(), tools))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MyLushuViewModelTest {
    private val backend = FakeBackend()
    private val consent = FakeConsent(initial = true)
    private var seenLevel = 0
    private var vmRef: MyLushuViewModel? = null

    @Test fun loadsAndMarksLevelSeen() = runTest(UnconfinedTestDispatcher()) {
        backend.mineResult = { MyLushu(listOf(share("rs_1")), MyLushuSummary(total = 1, shared = 1), ai.xianhuang.agent.account.PioneerLevel("LUSHU_PIONEER", "开路人", 2, 7.0)) }
        val pending = listOf(PendingShare("c1", "r9", "route-9", "查快递", 5))
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true }, LevelTracker({ seenLevel }, { seenLevel = it }), { pending })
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
        val out = MyLushuViewModel(backgroundScope, backend, consent, { false })
        out.load()
        assertEquals(Load.Error(null, signedOut = true), out.state.value)
        backend.mineResult = { throw HuangerError(500, "服务器忙") }
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true })
        vm.load()
        assertEquals(Load.Error("服务器忙", false), vm.state.value)
    }

    @Test fun refreshFailureKeepsOldDataAndTellsUser() = runTest(UnconfinedTestDispatcher()) {
        backend.mineResult = { MyLushu(listOf(share("rs_1"))) }
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyLushuViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        vm.load()
        backend.mineResult = { throw RuntimeException("timeout") }
        vm.load()
        assertEquals(listOf("rs_1"), (vm.state.value as Load.Ready).data.items.map { it.id })
        // 进页面的后台重取失败不打扰;只有用户自己下拉刷新失败才提示
        assertEquals(emptyList<MyLushuViewModel.Notice>(), notices)
        vm.load(pull = true)
        assertEquals(listOf("rs_1"), (vm.state.value as Load.Ready).data.items.map { it.id })
        assertEquals(listOf(MyLushuViewModel.Notice.Failed("timeout")), notices)
    }

    /** 进页面先摆上次的(等级不闪占位、不先出「加载中」),后台取到新的再换;换号后读不到别人的。 */
    @Test fun cachedSnapshotShownFirstThenReplaced() = runTest(UnconfinedTestDispatcher()) {
        val root = kotlin.io.path.createTempDirectory("rbcache").toFile()
        var account: String? = "acct_a"
        val cache = AccountSnapshot({ root }, { account }, "lushu-mine", MyLushu.serializer())
        val lv4 = ai.xianhuang.agent.account.PioneerLevel("LUSHU_PIONEER", "开路人", 4, 40.0)
        cache.write(MyLushu(listOf(share("rs_old")), MyLushuSummary(shared = 1), lv4))
        cache.clearMemory()
        // 文件里的(App 重开后):内存没有,load 时先读文件,再换成后端的
        val fresh = MyLushu(listOf(share("rs_new")), MyLushuSummary(shared = 2), lv4.copy(level = 5))
        var seen: MyLushu? = null
        backend.mineResult = { seen = (vmRef!!.state.value as? Load.Ready)?.data; fresh }
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true }, cache = cache, io = kotlinx.coroutines.Dispatchers.Unconfined)
        vmRef = vm
        assertEquals(Load.Loading, vm.state.value)
        vm.load()
        assertEquals(listOf("rs_old"), seen?.items?.map { it.id })
        val s = vm.state.value as Load.Ready
        assertEquals(5, s.data.pioneerLevel?.level)
        assertFalse(s.refreshing)
        // 第二次进页面:内存里有,首帧就是 Ready(不经过 Loading)
        val again = MyLushuViewModel(backgroundScope, backend, consent, { true }, cache = cache)
        assertEquals(listOf("rs_new"), (again.state.value as Load.Ready).data.items.map { it.id })
        // 换号:读不到上一个账号的
        account = "acct_b"
        assertNull(cache.peek())
        assertNull(cache.read())
        root.deleteRecursively()
    }

    // 0.7.1:路书页开路人的会员成长线落盘,App 重开(内存清空)后仍按账号读得到,换号读不到
    @Test fun memberTracksSurviveColdStartPerAccount() {
        val root = kotlin.io.path.createTempDirectory("rbtracks").toFile()
        var account: String? = "acct_a"
        val ser = kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.ui.biz.TrackInfo.serializer())
        val cache = AccountSnapshot({ root }, { account }, "lushu-tracks", ser)
        val t = listOf(ai.xianhuang.agent.ui.biz.TrackInfo("LUSHU_PIONEER", "开路人", 0, 0, "L0", 1, thresholds = listOf(1, 5, 12)))
        cache.write(t)
        // 冷启动:新进程里新建一份,内存是空的
        val cold = AccountSnapshot({ root }, { account }, "lushu-tracks", ser)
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
        val cache = AccountSnapshot({ root }, { "acct_a" }, "lushu-mine", MyLushu.serializer())
        cache.write(MyLushu(listOf(share("rs_old"))))
        backend.mineResult = { throw RuntimeException("timeout") }
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true }, cache = cache)
        vm.load()
        assertEquals(listOf("rs_old"), (vm.state.value as Load.Ready).data.items.map { it.id })
        root.deleteRecursively()
    }

    @Test fun withdrawAllCancellationIsNotReportedAsSuccessOrFailure() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyLushuViewModel.Notice>()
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
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyLushuViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        backend.withdrawResult = { throw RuntimeException("retry please") }
        vm.withdrawAll()
        assertEquals(listOf(MyLushuViewModel.Notice.Failed("retry please")), notices)
        assertTrue(consent.granted.value)
        assertEquals(0, consent.revoked)
        backend.withdrawResult = { 3 }
        vm.withdrawAll()
        assertEquals(listOf("*", "*"), backend.withdrawn)
        assertEquals(MyLushuViewModel.Notice.Withdrawn(3), notices.last())
        assertTrue(consent.granted.value)
        assertEquals(0, consent.revoked)
    }

    @Test fun sharePendingAndAlreadySharedConflict() = runTest(UnconfinedTestDispatcher()) {
        backend.mineResult = { MyLushu(listOf(share("rs_1", status = "pending"), share("rs_2", status = "pending"))) }
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyLushuViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        vm.load()
        // 分享成功:服务端给回分享后的那条
        backend.shareMineResult = { share(it, status = "shared") }
        backend.mineResult = { MyLushu(listOf(share("rs_1", status = "shared"), share("rs_2", status = "pending"))) }
        vm.share(share("rs_1", status = "pending"))
        assertEquals(MyLushuViewModel.Notice.Shared, notices.last())
        assertTrue((vm.state.value as Load.Ready).data.items.first { it.id == "rs_1" }.shared)
        // 409 not_pending:已经分享过,把服务端的话说给用户,不当失败
        backend.shareMineResult = { throw ai.xianhuang.agent.account.HuangerError(409, "已经分享过了", code = LushuShareFlow.NOT_PENDING) }
        vm.share(share("rs_2", status = "pending"))
        assertEquals(MyLushuViewModel.Notice.NotPending("已经分享过了"), notices.last())
        assertEquals(listOf("rs_1", "rs_2"), backend.sharedMine)
        // 其它错误:失败提示
        backend.shareMineResult = { throw ai.xianhuang.agent.account.HuangerError(500, "服务器忙") }
        vm.share(share("rs_2", status = "pending"))
        assertEquals(MyLushuViewModel.Notice.Failed("服务器忙"), notices.last())
    }

    /**
     * 0.7.3.8 先判后上线:没判过的写操作路径手动分享,服务端扣住、回 409 not_pending 带说明。
     * 要把服务端的话原样说给用户,不能说成「已经分享过了」,也不能在本机先摆成已分享(它还在待分享);服务端没给文案的照旧说已分享过。
     */
    @Test fun heldForWriteCheckShowsTheServerMessageAndStaysPending() = runTest(UnconfinedTestDispatcher()) {
        backend.mineResult = { MyLushu(listOf(share("rs_1", status = "pending"))) }
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyLushuViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        vm.load()
        val held = "这条路书里有下单、删除这类操作,要先检查一下,检查通过后会自动分享"
        backend.shareMineResult = { throw ai.xianhuang.agent.account.HuangerError(409, held, code = LushuShareFlow.NOT_PENDING) }
        vm.share(share("rs_1", status = "pending"))
        assertEquals(MyLushuViewModel.Notice.NotPending(held), notices.last())
        assertFalse((vm.state.value as Load.Ready).data.items.single().shared)
        // 服务端没给文案(用的是通用的请求失败):界面照旧说「这条已经分享过了」
        backend.shareMineResult = { throw ai.xianhuang.agent.account.HuangerError(409, ai.xianhuang.agent.account.HuangerAccount.httpFailed(409), code = LushuShareFlow.NOT_PENDING) }
        vm.share(share("rs_1", status = "pending"))
        assertEquals(MyLushuViewModel.Notice.NotPending(null), notices.last())
    }

    @Test fun withdrawOneAndAll() = runTest(UnconfinedTestDispatcher()) {
        var items = listOf(share("rs_1"), share("rs_2"))
        backend.mineResult = { MyLushu(items) }
        val vm = MyLushuViewModel(backgroundScope, backend, consent, { true })
        val notices = mutableListOf<MyLushuViewModel.Notice>()
        backgroundScope.launch { vm.notices.collect { notices += it } }
        vm.load()
        items = listOf(share("rs_1", status = "withdrawn"), share("rs_2"))
        vm.withdraw(share("rs_1"))
        assertEquals(listOf("rs_1"), backend.withdrawn)
        assertEquals("withdrawn", (vm.state.value as Load.Ready).data.items.first().status)
        assertFalse(MyLushuViewModel.canWithdraw((vm.state.value as Load.Ready).data.items.first()))
        consent.grant()
        vm.withdrawAll()
        assertEquals(listOf("rs_1", "*"), backend.withdrawn)
        assertEquals(0, consent.revoked)
        assertTrue(consent.granted.value)
        assertEquals(listOf(MyLushuViewModel.Notice.Withdrawn(1), MyLushuViewModel.Notice.Withdrawn(3)), notices)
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
        assertEquals(ai.xianhuang.agent.core.lushu.ShareGoal.of(asked.userText, asked.interactions), list.single().goal)
    }
}

class LushuPrefsTest {
    private val store = object : LushuPrefs.Store {
        val m = mutableMapOf<String, Any>()
        override fun getBoolean(key: String, default: Boolean) = m[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { m[key] = value }
        override fun getLong(key: String, default: Long) = m[key] as? Long ?: default
        override fun putLong(key: String, value: Long) { m[key] = value }
    }
    private var account: String? = "acc1"

    @Test fun referenceDefaultsOnAutoShareDefaultsOffPerAccount() {
        val p = LushuPrefs(store, { account })
        assertTrue(p.referenceShared.value)
        p.setReferenceShared(false)
        assertFalse(LushuPrefs(store, { account }).referenceShared.value)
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
        val p = LushuPrefs(store, { account }, remote, this, { now })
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
        val p = LushuPrefs(store, { account }, remote, this, { 100L })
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
        val p = LushuPrefs(store, { account }, remote, this, { 300L })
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
            turn("goal", now - 4000, reject = LushuShareFlow.NOT_ACHIEVED),
            turn("short", now - 5000),
        )), now) { p -> checked += p.runId; p.runId != "short" }
        assertEquals(listOf("ok", "second"), list.map { it.runId })
        // 已经记着拒绝原因的轮不再预判
        assertEquals(listOf("ok", "second", "short"), checked)
    }
}
