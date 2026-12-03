package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.MyRoutes
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.account.RoutebookRejected
import ai.xianhuang.agent.account.ShareResult
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.routebook.GoalVerdict
import ai.xianhuang.agent.core.routebook.RouteSharer
import ai.xianhuang.agent.core.routebook.ShareBlock
import ai.xianhuang.agent.core.routebook.ShareRejectCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RouteShareFlowTest {
    private val backend = FakeBackend()
    // 0.7.1.2 起路书分享默认开(随用户协议、隐私政策同意),不再单独弹授权
    private val consent = FakeConsent(initial = true)
    private val turns = mutableMapOf("r1" to Turn("查明天去上海的车票", "查到了", "succeeded", runId = "r1", shareRoute = "route-1"))
    private var signedIn = true
    private var draftResult: RouteSharer.DraftResult? = RouteSharer.DraftResult.Ok(draft())
    private var seenLevel = 0
    private val auto = FakeAuto()
    private val events = mutableListOf<ShareEvent>()
    private val target = ShareTarget("c1", "r1", "route-1", "查明天去上海的车票")

    private fun TestScope.flow(): RouteShareFlow {
        val f = RouteShareFlow(backgroundScope, backend, consent, ShareAskPolicy(MemStore()), { signedIn }, { draftResult },
            { "session-$it" }, { _, r, t -> turns[r] = t(turns.getValue(r)) },
            LevelTracker({ seenLevel }, { seenLevel = it }), { "route missing" }, auto)
        backgroundScope.launch { f.events.collect { events += it } }
        return f
    }

    @Test fun previewShowsSlotsAsBoxes() = runTest(UnconfinedTestDispatcher()) {
        val f = flow()
        f.open(target)
        val p = f.sheet.value as ShareSheet.Preview
        assertEquals("在示例 App 查北京到上海的车票", p.task)
        assertEquals(listOf("打开 App", "输入▢", "点击『查询』"), p.steps.map { it.label })
        assertFalse("以后自动分享默认不勾", p.autoShare)
        assertTrue(p.publishable)
        assertTrue(backend.shared.isEmpty())
    }

    @Test fun notSignedInAsksToSignInAndNeverDrafts() = runTest(UnconfinedTestDispatcher()) {
        signedIn = false
        draftResult = null
        val f = flow()
        f.open(target)
        assertEquals(ShareSheet.NeedsSignIn, f.sheet.value)
    }

    @Test fun rejectedDraftShowsReason() = runTest(UnconfinedTestDispatcher()) {
        draftResult = RouteSharer.DraftResult.Rejected("任务说法里有个人信息,没法写成通用的名字,不能分享")
        val f = flow()
        f.open(target)
        assertEquals(ShareSheet.Rejected("任务说法里有个人信息,没法写成通用的名字,不能分享"), f.sheet.value)
        draftResult = null
        f.open(target)
        assertEquals(ShareSheet.Rejected("route missing"), f.sheet.value)
    }

    @Test fun switchedOffInSettingsNeverDraftsUploadsOrReports() = runTest(UnconfinedTestDispatcher()) {
        consent.revoke(withdrawShared = false)
        var drafted = 0
        val f = RouteShareFlow(backgroundScope, backend, consent, ShareAskPolicy(MemStore()), { signedIn }, { drafted++; draftResult },
            { "session-$it" }, { _, r, t -> turns[r] = t(turns.getValue(r)) }, auto = auto, offNotice = { "已关闭" })
        f.open(target)
        assertEquals(ShareSheet.Rejected("已关闭"), f.sheet.value)
        auto.on = true
        assertFalse(f.autoReady())
        assertFalse(f.autoShare(target))
        assertEquals("关了就不做草稿(原始控件树不离开本机)", 0, drafted)
        assertTrue(backend.shared.isEmpty())
        assertTrue(backend.rejections.isEmpty())
    }

    @Test fun previewOpenThenSwitchedOffDoesNotSubmit() = runTest(UnconfinedTestDispatcher()) {
        val f = flow()
        f.open(target)
        consent.revoke(withdrawShared = false)
        f.confirm()
        assertTrue(f.sheet.value is ShareSheet.Rejected)
        assertTrue(backend.shared.isEmpty())
    }

    @Test fun defaultOnSharesSameDraftWithoutDialogAndRecordsTurn() = runTest(UnconfinedTestDispatcher()) {
        val f = flow()
        f.open(target)
        f.confirm()
        assertTrue(consent.granted.value)
        assertEquals(1, backend.shared.size)
        val body = backend.shared.single()
        assertEquals("route-v3", body.str("consent"))
        assertEquals("session-c1", body.str("session"))
        assertEquals("在示例 App 查北京到上海的车票", body.str("task"))
        // 原始控件树:去隐私在服务端做
        assertTrue("tree" in body.keys); assertFalse("route" in body.keys)
        assertEquals(ShareSheet.Hidden, f.sheet.value)
        val t = turns.getValue("r1")
        assertEquals(ShareState.SHARED, t.shareState)
        assertEquals("rs_1", t.shareId)
        assertEquals(120.0, t.shareRebate)
        // 用户亲手点的分享:服务端放进待分享的,接着手动分享出去
        assertEquals(listOf("rs_1"), backend.sharedMine)
        assertEquals("shared", t.shareLifecycle)
        assertEquals(ShareEvent.Shared(120.0, "new_book", null, role = "pioneer", status = "shared"), events.first())
    }

    @Test fun manualShareKeepsPendingWhenShareMineFailsAndGeneratedIsJustLogged() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        backend.shareMineResult = { throw HuangerError(409, "已经分享过了", code = RouteShareFlow.NOT_PENDING) }
        val f = flow()
        f.open(target); f.confirm()
        assertEquals("pending", turns.getValue("r1").shareLifecycle)
        assertEquals("pending", (events.last() as ShareEvent.Shared).status)
        // 服务端去隐私检查没过(generated):只算已记录,不记分享号,不提示失败
        backend.shareResult = { ShareResult(created = true, shareId = "rs_9", bookId = "rb_9", lifecycle = "generated", rebate = 30.0) }
        f.open(target); f.confirm()
        val t = turns.getValue("r1")
        assertEquals(ShareState.SHARED, t.shareState); assertNull(t.shareId); assertNull(t.shareLifecycle)
        assertNull((events.last() as ShareEvent.Shared).status)
        // 没生成(没办成、步数不够):带上差什么
        backend.shareResult = { ShareResult(created = false, publish = ai.xianhuang.agent.account.PublishGate(steps = 3, minSteps = 6, missing = listOf("too_few_steps"))) }
        f.open(target); f.confirm()
        assertEquals("too_few_steps;3;6", turns.getValue("r1").shareGate)
        assertEquals(listOf("too_few_steps"), (events.last() as ShareEvent.Shared).gate!!.missing)
    }

    @Test fun switchedBackOnSharesWithoutDialog() = runTest(UnconfinedTestDispatcher()) {
        consent.revoke(withdrawShared = false)
        consent.grant()
        val f = flow()
        f.open(target)
        f.confirm()
        assertEquals(1, backend.shared.size)
    }

    @Test fun serverRejectionShowsMessageAndAllowsRetry() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        backend.shareResult = { throw RoutebookRejected("路线里有疑似个人信息，未收") }
        val f = flow()
        f.open(target)
        f.confirm()
        val failed = f.sheet.value as ShareSheet.Failed
        assertEquals("路线里有疑似个人信息，未收", failed.message)
        assertNull(turns.getValue("r1").shareState)
        backend.shareResult = { ShareResult(shareId = "rs_2", bookId = "rb_1", lifecycle = "shared", rebate = 0.0, reason = "同一件事 24 小时内只返一次") }
        f.confirm()
        assertEquals(ShareEvent.Shared(0.0, null, "同一件事 24 小时内只返一次", status = "shared"), events.first())
    }

    /** 大部分步骤只能按位置点:照常进预览、能提交,预览标明只记了位置(提示别人可能点不准)。 */
    @Test fun blindRouteIsPreviewedAndShared() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        draftResult = RouteSharer.DraftResult.Ok(draft().copy(app = "金铲铲之战", blindOnly = true))
        val f = flow()
        f.open(target)
        assertTrue((f.sheet.value as ShareSheet.Preview).blindOnly)
        f.confirm()
        assertEquals(1, backend.shared.size)
        draftResult = RouteSharer.DraftResult.Ok(draft())
        f.open(target)
        assertFalse((f.sheet.value as ShareSheet.Preview).blindOnly)
    }

    @Test fun expiredLoginGoesBackToSignIn() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        backend.shareResult = { throw HuangerError(401, "请先登录") }
        val f = flow()
        f.open(target)
        f.confirm()
        assertEquals(ShareSheet.NeedsSignIn, f.sheet.value)
    }

    @Test fun levelUpIsCelebratedOnce() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        seenLevel = 1
        backend.mineResult = { MyRoutes(pioneerLevel = PioneerLevel("ROUTE_PIONEER", "开路人", 2, 5.0)) }
        val f = flow()
        f.open(target); f.confirm()
        assertEquals(ShareEvent.LevelUp(PioneerLevel("ROUTE_PIONEER", "开路人", 2, 5.0)), events.last())
        events.clear()
        f.open(target); f.confirm()
        assertTrue(events.none { it is ShareEvent.LevelUp })
        // 服务器没给等级:不庆祝
        backend.mineResult = { MyRoutes() }
        f.open(target); f.confirm()
        assertTrue(events.none { it is ShareEvent.LevelUp })
    }

    @Test fun samePathAndNewPathAreRecorded() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        backend.shareResult = { ShareResult(shareId = "rs_3", bookId = "rb_1", lifecycle = "shared", rebate = 0.0, pathId = "p1", role = "contributor", match = "same_path") }
        val f = flow()
        f.open(target); f.confirm()
        assertEquals("same_path", turns.getValue("r1").shareMatch)
        assertEquals(ShareEvent.Shared(0.0, "same_path", null, role = "contributor", status = "shared"), events.last())
        // 不认识的 match 为 null
        assertNull(ShareResult(match = "new").kind)
        assertNull(ShareResult().kind)
        assertEquals("new_path", ShareResult(match = "new_path").kind)
        assertTrue(ShareResult(match = "new_book").pioneer)
        assertFalse(ShareResult(role = "contributor", match = "new_book").pioneer)
    }

    @Test fun tickingAutoShareTurnsItOnAfterSubmit() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        val f = flow()
        f.open(target)
        f.setAutoShare(true)
        assertTrue((f.sheet.value as ShareSheet.Preview).autoShare)
        assertFalse("提交前不生效", auto.on)
        f.confirm()
        assertTrue(auto.on)
        // 勾过一次以后,再打开预览不再给勾选框(只说已开启、去设置关),提交也不会把它关掉
        val g = flow()
        g.open(target)
        val p = g.sheet.value as ShareSheet.Preview
        assertTrue(p.autoShareOn)
        assertTrue(p.autoShare)
        g.confirm()
        assertTrue(auto.on)
    }

    @Test fun autoReadyAndAutoMarkerClearedWhenNotSubmitted() = runTest(UnconfinedTestDispatcher()) {
        val f = flow()
        assertFalse(f.autoReady())
        auto.on = true
        assertTrue("路书分享默认开", f.autoReady())
        consent.revoke(withdrawShared = false)
        assertFalse("设置里关了", f.autoReady())
        consent.grant()
        assertTrue(f.autoReady())
        // 收尾时记成「正在自动分享」,没达成没提交:退回普通入口,不一直挂着「正在自动分享」
        turns["r1"] = turns.getValue("r1").copy(shareState = ShareState.AUTO)
        draftResult = RouteSharer.DraftResult.Ok(draft().copy(verdict = GoalVerdict(false, "停在确认订单页", "light")))
        assertFalse(f.autoShare(target))
        assertNull(turns.getValue("r1").shareState)
        // 提交成了:直接是已分享
        turns["r1"] = turns.getValue("r1").copy(shareState = ShareState.AUTO, shareReject = null)
        draftResult = RouteSharer.DraftResult.Ok(draft())
        assertTrue(f.autoShare(target))
        assertEquals(ShareState.SHARED, turns.getValue("r1").shareState)
    }

    @Test fun autoShareNeedsSwitchSignInAndRouteSharingOn() = runTest(UnconfinedTestDispatcher()) {
        val f = flow()
        // 开关没开
        assertFalse(f.autoShare(target))
        auto.on = true
        // 设置里关了路书分享
        consent.revoke(withdrawShared = false)
        assertFalse(f.autoShare(target))
        consent.grant()
        signedIn = false
        assertFalse(f.autoShare(target))
        signedIn = true
        // 本机判定不能分享:不提交
        draftResult = RouteSharer.DraftResult.Rejected("不能分享")
        assertFalse(f.autoShare(target))
        assertTrue(backend.shared.isEmpty())
        // 判定没达成(或没判成):不自动发,留在结果卡片上让用户看过预览再决定
        draftResult = RouteSharer.DraftResult.Ok(draft().copy(verdict = GoalVerdict(false, "停在确认订单页", "light")))
        assertFalse(f.autoShare(target))
        draftResult = RouteSharer.DraftResult.Ok(draft().copy(verdict = GoalVerdict.UNJUDGED))
        assertFalse(f.autoShare(target))
        assertTrue(backend.shared.isEmpty())
        draftResult = RouteSharer.DraftResult.Ok(draft())
        assertTrue(f.autoShare(target))
        assertEquals(1, backend.shared.size)
        val t = turns.getValue("r1")
        assertEquals(ShareState.SHARED, t.shareState)
        assertTrue(t.shareAuto)
        // 自动分享:服务端怎么给就怎么记(这里是待分享),不另外手动分享
        assertEquals(ShareEvent.Shared(120.0, "new_book", null, auto = true, role = "pioneer", status = "pending"), events.first { it is ShareEvent.Shared })
        assertTrue(backend.sharedMine.isEmpty())
        // 弹层没开过
        assertEquals(ShareSheet.Hidden, f.sheet.value)
    }

    // ---------- 本机不分享的原因上报(后端 ADR 0037) ----------

    private fun rejected(code: ShareRejectCode) =
        RouteSharer.DraftResult.Rejected("这次说的话和记下的做法对不上,不能分享", ShareBlock.Unreadable, "日历", code, "com.android.calendar")

    @Test fun autoShareRejectedLocallyReportsCodeAndPackageOnlyOncePerRun() = runTest(UnconfinedTestDispatcher()) {
        auto.on = true
        consent.grant()
        draftResult = rejected(ShareRejectCode.Mismatch)
        val f = flow()
        assertFalse(f.autoShare(target))
        assertTrue(backend.shared.isEmpty())
        assertEquals(listOf(Triple("mismatch", "com.android.calendar", "auto")), backend.rejections)
        // 同一轮再来(含手动打开预览)不重报
        assertFalse(f.autoShare(target))
        f.open(target)
        assertEquals(1, backend.rejections.size)
        // 上报体里没有原话
        assertFalse(backend.rejections.toString().contains("车票"))
    }

    @Test fun autoShareUploadFailureReportsButServerRejectionAndSignedOutDoNot() = runTest(UnconfinedTestDispatcher()) {
        auto.on = true
        consent.grant()
        val f = flow()
        backend.shareResult = { throw java.io.IOException("timeout") }
        assertFalse(f.autoShare(target))
        assertEquals(listOf(Triple("upload_failed", "com.example.app", "auto")), backend.rejections)
        backend.shareResult = { throw HuangerError(429, "too many") }
        assertFalse(f.autoShare(target.copy(runId = "r2")))
        assertEquals("upload_limited", backend.rejections.last().first)
        // 服务器拒收:服务器自己记,App 不报
        backend.shareResult = { throw RoutebookRejected("路线里有疑似个人信息，未收", reason = "sensitive") }
        assertFalse(f.autoShare(target.copy(runId = "r3")))
        assertEquals(2, backend.rejections.size)
        // 草稿出异常也报(只报码)
        draftResult = null
        assertFalse(f.autoShare(target.copy(runId = "r4")))
        assertEquals(Triple("route_missing", null, "auto"), backend.rejections.last())
    }

    @Test fun rejectionNotReportedWhenSwitchedOff() = runTest(UnconfinedTestDispatcher()) {
        draftResult = rejected(ShareRejectCode.LabelPersonal)
        consent.revoke(withdrawShared = false)
        val f = flow()
        // 设置里关了路书分享:手动打开只说已关闭,不做草稿也不报
        f.open(target)
        assertTrue(f.sheet.value is ShareSheet.Rejected)
        assertTrue(backend.rejections.isEmpty())
        consent.grant()
        f.open(target.copy(runId = "r2"))
        assertEquals(listOf(Triple("label_personal", "com.android.calendar", "manual")), backend.rejections)
    }

    @Test fun reporterIsSilentAndStopsAfter404() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        draftResult = rejected(ShareRejectCode.SettingWrong)
        backend.rejectionResult = { throw HuangerError(404, "not found") }
        val f = flow()
        f.open(target)
        // 后端没部署:静默,界面照常显示原因
        assertTrue(f.sheet.value is ShareSheet.Rejected)
        assertEquals(1, backend.rejections.size)
        f.open(target.copy(runId = "r2"))
        assertEquals("404 之后本进程不再报", 1, backend.rejections.size)
    }

    @Test fun dismissMarksTurnAndWithdrawUpdatesIt() = runTest(UnconfinedTestDispatcher()) {
        val f = flow()
        f.dismiss("c1", "r1")
        assertEquals(ShareState.DISMISSED, turns.getValue("r1").shareState)
        f.withdraw("c1", "r1", "rs_1")
        assertEquals(listOf("rs_1"), backend.withdrawn)
        assertEquals(ShareState.WITHDRAWN, turns.getValue("r1").shareState)
        assertEquals(ShareEvent.Withdrawn(1), events.last())
    }

    @Test fun withdrawnTurnRequiresFreshPreviewAndExplicitConfirmation() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        val f = flow()
        f.withdraw("c1", "r1", "rs_1")
        draftResult = rejected(ShareRejectCode.LabelPersonal)
        f.open(target)
        assertTrue(f.sheet.value is ShareSheet.Rejected)
        assertTrue(backend.shared.isEmpty())
        draftResult = RouteSharer.DraftResult.Ok(draft().copy(task = "新的脱敏预览"))
        f.open(target)
        assertEquals("新的脱敏预览", (f.sheet.value as ShareSheet.Preview).task)
        assertTrue(backend.shared.isEmpty())
        assertEquals(ShareState.WITHDRAWN, turns.getValue("r1").shareState)
        f.close()
        assertEquals(ShareState.WITHDRAWN, turns.getValue("r1").shareState)
        f.open(target)
        f.confirm()
        assertEquals("新的脱敏预览", backend.shared.single().str("task"))
        assertEquals(listOf("rs_1"), backend.withdrawn)
        assertEquals(ShareState.SHARED, turns.getValue("r1").shareState)
    }

    @Test fun bodyMatchesDraft() {
        val b: JsonObject = RouteShareFlow.body(draft(), null)
        assertFalse("session" in b)
        assertEquals("route-v3", b.str("consent"))
        assertTrue("goal" in b.keys && "tree" in b.keys)
    }

    // ---------- 录制的路书 ----------

    @Test fun recordedPreviewShowsNoAutoShareAndBodyCarriesSource() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        auto.on = true
        val f = flow()
        f.openRecorded(target) { RouteSharer.DraftResult.Ok(draft().copy(source = "recorded")) }
        val p = f.sheet.value as ShareSheet.Preview
        assertTrue(p.recorded)
        // 不给「以后自动分享」
        assertFalse(p.autoShare)
        f.confirm()
        val body = backend.shared.single()
        assertEquals("recorded", body.str("source"))
        val shared = events.filterIsInstance<ShareEvent.Shared>().single()
        assertTrue(shared.recorded)
    }

    @Test fun explainDropsMachineCodeRebateNote() {
        assertNull(ShareResult(rebate = 0.0, rebateNote = "not_enrolled").explain)
        assertNull(ShareResult(rebate = 0.0, rebateNote = "daily_cap_reached").explain)
        assertEquals("比已有路径少两步", ShareResult(reason = " 比已有路径少两步 ", rebateNote = "not_enrolled").explain)
        assertEquals("同一件事 24 小时内只返一次", ShareResult(rebateNote = "同一件事 24 小时内只返一次").explain)
    }

    @Test fun ordinaryShareBodyHasNoSource() = runTest(UnconfinedTestDispatcher()) {
        consent.grant()
        val f = flow()
        f.open(target)
        f.confirm()
        assertFalse("source" in backend.shared.single().keys)
    }

    // ---------- 本机拒绝记在这一轮上(不列进待分享) ----------

    @Test fun manualRejectionIsRecordedOnTheTurnAndClearedWhenADraftIsMade() = runTest(UnconfinedTestDispatcher()) {
        draftResult = RouteSharer.DraftResult.Rejected("隐私无法去除:…", ShareBlock.Personal, null, ShareRejectCode.LabelPersonal)
        val f = flow()
        f.open(target)
        assertTrue(f.sheet.value is ShareSheet.Rejected)
        assertEquals("label_personal", turns.getValue("r1").shareReject)
        // 一时的失败(做草稿出异常)不记
        turns["r2"] = Turn("x", "y", "succeeded", runId = "r2")
        draftResult = RouteSharer.DraftResult.Rejected("boom", code = ShareRejectCode.DraftError)
        f.open(target.copy(runId = "r2"))
        assertNull(turns.getValue("r2").shareReject)
        // 后来做成了草稿:清掉拒绝记录,回到「待分享」
        draftResult = RouteSharer.DraftResult.Ok(draft())
        f.open(target)
        assertTrue(f.sheet.value is ShareSheet.Preview)
        assertNull(turns.getValue("r1").shareReject)
    }

    @Test fun autoShareRecordsRejectionsAndSharesAchievedDrafts() = runTest(UnconfinedTestDispatcher()) {
        auto.on = true
        consent.grant()
        val f = flow()
        draftResult = RouteSharer.DraftResult.Rejected("隐私无法去除", ShareBlock.Personal, null, ShareRejectCode.LabelPersonal)
        assertFalse(f.autoShare(target))
        assertEquals("label_personal", turns.getValue("r1").shareReject)
        // 没达成:不提交,记成未达成目标
        turns["r1"] = turns.getValue("r1").copy(shareReject = null)
        draftResult = RouteSharer.DraftResult.Ok(draft().copy(verdict = GoalVerdict(false, "没办完", "light")))
        assertFalse(f.autoShare(target))
        assertEquals(RouteShareFlow.NOT_ACHIEVED, turns.getValue("r1").shareReject)
        // 达成:照常自动分享
        draftResult = RouteSharer.DraftResult.Ok(draft().copy(task = "把平板的名字改成小明的平板"))
        assertTrue(f.autoShare(target))
        assertEquals(ShareState.SHARED, turns.getValue("r1").shareState)
        assertNull(turns.getValue("r1").shareReject)
        assertEquals("把平板的名字改成小明的平板", backend.shared.last()["task"].toString().trim('"'))
        // 自动分享没开时,方向核对没达成不记
        auto.on = false
        turns["r3"] = Turn("x", "y", "succeeded", runId = "r3")
        f.notAchieved(target.copy(runId = "r3"), "没办完")
        assertNull(turns.getValue("r3").shareReject)
        auto.on = true
        f.notAchieved(target.copy(runId = "r3"), "没办完")
        assertEquals(RouteShareFlow.NOT_ACHIEVED, turns.getValue("r3").shareReject)
    }
}
