package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.testing.TOOLS

class RouteRecorderTest {
    private val goal = "在备忘录里写今天天气不错"
    private val home = Anchors("com.notes", listOf("备忘录", "全部笔记"))
    private val editor = Anchors("com.notes", listOf("新笔记", "完成"))
    private val newBtn = Selector("button", "新建", "n:id/new", listOf(800, 900, 999, 999), 0)
    private val field = Selector("edit", "", "n:id/body", listOf(0, 120, 999, 900), 0)

    private fun target(step: Int, tool: String, args: String, sel: Selector? = null, before: Anchors = home, after: Anchors = editor, effective: Boolean = true,
                       callId: String = "c$step", protected: Boolean = false) =
        RunEvent.ActionTarget(step.toLong(), step, tool, args, sel, before, after, effective, callId, protected)

    private fun result(step: Int, tool: String, json: String, callId: String = "c$step") =
        RunEvent.ToolResult(step.toLong(), step, tool, json, true, null, callId = callId)

    /** 一次核查通过的成功运行;[middle] 插在动作之间。 */
    private fun run(vararg middle: RunEvent, typed: String = "今天天气不错", typedResult: String = """{"ok":true,"typed":6,"secret":false,"verification":"match"}""",
                    goal: String = this.goal) = listOf(
        RunEvent.TaskStarted(0, goal, "m"),
        RunEvent.Criteria(1, listOf("写了"), emptyList()),
        target(1, "phone_launch_app", """{"package":"com.notes"}""", before = Anchors(null, emptyList()), after = home),
        result(1, "phone_launch_app", """{"ok":true}"""),
        RunEvent.ToolResult(2, 2, "phone_observe", """{"ok":true,"currentApp":"com.notes"}""", null, 1),
        target(3, "phone_tap", """{"ref":"@e2","snapshotId":"s1"}""", newBtn),
        result(3, "phone_tap", """{"ok":true,"changed":true}"""),
        *middle,
        target(4, "phone_type_text", """{"ref":"@e9","snapshotId":"s2","text":"$typed"}""", field, before = editor, after = Anchors("com.notes", listOf("保存"))),
        result(4, "phone_type_text", typedResult),
        // 另一次调用的结果(同一步号)不能拿来配对
        result(4, "phone_type_text", """{"ok":true,"secret":false}""", callId = "other"),
        RunEvent.Verifier(5, "pass", "{}"),
        RunEvent.TaskEnded(6, "succeeded", "写好了"),
    )

    @Test fun recordsOnlyEffectiveWrites() {
        val events = run(
            target(3, "phone_tap", """{"x":10,"y":10}""", effective = false),
            result(3, "phone_tap", """{"ok":true,"changed":false}"""),
            target(3, "phone_scroll", """{"direction":"down"}""", effective = false),
        )
        val r = RouteRecorder.record(goal, events, nowMs = 99, tools = TOOLS)!!
        assertEquals(listOf("phone_launch_app", "phone_tap", "phone_type_text"), r.steps.map { it.tool })
        assertEquals(listOf("com.notes"), r.packages)
        assertEquals(99, r.lastUsedMs)
        // 编号是一次读屏内的,路线里只留选择器
        val tap = Json.parseToJsonElement(r.steps[1].argsJson).jsonObject
        assertFalse("ref" in tap); assertFalse("snapshotId" in tap)
        assertEquals(newBtn, r.steps[1].target)
    }

    @Test fun runsThatUsedTheBrowserAreNotRecorded() {
        // 网页任务:用过 web_navigate,之后在网页上点的是共用的 tap,也不记
        val events = run(
            RunEvent.ModelReply(3, 3, "", "web_navigate", "{}", null, null, null),
            result(3, "web_navigate", """{"ok":true,"surface":"web"}"""),
        )
        assertNull(RouteRecorder.record(goal, events, 0, TOOLS))
    }

    @Test fun askedRunsOnlyRecordForSharing() {
        val events = run(
            RunEvent.ModelReply(3, 3, "", "ask_user", "{}", null, null, null),
            RunEvent.State(3, "waiting_input", "?"),
            result(3, "ask_user", "{\"ok\":true}", callId = "a"),
        )
        assertNull(RouteRecorder.record(goal, events, 0, TOOLS))
        assertNotNull(RouteRecorder.record(goal, events, 0, TOOLS, allowAsk = true))
        // 没答上的照旧不记
        assertNull(RouteRecorder.record(goal, events + RunEvent.State(4, "no_answer", "?"), 0, TOOLS, allowAsk = true))
    }

    @Test fun onlySucceededRunsMakeRoutes() {
        // 办没办成由调用方按 LearnGate 判;没跑核查的运行照样记得下
        assertNotNull(RouteRecorder.record(goal, run().filter { it !is RunEvent.Verifier }, 1, TOOLS))
        val ended = run().map { if (it is RunEvent.TaskEnded) RunEvent.TaskEnded(6, "failed", "x") else it }
        assertNull(RouteRecorder.record(goal, ended, 1, TOOLS))
    }

    /** P1:用户说算了而按语境算办完的、被标成不可学的运行不记路线(调用方漏问了 LearnGate 这里也挡住)。 */
    @Test fun unlearnableRunsMakeNoRoute() {
        fun why(events: List<RunEvent>): String? { var code: String? = null; RouteRecorder.record(goal, events, 1, TOOLS, why = { code = it }); return code }
        fun ended(e: RunEvent.TaskEnded) = run().map { if (it is RunEvent.TaskEnded) e else it }
        assertEquals("unlearnable", why(ended(RunEvent.TaskEnded(6, "succeeded", "不用了", stop = "user_dropped"))))
        assertEquals("unlearnable", why(ended(RunEvent.TaskEnded(6, "succeeded", "写好了", unlearnable = listOf("mistaken_follow")))))
        assertEquals("unlearnable", why(run() + ai.xianhuang.agent.core.agent.LearnGate.event(7, "mistaken_follow")))
        assertNull(why(run()))
    }

    /** K5 第 ② 条:途中碰到过验证码、出错 / 限制访问的页面、弹出来的系统权限框的运行不记路线(下次不一定再出现)。 */
    @Test fun runsThatMetAPassingObstacleMakeNoRoute() {
        fun why(vararg middle: RunEvent): String? { var code: String? = null; RouteRecorder.record(goal, run(*middle), 1, TOOLS, why = { code = it }); return code }
        assertEquals("captcha", why(RunEvent.Barrier(3, "captcha")))
        assertEquals("error_page", why(RunEvent.Barrier(3, "access_blocked")))
        assertEquals("captcha", why(result(3, "phone_tap", """{"ok":false,"error":"captcha_handback_required","executed":false}""", callId = "cx")))
        // 记事本用到一半弹了系统权限框、点了允许又回到记事本
        val dialog = Anchors("com.android.permissioncontroller", listOf("允许", "不允许"))
        assertEquals("permission_dialog", why(target(3, "phone_tap", """{"ref":"@e1","snapshotId":"s9"}""",
            Selector("button", "允许", "android:id/allow", listOf(0, 800, 999, 900), 0, true), before = dialog, after = home, callId = "cp")))
        // 别的障碍(弹窗、登录)和没障碍的照旧记
        assertNull(why(RunEvent.Barrier(3, "popup")))
        assertNull(why())
        assertTrue(RouteRecorder.SKIP_CODES.containsAll(listOf("captcha", "error_page", "permission_dialog")))
    }

    /** 整个任务就在安全中心、权限设置里办的(从桌面打开,一直在里面)不算碰到权限框。 */
    @Test fun aTaskDoneInsideTheSecurityCenterIsNotAPermissionDialog() {
        val center = Anchors("com.miui.securitycenter", listOf("手机管家", "清理加速"))
        val events = listOf(
            RunEvent.TaskStarted(0, "打开手机管家清理一下", "m"),
            target(1, "phone_launch_app", """{"package":"com.miui.securitycenter"}""", before = Anchors("com.miui.home", listOf("桌面")), after = center),
            target(2, "phone_tap", """{"ref":"@e2","snapshotId":"s1"}""", Selector("button", "清理加速", null, listOf(0, 100, 999, 200), 0, true), before = center, after = center),
            RunEvent.TaskEnded(3, "succeeded", "清好了"),
        )
        assertNull(RouteRecorder.obstacle(events, TOOLS))
    }

    @Test fun skippedRoutesReportAReasonCodeWithoutChangingTheDecision() {
        fun why(events: List<RunEvent>, g: String = goal): Pair<Boolean, String?> {
            var code: String? = null
            val r = RouteRecorder.record(g, events, 1, TOOLS, why = { code = it })
            assertEquals(RouteRecorder.record(g, events, 1, TOOLS) == null, r == null)
            return (r != null) to code
        }
        assertEquals(true to null, why(run()))
        assertEquals(false to "not_succeeded", why(run().map { if (it is RunEvent.TaskEnded) RunEvent.TaskEnded(6, "failed", "x") else it }))
        assertEquals(false to "masked_input", why(run(typed = "***")))
        assertEquals(false to "input_maybe_secret", why(run(typedResult = """{"ok":true,"typed":6}""")))
        assertEquals(false to "slot_mismatch", why(run(typed = "张三的银行卡号")))
        assertTrue(RouteRecorder.SKIP_CODES.containsAll(listOf("not_succeeded", "masked_input", "slot_mismatch", "too_few_ui_steps", "single_package")))
    }

    @Test fun typedTextInGoalBecomesSlot() {
        val r = RouteRecorder.record(goal, run(), 1, TOOLS)!!
        assertEquals("在备忘录里写{1}", r.template)
        assertEquals(1, r.slots)
        val typed = Json.parseToJsonElement(r.steps[2].argsJson).jsonObject
        assertEquals("{1}", typed["text"]!!.jsonPrimitive.content)
        assertFalse(r.steps.any { "今天天气不错" in it.argsJson })
    }

    @Test fun typedTextNotASlotMeansNoRoute() {
        // 不在原话里、太短、在原话里出现不止一次、被更长的槽吞掉:都不记
        assertNull(RouteRecorder.record(goal, run(typed = "日记"), 1, TOOLS))
        assertNull(RouteRecorder.record("写个a", run(typed = "a", goal = "写个a"), 1, TOOLS))
        val twice = "写今天天气不错,今天天气不错"
        assertNull(RouteRecorder.record(twice, run(goal = twice), 1, TOOLS))
        val swallowed = run(target(3, "phone_type_text", """{"text":"天气"}""", field, callId = "s"), result(3, "phone_type_text", """{"ok":true,"secret":false}""", callId = "s"))
        assertNull(RouteRecorder.record(goal, swallowed, 1, TOOLS))
    }

    @Test fun targetNameInGoalBecomesSlot() {
        val memo = Selector("button", "备忘录", null, listOf(0, 0, 100, 100), 0, uniqueAtRecord = true)
        val events = run(target(3, "phone_tap", """{"ref":"@e1","snapshotId":"s1","target":"备忘录图标"}""", memo, callId = "m"),
            result(3, "phone_tap", """{"ok":true,"changed":true}""", callId = "m"))
        val r = RouteRecorder.record(goal, events, 1, TOOLS)!!
        assertEquals("在{1}里写{2}", r.template)
        assertEquals(2, r.slots)
        val tap = r.steps.first { it.target?.role == "button" && it.target.resourceId == null }
        assertEquals(memo.copy(name = "{1}"), tap.target)
        // 模型写的 target 描述留在本机路线里(提炼视觉路书用),分享时由 RouteDeidentifier 去掉
        assertEquals("备忘录图标", Json.parseToJsonElement(tap.argsJson).jsonObject["target"]!!.jsonPrimitive.content)
        // 一个字的名字碰巧在原话里:没法可靠绑槽,不记
        val one = Selector("button", "写", null, listOf(0, 0, 1, 1), 0)
        assertNull(RouteRecorder.record(goal, run(target(3, "phone_tap", "{}", one, callId = "w"), result(3, "phone_tap", """{"ok":true,"changed":true}""", callId = "w")), 1, TOOLS))
    }

    @Test fun publicActionButtonIsKeptButContentTargetsStayParameterized() {
        fun recorded(role: String, name: String): Route {
            val g = "在备忘录里写今天天气不错后$name"
            val selector = Selector(role, name, "n:id/action", listOf(0, 0, 100, 100), 0)
            val events = run(target(3, "phone_tap", "{}", selector, callId = "action"),
                result(3, "phone_tap", """{"ok":true,"changed":true}""", callId = "action"), goal = g)
            return RouteRecorder.record(g, events, 1, TOOLS)!!
        }
        for (role in listOf("Button", "button", "android.widget.Button")) {
            val route = recorded(role, "删除")
            assertEquals(1, route.slots)
            assertEquals("删除", route.steps[2].target!!.name)
            assertEquals("在备忘录里写{1}后删除", route.template)
        }
        // 只凭“它是按钮”不能放过用户名字;普通内容节点也不冒充公开动作按钮。
        assertEquals("{1}", recorded("Button", "李雷").steps[2].target!!.name)
        assertEquals("{1}", recorded("TextView", "删除").steps[2].target!!.name)
        assertEquals("{1}", recorded("Button", "删除李雷").steps[2].target!!.name)
    }

    @Test fun targetNameContainingSlotValueIsDropped() {
        val sel = Selector("button", "发送今天天气不错", "n:id/x", listOf(0, 0, 1, 1), 0, uniqueAtRecord = true)
        val events = run().toMutableList().apply {
            add(indexOfFirst { it is RunEvent.Verifier }, target(5, "phone_tap", "{}", sel, callId = "x"))
        }
        val t = RouteRecorder.record(goal, events, 1, TOOLS)!!.steps.last().target!!
        assertEquals("", t.name); assertFalse(t.uniqueAtRecord); assertEquals("n:id/x", t.resourceId)
    }

    @Test fun tooManyStepsMeansNoRoute() {
        val many = (1..MAX_ROUTE_STEPS).map { target(3, "phone_back", "{}", callId = "b$it") }.toTypedArray()
        assertNull(RouteRecorder.record(goal, run(*many), 1, TOOLS))
    }

    @Test fun takeoverOrInputOrConfirmationMeansNoRoute() {
        val spoilers = listOf(
            RunEvent.Takeover(3, "login", "skipped", 10, 0),
            RunEvent.State(3, "waiting_input", "哪个?"),
            RunEvent.State(3, "waiting_takeover", "请登录"),
            RunEvent.Confirmation(3, "send", "x", null, null, "declined"),
            RunEvent.Barrier(3, "payment"),
            RunEvent.ToolResult(3, 3, "request_confirmation", """{"ok":false,"error":"payment_requires_takeover"}""", null, null),
            RunEvent.ModelReply(3, 3, "", "web_navigate", "{}", null, null, null),
            target(3, "web_interact", "{}"),
            // 用过沙箱的做法:路线只记屏幕操作
            RunEvent.ToolResult(3, 3, "run_command", """{"ok":true,"exitCode":0}""", null, null),
            RunEvent.ModelReply(3, 3, "", "share_file", "{}", null, null, null),
        )
        assertNotNull(RouteRecorder.record(goal, run(), 1, TOOLS))
        for (e in spoilers) assertNull(e.toString(), RouteRecorder.record(goal, run(e), 1, TOOLS))
    }

    /**
     * 只差付款也算办成(2026-11-08)之后,路书照旧不记付款这一步:走到过付款的运行(付款障碍、付款身份验证页被拦、交给用户付款、
     * 支付页的输入)整条不进路线,分享用的 allowAsk 也一样。
     */
    @Test fun paymentStepsNeverEnterRoutes() {
        val payStep = listOf(
            RunEvent.Barrier(3, "payment"),
            RunEvent.ToolResult(3, 3, "phone_tap", """{"ok":false,"error":"payment_auth_required","executed":false,"matched":"支付密码"}""", null, null, callId = "pay"),
            RunEvent.ModelReply(3, 3, "", "hand_to_user", """{"reason":"payment","message":"请付款"}""", null, null, null),
            RunEvent.Takeover(3, "payment", "user_finished", 10, 4),
            RunEvent.ToolResult(3, 3, "phone_observe", """{"ok":true,"currentApp":"com.eg.android.AlipayGphone","protected":true}""", null, null),
        )
        for (e in payStep) {
            assertNull(e.toString(), RouteRecorder.record(goal, run(e), 1, TOOLS))
            // 分享底稿(allowAsk,0.7.2.7):截到付款那一步之前,付款那一下和之后的步骤不进路线
            RouteRecorder.record(goal, run(e), 1, TOOLS, allowAsk = true)?.let { r ->
                assertTrue(e.toString(), r.steps.none { it.tool == "phone_type_text" })
            }
        }
        // 支付页上的输入(密码框)不记
        assertNull(RouteRecorder.record(goal, run(typedResult = """{"ok":true,"typed":6,"secret":true}"""), 1, TOOLS, allowAsk = true))
        // 收银台上点了「确认支付」「立即支付」:付款那一下,整条不记;「提交订单」是生成订单,照记
        for (name in listOf("确认支付 ¥23", "立即支付", "确认付款")) {
            val pay = Selector("button", name, "n:id/pay", listOf(0, 900, 999, 999), 0)
            assertNull(name, RouteRecorder.record(goal, run(target(3, "phone_tap", "{}", pay, callId = "p"), result(3, "phone_tap", """{"ok":true,"changed":true}""", "p")), 1, TOOLS))
            RouteRecorder.record(goal, run(target(3, "phone_tap", "{}", pay, callId = "p"), result(3, "phone_tap", """{"ok":true,"changed":true}""", "p")), 1, TOOLS, allowAsk = true)?.let { r ->
                assertTrue(name, r.steps.none { it.target?.name == name || it.tool == "phone_type_text" })
            }
        }
        val submit = Selector("button", "提交订单", "n:id/submit", listOf(0, 900, 999, 999), 0)
        assertNotNull(RouteRecorder.record(goal, run(target(3, "phone_tap", "{}", submit, callId = "s"), result(3, "phone_tap", """{"ok":true,"changed":true}""", "s")), 1, TOOLS))
    }

    /**
     * 11-24 R-S6-xc(携程 36 步、停在「提交订单」前、中途同意过下单卡):以前下单确认整条作废,结果卡只出技能草稿、没有分享入口。
     * 0.7.2.7 起分享底稿截到下单确认之前;本机回放的路线(不带 allowAsk)照旧整条不记。用户拒绝的确认照旧整条作废。
     */
    @Test fun shareDraftStopsBeforeTheMoneyStep() {
        fun at(ms: Long, e: (Long) -> RunEvent) = e(ms)
        val before = run().filter { it !is RunEvent.TaskEnded && it !is RunEvent.Verifier && !(it is RunEvent.ActionTarget && it.step == 4) && !(it is RunEvent.ToolResult && it.step == 4) }
        val order = RunEvent.Confirmation(10, "order", "携程 桔子水晶", null, "¥389", "approved")
        val afterOrder = listOf(
            target(11, "phone_tap", "{}", Selector("button", "提交订单", "n:id/submit", listOf(0, 900, 999, 999), 0), callId = "s"),
            result(11, "phone_tap", """{"ok":true,"changed":true}""", "s"),
            RunEvent.TaskEnded(20, "succeeded", "停在提交订单前"),
        )
        val events = before + order + afterOrder
        assertNull(RouteRecorder.record(goal, events, 1, TOOLS))
        val r = RouteRecorder.record(goal, events, 1, TOOLS, allowAsk = true)!!
        assertEquals(listOf("phone_launch_app", "phone_tap"), r.steps.map { it.tool })
        assertTrue(r.steps.none { it.target?.name == "提交订单" })
        assertEquals(10L, RouteRecorder.moneyStepAt(events, TOOLS))
        // 用户不同意的下单:照旧整条不记
        val declined = before + order.copy(decision = "declined") + afterOrder
        assertNull(RouteRecorder.record(goal, declined, 1, TOOLS, allowAsk = true))
        // 没走到花钱那一步的:不截
        assertNull(RouteRecorder.moneyStepAt(run(), TOOLS))
    }

    @Test fun passwordInputMeansNoRoute() {
        assertNull(RouteRecorder.record(goal, run(typedResult = """{"ok":true,"typed":6,"secret":true}"""), 1, TOOLS))
        // 端口没说不是密码框:按是处理
        assertNull(RouteRecorder.record(goal, run(typedResult = """{"ok":true,"typed":6}"""), 1, TOOLS))
        assertNull(RouteRecorder.record(goal, run(typed = "***"), 1, TOOLS))
        val shielded = RunEvent.ToolResult(3, 3, "phone_observe", """{"ok":true,"currentApp":"com.notes","protected":true}""", null, null)
        assertNull(RouteRecorder.record(goal, run(shielded), 1, TOOLS))
        assertNull(RouteRecorder.record(goal, run(target(3, "phone_back", "{}", protected = true, callId = "p")), 1, TOOLS))
        // 密码框核对按调用配对:配不上就不记
        val unpaired = run().map { if (it is RunEvent.ActionTarget && it.tool == "phone_type_text") it.copy(callId = "nobody") else it }
        assertNull(RouteRecorder.record(goal, unpaired, 1, TOOLS))
    }

    @Test fun anchorsExcludeNumbersAndTarget() {
        val noisy = Anchors("com.notes", listOf("备忘录", "3条新消息", "新建", "今天天气不错的日子", "一二三四五六七八九十一二三"))
        val events = run().map {
            if (it is RunEvent.ActionTarget && it.tool == "phone_tap") it.copy(before = noisy, after = Anchors("com.notes", listOf("今天天气不错", "新笔记"))) else it
        }
        val tap = RouteRecorder.record(goal, events, 1, TOOLS)!!.steps[1]
        // 数字、目标自己、含输入值的字都不当锚点
        assertEquals(listOf("备忘录"), tap.before.texts)
        assertEquals(listOf("新笔记"), tap.after.texts)
        assertTrue(RouteAnchors.stable("全部笔记"))
        for (s in listOf("12:30", "¥25", "2026-10-23", "", "一二三四五六七八九十一二三")) assertFalse(s, RouteAnchors.stable(s))
    }

    @Test fun readFlowStopCutsTheReadPhase() {
        // S3:页面流在结果页停下交还读价,之后模型的滚动、进详情、返回不进路线
        val stop = RunEvent.State(3, "rule_flow_end", "jd.shop.search steps=2 reason=stop:results are on screen now: answer from the cards")
        val after = listOf(
            target(7, "phone_scroll", """{"direction":"down"}""", before = editor, after = editor),
            target(8, "phone_tap", """{"ref":"@e5"}""", newBtn, before = editor, after = home),
            target(9, "phone_back", "{}", before = home, after = editor),
        )
        val base = run()
        val end = base.indexOfFirst { it is RunEvent.Verifier }
        val events = base.subList(0, end).map { if (it is RunEvent.ActionTarget) it.copy(atMs = 1) else it } + stop + after + base.subList(end, base.size)
        assertEquals(listOf("phone_launch_app", "phone_tap", "phone_type_text"), RouteRecorder.record(goal, events, 1, TOOLS)!!.steps.map { it.tool })
        // 不是读结果的停下(拒点、页面对不上)不截
        val guard = RunEvent.State(3, "rule_flow_end", "jd.shop.search steps=0 reason=guard:forbidden")
        val events2 = base.subList(0, end).map { if (it is RunEvent.ActionTarget) it.copy(atMs = 1) else it } + guard + after + base.subList(end, base.size)
        assertEquals(6, RouteRecorder.record(goal, events2, 1, TOOLS)!!.steps.size)
    }

    @Test fun noEffectiveStepMeansNoRoute() {
        val events = run().map { if (it is RunEvent.ActionTarget) it.copy(effective = false) else it }
        assertNull(RouteRecorder.record(goal, events, 1, TOOLS))
    }

    @Test fun incompleteBatchStepMeansNoRoute() {
        val gap = RunEvent.ActionTarget(3, 3, "phone_back", "{}", null, Anchors(null, emptyList()), Anchors(null, emptyList()), true, "c3.2",
            source = "batch", incomplete = true)
        assertNull(RouteRecorder.record(goal, run(gap), 1, TOOLS))
        // 批里取到了目标的子步和单步一样记
        val sub = RunEvent.ActionTarget(3, 3, "phone_back", "{}", null, editor, editor, true, "c3.2", source = "batch")
        assertEquals(listOf("phone_launch_app", "phone_tap", "phone_back", "phone_type_text"), RouteRecorder.record(goal, run(sub, result(3, "phone_back", """{"ok":true,"changed":true}""", "c3.2")), 1, TOOLS)!!.steps.map { it.tool })
    }

    // ---------- 0.6.10:问过用户、固定输入词、只读的辅助调用 ----------

    private val settings = Anchors("com.android.settings", listOf("设置", "搜索设置"))
    private val searchBox = Selector("EditText", "搜索设置", "search_src_text", listOf(80, 49, 261, 77), 0, true)

    /** 设置里搜一个原话里没有的词(S16-a「关于平板」、S26-a「设备名称」)。 */
    private fun searched(word: String, goal: String, sel: Selector = searchBox, pkg: Anchors = settings, vararg middle: RunEvent) = listOf(
        RunEvent.TaskStarted(0, goal, "m"),
        target(1, "phone_launch_app", """{"package":"${pkg.packageName}"}""", before = Anchors(null, emptyList()), after = pkg),
        result(1, "phone_launch_app", """{"ok":true}"""),
        *middle,
        target(2, "phone_tap", """{"ref":"@e1"}""", sel, before = pkg, after = pkg),
        result(2, "phone_tap", """{"ok":true,"changed":true}"""),
        target(3, "phone_type_text", """{"ref":"@e1","text":"$word"}""", sel, before = pkg, after = pkg),
        result(3, "phone_type_text", """{"ok":true,"secret":false}"""),
        target(4, "phone_tap", """{"ref":"@e5"}""", Selector("TextView", "", null, listOf(0, 200, 999, 260), 0), before = pkg, after = pkg),
        result(4, "phone_tap", """{"ok":true,"changed":true}"""),
        RunEvent.TaskEnded(6, "succeeded", "好了"),
    )

    @Test fun fixedSearchWordIsKeptVerbatim() {
        val goal = "看看平板的型号是多少"
        val r = RouteRecorder.record(goal, searched("关于平板", goal), 1, TOOLS)!!
        assertEquals(goal, r.template)
        assertEquals(0, r.slots)
        assertEquals("关于平板", Json.parseToJsonElement(r.steps[2].argsJson).jsonObject["text"]!!.jsonPrimitive.content)
        assertNotNull(RouteRecorder.record("把平板改个名字", searched("设备名称", "把平板改个名字"), 1, TOOLS))
        // 已确认系统搜索框中的公共设置词即使出现在原话里也保留字面量。
        val withSlot = "在设置里搜蓝牙"
        assertEquals(withSlot, RouteRecorder.record(withSlot, searched("蓝牙", withSlot), 1, TOOLS)!!.template)
    }

    @Test fun fixedWordsThatMayBePersonalAreNotKept() {
        val goal = "看看平板的型号是多少"
        // 太长、带数字、手机号、邮箱、一个字、称呼
        for (w in listOf("一二三四五六七八九十一二三", "关于平板2", "13812345678", "a@b.cn", "关", "王先生")) {
            assertNull(w, RouteRecorder.record(goal, searched(w, goal), 1, TOOLS))
        }
        // 夹带原话里的私有片段(人名、日期):不当固定词
        val g2 = "给张三发个提醒"
        assertNull(RouteRecorder.record(g2, searched("张三提醒", g2), 1, TOOLS))
        assertNull(RouteRecorder.record("看下明天的安排", searched("明天日程", "看下明天的安排"), 1, TOOLS))
        // 不是搜索框、也不在系统设置里(表单里填的名字、备注):不记
        val form = Selector("EditText", "收件人", "n:id/to", listOf(0, 100, 999, 160), 0, true)
        val shop = Anchors("com.taobao.taobao", listOf("确认订单"))
        assertNull(RouteRecorder.record(goal, searched("李四", goal, form, shop), 1, TOOLS))
        // 普通 App 的搜索框可以
        assertNotNull(RouteRecorder.record("买点水果", searched("车厘子", "买点水果", Selector("EditText", "", "n:id/search_input", listOf(0, 80, 999, 140), 0), shop), 1, TOOLS))
        // 聊天、地图、打车类 App 里的搜索也不记(搜的多半是人、地址)
        val wx = Anchors("com.tencent.mm", listOf("微信"))
        assertNull(RouteRecorder.record("看看群消息", searched("家人", "看看群消息", Selector("EditText", "搜索", "n:id/search", listOf(0, 80, 999, 140), 0), wx), 1, TOOLS))
        // 密码框照旧不记
        val secret = searched("关于平板", goal).map { if (it is RunEvent.ToolResult && it.tool == "phone_type_text") it.copy(resultJson = """{"ok":true}""") else it }
        assertNull(RouteRecorder.record(goal, secret, 1, TOOLS))
        // 公共搜索词重复出现不需要强行绑槽;任意私有词仍不能这样放行。
        val twice = "搜蓝牙看看蓝牙"
        assertEquals(0, RouteRecorder.record(twice, searched("蓝牙", twice), 1, TOOLS)!!.slots)
        assertNull(RouteRecorder.record("搜私人名称看看私人名称", searched("私人名称", "搜私人名称看看私人名称"), 1, TOOLS))
    }

    /** 2026-11-11 魅族铺量 S23-a、S14-a:办成了、方向也对,路线却因为点的项的名字绑不成槽整条没记,结果卡片上没有分享入口。 */
    @Test fun targetNameInGoalButNotBindableIsKeptAsIs() {
        val settingsPkg = Anchors("com.android.settings", listOf("默认应用"))
        fun tapping(goal: String, word: String, vararg names: String) = searched(word, goal, pkg = settingsPkg).toMutableList().apply {
            val end = indexOfFirst { it is RunEvent.TaskEnded }
            names.forEachIndexed { i, n ->
                val id = "n$i"
                add(end + 2 * i, target(10 + i, "phone_tap", """{"ref":"@e$i"}""", Selector("TextView", n, null, listOf(0, 300, 999, 380), 0, true),
                    before = settingsPkg, after = settingsPkg.copy(texts = listOf(n)), callId = id))
                add(end + 2 * i + 1, result(10 + i, "phone_tap", """{"ok":true,"changed":true}""", callId = id))
            }
        }
        // 「浏览器」在原话里出现两次:照原样按名字记
        val browser = "默认浏览器改成系统自带的浏览器"
        val r = RouteRecorder.record(browser, tapping(browser, "默认应用", "浏览器"), 1, TOOLS)!!
        assertEquals(browser, r.template)
        assertEquals("浏览器", r.steps.last().target!!.name)
        // 电池养护在真实系统搜索框里是公共设置词,不再让其子串影响后续控件。
        val battery = "打开电池养护，最多只充到 80%"
        val b = RouteRecorder.record(battery, tapping(battery, "电池养护", "电池", "充电上限"), 1, TOOLS)!!
        assertEquals(battery, b.template)
        assertEquals(listOf("电池", "充电上限"), b.steps.takeLast(2).map { it.target!!.name })
        // 一个字、人名这类照旧整条不记
        assertNull(RouteRecorder.record("写个字写", tapping("写个字写", "关于平板", "写"), 1, TOOLS))
        val person = "给张三发消息，再看看张三的朋友圈"
        assertNull(RouteRecorder.record(person, tapping(person, "关于平板", "张三"), 1, TOOLS))
    }

    @Test fun answeredAskIsRecordedWithAnswerMergedIntoGoal() {
        val asked = arrayOf<RunEvent>(
            RunEvent.ModelReply(1, 1, "", "ask_user", "{}", null, null, null),
            RunEvent.State(1, "waiting_input", "搜什么?"),
            result(1, "ask_user", "{\"ok\":true}", callId = "a"),
        )
        val goal = ai.xianhuang.agent.core.lushu.ShareGoal.of("在设置里搜一下",
            listOf(ai.xianhuang.agent.core.agent.Interaction("ask", "搜什么?", answer = "蓝牙")))
        assertEquals("在设置里搜一下（蓝牙）", goal)
        val r = RouteRecorder.record(goal, searched("蓝牙", goal, middle = *asked), 1, TOOLS, allowAsk = true)!!
        assertEquals(goal, r.template)
        // 没答上的照旧不记
        val noAnswer = searched("蓝牙", goal, middle = *(asked + RunEvent.State(1, "no_answer", "?")))
        assertNull(RouteRecorder.record(goal, noAnswer, 1, TOOLS, allowAsk = true))
    }

    private fun cmd(step: Int, command: String, id: String = "rc$step") = arrayOf<RunEvent>(
        RunEvent.ModelReply(step.toLong(), step, "", "run_command", kotlinx.serialization.json.buildJsonObject { put("command", JsonPrimitive(command)) }.toString(), null, null, null),
        RunEvent.ToolResult(step.toLong(), step, "run_command", """{"ok":true,"exitCode":0}""", null, null, callId = id),
    )

    @Test fun readOnlySandboxCommandsDoNotSpoilTheRoute() {
        val goal = "看看平板的型号是多少"
        for (c in listOf(
            "huanger phone system_command '{\"command\":\"settings get secure android_id_hint\"}'",
            "huanger phone system_command '{\"command\":\"getprop ro.product.model\"}' 2>&1 | head -5",
            "huanger phone list_apps '{}' | grep -o 设置",
        )) {
            val r = RouteRecorder.record(goal, searched("关于平板", goal, middle = *cmd(1, c)), 1, TOOLS)
            assertNotNull(c, r)
            // 路线里只有界面步骤
            assertTrue(r!!.steps.none { it.tool == "run_command" })
        }
        for (c in listOf(
            "huanger phone system_command '{\"command\":\"settings put global adb_enabled 1\"}'",
            "huanger phone tap '{\"ref\":\"@e1\"}'",
            "curl https://example.com > /workspace/a.html",
            "echo hi > /workspace/a.txt",
            "rm -rf /workspace/x",
            "getprop ro.product.model; \$(rm x)",
        )) assertNull(c, RouteRecorder.record(goal, searched("关于平板", goal, middle = *cmd(1, c)), 1, TOOLS))
        // 结果配不上只读的调用(同一步两次 run_command、只有结果没有调用):不认
        assertNull(RouteRecorder.record(goal, searched("关于平板", goal, middle = *arrayOf(RunEvent.ToolResult(1, 1, "run_command", """{"ok":true}""", null, null))), 1, TOOLS))
        val two = cmd(1, "getprop ro.product.model") + cmd(1, "rm -rf /workspace/x", "rc1b")
        assertNull(RouteRecorder.record(goal, searched("关于平板", goal, middle = *two), 1, TOOLS))
    }

    @Test fun readOnlyBizQueriesDoNotSpoilTheRoute() {
        val batch = ai.xianhuang.agent.core.cap.biz.BizBatchTool { emptyMap() }
        val change = ai.xianhuang.agent.core.cap.biz.RemoteBizTool(ai.xianhuang.agent.core.cap.biz.BizToolItem("biz_trip_join", group = "trip", kind = "mutation", risk = "self_change"))
        val query = ai.xianhuang.agent.core.cap.biz.RemoteBizTool(ai.xianhuang.agent.core.cap.biz.BizToolItem("biz_trip_search", group = "trip"))
        val tools = ai.xianhuang.agent.core.tool.ToolIndex(TOOLS.names.mapNotNull { TOOLS[it] } + listOf(batch, change, query))
        val goal = "看看平板的型号是多少"
        fun used(tool: String) = searched("关于平板", goal, middle = *arrayOf(
            RunEvent.ModelReply(1, 1, "", tool, "{}", null, null, null),
            RunEvent.ToolResult(1, 1, tool, """{"ok":true}""", null, null, callId = "b")))
        assertNotNull(RouteRecorder.record(goal, used("biz_batch"), 1, tools))
        assertNotNull(RouteRecorder.record(goal, used("biz_trip_search"), 1, tools))
        assertNull(RouteRecorder.record(goal, used("biz_trip_join"), 1, tools))
        // 读网页不是辅助调用(在另一块屏上做事)
        assertNull(RouteRecorder.record(goal, used("web_read_page"), 1, tools))
    }

    /** XH2-011:电商类 App 里原话没有的控件名(上一个任务的搜索历史、商品名)不按名字记;界面固定文字和原话里的字照旧。 */
    @Test fun commerceNamesNotInGoalAreNotRecorded() {
        val pdd = "com.xunmeng.pinduoduo"
        val g = "在拼多多找减脂零食"
        val page = Anchors(pdd, listOf("历史搜索", "综合"))
        val box = Selector("EditText", "搜索", "$pdd:id/search_input", listOf(80, 49, 900, 77), 0, true)
        val events = listOf(
            RunEvent.TaskStarted(0, g, "m"),
            target(1, "phone_launch_app", """{"package":"$pdd"}""", before = Anchors(null, emptyList()), after = page),
            result(1, "phone_launch_app", """{"ok":true}"""),
            target(2, "phone_tap", "{}", Selector("TextView", "冬季棉拖鞋高帮", null, listOf(0, 200, 300, 240), 0, true), page, page),
            result(2, "phone_tap", """{"ok":true}"""),
            target(3, "phone_tap", "{}", box, page, page),
            result(3, "phone_tap", """{"ok":true}"""),
            target(4, "phone_type_text", """{"text":"减脂零食"}""", box, page, page),
            result(4, "phone_type_text", """{"ok":true,"secret":false}"""),
            target(5, "phone_tap", "{}", Selector("TextView", "去皮鸭腿高蛋白健身代餐", null, listOf(0, 300, 499, 600), 0, true), page, page),
            result(5, "phone_tap", """{"ok":true}"""),
            target(6, "phone_tap", "{}", Selector("TextView", "综合", null, listOf(0, 100, 100, 140), 0, true), page, page),
            result(6, "phone_tap", """{"ok":true}"""),
            RunEvent.TaskEnded(7, "succeeded", "找到了"),
        )
        val r = RouteRecorder.record(g, events, 0, TOOLS)!!
        assertEquals("在拼多多找{1}", r.template)
        assertEquals(Selector("TextView", "", null, listOf(0, 200, 300, 240), 0, false), r.steps[1].target)
        assertEquals(box, r.steps[2].target)
        assertEquals("", r.steps[4].target!!.name)
        assertEquals("综合", r.steps[5].target!!.name)
    }
}
