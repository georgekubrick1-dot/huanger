package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.guard.Severity
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.record.RunHandle
import ai.xianhuang.agent.record.RunRecordLink
import ai.xianhuang.agent.record.RunStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.core.tool.Verb

class RunTimelineViewModelTest {
    @get:Rule val texts = ChineseTexts()

    @get:Rule val tmp = TemporaryFolder()

    private var clock = 1_760_000_000_000L
    private val store by lazy { RunStore(tmp.root.resolve("files"), { null }, 30, { clock }) { it } }

    private fun run(goal: String, block: RunHandle.() -> Unit): String {
        val h = store.open(goal)
        h.block()
        h.close()
        return h.runId
    }

    private fun ready(runId: String) = RunTimelineViewModel(store, runId).load() as TimelineUi.Ready

    /** 任务还在跑、还没有结束事件时算「进行中」:页面据此每秒重读,跑完就停。 */
    @Test fun anUnfinishedRunOfALiveTaskReadsAsRunning() {
        val h = store.open("打开设置")
        store.append(h.runId, RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000))
        val live = RunTimelineViewModel(store, h.runId, alive = { it == h.runId }).load() as TimelineUi.Ready
        assertTrue("没结束就算在跑", live.header.running)
        store.append(h.runId, RunEvent.TaskEnded(clock + 2_000, "succeeded", "好了"))
        val done = RunTimelineViewModel(store, h.runId, alive = { it == h.runId }).load() as TimelineUi.Ready
        assertFalse("结束之后不再重读", done.header.running)
    }

    /** 没有结束记录、任务也已经不在了(进程被杀、记录没写完):算已结束,不一直按秒重读。 */
    @Test fun anUnfinishedRunWhoseTaskIsGoneIsNotRunning() {
        val h = store.open("打开设置")
        store.append(h.runId, RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000))
        val gone = RunTimelineViewModel(store, h.runId, alive = { false }).load() as TimelineUi.Ready
        assertFalse(gone.header.running)
        val other = RunTimelineViewModel(store, h.runId, alive = { it == "another-run" }).load() as TimelineUi.Ready
        assertFalse("别的任务在跑不算这一次", other.header.running)
    }

    @Test fun usedMemoryAppearsInProcessHeader() {
        val id = run("总结") { event(RunEvent.MemoryUsed(clock, listOf("m1", "m2"))) }
        val ui = RunTimelineViewModel(store, id, resolveMemory = { ids -> ids.map { "记忆 $it" } }).load() as TimelineUi.Ready
        assertEquals(listOf("记忆 m1", "记忆 m2"), ui.header.usedMemory)
    }

    /** 0.6.14:并进这一轮的跟进各段接在同一个运行过程里,步骤接着编号,用时、次数、步数合起来,不另起一页。 */
    @Test fun followupStagesJoinTheSameProcess() {
        val order = run("帮我点个外卖") {
            event(RunEvent.TaskStarted(clock, "帮我点个外卖", "m1"))
            event(RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 100, 10, 0, 900, repliedAtMs = clock + 1_000))
            event(RunEvent.ModelReply(clock + 2_000, 2, "", null, null, 100, 10, 0, 900, repliedAtMs = clock + 2_000))
            event(RunEvent.TaskEnded(clock + 3_000, "succeeded", "下好了"))
        }
        clock += 600_000
        val check = run("查单") {
            event(RunEvent.TaskStarted(clock, "查单", "m1"))
            event(RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 50, 5, 0, 800, repliedAtMs = clock + 1_000))
            event(RunEvent.TaskEnded(clock + 2_000, "succeeded", "{}"))
        }
        val alone = ready(order)
        val ui = RunTimelineViewModel(store, order, stages = { listOf(check, order) }).load() as TimelineUi.Ready
        assertEquals(listOf(1, 2, 3), ui.steps.map { it.step })
        assertEquals(listOf(order, order, check), ui.steps.map { it.recordId })
        assertEquals(clock, ui.steps.last().stageStartedAt)
        assertEquals(null, ui.steps.first().stageStartedAt)
        assertEquals(3, ui.header.modelCalls)
        assertEquals(alone.header.metrics!!.totalMs + 2_000, ui.header.metrics!!.totalMs)
        assertEquals(250L, ui.header.metrics!!.inputTokens)
        assertEquals(listOf(order, check), RunTimelineViewModel(store, order, stages = { listOf(check) }).recordIds())
        // 旧记录:没有跟进时和以前完全一样
        assertEquals(alone, RunTimelineViewModel(store, order, stages = { emptyList() }).load())
    }

    /** 0.7.3.20:代打电话的任务,运行过程页上的号码和对话里一样打码(任务原话、完成标准、晃儿说的话)。 */
    @Test fun phoneNumbersAreMaskedOnThePage() {
        val id = run("给张同学打电话 13800138000") {
            event(RunEvent.TaskStarted(clock, "给张同学打电话 13800138000", "m1"))
            event(RunEvent.Criteria(clock, listOf("已拨打 138 0013 8000"), emptyList()))
            event(RunEvent.ModelReply(clock + 1_000, 1, "这就拨 13800138000", "phone_call_dial", """{"number":"13800138000"}""", 10, 1, 0, 900, repliedAtMs = clock + 1_000))
        }
        val ui = ready(id)
        val shown = listOf(ui.header.goal) + ui.header.criteria + ui.steps.flatMap { listOfNotNull(it.said, it.fullSaid, it.detail, it.fullDetail, it.title) }
        assertTrue(shown.toString(), shown.none { "0013" in it })
        assertTrue(ui.header.goal, "138****8000" in ui.header.goal)
    }

    @Test fun headerCarriesRunMetrics() {
        val id = run("查天气") {
            event(RunEvent.TaskStarted(clock, "查天气", "m1"))
            event(RunEvent.ModelReply(clock + 3_000, 1, "", null, null, 1_000, 100, 0, 2_500, repliedAtMs = clock + 3_000))
            event(RunEvent.TaskEnded(clock + 4_000, "succeeded", "晴"))
        }
        val m = ready(id).header.metrics!!
        assertEquals(id, m.runId)
        assertEquals(4_000L, m.totalMs)
        assertEquals(3_000L, m.firstFeedbackMs)
        assertEquals(1, m.modelCalls)
    }

    @Test fun headerCarriesTheStepLimit() {
        val limited = run("查天气") {
            event(RunEvent.TaskStarted(clock, "查天气", "m1", stepLimit = 60))
            event(RunEvent.TaskEnded(clock + 1_000, "succeeded", "晴"))
        }
        assertEquals(60, ready(limited).header.stepLimit)
        val unlimited = run("看电量") {
            event(RunEvent.TaskStarted(clock, "看电量", "m1"))
            event(RunEvent.TaskEnded(clock + 1_000, "succeeded", "85%"))
        }
        assertNull(ready(unlimited).header.stepLimit)
    }

    /** 步数用完后的收尾那一轮记作第上限加一步:显示用了几步时不算它,不会出现 4 / 3。 */
    @Test fun stepsUsedNeverExceedsTheLimit() {
        val id = run("查快递") {
            event(RunEvent.TaskStarted(clock, "查快递", "m1", stepLimit = 3))
            (1..4).forEach { step -> event(RunEvent.ModelReply(clock + step * 1_000L, step, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + step * 1_000L)) }
            event(RunEvent.TaskEnded(clock + 5_000, "failed", "已达到 3 步上限"))
        }
        assertEquals(3, ready(id).header.stepsUsed)
        val early = run("看电量") {
            event(RunEvent.TaskStarted(clock, "看电量", "m1", stepLimit = 30))
            event(RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000))
            event(RunEvent.ModelReply(clock + 2_000, 2, "85%", null, null, 500, 10, 0, 900, repliedAtMs = clock + 2_000))
            event(RunEvent.TaskEnded(clock + 3_000, "succeeded", "85%"))
        }
        assertEquals(2, ready(early).header.stepsUsed)
    }

    /** 0.6.14 A3x 复测 blk1/blk2:应用访问卡片答完后没执行的那一步(app_access_declined / allowed)不在步骤里单独占一步。 */
    @Test fun blockedAppCardAnswerIsNotShownAsAStep() {
        val id = run("打开京东") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_launch_app", """{"package":"com.jingdong.app.mall"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 1, "phone_launch_app",
                """{"ok":false,"error":"app_access_declined","executed":false,"package":"com.jingdong.app.mall"}""", null, null))
            event(RunEvent.ModelReply(clock, 2, "", "phone_list_apps", "{}", 10, 1, null))
            event(RunEvent.ToolResult(clock, 2, "phone_list_apps", """{"ok":true}""", null, null))
            event(RunEvent.TaskEnded(clock, "not_done", "京东在应用访问里被禁用了"))
        }
        val ui = ready(id)
        assertEquals(listOf(2), ui.steps.map { it.step })
        // 模型调用照算
        assertEquals(2, ui.header.modelCalls)
    }

    @Test fun groupsEventsIntoSteps() {
        val long = "先".repeat(100)
        val id = run("看电量") {
            event(RunEvent.TaskStarted(clock, "看电量", "m1"))
            event(RunEvent.Criteria(clock, listOf("看到电量百分比"), emptyList()))
            event(RunEvent.ModelReply(clock, 1, long, "phone_launch_app", """{"package":"com.android.settings"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 1, "phone_launch_app", """{"ok":true}""", true, null))
            event(RunEvent.ModelReply(clock, 2, "看看", "phone_observe", "{}", 10, 1, null))
            event(RunEvent.ToolResult(clock, 2, "phone_observe", """{"ok":true,"elements":[]}""", null, 1))
            media(1, byteArrayOf(1, 2, 3))
            event(RunEvent.Media(clock, 1, 2, "com.android.settings"))
            event(RunEvent.ModelReply(clock, 3, "", "phone_tap", """{"ref":"@e3"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 3, "phone_tap", """{"ok":true}""", false, null))
            event(RunEvent.ModelReply(clock, 4, "", "phone_tap", """{"ref":"@e9"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 4, "phone_tap", """{"ok":false,"error":"ref_expired","message":"x"}""", null, null))
            clock += 65_000
            event(RunEvent.TaskEnded(clock, "succeeded", "85%"))
        }
        val ui = ready(id)
        assertEquals(listOf(1, 2, 3, 4), ui.steps.map { it.step })
        val (launch, look, tap, stale) = ui.steps
        assertEquals("先".repeat(80) + "…", launch.said)
        assertTrue("展开后能看到截掉的原话", launch.fullSaid.length > 80 && !launch.fullSaid.endsWith("…"))
        assertEquals("打开 App", launch.tool)
        // 说法写「打开应用」;包名不写给人看(手机上查不到名字时用内置知识里的名字,都没有就只写动作词)
        assertTrue(launch.title, launch.title.startsWith("打开应用"))
        assertFalse(launch.title.contains("com.android.settings"))
        assertNull(launch.detail)
        assertEquals("看屏幕", look.title)
        assertEquals("点击按钮", tap.title)
        assertEquals("生效", launch.result)
        assertEquals("看屏幕", look.tool)
        assertEquals(1, look.screenshotId)
        assertTrue(store.screen(id, 1)!!.isFile)
        assertEquals("没变化", tap.result)
        assertEquals("界面已经变了,要重新看屏幕", stale.result)
        assertTrue(stale.failed)
        assertFalse(tap.failed)
        assertNull(launch.screenshotId)

        val h = ui.header
        assertEquals("看电量", h.goal)
        assertEquals(listOf("看到电量百分比"), h.criteria)
        assertEquals("办成了", h.outcome)
        assertEquals("1 分 5 秒", h.duration)
        assertEquals(4, h.modelCalls)
        assertEquals("没有核查", h.verdict)
    }

    /**
     * 0.7.3.3 对话 4e377dfc:工具结果自报 done_verified、界面有变化的一步写「生效」,但写操作账本收尾时把它标成了未确认、
     * 回答末尾说「这一步没能确认」。运行过程按账本的结论写,不和回答打架;账本确认了的、没有账本快照的旧记录照旧。
     */
    @Test fun stepTheLedgerLeftUnconfirmedIsNotShownAsWorked() {
        val id = run("搜湿厕纸") {
            event(RunEvent.TaskStarted(clock, "搜湿厕纸", "m1"))
            event(RunEvent.ModelReply(clock, 1, "", "phone_type_text", """{"text":"湿厕纸","pressEnter":true}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 1, "phone_type_text", """{"ok":true,"status":"done_verified"}""", true, null))
            event(RunEvent.ModelReply(clock, 2, "", "phone_type_text", """{"text":"湿厕纸","pressEnter":true}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 2, "phone_type_text", """{"ok":true,"status":"done_verified"}""", true, null))
            event(RunEvent.ModelReply(clock, 3, "", "phone_tap", """{"ref":"@e3"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 3, "phone_tap", """{"ok":true}""", true, null))
            event(RunEvent.Effects(clock, listOf(
                ai.xianhuang.agent.core.agent.EffectRecord(1, 1, "phone_type_text", "send", "「湿厕纸」", "出现「湿厕纸」", "done_verified",
                    "readback", "德佑湿厕纸", finalRead = true),
                ai.xianhuang.agent.core.agent.EffectRecord(2, 2, "phone_type_text", "send", "「湿厕纸」", "出现「湿厕纸」", "unconfirmed"),
            )))
            event(RunEvent.TaskEnded(clock, "unverified", "搜索结果还在。\n\n(这一步没能确认:发送 「湿厕纸」。)"))
        }
        val (confirmed, unconfirmed, tap) = ready(id).steps
        assertEquals("生效", confirmed.result)
        assertEquals("已执行，没能确认", unconfirmed.result)
        assertFalse(unconfirmed.failed)
        assertEquals("生效", tap.result)
    }

    /** 0.6.16:每一行写「动作词 · 名字」,不露出 biz_route_save、check_results 这类内部名;只调模型没调工具的一步也有说法。 */
    @Test fun everyStepSaysWhatItDidInPlainWords() {
        val id = run("排一条路线") {
            event(RunEvent.ModelReply(clock, 1, "", "skill_read", """{"name":"local-route"}""", 10, 1, null))
            event(RunEvent.Activity(clock, 1, "observe", "skill_read", subject = "本地路线"))
            event(RunEvent.ToolResult(clock, 1, "skill_read", """{"ok":true}""", null, null))
            event(RunEvent.ModelReply(clock, 2, "", "biz_route_save", "{}", 10, 1, null))
            event(RunEvent.ToolResult(clock, 2, "biz_route_save", """{"ok":true}""", null, null))
            event(RunEvent.ModelReply(clock, 3, "", "check_results", "{}", 10, 1, null))
            event(RunEvent.ModelReply(clock, 4, "", "phone_tap", """{"ref":"@e3","snapshotId":"s1"}""", 10, 1, null))
            event(RunEvent.Activity(clock, 4, "act", "phone_tap", "com.sankuai.meituan", "changed", subject = "去结算"))
            event(RunEvent.ToolResult(clock, 4, "phone_tap", """{"ok":true}""", true, null))
        }
        val steps = ready(id).steps
        assertEquals(listOf("使用技能 · 本地路线", "调用工具 · 保存路线", "核对结果", "点击按钮 · 去结算"), steps.map { it.title })
        val all = steps.joinToString { it.title + it.detail + it.activities.joinToString { a -> a.text } }
        for (bad in listOf("biz_", "check_results", "phone_", "local-route", "@e3", "com.sankuai")) assertFalse(bad, all.contains(bad))
    }

    /**
     * 0.6.16 验收:吊顶头部的「N 步」、吊顶里最大的「第 N 步」、运行过程页的「共 N 步」是同一个数。
     * 核对结果那一步没有动作记录、不进吊顶的步骤列表,按行数数会少一步(「11 步」下面列到「第 12 步」)。
     */
    @Test fun ceilingAndTimelineCountTheSameSteps() {
        val acts = mutableListOf<RunEvent.Activity>()
        val id = run("排路线再点杯奶茶") {
            for (step in 1..12) {
                val tool = when (step) { 4 -> "check_results"; 1 -> "skill_read"; in 2..3 -> "biz_route_save"; else -> "phone_tap" }
                event(RunEvent.ModelReply(clock, step, "", tool, "{}", 10, 1, null))
                if (tool != "check_results") {
                    val a = RunEvent.Activity(clock + step, step, "act", tool, "com.sankuai.meituan", "changed", subject = "去结算")
                    acts += a
                    event(a)
                    event(RunEvent.ToolResult(clock, step, tool, """{"ok":true}""", true, null))
                }
            }
        }
        val timeline = ready(id).steps
        val base = Exchange("排路线再点杯奶茶", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = id, activities = acts)
        val ex = base.copy(steps = ChatViewModel.rows(base, ToolLabels(knownTools()), { it }))
        val maxShown = WorkPanel.lines(ex).filterIsInstance<WorkPanel.Line.Step>().maxOf { it.row.step }
        assertEquals(12, timeline.size)
        assertEquals(12, maxShown)
        assertEquals(12, WorkPanel.stepCount(ex))
        assertTrue(WorkPanel.stats(ex, WorkPanel.Mode.Ended)!!.startsWith("12 步"))
        // 在跑时:跟到的最大步号也算上还没出行的那几步
        assertEquals(13, WorkPanel.stepCount(ex.copy(lastStep = 13)))
        assertTrue(WorkPanel.processHead(ex.copy(status = ExchangeStatus.Working, lastStep = 13), WorkPanel.Mode.Live).endsWith("第 13 步"))
    }

    /** 输入那一步两边口径一样:「输入文字 · 搜索框 · 杨枝甘露」;敏感框(活动里没有 input)只写「输入文字 · 框名」。 */
    @Test fun typingReadsTheSameInBothPlaces() {
        val plain = RunEvent.Activity(clock, 1, "act", "phone_type_text", "com.sankuai.meituan", "changed", subject = "搜索框", input = "杨枝甘露")
        val secret = RunEvent.Activity(clock, 2, "act", "phone_type_text", "com.sankuai.meituan", "changed", subject = "支付密码")
        val id = run("点奶茶") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_type_text", """{"ref":"@e4","text":"杨枝甘露"}""", 10, 1, null))
            event(plain)
            event(RunEvent.ToolResult(clock, 1, "phone_type_text", """{"ok":true,"secret":false}""", true, null))
            event(RunEvent.ModelReply(clock, 2, "", "phone_type_text", """{"ref":"@e5","text":"${Redactor.MASK}"}""", 10, 1, null))
            event(secret)
            event(RunEvent.ToolResult(clock, 2, "phone_type_text", """{"ok":true,"secret":true}""", true, null))
        }
        val timeline = ready(id).steps.map { listOfNotNull(it.title, it.detail).joinToString(" · ") }
        val base = Exchange("点奶茶", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = id, activities = listOf(plain, secret))
        val ceiling = ChatViewModel.rows(base, ToolLabels(knownTools()), { it }).map { it.title }
        assertEquals(listOf("输入文字 · 搜索框 · 杨枝甘露", "输入文字 · 支付密码"), timeline)
        assertEquals(timeline, ceiling)
    }

    @Test fun rejectedLightReplyCountsAsCallButNotStep() {
        val id = run("看电量") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_observe", "{}", 10, 1, null, model = "light", role = "light_rejected"))
            event(RunEvent.ModelReply(clock, 1, "", "phone_tap", """{"ref":"@e3"}""", 10, 1, null, model = "main", role = "main"))
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null))
            event(RunEvent.TaskEnded(clock, "succeeded", "85%"))
        }
        val ui = ready(id)
        assertEquals(2, ui.header.modelCalls)
        // 改派掉的 observe 不进步骤:这一步显示的是主模型的 tap
        assertEquals(ToolLabels(knownTools()).label("phone_tap"), ui.steps.single().tool)
    }

    @Test fun stepTimingIncludesModelRetryAndToolWithoutCountingBatchChildrenTwice() {
        val id = run("连续操作") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_observe", "{}", null, null, null,
                latencyMs = 1_200, role = "light_rejected"))
            event(RunEvent.ModelReply(clock, 1, "", "do_steps", "{}", null, null, null,
                latencyMs = 2_300, retryWaitMs = 500))
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null,
                durationMs = 700, source = "batch"))
            event(RunEvent.ToolResult(clock, 1, "phone_type_text", """{"ok":true}""", true, null,
                durationMs = 900, source = "batch"))
            event(RunEvent.ToolResult(clock, 1, "do_steps", """{"ok":true}""", true, null,
                durationMs = 2_000, source = "model"))
        }
        val timing = ready(id).steps.single().timing
        assertEquals(4_000L, timing.modelMs)
        assertEquals(2_000L, timing.toolMs)
        assertEquals(500L, timing.retryMs)
        assertEquals(6_000L, timing.totalMs)
        assertEquals("约 6.0 秒 · 模型 4.0 秒 · 操作 2.0 秒 · 含重试 500 毫秒",
            RunTimelineViewModel.timingLabel(timing))
    }

    /** 每一步写开始的时刻:回复到的时刻减去等模型的时间;同一步多次问模型取最早那次;没有模型记录时按操作倒推。 */
    @Test fun eachStepShowsWhenItStarted() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val t0 = java.time.ZonedDateTime.of(2026, 12, 18, 14, 3, 30, 0, zone).toInstant().toEpochMilli()
        val id = run("开始时刻") {
            // 带调用的回复:执行完才记(atMs 晚 900 毫秒),回复到手的时刻在 repliedAtMs
            event(RunEvent.ModelReply(t0 + 900, 1, "", "phone_tap", "{}", null, null, null, latencyMs = 2_500, retryWaitMs = 500, repliedAtMs = t0))
            event(RunEvent.ToolResult(t0 + 800, 1, "phone_tap", """{"ok":true}""", true, null, durationMs = 700, source = "model"))
            event(RunEvent.ModelReply(t0 + 5_000, 1, "", "phone_tap", "{}", null, null, null, latencyMs = 1_000))
            event(RunEvent.ToolResult(t0 + 61_000, 2, "phone_tap", """{"ok":true}""", true, null, durationMs = 1_000, source = "replay"))
        }
        val steps = ready(id).steps
        assertEquals(t0 - 3_000, steps[0].startedAt)
        assertEquals("14:03:27", RunTimelineViewModel.startClock(steps[0].startedAt!!, zone))
        assertTrue(RunTimelineViewModel.timingLine(steps[0], zone).startsWith("14:03:27 · 约 "))
        assertEquals("14:04:30 · 操作 1.0 秒", RunTimelineViewModel.timingLine(steps[1], zone))
        // 读不到时刻:只写耗时,和以前一样
        assertEquals("耗时未记录", RunTimelineViewModel.timingLine(steps[0].copy(startedAt = null, timing = StepTiming()), zone))
    }

    @Test fun replayTimingAndLegacyMissingTimingAreLabeledHonestly() {
        val replay = run("回放") {
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null,
                durationMs = 850, source = "replay"))
        }
        assertEquals("操作 850 毫秒", RunTimelineViewModel.timingLabel(ready(replay).steps.single().timing))

        val legacy = run("旧记录") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_tap", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null))
        }
        assertEquals("耗时未记录", RunTimelineViewModel.timingLabel(ready(legacy).steps.single().timing))
        assertNull(ready(legacy).steps.single().timing.totalMs)
    }

    @Test fun activitiesMergeReadsAndKeepActionsSeparate() {
        val id = run("查页面并操作") {
            event(RunEvent.ModelReply(clock, 1, "", "do_steps", "{}", 10, 1, null))
            repeat(3) { i ->
                event(RunEvent.Activity(clock, 1, "observe", "web_read_page", "example.com", "completed", listOf(i + 1), callId = "r$i"))
            }
            event(RunEvent.Activity(clock, 1, "act", "web_tap", "example.com", "done", callId = "a1"))
            event(RunEvent.Activity(clock, 1, "act", "web_tap", "example.com", "no_effect", callId = "a2"))
        }
        val rows = ready(id).steps.single().activities
        assertEquals(3, rows.size)
        assertEquals(3, rows[0].count)
        assertEquals(listOf(1, 2, 3), rows[0].obsIds)
        assertEquals(listOf("act", "act"), rows.drop(1).map { it.kind })
    }

    @Test fun showsVerifierAndGuardTags() {
        // 和 AgentLoop 一样用守卫自己的序列化拼结果
        fun withGuard(vararg v: GuardVerdict) =
            JsonObject(mapOf("ok" to JsonPrimitive(true), "guard" to JsonArray(v.map { it.toJson() }))).toString()
        val warn = withGuard(GuardVerdict("no_progress", Severity.Warn, buildJsonObject { put("same", 3) }))
        val stop = withGuard(GuardVerdict("repeating_action", Severity.Stop, buildJsonObject { put("code", "x"); put("n", 3) }))
        // 键的顺序换了也认得
        val reordered = """{"ok":true,"guard":[{"evidence":{"a":1},"severity":"warn","code":"too_many_failures"},{"severity":"warn","code":"brand_new"}]}"""
        val id = run("发消息") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_scroll", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 1, "phone_scroll", warn, false, null))
            event(RunEvent.ModelReply(clock, 2, "", "phone_scroll", "{}", null, null, null))
            // 截短的结果不再是合法 JSON,标签照样认得出
            event(RunEvent.ToolResult(clock, 2, "phone_scroll", RunEvent.clip(stop + " ".repeat(RunEvent.MAX_FIELD)), false, null))
            event(RunEvent.ModelReply(clock, 4, "", "phone_tap", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 4, "phone_tap", reordered, null, null))
            event(RunEvent.ModelReply(clock, 5, "", "phone_tap", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 5, "phone_tap", """{"ok":false,"error":"some_new_code"}""", null, null))
            event(RunEvent.ModelReply(clock, 3, "好了", "finish", """{"answer":"x"}""", null, null, null))
            event(RunEvent.Verifier(clock, "fail", "{}"))
            event(RunEvent.ToolResult(clock, 3, "finish", """{"ok":false,"error":"verification_failed"}""", null, null))
            event(RunEvent.TaskEnded(clock, "failed", "已安全停止"))
        }
        val ui = ready(id)
        assertEquals(listOf(Tag("守卫提醒:画面一直没变化", TagTone.Warn)), ui.steps[0].tags)
        assertEquals(listOf(Tag("守卫停止:同一个操作反复做", TagTone.Bad)), ui.steps[1].tags)
        assertEquals(listOf(Tag("核查没通过", TagTone.Bad)), ui.steps.single { it.step == 3 }.tags)
        val four = ui.steps.single { it.step == 4 }
        assertEquals(listOf(Tag("守卫提醒:连着几次都没按预期变化", TagTone.Warn), Tag("守卫提醒", TagTone.Warn)), four.tags)
        assertEquals("页面没按预期变化", ui.steps.single { it.step == 5 }.result)
        assertTrue(ui.steps.single { it.step == 5 }.failed)
        assertFalse(ui.toString().contains("brand_new") || ui.toString().contains("some_new_code"))
        assertEquals("核查没通过", ui.header.verdict)
        assertEquals("没办成:已安全停止", ui.header.outcome)
    }

    /** 0.7.2.10:确认卡没人答(timed_out)不写成「你没同意」,写「确认超时，没有执行」。 */
    @Test fun confirmationTimeoutIsNotShownAsDeclined() {
        val id = run("删闹钟") {
            event(RunEvent.ModelReply(clock, 1, "", "request_confirmation", "{}", null, null, null))
            event(RunEvent.Confirmation(clock, "delete", "闹钟 07:23", null, null, "timed_out"))
            event(RunEvent.ToolResult(clock, 1, "request_confirmation", """{"ok":false,"error":"confirmation_timed_out"}""", null, null))
            event(RunEvent.TaskEnded(clock, "succeeded", "没有执行"))
        }
        val step = ready(id).steps.single { it.step == 1 }
        assertEquals(listOf(Tag("确认超时，没有执行", TagTone.Warn)), step.tags)
        assertEquals("确认超时，没有执行", step.result)
    }

    @Test fun missingRunSaysWhy() {
        fun gone(id: String, ledger: ai.xianhuang.agent.core.run.RunStore? = null) =
            (RunTimelineViewModel(store, id, ledger = ledger).load() as TimelineUi.Expired).reason
        // 本机一次记录都没有:不是被清理的
        assertEquals(RunRecordLink.Gone.NotOnThisPhone, gone("20250101-000000-abcdef"))
        val kept = run("留着的") { event(RunEvent.TaskEnded(clock, "cancelled", "")) }
        // 比本机现存最早的还早:超过存储上限被清理的,说清楚是存储上限,不说天数
        assertEquals(RunRecordLink.Gone.Expired, gone("20250101-000000-abcdef"))
        val text = (RunTimelineViewModel(store, "20250101-000000-abcdef").load() as TimelineUi.Expired).text
        assertTrue(text, text.contains("存储上限"))
        assertFalse(text, text.contains("天"))
        assertEquals(RunRecordLink.Gone.NotOnThisPhone, gone("../../etc"))
        // 比现存的晚却没有:不在这台手机上
        clock += 1_000
        val id = run("x") { event(RunEvent.TaskEnded(clock, "cancelled", "")) }
        tmp.root.resolve("files/runs/$id").deleteRecursively()
        assertEquals(RunRecordLink.Gone.NotOnThisPhone, gone(id))
        assertTrue(kept.isNotEmpty())
        // 提醒、定时任务通知本来就没有过程
        assertEquals(RunRecordLink.Gone.NoRun, gone("reminder:k1"))
        assertEquals(RunRecordLink.Gone.NoRun, gone("schedule-failed:k1"))
        // 记录开起来之前就中断的
        val ledger = ai.xianhuang.agent.core.run.MemoryRunStore()
        ledger.save(ai.xianhuang.agent.core.run.StoredRun(ai.xianhuang.agent.core.run.RunId("early"), "t", "g",
            ai.xianhuang.agent.core.run.RunPhase.Interrupted))
        assertEquals(RunRecordLink.Gone.BeforeRecord, gone("interrupted:early", ledger))
        assertEquals(RunRecordLink.Gone.NotOnThisPhone, gone("interrupted:unknown", ledger))
    }

    /**
     * 0.7.3.9:旧对话隔了很久又接着说,最早那段的记录超过存储上限被清理了,接着说的那段还在:
     * 照常显示接着说的步骤(画面按它的记录取),最底下说明更早的过程超过存储上限被清理,不整页报「已清理」。
     */
    @Test fun reactivatedConversationShowsTheNewStagesAndSaysTheEarlierOneWasCleared() {
        val first = run("查下周天气") { event(RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 100, 10, 0, 900, repliedAtMs = clock + 1_000)) }
        clock += 10L * 24 * 3600 * 1000
        val again = run("再帮我看看周末") {
            event(RunEvent.TaskStarted(clock, "再帮我看看周末", "m1"))
            event(RunEvent.ModelReply(clock + 1_000, 1, "看一下", "phone_read_screen", "{}", 100, 10, 0, 900, repliedAtMs = clock + 1_000))
            event(RunEvent.ToolResult(clock + 2_000, 1, "phone_read_screen", "{\"ok\":true}", true, 3))
            event(RunEvent.TaskEnded(clock + 3_000, "succeeded", "周末晴"))
        }
        tmp.root.resolve("files/runs/$first").deleteRecursively() // 超过存储上限被清理

        val vm = RunTimelineViewModel(store, first, stages = { listOf(again) })
        val ui = vm.load() as TimelineUi.Ready
        assertEquals(RunRecordLink.Gone.Expired, ui.earlier)
        assertTrue(ui.earlierText!!, ui.earlierText!!.contains("存储上限"))
        assertEquals("再帮我看看周末", ui.header.goal)
        assertFalse(ui.header.running)
        assertEquals(listOf(1), ui.steps.map { it.step })
        assertEquals("画面按接着说那段的记录取", again, ui.steps.single().recordId)
        assertEquals("最早一步下面写「你接着说 · 时刻」", clock, ui.steps.single().stageStartedAt)
        assertTrue(ui.steps.single().stageByUser)
        assertTrue("用量记录按还在的那段取", vm.usageLog().isNotEmpty())

        // 只剩打头那段被清理、后面什么都没有:整页说明原因
        assertTrue(RunTimelineViewModel(store, first, stages = { emptyList() }).load() is TimelineUi.Expired)
        // 打头那段还在:和以前一样,没有说明
        assertNull((RunTimelineViewModel(store, again).load() as TimelineUi.Ready).earlierText)
    }

    /** 0.6.7 以前中断补记的一轮记的是 `interrupted:<账本编号>`:经运行账本找回记录,照样能看中断前的步骤。 */
    @Test fun oldInterruptedTurnOpensItsRecordThroughTheLedger() {
        val id = run("打开设置") { event(RunEvent.ModelReply(clock + 1_000, 1, "看看", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000)) }
        val ledger = ai.xianhuang.agent.core.run.MemoryRunStore()
        ledger.save(ai.xianhuang.agent.core.run.StoredRun(ai.xianhuang.agent.core.run.RunId("u-1"), "t", "打开设置",
            ai.xianhuang.agent.core.run.RunPhase.Interrupted, recordId = id))
        val vm = RunTimelineViewModel(store, "interrupted:u-1", ledger = ledger)
        assertEquals(id, vm.runId)
        assertTrue(vm.load() is TimelineUi.Ready)
    }

    @Test fun maskedFieldsStayMasked() {
        val key = "sk-" + "a".repeat(30)
        val id = run("登录 $key") {
            val args = Redactor.args(Verb.TypeText, """{"ref":"@e2","text":"hunter2"}""", secretField = true)
            event(RunEvent.ModelReply(clock, 1, Redactor.text("我输入密码 $key"), "phone_type_text", args, null, null, null))
            event(RunEvent.ToolResult(clock, 1, "phone_type_text", """{"ok":true,"secret":true}""", true, null))
        }
        val ui = ready(id)
        val all = ui.toString()
        assertFalse(all.contains("hunter2"))
        assertFalse(all.contains(key))
        // 输入那一步不从调用参数里取输入的字(参数不知道是不是密码框),只按活动里记下的普通框内容写
        assertNull(ui.steps.single().detail)
        assertTrue(ui.steps.single().said.contains(Redactor.MASK))
        assertTrue(ui.header.goal.contains(Redactor.MASK))
        assertEquals("没有结束", ui.header.outcome)
    }

    /**
     * 「运行过程」页的「共 N 步」和小结里给用户看的步数([ai.xianhuang.agent.core.record.RunMetrics.displaySteps])是同一个数,
     * 对话里收起那一行用的就是后者;用时也是同一个总时长。
     */
    @Test fun listedStepsEqualTheSummaryStepCount() {
        val id = run("去领福利") {
            event(RunEvent.TaskStarted(clock, "去领福利", "m"))
            for (step in 1..50) {
                event(RunEvent.ModelReply(clock + step * 10_000L, step, "", "phone_tap", "{}", 100, 10, 0, 1_000))
                if (step % 2 == 0) event(RunEvent.Activity(clock + step * 10_000L + 1, step, "observe", "phone_observe", null))
                else event(RunEvent.ToolResult(clock + step * 10_000L + 1, step, "phone_tap", "{\"ok\":true}", true, null, 10, 0))
            }
            event(RunEvent.ModelReply(clock + 520_000L, 51, "领到了", null, null, 100, 10, 0, 1_000))
            event(RunEvent.TaskEnded(clock + 523_400L, "succeeded", "领到了"))
        }
        val ui = ready(id)
        val m = ui.header.metrics!!
        assertEquals(51, ui.steps.size)
        assertEquals(ui.steps.size, m.displaySteps)
        assertEquals(523_400L, m.totalMs)
        val stored = store.metrics.byIds(setOf(id)).getValue(id)
        assertEquals("写盘的小结和页面算的一样", m.displaySteps, stored.displaySteps)
        assertEquals("做了 51 步 · 8 分 43 秒",
            stepsSummary(Exchange("去领福利", emptyList(), ExchangeStatus.Done("领到了", null), live = false, elapsedMs = 18_000L), stored))
    }

    /**
     * 别的设备同步来的记录(只有开始事件,0.6.14 补测 C 组):本机没在跑,不算进行中,结局写「在另一台设备上运行」,注明设备;
     * 那台同步上来结束事件后按结局写。
     */
    @Test fun aRunPulledFromAnotherDeviceIsNeverRunningHere() {
        val h = store.open("看看天气")
        store.append(h.runId, RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000))
        val vm = RunTimelineViewModel(store, h.runId, alive = { true }, elsewhere = { if (it == h.runId) "HONOR X60 GT" else null })
        val pulled = vm.load() as TimelineUi.Ready
        assertFalse("别的设备的不算本机进行中", pulled.header.running)
        assertEquals("在 HONOR X60 GT 上运行", pulled.header.outcome)
        assertEquals("HONOR X60 GT", pulled.header.elsewhere)
        val unknown = RunTimelineViewModel(store, h.runId, alive = { true }, elsewhere = { "" }).load() as TimelineUi.Ready
        assertEquals("在另一台设备上运行", unknown.header.outcome)
        store.append(h.runId, RunEvent.TaskEnded(clock + 2_000, "succeeded", "晴"))
        val ended = vm.load() as TimelineUi.Ready
        assertEquals("同步来的最终状态为准", "做成了".let { ended.header.outcome }, ended.header.outcome)
        assertTrue(ended.header.outcome != "在 HONOR X60 GT 上运行")
    }

    /** 比价有子任务没读到价格(0.6.14 RC1 K12s):过程页写「没办成」,不写「完成」,也不标红。 */
    @Test fun comparisonWithAChildNotDoneReadsAsNotDone() {
        val notDone = """{"ok":false,"parallel":true,"results":[{"package":"com.jingdong.app.mall","status":"not_done","reason":"login"}],"hint":"x"}"""
        assertEquals("没办成", RunTimelineViewModel.resultLabel(notDone, null))
        assertEquals("完成", RunTimelineViewModel.resultLabel("""{"ok":true,"parallel":true,"results":[{"status":"completed"}]}""", null))
        assertEquals("页面没按预期变化", RunTimelineViewModel.resultLabel("""{"ok":false,"error":"phone_unavailable","message":"m"}""", null))
        assertFalse(RunTimelineViewModel.resultFailed(notDone))
        assertEquals("等了一会儿没反应", RunTimelineViewModel.resultLabel("""{"ok":false,"error":"timeout"}""", null))
    }

    /**
     * 0.7.3.4 小米回归(mi-R2-37):应用访问询问卡没人答、过期作废的那一步,和「请你处理」被跳过的那一步,
     * 运行过程页都标成了「页面没按预期变化」。原因不在页面上:卡没被回答、这一步没做,照实写。
     */
    @Test fun unansweredAskCardIsNotBlamedOnThePage() {
        fun askFirst(code: String) =
            """{"ok":false,"error":"$code","executed":false,"kind":"appstep","category":"app_step:com.miui.calculator","subject":"计算器","message":"m"}"""
        assertEquals("卡片没人回答，这一步没做", RunTimelineViewModel.resultLabel(askFirst("ask_first_unconfirmed"), null))
        assertEquals("确认超时，没有执行", RunTimelineViewModel.resultLabel(askFirst("ask_first_expired"), null))
        assertEquals("你没有同意", RunTimelineViewModel.resultLabel(askFirst("ask_first_declined"), null))
        assertEquals("问不到你，这一步没做", RunTimelineViewModel.resultLabel(askFirst("ask_first_unavailable"), null))
        // 没做成照样标红,只是说法换了
        assertTrue(RunTimelineViewModel.resultFailed(askFirst("ask_first_unconfirmed")))
        // 「请你处理」:跳过、等到超时的结果没有 error,只有 reason
        assertEquals("你跳过了，这一步没处理",
            RunTimelineViewModel.resultLabel("""{"ok":false,"reason":"takeover_skipped","skippedByUser":true,"counts_as_failure":false,"note":"n"}""", null))
        assertEquals("等你处理超时，这一步没处理",
            RunTimelineViewModel.resultLabel("""{"ok":false,"reason":"takeover_timeout","counts_as_failure":false,"note":"n"}""", null))
        // 没人在场、没送到你手里的接管
        assertEquals("问不到你，这一步没做",
            RunTimelineViewModel.resultLabel("""{"ok":false,"outcome":"unavailable","error":"takeover_unavailable","reason":"takeover_unavailable","counts_as_failure":false,"note":"n"}""", null))
        // 认不出的码、别的 reason 照旧
        assertEquals("页面没按预期变化", RunTimelineViewModel.resultLabel("""{"ok":false,"reason":"takeover_failed"}""", null))
        assertEquals("页面没按预期变化", RunTimelineViewModel.resultLabel("""{"ok":false,"error":"phone_unavailable"}""", null))
        // 对话页展开的步骤用同一套说法
        assertEquals("卡片没人回答，这一步没做", ChatCopy.failedLabel("ask_first_unconfirmed"))
        assertEquals("你跳过了，这一步没处理", ChatCopy.failedLabel("takeover_skipped"))
        // 英文界面不留中文
        val before = ai.xianhuang.agent.i18n.UiText.source
        ai.xianhuang.agent.i18n.UiText.source = ai.xianhuang.agent.i18n.ResFileTexts.english
        try {
            assertEquals("Card not answered, step not done", RunTimelineViewModel.resultLabel(askFirst("ask_first_unconfirmed"), null))
        } finally {
            ai.xianhuang.agent.i18n.UiText.source = before
        }
    }

    /** 没送到用户手里的接管不标「接管」;真交出去的照旧标。 */
    @Test fun undeliveredTakeoverHasNoTakeoverTag() {
        fun tags(outcome: String) = ready(run("登录") {
            event(RunEvent.ModelReply(clock, 1, "", "hand_to_user", """{"reason":"login","message":"m"}""", 10, 1, null))
            event(RunEvent.Takeover(clock + 1, "login", outcome, 1, 0))
        }).steps.single().tags
        assertEquals(emptyList<Tag>(), tags("unavailable"))
        assertEquals(1, tags("completed").size)
    }

    /**
     * 0.7.3.4 小米回归(mi-R2-37):「请你处理」那一步的标题是「交给你处理 · other」。调用参数里的 reason 是内部原因码:
     * 有说法的换成接管卡那一套(「登录」「付款」……),「other」和认不出的码不写;别的工具的 reason 是一句给人看的话,照旧。
     */
    @Test fun handOverStepNeverShowsTheRawReasonCode() {
        fun line(tool: String, reason: String): String {
            val s = RunTimelineViewModel.steps(listOf(
                RunEvent.ModelReply(clock, 1, "", tool, """{"reason":"$reason","message":"请你在计算器里自己算一下"}""", 10, 1, null),
                RunEvent.ToolResult(clock, 1, tool, """{"ok":false,"reason":"takeover_skipped","skippedByUser":true}""", null, null),
            )).single()
            // 收起和展开(fullDetail)都不带原因码
            assertEquals(s.detail, s.fullDetail)
            // 界面上这一行的拼法:标题 · 细节
            return listOfNotNull(s.title.ifBlank { null }, s.detail).joinToString(" · ")
        }
        fun hand(reason: String) = line("hand_to_user", reason)
        assertEquals("交给你处理", hand("other"))
        assertEquals("交给你处理", hand("manual_review"))
        assertEquals("交给你处理", hand("some_new_code"))
        assertEquals("交给你处理 · 登录", hand("login"))
        assertEquals("交给你处理 · 登录", hand("2fa"))
        assertEquals("交给你处理 · 验证码", hand("captcha"))
        assertEquals("交给你处理 · 风控验证", hand("access_blocked"))
        assertEquals("交给你处理 · 风控验证", hand("risk_control"))
        assertEquals("交给你处理 · 付款", hand("payment"))
        assertEquals("交给你处理 · 需要你决定", hand("decision"))
        assertNull(RunTimelineViewModel.takeoverReasonShown(null))
        assertNull(RunTimelineViewModel.takeoverReasonShown(" "))
        // 别的工具的 reason 不是码,原样留着
        assertTrue(line("handle_obstacle", "屏上弹出了升级提示").endsWith(" · 屏上弹出了升级提示"))
        // 十种语言都用已有的接管原因说法;没有说法的在哪种语言下都不露出码
        val before = ai.xianhuang.agent.i18n.UiText.source
        try {
            ai.xianhuang.agent.i18n.UiText.source = ai.xianhuang.agent.i18n.ResFileTexts.english
            assertEquals("Handed to you", hand("other"))
            assertEquals("Handed to you · Sign-in", hand("login"))
            for (folder in listOf("values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")) {
                ai.xianhuang.agent.i18n.UiText.source = ai.xianhuang.agent.i18n.ResFileTexts(folder, java.util.Locale.ROOT)
                assertFalse(folder, "other" in hand("other"))
                assertFalse(folder, " · " in hand("other"))
                assertFalse(folder, "login" in hand("login"))
                assertTrue(folder, " · " in hand("login"))
            }
        } finally {
            ai.xianhuang.agent.i18n.UiText.source = before
        }
    }

    /** 0.7.3.2 对话 b2c4ef0c(酒店比价):两家比出了结果、一家没读到 → 「部分完成」,不写「没办成」;只有一家有结果仍写「没办成」。 */
    @Test fun comparisonWithTwoResultsIsPartialNotNotDone() {
        val two = """{"ok":false,"parallel":true,"intent":"compare","results":[{"package":"a","status":"completed"},{"package":"b","status":"completed"},{"package":"c","status":"not_done","reason":"login"}]}"""
        assertEquals("部分完成", RunTimelineViewModel.resultLabel(two, null))
        val one = """{"ok":false,"parallel":true,"results":[{"package":"a","status":"completed"},{"package":"c","status":"not_done","reason":"no_price"}]}"""
        assertEquals("没办成", RunTimelineViewModel.resultLabel(one, null))
    }

    /** 没办成的原因按单元截到 40 个:切点落在 emoji 中间时退一格,不以半个代理结尾。 */
    @Test fun aFailureReasonIsNotCutInsideAnEmoji() {
        assertEquals("字".repeat(39) + "…", RunTimelineViewModel.failedWhy("字".repeat(39) + "🎉还有"))
        assertEquals("字".repeat(38) + "🎉", RunTimelineViewModel.failedWhy("字".repeat(38) + "🎉"))
    }
}
