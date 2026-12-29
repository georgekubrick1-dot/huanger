package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.child.ChildPhase
import ai.xianhuang.agent.core.child.ChildResult
import ai.xianhuang.agent.core.child.PhoneComparisonHost
import ai.xianhuang.agent.core.child.PhoneComparisonResult
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.STATUS_RECORD
import ai.xianhuang.agent.core.tool.SubActions
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.ToolStatus
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.AfterTaskMarks
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemAction
import ai.xianhuang.agent.core.uistate.SystemActionResult
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import ai.xianhuang.agent.core.uistate.WheelOutcome
import ai.xianhuang.agent.core.uistate.PackageDumpFixture
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * F3/E B1:手机系统动作与高级工具都显式声明 status。
 * 每个工具三条:派发成功 → dispatched(或导航、读取类的 done_verified);自核通过 → done_verified;拒绝 → refused。
 * 影子档(默认)下 status 不进给模型的结果,只在运行记录的 f3 里,且不带 status_inferred(是工具自己声明的)。
 */
class B1StatusTest {
    // 0.7.2.12 起 f3.status_text 默认 on;这组测的是影子档下声明的 status 只进运行记录,显式钉在 shadow
    @org.junit.Before fun shadow() { Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.Shadow) } }
    @org.junit.After fun resetRules() { Rules.overrides = { emptyMap() } }
    private val zone = ZoneId.systemDefault()
    private fun at(h: Int, m: Int, plusDays: Long = 0): Long =
        LocalDateTime.now(zone).withHour(h).withMinute(m).withSecond(0).withNano(0).plusDays(plusDays).atZone(zone).toInstant().toEpochMilli()

    private class Phone(var answer: (SystemAction) -> SystemActionResult = { SystemActionResult(ActionResult.Ok(), "com.example.clock") }) : ScreenPort by FakeScreen() {
        var bulk: (List<SystemAction.AddCalendarEvent>) -> SystemActionResult = { SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED)) }
        var share: ActionResult = ActionResult.Ok(changed = true)
        var link: ActionResult = ActionResult.Ok(changed = true)
        var wheel = WheelOutcome(true, "40", "00", 20, "actions")
        var shell: (String) -> SystemCommandResult = { SystemCommandResult(0, "") }
        override val afterTask = AfterTaskMarks()
        override suspend fun systemAction(action: SystemAction) = answer(action)
        override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>) = bulk(events)
        override suspend fun shareText(packageName: String, text: String) = share
        override suspend fun openLink(action: String?, uri: String?, packageName: String?) = link
        override suspend fun setWheel(ref: String, snapshotId: String, value: String) = wheel
        override suspend fun systemCommand(command: String) = shell(command)
    }

    private fun call(name: String, args: String = "{}") = Part.ToolCall("c", name, args)

    /** 工具声明的结果语义(影子档在运行记录 f3 里)。 */
    private fun ToolExecution.st(): String {
        val f3 = record[STATUS_RECORD]!!.jsonObject
        assertNull("工具自己声明,不是推出来的: $f3", f3[ToolStatus.INFERRED])
        assertNull("影子档不进给模型的结果", content[ToolStatus.STATUS]?.takeIf { it is JsonPrimitive && it.jsonPrimitive.content in WIRES })
        return f3[ToolStatus.STATUS]!!.jsonPrimitive.content
    }
    /** executed:B2 合入后影子档与 status 一起挪进运行记录 f3(模型所见不变);on 档仍在结果里。 */
    private fun ToolExecution.executed(): String =
        (content[ToolStatus.EXECUTED] ?: record[STATUS_RECORD]?.jsonObject?.get(ToolStatus.EXECUTED))!!.jsonPrimitive.content
    private val WIRES = setOf("done_verified", "dispatched", "partial", "failed", "refused")
    private fun ToolDispatcher.effects() = ctx.effects.all

    // ---------- 闹钟 ----------

    @Test fun alarmVerifiedIsDoneVerifiedAndLedgered() = runTest {
        // 原句:「明天 9:40 叫我起床」,系统报的下一个闹钟就是 9:40
        val d = toolDispatcher(Phone { SystemActionResult(ActionResult.Ok(), "com.example.clock", alarmReadable = true, nextAlarmAfter = at(9, 40, 1)) })
        val r = d.execute(call("phone_set_alarm", """{"hour":9,"minute":40}"""))
        assertEquals("done_verified", r.st())
        val e = d.effects().single()
        assertEquals(EffectStatus.DoneVerified, e.status)
        assertEquals(EffectKind.Create, e.kind)
        assertTrue(e.expect.describe(), "09:40" in e.expect.describe())
        // 闹钟的期望声明了按时刻比(时钟写「上午9:40」也算读到);只有它声明
        assertEquals(EffectExpect.Present("09:40", "com.example.clock", clock = true), e.expect)
    }

    @Test fun alarmEarlierFirstIsOnlyDispatched() = runTest {
        // 反例:有更早闹钟挡住时 check=not_seen 只说明时钟收下了,看不到它,必须是 dispatched
        val earlier = System.currentTimeMillis() + 60_000
        val later = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 2 * 3_600_000).atZone(zone)
        val d = toolDispatcher(Phone { SystemActionResult(ActionResult.Ok(), "com.example.clock", alarmReadable = true, nextAlarmBefore = earlier, nextAlarmAfter = earlier) })
        val r = d.execute(call("phone_set_alarm", """{"hour":${later.hour},"minute":${later.minute}}"""))
        assertEquals("not_seen", r.content["check"]!!.jsonPrimitive.content)
        assertEquals("dispatched", r.st())
        assertEquals(EffectStatus.Dispatched, d.effects().single().status)
        assertEquals(true, (d.effects().single().expect as EffectExpect.Present).clock)
        // 时钟开了新建页(Flyme)也只是派发
        val shown = toolDispatcher(Phone { SystemActionResult(ActionResult.Ok(), "com.example.clock", showing = true) })
            .execute(call("phone_set_alarm", """{"hour":7,"minute":0}"""))
        assertEquals("dispatched", shown.st())
    }

    @Test fun alarmWrongDayIsRefusedAndNotLedgered() = runTest {
        // 原句里没说重复,模型带了 days:不定 → refused,账本不记;没有时钟接为 failed
        val d = toolDispatcher(Phone(), utterances = said("明天早上七点叫我"))
        val r = d.execute(call("phone_set_alarm", """{"hour":7,"minute":0,"days":["MON"]}"""))
        assertEquals(SetAlarm.REPEAT_NOT_ASKED, r.content["error"]!!.jsonPrimitive.content)
        assertEquals("refused", r.st())
        assertTrue(d.effects().isEmpty())
        val none = toolDispatcher(Phone { SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED)) })
            .execute(call("phone_set_alarm", """{"hour":7,"minute":0}"""))
        assertEquals("failed", none.st())
    }

    // ---------- 计时器、闹钟列表、日程、短信 ----------

    @Test fun timerIsDispatchedNeverVerified() = runTest {
        val d = toolDispatcher(Phone())
        assertEquals("dispatched", d.execute(call("phone_set_timer", """{"seconds":300,"label":"泡面"}""")).st())
        // 0.7.3.8:期望按剩余时长比(计时页只显示剩余,荣耀不显示标签),对象写「计时器 5分钟」,不再写「设计时器」
        val e = d.effects().single()
        assertEquals(300, (e.expect as EffectExpect.Countdown).seconds)
        assertEquals("新建 计时器 5分钟", e.what)
        // 没有标签也一样能读回,不再是「无法读回」
        val d2 = toolDispatcher(Phone())
        d2.execute(call("phone_set_timer", """{"seconds":60}"""))
        assertEquals(EffectExpect.Countdown(60, "com.example.clock"), d2.effects().single().expect)
        // 反例:标签不进期望(标签正好是「03:42」「10分钟」也不拿它去找,空闲页上的预设按钮「10 分钟」不算设上)
        val d3 = toolDispatcher(Phone())
        d3.execute(call("phone_set_timer", """{"seconds":60,"label":"03:42"}"""))
        assertTrue(d3.effects().single().expect is EffectExpect.Countdown)
        val bad = toolDispatcher(Phone { SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED)) }).execute(call("phone_set_timer", """{"seconds":60}"""))
        assertEquals("failed", bad.st())
    }

    @Test fun showAlarmsIsNavigationNotLedgered() = runTest {
        val d = toolDispatcher(Phone())
        assertEquals("done_verified", d.execute(call("phone_show_alarms")).st())
        assertTrue(d.effects().isEmpty())
    }

    @Test fun calendarEventIsDispatchedUntilTheTitleIsRead() = runTest {
        // 原句:「下周二下午两点半加个牙医」:预填页打开了,还没保存 → dispatched,期望 = 日程标题出现
        val d = toolDispatcher(Phone { SystemActionResult(ActionResult.Ok(), "com.example.calendar", showing = true) })
        val r = d.execute(call("phone_add_calendar_event", """{"title":"牙医","start":"2026-11-02T14:30"}"""))
        assertEquals("dispatched", r.st())
        val e = d.effects().single()
        assertEquals(EffectKind.Create, e.kind)
        assertEquals("出现「牙医」", e.expect.describe())
        // 反例:参数不对没碰手机,不进账
        val d2 = toolDispatcher(Phone())
        assertEquals("invalid_arguments", d2.execute(call("phone_add_calendar_event", """{"title":"牙医","start":"下周二"}""")).content["error"]!!.jsonPrimitive.content)
        assertTrue(d2.effects().isEmpty())
    }

    @Test fun smsDraftIsDispatchedSendWithBodyExpected() = runTest {
        val d = toolDispatcher(Phone { SystemActionResult(ActionResult.Ok(), "com.example.messages", showing = true) })
        val r = d.execute(call("phone_compose_sms", """{"recipient":"13800000000","body":"我到楼下了"}"""))
        assertEquals("dispatched", r.st())
        assertEquals("opened", r.content["draft"]!!.jsonPrimitive.content)
        assertEquals("false", r.content["sent"]!!.jsonPrimitive.content)
        val e = d.effects().single()
        assertEquals(EffectKind.Send, e.kind)
        assertEquals("出现「我到楼下了」", e.expect.describe())
    }

    @Test fun bulkCalendarVerifiedByIdsFailedHalfwayIsExecuted() = runTest {
        val phone = Phone()
        phone.bulk = { ev -> SystemActionResult(ActionResult.Ok(), eventUris = ev.indices.map { "content://com.android.calendar/events/${it + 7}" }) }
        val d = toolDispatcher(phone)
        val args = """{"events":[{"title":"早课","start":"2026-11-02T08:00"},{"title":"晚课","start":"2026-11-02T19:00"}]}"""
        val r = d.execute(call("phone_calendar_bulk_insert", args))
        assertEquals("done_verified", r.st())
        assertTrue(r.record[STATUS_RECORD]!!.jsonObject["evidence"]!!.jsonObject["what"]!!.jsonPrimitive.content.contains("7,8"))
        // 反例:提供方写到一半出错 → failed,而且 executed(可能写进了几条,不能当没写)
        phone.bulk = { SystemActionResult(ActionResult.Failed("calendar_write_unconfirmed")) }
        val half = toolDispatcher(phone).execute(call("phone_calendar_bulk_insert", args))
        assertEquals("failed", half.st())
        assertEquals("true", half.executed())
        // 没有权限、什么都没写 → failed 且没执行
        phone.bulk = { SystemActionResult(ActionResult.Failed("calendar_permission_required")) }
        assertEquals("false", toolDispatcher(phone).execute(call("phone_calendar_bulk_insert", args)).executed())
    }

    // ---------- App、分享、链接、滚轮 ----------

    @Test fun launchAppIsVerifiedNavigationNotLedgered() = runTest {
        val d = toolDispatcher(Phone())
        assertEquals("done_verified", d.execute(call("phone_launch_app", """{"package":"com.x"}""")).st())
        assertTrue(d.effects().isEmpty())
        val failed = toolDispatcher(object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = ActionResult.Failed("launch_failed")
        }).execute(call("phone_launch_app", """{"package":"com.x"}"""))
        assertEquals("failed", failed.st())
    }

    @Test fun appAfterTaskIsVerifiedMarkOrRefused() = runTest {
        val d = toolDispatcher(Phone())
        assertEquals("done_verified", d.execute(call("phone_app_after_task", """{"package":"com.music","action":"keep","reason":"接着听"}""")).st())
        assertTrue(d.effects().isEmpty())
        val none = toolDispatcher(FakeScreen()).execute(call("phone_app_after_task", """{"package":"com.music","action":"keep","reason":"x"}"""))
        assertEquals("refused", none.st())
    }

    @Test fun shareTextIsDispatchedSendInTheTargetApp() = runTest {
        val d = toolDispatcher(Phone())
        assertEquals("dispatched", d.execute(call("phone_share_text", """{"package":"com.example.chat","text":"明天 7 点见"}""")).st())
        val e = d.effects().single()
        assertEquals(EffectKind.Send, e.kind)
        assertEquals("出现「明天 7 点见」", e.expect.describe())
        val phone = Phone(); phone.share = ActionResult.Failed("cannot_share")
        assertEquals("failed", toolDispatcher(phone).execute(call("phone_share_text", """{"package":"com.example.notes","text":"hi"}""")).st())
    }

    @Test fun openLinkNotListedIsRefused() = runTest {
        val d = toolDispatcher(Phone())
        val r = d.execute(call("phone_open_link", """{"uri":"https://evil.example/x","package":"com.x"}"""))
        assertEquals("invalid_link", r.content["error"]!!.jsonPrimitive.content)
        assertEquals("refused", r.st())
        d.ctx.allowedLinks += "xhs://search" to "com.x"
        assertEquals("done_verified", d.execute(call("phone_open_link", """{"uri":"xhs://search","package":"com.x"}""")).st())
        assertTrue(d.effects().isEmpty())
    }

    @Test fun wheelReadBackIsVerifiedNotReachedIsFailed() = runTest {
        val phone = Phone()
        val d = toolDispatcher(phone)
        val id = d.execute(call("phone_observe")).content["snapshotId"]?.jsonPrimitive?.content ?: "snap1"
        assertEquals("done_verified", d.execute(call("phone_set_wheel", """{"ref":"@e1","snapshotId":"$id","value":"40"}""")).st())
        phone.wheel = WheelOutcome(false, "23", "20", 4, "actions", error = "at_end")
        val end = d.execute(call("phone_set_wheel", """{"ref":"@e1","snapshotId":"$id","value":"30"}"""))
        assertEquals("failed", end.st())
        assertEquals("true", end.executed())
        assertTrue("滚轮是没保存的输入,不进账", d.effects().isEmpty())
    }

    // ---------- 系统命令 ----------

    @Test fun permissionCommandReadBackIsVerifiedWithValueExpected() = runTest {
        val grant = "pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION"
        val phone = Phone()
        phone.shell = { c -> if (c.startsWith("dumpsys package")) SystemCommandResult(0, PackageDumpFixture.shell(c, dump(true))) else SystemCommandResult(0, "") }
        val d = toolDispatcher(phone)
        assertEquals("done_verified", d.execute(call("phone_system_command", buildJsonObject { put("command", grant) }.toString())).st())
        assertEquals("ACCESS_FINE_LOCATION = granted=true", d.effects().single().expect.describe())
        // 反例:退出码 0 但读回没变 → failed(已执行)
        phone.shell = { c -> if (c.startsWith("dumpsys package")) SystemCommandResult(0, PackageDumpFixture.shell(c, dump(false))) else SystemCommandResult(0, "") }
        val not = toolDispatcher(phone).execute(call("phone_system_command", buildJsonObject { put("command", grant) }.toString()))
        assertEquals("failed", not.st())
    }

    @Test fun commandWritesAreDispatchedQueriesAreNotLedgered() = runTest {
        val d = toolDispatcher(Phone())
        assertEquals("dispatched", d.execute(call("phone_system_command", """{"command":"settings put system accelerometer_rotation 0"}""")).st())
        assertEquals("accelerometer_rotation = 0", d.effects().single().expect.describe())
        // 反例:只读的查询不进账
        val q = toolDispatcher(Phone())
        assertEquals("dispatched", q.execute(call("phone_system_command", """{"command":"getprop ro.product.model"}""")).st())
        assertTrue(q.effects().isEmpty())
        // 用 shell 点屏:不执行 → refused
        val tap = toolDispatcher(Phone()).execute(call("phone_system_command", """{"command":"input tap 100 200"}"""))
        assertEquals("use_phone_tool", tap.content["error"]!!.jsonPrimitive.content)
        assertEquals("refused", tap.st())
        // 退出码非 0 → failed
        val phone = Phone(); phone.shell = { SystemCommandResult(1, "Error") }
        assertEquals("failed", toolDispatcher(phone).execute(call("phone_system_command", """{"command":"settings put global x 1"}""")).st())
    }

    /** 命令的输出进证据账本(0.7.3.16):停下前的核对要看得到手机上那次的结果;没执行的不记,命令自己的字不算。 */
    @Test fun commandOutputIsEvidence() = runTest {
        val phone = Phone(); phone.shell = { SystemCommandResult(0, "4 packets transmitted, 4 received\nexit=0") }
        val d = toolDispatcher(phone)
        d.execute(call("phone_system_command", """{"command":"ping -c 4 example.com; echo exit=0"}"""))
        val read = d.evidence(fresh = false).ledger.all.single()
        assertTrue(read.text, "4 packets transmitted, 4 received" in read.text && "untrusted" !in read.text)
        assertTrue(read.where!!, "ping -c 4 example.com" in read.where!!)
        val refused = toolDispatcher(Phone())
        refused.execute(call("phone_system_command", """{"command":"input tap 100 200"}"""))
        assertTrue(refused.evidence(fresh = false).ledger.all.isEmpty())
    }

    /** T6(R2-12):没有对象的一笔用工具的中文名,账本尾巴里不出现英文工具名。 */
    @Test fun ledgerEntryWithoutTargetUsesTheToolLabel() = runTest {
        val phone = Phone(); phone.shell = { SystemCommandResult(1, "Error") }
        val d = toolDispatcher(phone)
        d.execute(call("phone_system_command", """{"command":"svc wifi disable"}"""))
        val e = d.effects().single()
        assertTrue(e.what, "phone_system_command" !in e.what && "系统命令" in e.what)
    }

    // ---------- 诊断、意图、采集、查找、弹窗、比价 ----------

    @Test fun diagnoseIsAReadNotLedgered() = runTest {
        val d = toolDispatcher(FakeScreen())
        val r = d.execute(call("phone_diagnose"))
        assertEquals("done_verified", r.st())
        assertTrue(d.effects().isEmpty())
    }

    @Test fun collectCompleteIsVerifiedInterruptedIsPartialWechatIsRefused() = runTest {
        fun pages(failAt: Int?): SubActions {
            var reads = 0
            return SubActions { c ->
                if (c.name == "phone_scroll") ToolExecution(buildJsonObject { put("ok", true) })
                else if (failAt != null && reads >= failAt) ToolExecution(buildJsonObject { put("ok", false); put("error", "read_failed") })
                else ToolExecution(buildJsonObject {
                    reads++
                    put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p$reads")
                    put("elements", JsonArray(listOf(buildJsonObject { put("name", "行$reads") })))
                })
            }
        }
        fun run(sub: SubActions, pagesArg: Int = 2): ToolExecution = kotlinx.coroutines.runBlocking {
            val d = toolDispatcher(FakeScreen()); d.ctx.sub = sub
            PhoneCollect.execute(Args(PhoneCollect.def, buildJsonObject { put("direction", "down"); put("pages", pagesArg) }), d.ctx)
        }
        assertEquals("done_verified", run(pages(null)).content[ToolStatus.STATUS]!!.jsonPrimitive.content)
        // 反例:读了一屏就读不下去了 → partial,不是 done_verified
        val part = run(pages(1), 5)
        assertEquals("partial", part.content[ToolStatus.STATUS]!!.jsonPrimitive.content)
        assertEquals("false", part.executed())
        val wechat = toolDispatcher(object : ScreenPort by FakeScreen() {
            override suspend fun observedAppInstance() = ai.xianhuang.agent.core.uistate.AppInstance("com.tencent.mm", 0)
        }).execute(call("phone_collect", """{"direction":"up"}"""))
        assertEquals("refused", wechat.st())
    }

    @Test fun findWithoutTargetDialogWithoutButtonAreRefusedOrRead() = runTest {
        val d = toolDispatcher(FakeScreen())
        // 没有子动作入口:没滚过 → refused
        val find = PhoneFind.execute(Args(PhoneFind.def, buildJsonObject { put("text", "设置"); put("direction", "down") }), d.ctx)
        assertEquals("refused", find.content[ToolStatus.STATUS]!!.jsonPrimitive.content)
        // 只看弹窗(没给按钮)→ done_verified,不进账
        val look = d.execute(call("phone_dialog"))
        assertEquals("done_verified", look.st())
        // 要点的按钮找不到 → refused
        val miss = d.execute(call("phone_dialog", """{"buttonText":"允许"}"""))
        assertEquals("refused", miss.st())
        assertTrue(d.effects().isEmpty())
    }

    @Test fun intentIsARegistrationNotLedgered() = runTest {
        val d = toolDispatcher(FakeScreen())
        val r = PhoneIntent.execute(Args(PhoneIntent.def, buildJsonObject { put("intent", "search"); put("slots", buildJsonObject { put("query", "抽纸") }) }), d.ctx)
        assertEquals("done_verified", r.content[ToolStatus.STATUS]!!.jsonPrimitive.content)
        assertEquals("false", r.executed())
    }

    @Test fun comparisonAllDoneIsVerifiedSomeMissingIsPartial() = runTest {
        val parent = RunSpec(RunId("parent"), "比价", "conversation")
        var text = listOf("¥12.9 到手", "¥13.5 到手")
        val host = PhoneComparisonHost { _, requests ->
            requests.mapIndexed { i, r -> PhoneComparisonResult(r.packageName, 10 + i, ChildResult(RunId("c$i"), ChildPhase.Completed, text[i])) }
        }
        val args = """{"targets":[{"package":"com.one","question":"抽纸多少钱"},{"package":"com.two","question":"抽纸多少钱"}]}"""
        val all = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host, utterances = said("比比哪家抽纸便宜"))
            .execute(call("phone_parallel_compare", args))
        assertEquals("done_verified", all.st())
        // 反例:一家被登录墙挡住、一个价也没读到 → partial(ok 照旧是 false)
        text = listOf("¥12.9 到手", "需要登录才能查看")
        val part = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host, utterances = said("比比哪家抽纸便宜"))
            .execute(call("phone_parallel_compare", args))
        assertEquals("false", part.content["ok"]!!.jsonPrimitive.content)
        assertEquals("partial", part.st())
        assertEquals(listOf("com.two"), (part.content["missing"] as JsonArray).map { it.jsonPrimitive.content })
    }

    // ---------- 资源检查 ----------

    /** 清点表 B1 行的写类工具:源码里不再直接用 okObj / ok { } 交出成功结果(都经 status 声明)。 */
    @Test fun b1WriteToolsNeverReturnBareOk() {
        val root = File("src/main/kotlin/ai/xianhuang/agent/core")
        val bare = Regex("""(?<![A-Za-z_.])ok \{""")
        val checked = mapOf(
            "cap/phone/SystemActionTools.kt" to 0, "cap/phone/OpenLink.kt" to 0, "cap/phone/SetWheel.kt" to 0,
            "cap/phone/PhoneVaultFill.kt" to 0, "cap/phone/PhoneAdvancedTools.kt" to 0, "cap/phone/PhoneAutomationTools.kt" to 0,
            "cap/phone/PhoneIntent.kt" to 0, "cap/phone/PhoneComparisonTool.kt" to 0,
            // ListApps 是读工具(不在 B1),它的 ok { } 保留
            "cap/phone/AppTools.kt" to 1,
            // Diagnose 的两处 ok { } 在 check(),由 execute 统一补 status
            "uistate/tools/Diagnose.kt" to 2,
        )
        for ((f, n) in checked) assertEquals(f, n, bare.findAll(File(root, f).readText()).count())
    }

    /** 清点表(F3E-工具清点.tsv)里 B1 的 26 个工具名都在,且每个都是本批改过的类。 */
    @Test fun allB1ToolsDeclareStatusInTheirExecute() {
        val root = File("src/main/kotlin/ai/xianhuang/agent/core")
        val mark = Regex("""\.mark(Verified|Dispatched|Partial|Read|NotOk|Failed|Refused)\(""")
        for (f in listOf("cap/phone/SystemActionTools.kt", "cap/phone/AppTools.kt", "cap/phone/OpenLink.kt", "cap/phone/PhoneIntent.kt",
            "cap/phone/PhoneVaultFill.kt", "cap/phone/PhoneAdvancedTools.kt", "cap/phone/PhoneAutomationTools.kt", "cap/phone/SetWheel.kt",
            "cap/phone/PhoneComparisonTool.kt", "uistate/tools/Diagnose.kt")) {
            assertTrue(f, mark.containsMatchIn(File(root, f).readText()))
        }
    }

    private fun said(vararg t: String) = ai.xianhuang.agent.core.memory.UserUtterances().apply { t.forEach { add(it) } }

    /** 同 PermissionCommandTest:百度地图定位权限的 dumpsys 片段。 */
    private fun dump(granted: Boolean) = """
        Packages:
          Package [com.baidu.BaiduMap] (c0ffee):
            userId=10234
            User 0: ceDataInode=1 installed=true hidden=false
              runtime permissions:
                android.permission.ACCESS_FINE_LOCATION: granted=$granted, flags=[ USER_SET ]
    """.trimIndent()
}
