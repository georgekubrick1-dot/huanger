package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryPersistence
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.cap.sandbox.FakeSandbox
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenCheck
import ai.xianhuang.agent.core.uistate.ScreenDiagnosis
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenState
import ai.xianhuang.agent.core.uistate.Verification
import ai.xianhuang.agent.core.testing.PromptSurface
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.guard.Severity
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.assembly.toolDispatcher

/**
 * 工具与主循环给模型的反馈文字(提示、错误说明、提醒):按典型情形逐条触发,原样写进金样。
 * 情形按行为描述,不依赖这些字放在哪个文件里。
 */
private fun JsonPrimitiveOf(s: String) = kotlinx.serialization.json.JsonPrimitive(s)

internal object PromptSurfaceFeedback {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c1", name, args)

    /** 各错误码经一次失败的点击转成的说明(端口报什么码,模型就看到对应的说明)。 */
    private val FAILURE_CODES = listOf(
        "app_in_use_by_user", "app_in_use_by_other_task", "app_not_found", "no_focus", "not_editable", "no_app_open", "no_history",
        "tab_crashed", "obscured", "keyboard_covered", "offscreen", "key_not_allowed", "no_tab_open", "handed_over", "site_mode_unavailable",
        "downloads_unavailable", "devtools_unavailable", "input_uncertain", "not_a_select", "no_such_option", "option_disabled",
        "select_disabled", "select_not_applied", "web_surface_inactive", "upload_not_opened", "upload_unavailable", "focus_moved",
        "link_unresolved", "invalid_link", "phone_unavailable", "ref_expired", "keep_open_unavailable", "users_page", "some_new_code", "Not A Code!",
    )

    private class Checked(private val c: ScreenCheck?, private val base: FakeScreen = FakeScreen()) : ScreenPort by base {
        override suspend fun checkScreen() = c
    }

    suspend fun tools(): String {
        val out = mutableListOf<Pair<String, String>>()
        suspend fun add(label: String, d: ToolDispatcher, name: String, args: String = "{}") {
            out += label to d.execute(call(name, args)).content.toString()
        }
        val phone = toolDispatcher(FakeScreen())
        add("unknown tool", phone, "phone_fly")
        add("invalid: unknown argument", phone, "phone_tap", """{"x":1,"y":1,"bogus":1}""")
        add("invalid: unknown argument (no refs)", phone, "phone_launch_app", """{"package":"com.x","bogus":1}""")
        add("invalid: not json", phone, "phone_tap", "{")
        add("invalid: not an object", phone, "phone_tap", "[]")
        add("invalid: required", phone, "phone_type_text", "{}")
        add("invalid: located ref elsewhere", phone, "phone_type_text", """{"text":"a","ref":"@v1","snapshotId":"s"}""")
        add("finish without evidence", phone, "finish", """{"answer":"done"}""")
        add("pay via confirmation", phone, "request_confirmation", """{"action":"pay","target":"x","content":"y","app":"com.x"}""")
        add("order without amount", phone, "request_confirmation", """{"action":"order","target":"x","content":"y","app":"com.x"}""")
        for (k in listOf("popup", "login", "captcha", "access_blocked", "payment")) add("barrier $k", phone, "handle_obstacle", """{"kind":"$k"}""")
        add("recall unknown", phone, "view_past_screens", """{"ids":[99]}""")
        add("phone_open_link not listed", toolDispatcher(FakeScreen(), deepLinks = true), "phone_open_link", """{"uri":"https://a.example.com/x","package":"com.x"}""")
        add("phone_launch_app bad package", phone, "phone_launch_app", """{"package":"nope"}""")

        for (code in FAILURE_CODES) {
            val s = FakeScreen().apply { result = ActionResult.Failed(code) }
            add("tap failed $code", toolDispatcher(s), "phone_tap", """{"x":1,"y":1}""")
        }
        add("tap failed with port hint", toolDispatcher(FakeScreen().apply { result = ActionResult.Failed("obscured", "盖住它的是登录弹窗") }), "phone_tap", """{"x":1,"y":1}""")
        add("tap unchanged", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = false) }), "phone_tap", """{"x":1,"y":1}""")
        add("back unchanged", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = false) }), "phone_back")
        add("scroll unchanged", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = false, appSwitched = "com.y") }), "phone_scroll", """{"direction":"down"}""")
        add("tap switched app", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = true, appSwitched = "com.y") }), "phone_tap", """{"x":1,"y":1}""")
        add("tap switched by target", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = true, appSwitched = "com.y", switchedByTarget = true) }), "phone_tap", """{"x":1,"y":1}""")
        add("tap not settled", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = true, settled = false) }), "phone_tap", """{"x":1,"y":1}""")
        add("type mismatch", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MISMATCH) }), "phone_type_text", """{"text":"a"}""")
        add("type readback mismatch", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MISMATCH, readback = "other") }), "phone_type_text", """{"text":"a"}""")
        add("type residual draft", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MISMATCH, readback = "old draft a", residualDraft = true) }), "phone_type_text", """{"text":"a"}""")
        add("type unknown + enter", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.UNKNOWN) }), "phone_type_text", """{"text":"a","pressEnter":true}""")
        add("type switched + enter", toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(verification = Verification.MATCH, appSwitched = "com.y") }), "phone_type_text", """{"text":"a","pressEnter":true}""")
        add("double tap", phone, "phone_tap", """{"x":1,"y":1,"clicks":2}""")

        val shot = toolDispatcher(FakeScreen())
        shot.execute(call("phone_observe"))
        add("screenshotId as snapshotId", shot, "phone_tap", """{"ref":"@e1","snapshotId":"1"}""")

        for ((label, c) in listOf(
            "blank" to ScreenCheck(ScreenState.BLANK, "com.x", false),
            "blank no window" to ScreenCheck(ScreenState.BLANK, null, false, cause = ScreenDiagnosis.NO_WINDOW),
            "loading" to ScreenCheck(ScreenState.LOADING, "com.x", false),
            "protected" to ScreenCheck(ScreenState.PROTECTED, "com.x", false),
            "capture unavailable" to ScreenCheck(ScreenState.CAPTURE_UNAVAILABLE, "com.x", true, takeoverReason = ScreenDiagnosis.DISPLAY_CAPTURE),
            "needs human" to ScreenCheck(ScreenState.NEEDS_HUMAN, "com.x", true, takeoverReason = "login"),
            "unsupported browser" to ScreenCheck(ScreenState.NORMAL, "com.x", false, takeoverReason = ScreenDiagnosis.UNSUPPORTED_BROWSER),
        )) add("phone_diagnose $label", toolDispatcher(Checked(c)), "phone_diagnose")

        val web = FakeWebPort()
        val onWeb = toolDispatcher(FakeScreen(), web = web, workspacePath = { ai.xianhuang.agent.core.workspace.WorkspacePathCheck.NotFound })
        add("interact on phone", onWeb, "web_interact", """{"action":"key","key":"Enter"}""")
        add("script on phone", onWeb, "web_script", """{"code":"return 1"}""")
        add("navigate", onWeb, "web_navigate", """{"url":"https://shop.example.com/"}""")
        add("tabs switch unknown", onWeb, "web_tabs", """{"action":"switch","tabId":"zz"}""")
        add("capture without devtools", onWeb, "web_capture")
        add("wait without devtools", onWeb, "web_wait_for", """{"condition":"network_idle"}""")
        web.devtools = true
        web.waitOutcome = ai.xianhuang.agent.core.cap.web.WaitOutcome(false, 5000, web.url)
        add("wait not met", onWeb, "web_wait_for", """{"condition":"text_present","value":"x"}""")
        add("capture unknown id", onWeb, "web_capture", """{"id":"r9"}""")
        add("upload outside", onWeb, "web_upload", """{"ref":"@e1","snapshotId":"w1","paths":["/sdcard/a.jpg"]}""")
        add("upload missing", onWeb, "web_upload", """{"ref":"@e1","snapshotId":"w1","paths":["/workspace/a.jpg"]}""")
        add("downloads", onWeb, "web_downloads")
        web.crash = true
        add("read page crashed", onWeb, "web_read_page")
        web.crash = false
        web.handedOver = true
        add("read page handed over", onWeb, "web_read_page")
        web.handedOver = false
        web.downloadsAvailable = false
        add("downloads unavailable", onWeb, "web_downloads")

        val mem = MemoryStore(object : MemoryPersistence {
            override fun load(): List<MemoryItem> = emptyList()
            override fun save(items: List<MemoryItem>) {}
        }, clock = { 1L }, ids = { "m" })
        val withMem = toolDispatcher(FakeScreen(), memory = mem, utterances = UserUtterances().apply { add("帮我看看订单") })
        add("memory quote not from user", withMem, "memory_save", """{"kind":"fact","content":"x","quote":"别的话"}""")
        val withSkills = toolDispatcher(FakeScreen(), skills = ai.xianhuang.agent.core.knowledge.GuideCatalog.loadBundled(), utterances = UserUtterances().apply { add("帮我建一个技能") },
            personalSkills = ai.xianhuang.agent.core.skills.InMemoryPersonalSkills())
        add("skill save missing section", withSkills, "skill_save",
            """{"markdown":"---\nname: order-coffee\ndisplay: 点咖啡\ndescription: 点咖啡时用\n---\n## 入口\n打开 App","quote":"帮我建一个技能"}""")

        val withHistory = toolDispatcher(FakeScreen(), runSpec = ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("t"), "t", "thread",
            priorTurns = listOf(Turn("之前", "好", "succeeded", runId = "r1"))), runRecords = object : ai.xianhuang.agent.core.record.RunRecords {
                override suspend fun summary(runId: String): ai.xianhuang.agent.core.record.RunSummary? = null
                override suspend fun events(runId: String) = emptyList<ai.xianhuang.agent.core.record.RunEvent>()
            })
        add("history turn not found", withHistory, "history_read", """{"turn":5}""")
        add("history not recorded", withHistory, "history_read", """{"turn":1}""")

        val notReady = toolDispatcher(FakeScreen(), sandbox = FakeSandbox(SandboxStatus.NotInstalled), workspace = { "w" })
        add("sandbox not ready", notReady, "run_command", """{"command":"ls"}""")

        out += "read refuses a write" to phone.executeRead(call("phone_tap", """{"x":1,"y":1}""")).content.toString()
        return PromptSurface.entries(out)
    }

    /**
     * 主循环的提醒、说明、来源标签:经主循环和它的策略里用它们的那些名字取(私有的按名字反射调),
     * 证明每处用的是对的那条、填法对。带参数的照典型参数调。
     */
    fun loop(): String {
        fun fileCall(cls: String, name: String, vararg args: Any): String {
            val m = Class.forName("ai.xianhuang.agent.core.agent.$cls").declaredMethods.first { it.name == name }.apply { isAccessible = true }
            return m.invoke(null, *args) as String
        }
        val empty = TurnPolicy.afterEmpty(already = false, truncated = false)!!
        val truncated = TurnPolicy.afterEmpty(already = false, truncated = true)!!
        val unconfirmed = TurnPolicy.unconfirmed(listOf("¥89", "「已发送」"))
        val language = TurnPolicy.language(ReplyLanguage.Mismatch(ReplyLanguage.CHINESE, ReplyLanguage.Family("Latin script")))
        val languageAsked = TurnPolicy.language(ReplyLanguage.Mismatch(ReplyLanguage.CHINESE, ReplyLanguage.Family("English"), asked = true))
        val leaked = TurnPolicy.leakedToolCall("ask_user")
        val progress = TurnPolicy.beforeStep(TurnSnapshot(11, 20))!!
        val final = TurnPolicy.finalTurn()
        val completed = TurnPolicy.closeout(Closeout.Completed)
        val noNewData = TurnPolicy.closeout(Closeout.NoNewData, "已收集 · 12 · 2026-10-31")
        val stuck = GuardVerdict("no_progress", Severity.Warn, JsonObject(emptyMap()))
        val giveUp = StuckAdvice.next(StuckState(warnings = 1), StuckInput(listOf(stuck), null, null)).second!!
        val typedAgain = StuckAdvice.next(StuckState(typed = mapOf("null\u0000外卖" to 2)), StuckInput(listOf(stuck), "外卖", null)).second!!
        val items = listOf(
            "empty_reply" to empty.text,
            "truncated_reply" to truncated.text,
            "unconfirmed_nudge" to unconfirmed.text,
            "language_nudge" to language.text,
            "language_asked_nudge" to languageAsked.text,
            "raw_output_nudge" to TurnPolicy.rawOutput().text,
            "reminder_reply_nudge" to ai.xianhuang.agent.core.prompt.Feedback["reminder_reply_nudge"],
            "reminder_reply_source" to ai.xianhuang.agent.core.prompt.Feedback["reminder_reply_source"],
            "remember_source" to ai.xianhuang.agent.core.prompt.Feedback["remember_source"],
            "remember_nudge" to ai.xianhuang.agent.core.prompt.Feedback["remember_nudge"],
            "steer_report_nudge" to ai.xianhuang.agent.core.prompt.Feedback.format("steer_report_nudge", "items" to "「再查一下明天上海的天气，结果也告诉我」"),
            "remember_not_saved" to ai.xianhuang.agent.core.prompt.Feedback["remember_not_saved"],
            "remember_memory_off" to ai.xianhuang.agent.core.prompt.Feedback["remember_memory_off"],
            "leaked_call_nudge" to leaked.text,
            "announced_call_nudge" to TurnPolicy.announcedToolCall("我再点一下").text,
            "answer_or_failure" to ANSWER_OR_FAILURE,
            "give_up_advice" to giveUp,
            "repeated_input_advice" to typedAgain,
            "progress_check" to progress.text,
            "final_turn" to final.text,
            "completed_closeout" to completed.text,
            "no_new_data_closeout" to noNewData.text,
            "budget_closeout" to TurnPolicy.closeout(Closeout.Budget, "已看 · 30 条 · 2026-10-09").text,
            "user_absent_closeout" to TurnPolicy.closeout(Closeout.UserAbsent).text,
            "hard_limit_closeout" to TurnPolicy.closeout(Closeout.HardLimit).text,
            "token_limit_closeout" to TurnPolicy.closeout(Closeout.TokenLimit).text,
            "guard_closeout" to TurnPolicy.closeout(Closeout.Guard, why = "已安全停止(no_progress):操作多次后画面一直没有变化。").text,
            "host_limit_closeout" to TurnPolicy.closeout(Closeout.HostLimit, why = "no progress on the same step for 5 minutes").text,
            "closeout_source" to completed.source,
            "screenshot_note" to NoticePolicy.imageNote(Verb.Screenshot, offScreen = false),
            "file_image_note" to NoticePolicy.imageNote(Verb.ReadFile, offScreen = true),
            "action_frame_note" to NoticePolicy.imageNote(Verb.Tap, offScreen = false),
            "batch_view_note" to fileCall("AgentLoopKt", "batchViewNote", ""),
            "recalled_note" to NoticePolicy.imageNote(Verb.ViewPastScreens, offScreen = false),
            "nudge_source" to empty.source,
            "unconfirmed_source" to unconfirmed.source,
            "language_source" to language.source,
            "leaked_call_source" to leaked.source,
            "progress_source" to progress.source,
            "final_source" to final.source,
            "replay_source" to fileCall("RouteReplayKt", "getREPLAY_SOURCE"),
            "lushu_reference" to ai.xianhuang.agent.core.lushu.ReferencePick(
                ai.xianhuang.agent.core.lushu.ReferenceBook("b", "在携程订{1}到{2}的火车票", 2, listOf("ctrip.android.view"),
                    kotlinx.serialization.json.JsonArray(listOf("打开携程", "点「火车票」", "在出发地输入 {1}", "在到达地输入 {2}").map(::JsonPrimitiveOf)), contributors = 12),
                listOf("北京", "上海"), listOf("打开携程", "点「火车票」", "在出发地输入 北京", "在到达地输入 上海")).text,
            "lushu_source" to ai.xianhuang.agent.core.prompt.Feedback["lushu_source"],
            "approved_step_first" to AgentLoop.APPROVED_STEP_FIRST,
            "replay_screen_header" to fileCall("RouteReplayKt", "getREPLAY_SCREEN_HEADER"),
            "replay_no_screen" to fileCall("RouteReplayKt", "getREPLAY_NO_SCREEN"),
            "confirmation_declined" to UserExchange.CONFIRMATION_DECLINED,
            "confirmation_declined.by_user" to UserExchange.CONFIRMATION_DECLINED_BY_USER,
            "confirmation_timed_out" to UserExchange.CONFIRMATION_TIMED_OUT,
            "confirmation_approved" to UserExchange.CONFIRMATION_APPROVED,
            "no_answer_message" to UserExchange.INPUT_TIMEOUT_MESSAGE,
            "handback_note" to UserExchange.HANDBACK_NOTE,
            "no_handback_note" to UserExchange.NO_HANDBACK_NOTE,
            "takeover_page_refreshed" to UserExchange.PAGE_REFRESHED_NOTE,
            "takeover_skipped_note" to UserExchange.SKIPPED_NOTE,
            "takeover_skipped_step" to UserExchange.SKIPPED_STEP_NOTE,
            "takeover_skipped_again" to UserExchange.SKIPPED_AGAIN_NOTE,
            "tap_covered" to coveredTap(emptyList()),
            "tap_covered_close" to coveredTap(listOf("@e3" to "", "@e7" to "我知道了")),
            "target_covered" to ai.xianhuang.agent.core.action.Refusals.covered(
                ai.xianhuang.agent.core.gate.Covered("你要去哪儿", "去领券", "s1", listOf("@e3" to "×"))).toString(),
            "user_finished_note" to AgentLoop.USER_FINISHED_NOTE,
            "user_finished_prompt" to UserExchange.USER_FINISHED_PROMPT,
            "payment_seen_prompt" to ai.xianhuang.agent.core.prompt.Feedback.format("payment_seen_prompt", "amount" to "¥418.00"),
        )
        return PromptSurface.entries(items + loopResults())
    }

    /** 点 ref 时目标被弹窗盖住的拒绝说明(执行入口给的)。 */
    private fun coveredTap(closes: List<Pair<String, String>>): String {
        val hit = ai.xianhuang.agent.core.gate.Irreversible(ai.xianhuang.agent.core.risk.IrrevAction.order, "8.80元购买")
        val c = ai.xianhuang.agent.core.gate.Covered("你要去哪儿", "8.80元购买", "s1", closes)
        return ai.xianhuang.agent.core.action.Refusals.content("confirmation_required", ai.xianhuang.agent.core.action.RefusalStyle.Model,
            emptyList(), hit, null, c).toString()
    }

    /** 主循环自己写的工具结果:一次给了多个调用、申报的 App 不是眼前的、没有确认关卡时申报。 */
    private fun loopResults(): List<Pair<String, String>> = runBlocking {
        fun reply(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
        val done = ai.xianhuang.agent.core.testing.answerReply("ok")
        val confirm = Part.ToolCall("c", "request_confirmation", "{\"action\":\"send\",\"target\":\"x\",\"content\":\"y\",\"app\":\"com.y\"}")
        val a = FakeModel(reply(Part.ToolCall("o1", "phone_observe", "{}"), Part.ToolCall("o2", "phone_observe", "{}")), reply(confirm), done)
        AgentLoop(a, toolDispatcher(FakeScreen()), "BASE").run("t")
        val b = FakeModel(reply(confirm), done)
        AgentLoop(b, toolDispatcher(FakeScreen()), "BASE", confirmations = null).run("t")
        listOf(a, b).flatMapIndexed { i, m ->
            m.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { "loop result ${i + 1}.${it.callId}" to it.content }
        }
    }
}
