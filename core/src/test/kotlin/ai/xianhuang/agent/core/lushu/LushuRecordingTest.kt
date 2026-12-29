package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 录制路书:状态机、事件过滤、输入不落盘、做成的草稿。 */
class LushuRecordingTest {
    private val pkg = "com.example.rail"
    private val own = "xianhuang.mobile"
    private val display = 7
    private val apps = listOf(pkg to "示例铁路", "com.other" to "别的")
    private val tools = knownTools()

    private fun briefed(): RecordingSession {
        var b = RecordingBrief()
        for (say in listOf("示例铁路", "查到上海的车票", "看到车次列表", "没有")) {
            b = (BriefDialog.answer(b, say, apps) as BriefDialog.Reply.Next).brief
        }
        return RecordingMachine.updateBrief(RecordingSession("abcdef0123456789"), b, 1)
    }

    private fun started(): RecordingSession {
        val ready = RecordingMachine.confirm(briefed(), 2)!!
        return (RecordingMachine.start(ready, accessibilityOn = true, screenShown = true, now = 3) as RecordingMachine.Result.Ok).session
    }

    private fun el(name: String, role: String = "Button", bounds: List<Int> = listOf(0, 0, 100, 100), editable: Boolean = false, rid: String? = null) =
        UiElement("@e1", role, name, 0, 0, bounds, rid, clickable = true, editable = editable, scrollable = false)

    private fun screen(pkg: String?, vararg e: UiElement) = ScreenSnapshot("s", pkg, e.toList(), 1080, 2400)

    // ---------- 目标 ----------

    @Test fun briefAsksEachFieldInTurn() {
        var b = RecordingBrief()
        assertEquals(BriefField.App, b.missing)
        assertTrue(BriefDialog.answer(b, "不存在的App", apps) is BriefDialog.Reply.AppNotFound)
        b = (BriefDialog.answer(b, "铁路", apps) as BriefDialog.Reply.Next).also { assertEquals(BriefField.Goal, it.next) }.brief
        assertEquals(pkg, b.packageName)
        b = (BriefDialog.answer(b, "查票", apps) as BriefDialog.Reply.Next).brief
        assertEquals(BriefField.DoneWhen, b.missing)
        b = (BriefDialog.answer(b, "出现车次列表", apps) as BriefDialog.Reply.Next).brief
        assertEquals(BriefField.Stops, b.missing)
        val r = BriefDialog.answer(b, "提交订单前，付款前", apps) as BriefDialog.Reply.Next
        assertNull(r.next)
        assertEquals(listOf("提交订单前", "付款前"), r.brief.stops)
        assertTrue(r.brief.complete)
    }

    @Test fun sensitiveAnswersAreRefused() {
        val b = (BriefDialog.answer(RecordingBrief(), "示例铁路", apps) as BriefDialog.Reply.Next).brief
        assertEquals(BriefDialog.Reply.Sensitive, BriefDialog.answer(b, "密码是 Abc123456", apps))
    }

    // ---------- 状态机 ----------

    @Test fun cannotStartBeforeGoalConfirmed() {
        val s = briefed()
        val r = RecordingMachine.start(s, accessibilityOn = true, screenShown = true, now = 1)
        assertEquals(RecordingMachine.Result.Refused(StartRefusal.GoalNotConfirmed), r)
        // 没说清就确认不了
        assertNull(RecordingMachine.confirm(RecordingMachine.updateBrief(RecordingSession("x"), RecordingBrief(appLabel = "a"), 1), 2))
    }

    @Test fun startNeedsScreenAndAccessibility() {
        val ready = RecordingMachine.confirm(briefed(), 2)!!
        assertEquals(RecordingMachine.Result.Refused(StartRefusal.NoScreen), RecordingMachine.start(ready, true, false, 3))
        assertEquals(RecordingMachine.Result.Refused(StartRefusal.NoAccessibility), RecordingMachine.start(ready, false, true, 3))
        assertEquals(RecordingPhase.Recording, started().phase)
    }

    @Test fun appLeftOrAccessibilityOffStops() {
        val s = started()
        val lost = RecordingMachine.lost(s, RecordingStop.AppLeft, 5)
        assertEquals(RecordingPhase.Interrupted, lost.phase)
        assertFalse(RecordingMachine.collects(lost))
        val paused = RecordingMachine.pause(s, 4)
        assertEquals(RecordingPhase.Interrupted, RecordingMachine.lost(paused, RecordingStop.AccessibilityOff, 5).phase)
        // 停下之后不能接着录,只能交还收尾
        assertEquals(RecordingMachine.Result.Refused(StartRefusal.WrongPhase), RecordingMachine.resume(lost, true, true, 6))
        assertEquals(RecordingPhase.Finished, RecordingMachine.finish(lost, 7)!!.phase)
        // 暂停后继续要副屏画面还在
        assertEquals(RecordingMachine.Result.Refused(StartRefusal.NoScreen), RecordingMachine.resume(paused, true, false, 6))
    }

    @Test fun pausedEventsAreNotRecorded() {
        val tape = RecordingTape(started(), display, own, tools)
        tape.screen(screen(pkg, el("查询")))
        assertTrue(tape.input(RecordedInput.Tap(display, pkg, 50, 50), 10))
        tape.phase(RecordingMachine.pause(tape.session, 11))
        assertFalse(tape.input(RecordedInput.Tap(display, pkg, 50, 50), 12))
        assertEquals(1, tape.session.steps.size)
        tape.phase((RecordingMachine.resume(tape.session, true, true, 13) as RecordingMachine.Result.Ok).session)
        assertTrue(tape.input(RecordedInput.Back(display, pkg), 14))
        assertEquals(2, tape.session.steps.size)
    }

    @Test fun ownUiAndOtherDisplaysAreFiltered() {
        val tape = RecordingTape(started(), display, own, tools)
        // 主屏上、闲晃自己的包(副屏操作页、左上角「交还」)
        assertFalse(tape.input(RecordedInput.Tap(0, own, 10, 10), 1))
        assertFalse(tape.input(RecordedInput.Tap(display, own, 10, 10), 1))
        assertFalse(tape.input(RecordedInput.Typed(0, pkg, "上海", false, "id/a", emptyList()), 1))
        // 后台屏上开着闲晃自己的页面时也不记
        tape.screen(screen(own, el("暂停")))
        assertTrue(tape.session.steps.isEmpty())
    }

    // ---------- 脱敏 ----------

    @Test fun typedTextNeverPersisted() {
        val tape = RecordingTape(started(), display, own, tools)
        val field = el("出发地", role = "EditText", bounds = listOf(0, 100, 999, 160), editable = true, rid = "$pkg:id/from")
        tape.screen(screen(pkg, field, el("查询")))
        tape.input(RecordedInput.Typed(display, pkg, "杭", false, "$pkg:id/from", field.bounds), 1)
        tape.input(RecordedInput.Typed(display, pkg, "杭州", false, "$pkg:id/from", field.bounds), 2)
        assertEquals(1, tape.session.steps.size)
        assertEquals(listOf("杭州"), tape.typedValues)
        tape.screen(screen(pkg, field.copy(name = "杭州"), el("杭州东")))
        val disk = RecordingCodec.encode(tape.session)
        assertFalse("杭州" in disk)
        assertEquals("{1}", Json.parseToJsonElement(tape.session.steps[0].argsJson).jsonObject["text"]!!.jsonPrimitive.content)
        // 读回来也一样
        assertEquals(tape.session, RecordingCodec.decode(disk))
    }

    @Test fun searchHintIsNotKeptAsStepName() {
        val tape = RecordingTape(started(), display, own, tools)
        // 搜索框里轮播的推荐词(提示语):有资源 ID 时不当步骤名
        val search = el("武汉站", role = "EditText", bounds = listOf(0, 100, 999, 160), editable = true, rid = "$pkg:id/search").copy(hint = true)
        tape.screen(screen(pkg, search))
        tape.input(RecordedInput.Tap(display, pkg, 500, 130), 1)
        assertEquals("", tape.session.steps[0].target!!.name)
        assertEquals("$pkg:id/search", tape.session.steps[0].target!!.resourceId)
        // 认不出框(没有资源 ID)的,提示语照旧留着当唯一线索
        val bare = search.copy(resourceId = null)
        tape.screen(screen(pkg, bare))
        tape.input(RecordedInput.Tap(display, pkg, 500, 130), 2)
        assertEquals("武汉站", tape.session.steps[1].target!!.name)
    }

    @Test fun passwordInputSpoilsTheRecording() {
        val tape = RecordingTape(started(), display, own, tools)
        tape.input(RecordedInput.Typed(display, pkg, "hunter22", true, "id/pwd", emptyList()), 1)
        assertTrue(tape.session.secretInput)
        assertEquals(listOf(""), tape.typedValues)
        assertFalse("hunter22" in RecordingCodec.encode(tape.session))
        val done = RecordingMachine.finish(tape.session, 2)!!
        assertEquals(RecordedLushu.Built.Rejected(RecordedLushu.Why.SecretInput), RecordedLushu.build(done, tape.typedValues, 3))
    }

    @Test fun tappingPayButtonSpoilsTheRecording() {
        val tape = RecordingTape(started(), display, own, tools)
        tape.input(RecordedInput.Launch(display, pkg), 1)
        tape.screen(screen(pkg, el("提交订单")))
        tape.input(RecordedInput.Tap(display, pkg, 50, 50), 2)
        tape.screen(screen(pkg, el("确认支付")))
        tape.input(RecordedInput.Tap(display, pkg, 50, 50), 3)
        tape.screen(screen(pkg, el("支付成功")))
        val done = RecordingMachine.finish(tape.session, 4)!!
        assertEquals(RecordedLushu.Built.Rejected(RecordedLushu.Why.Payment), RecordedLushu.build(done, tape.typedValues, 5))
    }

    @Test fun flippedSettingSwitchIsRecordedForTheJudge() {
        val tape = RecordingTape(started(), display, own, tools)
        val sys = "com.android.settings"
        tape.input(RecordedInput.Launch(display, sys), 1)
        val row = el("限制广告追踪", role = "LinearLayout", bounds = listOf(0, 300, 999, 380))
        fun page(on: Boolean) = screen(sys, row,
            UiElement("@e2", "Switch", "", 0, 0, listOf(820, 310, 980, 370), null, clickable = true, editable = false, scrollable = false,
                states = if (on) setOf(ai.xianhuang.agent.core.uistate.UiStates.CHECKED) else emptySet()))
        tape.screen(page(false))
        tape.input(RecordedInput.Tap(display, sys, 500, 340), 2)
        tape.screen(page(true))
        assertEquals(listOf(ai.xianhuang.agent.core.action.SettingChange("限制广告追踪", sys, before = false, after = true)), tape.session.settings)
        val done = RecordingMachine.finish(tape.session, 3)!!
        assertEquals(listOf("「限制广告追踪」: off -> on"), RecordedLushu.evidence(done, tape.typedValues, page(true)).settings)
    }

    // ---------- 草稿 ----------

    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    @Test fun recordedDraftIsDeidentifiedAndTagged() = runTest {
        val tape = RecordingTape(started(), display, own, tools)
        tape.input(RecordedInput.Launch(display, pkg), 1)
        val home = screen(pkg, el("车票预订"), el("到达地", rid = "$pkg:id/to"), el("查询", rid = "$pkg:id/query"))
        tape.screen(home)
        tape.input(RecordedInput.Tap(display, pkg, 50, 50), 2)
        val field = el("搜索城市", role = "EditText", bounds = listOf(0, 100, 999, 160), editable = true, rid = "$pkg:id/search")
        tape.screen(screen(pkg, field, el("选择城市")))
        tape.input(RecordedInput.Typed(display, pkg, "上海", false, "$pkg:id/search", field.bounds), 3)
        tape.screen(screen(pkg, field.copy(name = "上海"), el("上海虹桥")))
        tape.input(RecordedInput.Swipe(display, pkg, "down"), 4)
        tape.input(RecordedInput.LongPress(display, pkg), 5)
        tape.screen(screen(pkg, el("上海虹桥"), el("查询", rid = "$pkg:id/query")))
        tape.input(RecordedInput.Tap(display, pkg, 50, 50), 6)
        val done = RecordingMachine.finish(tape.session, 7)!!
        assertEquals(1, done.skipped)
        val built = RecordedLushu.build(done, tape.typedValues, 8) as RecordedLushu.Built.Ok
        assertEquals("查到上海的车票（{1}）", built.route.template)
        assertEquals(5, built.route.steps.size)
        val last = screen(pkg, el("G1次"), el("二等座"), field.copy(name = "上海"))
        val evidence = RecordedLushu.evidence(done, tape.typedValues, last)
        assertTrue(evidence.lastScreen.none { "上海" in it })
        val m = FakeModel(text("""{"stage":"lookup","achieved":true,"reason":"列出了车次"}"""))
        val r = RecordedLushu.draft(LushuSharer(m), built, evidence) as LushuSharer.DraftResult.Ok
        assertTrue(r.draft.recorded)
        assertTrue(r.verdict.achieved)
        val body = LushuDraft.encode(r.draft.body("sess"))
        val o = Json.parseToJsonElement(body).jsonObject
        assertEquals(LushuRules.CONSENT, o["consent"]!!.jsonPrimitive.content)
        assertEquals("recorded", o["source"]!!.jsonPrimitive.content)
    }

    @Test fun longPressIsRecordedAsHoldTap() {
        // 0732 G2:示范里长按闹钟进多选,以前只数一下(skipped),路线里没有这一步
        val tape = RecordingTape(started(), display, own, tools)
        tape.input(RecordedInput.Launch(display, pkg), 1)
        tape.screen(screen(pkg, el("07:30 起床", bounds = listOf(0, 0, 999, 100))))
        tape.input(RecordedInput.LongPress(display, pkg, 50, 50), 2)
        val step = tape.session.steps.last()
        assertEquals(0, tape.session.skipped)
        assertTrue(step.argsJson, "\"holdMs\":800" in step.argsJson)
        assertEquals("长按", LushuDraft.previewStep(step).action)
        // 反例:没有位置的旧调用方照旧只数一下;普通点按不带 holdMs
        tape.input(RecordedInput.LongPress(display, pkg), 3)
        assertEquals(1, tape.session.skipped)
        tape.input(RecordedInput.Tap(display, pkg, 50, 50), 4)
        assertFalse(tape.session.steps.last().argsJson.contains("holdMs"))
    }

    @Test fun ordinaryShareHasNoSourceKey() {
        val d = ShareDraft("在示例 App 查车票", DraftTree(listOf(pkg), emptyMap(), emptyList()), emptyList())
        assertFalse("source" in Json.parseToJsonElement(LushuDraft.encode(d.body())).jsonObject.keys)
        assertFalse(d.recorded)
    }

    @Test fun noUiStepOrNotFinishedIsRejected() {
        val tape = RecordingTape(started(), display, own, tools)
        tape.input(RecordedInput.Back(display, pkg), 1)
        assertEquals(RecordedLushu.Built.Rejected(RecordedLushu.Why.NotFinished), RecordedLushu.build(tape.session, emptyList(), 2))
        assertEquals(RecordedLushu.Built.Rejected(RecordedLushu.Why.NoUiStep), RecordedLushu.build(RecordingMachine.finish(tape.session, 2)!!, emptyList(), 3))
    }

    /** 录制路书和办成后分享同一口径:打开 App 不算,最后一次点击、输入之后的滑动、返回(回看)不算。 */
    @Test fun recordingCountsOnlyUiSteps() {
        val tape = RecordingTape(started(), display, own, tools)
        tape.input(RecordedInput.Launch(display, pkg), 1)
        tape.screen(screen(pkg, el("车票预订")))
        tape.input(RecordedInput.Tap(display, pkg, 50, 50), 2)
        tape.screen(screen(pkg, el("查询")))
        tape.input(RecordedInput.Tap(display, pkg, 50, 50), 3)
        tape.input(RecordedInput.Swipe(display, pkg, "down"), 4)
        tape.input(RecordedInput.Back(display, pkg), 5)
        val done = RecordingMachine.finish(tape.session, 6)!!
        // 原始 5 步,界面步数 2;0.7.3.9 起不设步数门槛,两步也生成路书
        assertEquals(5, done.steps.size)
        assertEquals(2, UiSteps.count(done.steps))
        assertTrue(RecordedLushu.build(done, tape.typedValues, 7) is RecordedLushu.Built.Ok)
    }

    @Test fun gestureClassification() {
        assertEquals(RecordingTape.Gesture.Tap, RecordingTape.gesture(0.5f, 0.5f, 0.505f, 0.5f, 100))
        assertEquals(RecordingTape.Gesture.LongPress, RecordingTape.gesture(0.5f, 0.5f, 0.5f, 0.5f, 800))
        assertEquals(RecordingTape.Gesture.Swipe("down"), RecordingTape.gesture(0.5f, 0.8f, 0.5f, 0.2f, 300))
        assertEquals(RecordingTape.Gesture.Swipe("right"), RecordingTape.gesture(0.8f, 0.5f, 0.2f, 0.5f, 300))
    }

    @Test fun skillDraftOnlyWithStops() {
        val b = briefed().brief
        assertNull(RecordedSkill.draft(b, "abc", 1) { false })
        val withStops = b.copy(stops = listOf("提交订单前"), stopsAsked = true)
        val s = assertNotNull(RecordedSkill.draft(withStops, "abcdef01", 1) { false }).let { RecordedSkill.draft(withStops, "abcdef01", 1) { false }!! }
        assertEquals(ai.xianhuang.agent.core.skills.SkillStatus.pending, s.status)
        assertTrue("提交订单前" in s.markdown)
        assertNull(ai.xianhuang.agent.core.skills.SkillDrafter.validate(s.markdown, ai.xianhuang.agent.core.assembly.knownToolNames(), null))
    }
}
