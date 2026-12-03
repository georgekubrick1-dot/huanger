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
        assertEquals("出错:界面已经变了,要重新看屏幕", stale.result)
        assertNull(launch.screenshotId)

        val h = ui.header
        assertEquals("看电量", h.goal)
        assertEquals(listOf("看到电量百分比"), h.criteria)
        assertEquals("办成了", h.outcome)
        assertEquals("1 分 5 秒", h.duration)
        assertEquals(4, h.modelCalls)
        assertEquals("没有核查", h.verdict)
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
        assertEquals(listOf(Tag("守卫提醒:操作连续失败", TagTone.Warn), Tag("守卫提醒", TagTone.Warn)), four.tags)
        assertEquals("出错了", ui.steps.single { it.step == 5 }.result)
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
        assertEquals("出错:确认超时，没有执行", step.result)
    }

    @Test fun missingRunSaysWhy() {
        val now = { clock }
        fun gone(id: String, ledger: ai.xianhuang.agent.core.run.RunStore? = null) =
            (RunTimelineViewModel(store, id, ledger = ledger, now = now).load() as TimelineUi.Expired).reason
        // 远早于保留期的记录:说清楚保留几天、已清理
        assertEquals(RunRecordLink.Gone.Expired, gone("20250101-000000-abcdef"))
        assertTrue((RunTimelineViewModel(store, "20250101-000000-abcdef", now = now).load() as TimelineUi.Expired).text.contains("7 天"))
        assertEquals(RunRecordLink.Gone.NotOnThisPhone, gone("../../etc"))
        // 保留期内却没有:不在这台手机上
        val id = run("x") { event(RunEvent.TaskEnded(clock, "cancelled", "")) }
        tmp.root.resolve("files/runs/$id").deleteRecursively()
        assertEquals(RunRecordLink.Gone.NotOnThisPhone, gone(id))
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

    /** 比价有子任务没读到价格(0.6.14 RC1 K12s):过程页写「没办成」,不写「完成」也不写「出错」。 */
    @Test fun comparisonWithAChildNotDoneReadsAsNotDone() {
        val notDone = """{"ok":false,"parallel":true,"results":[{"package":"com.jingdong.app.mall","status":"not_done","reason":"login"}],"hint":"x"}"""
        assertEquals("没办成", RunTimelineViewModel.resultLabel(notDone, null))
        assertEquals("完成", RunTimelineViewModel.resultLabel("""{"ok":true,"parallel":true,"results":[{"status":"completed"}]}""", null))
        assertEquals("出错了", RunTimelineViewModel.resultLabel("""{"ok":false,"error":"phone_unavailable","message":"m"}""", null))
    }
}
