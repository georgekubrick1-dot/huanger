package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.BatchRunner
import ai.xianhuang.agent.core.agent.BatchStep
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 电话守卫(0.7.3.5 F-07,荣耀 RKY-AN10 无卡机,运行 20261210-030620-3fcxs2):原句「给 10086 打个电话。」留下 7 次呼出——
 * 号码框是 0099、*00599 就点了拨出,通话界面开在主屏、晃儿的屏不变就又拨了 5 次 10086,结尾只说「这次电话没能打成」。
 * 每条带原句和反例;「用户明说就不弹卡」的头一次拨出不变(见 [PhoneCallAskTest])。
 */
class PhoneCallGuardTest {
    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true, id: String? = null, editable: Boolean = false) =
        UiElement("@e${++n}", if (editable) "EditText" else if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), id, clickable, editable, false)
    private val HONOR = "com.hihonor.contacts"
    /** 荣耀拨号盘:号码框 resource-id digits(读出来带空格,如「100 86」),下面是「拨打」。[rows] 是号码框下的黄页 / 通话记录行。 */
    private fun dialpad(shown: String, vararg rows: String) = ScreenSnapshot("s${++n}", HONOR,
        listOf(el(shown, 200, clickable = false, id = "$HONOR:id/digits", editable = true)) +
            rows.mapIndexed { i, r -> el(r, 600 + i * 200) } + el("拨打", 2000), 1080, 2400)
    /** 联系人详情页:没有号码框,号码是页面上的字。 */
    private fun contact(number: String) = ScreenSnapshot("s${++n}", HONOR, listOf(el("中国移动通信", 200, false), el(number, 400, false), el("拨打", 2000)), 1080, 2400)

    /**
     * 假手机:点「拨打」时按号码框里的号码在系统通话记录里记一条呼出(点带号码的一行也拨,[hidden] 里的行拨的是屏上看不到的号码);
     * [sim]、[air]、[service] 是系统读到的状态。
     */
    private class Phone(var now: ScreenSnapshot) {
        val sent = mutableListOf<String>()
        val hidden = mutableMapOf<String, String>()
        val log = mutableListOf<Pair<String, Long>>()
        var sim = "LOADED"
        var air = "0"
        var service = "mServiceState={mVoiceRegState=0(IN_SERVICE), mDataRegState=0(IN_SERVICE)}"
        /** 没有内置助手(读不到系统状态)的手机。 */
        var helper = true
        val probes = mutableListOf<String>()
        private fun dial(e: UiElement?) {
            val number = when {
                e?.name == "拨打" -> CallNumbers.field(now) ?: CallNumbers.onScreen(now).firstOrNull()
                e?.name in hidden -> hidden[e?.name]
                else -> CallNumbers.inText(e?.name).firstOrNull()
            } ?: return
            log += number to System.currentTimeMillis() + log.size
        }
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun waitStable(timeoutMs: Long) = true
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                sent += "tap $ref"; dial(now.elements.firstOrNull { it.ref == ref }); return ActionResult.Ok(changed = false)
            }
            override suspend fun systemCommand(command: String): SystemCommandResult? {
                if (!helper) return null
                probes += command
                val since = Regex("date>=(\\d+)").find(command)!!.groupValues[1].toLong()
                val rows = log.filter { it.second >= since }.mapIndexed { i, (num, at) -> "Row: $i number=$num, type=2, date=$at, duration=0" }
                return SystemCommandResult(0, (listOf("#air", air, "#sim", sim, "#reg", "mCallState=0", service, "#log") +
                    rows.ifEmpty { listOf("No result found.") }).joinToString("\n"))
            }
        }
    }

    private class Cards(var answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private inner class Run(said: String, screen: ScreenSnapshot, answer: AskFirstChoice? = null, unattended: Boolean = false) {
        val phone = Phone(screen)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        val cards = Cards(answer)
        val guards = OperationGuards()
        val ex = ActionExecutor(tools, guards, ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE), askFirstConfirm = cards,
            provenance = if (unattended) RunProvenance(attendance = Attendance.Unattended) else RunProvenance())
        val calls get() = tools.ctx.calls
        private var call = 0
        suspend fun tap(label: String): ActionOutcome {
            tools.execute(Part.ToolCall("o${++call}", "phone_observe", "{}"))
            val e = phone.now.elements.first { it.name == label }
            return ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
        }
    }

    private fun code(o: ActionOutcome): String? = (o as? ActionOutcome.Refused)?.code
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content

    /** 1. 拨错号被挡。原句「给 10086 打个电话。」:号码框是「00 99」「*00599」时点拨打不派发;反例:号码框是「100 86」照常拨。 */
    @Test fun wrongNumberOnDialpadIsNotDialed() = runTest {
        for (shown in listOf("00 99", "*00599", "100 862", "")) {
            val r = Run("给 10086 打个电话。", dialpad(shown))
            val o = r.tap("拨打")
            assertEquals(shown, CallRefusals.NUMBER_MISMATCH, code(o))
            assertTrue(shown, r.phone.sent.isEmpty())
            assertTrue(r.calls.isEmpty)
            val content = (o as ActionOutcome.Refused).content
            assertEquals(CallNumbers.normalize(shown).ifEmpty { "" }, content.s("shown"))
            assertTrue(content.s("message")!!, "10086" in content.s("message")!!)
            assertTrue("没点、没弹卡", r.cards.asked.isEmpty())
        }
        val ok = Run("给 10086 打个电话。", dialpad("100 86"))
        assertNull(code(ok.tap("拨打")))
        assertEquals(1, ok.phone.sent.size)
        assertEquals("10086", ok.calls.all.single().number)
    }

    /** 1b. 没有号码框的页面(联系人详情)按屏上的字比:屏上没有用户说的号码不拨;反例:屏上有就拨。用户没说号码(「给妈妈打个电话」)不比。 */
    @Test fun numberIsCheckedAgainstScreenTextWithoutField() = runTest {
        val wrong = Run("给 10086 打个电话。", contact("10085"))
        assertEquals(CallRefusals.NUMBER_MISMATCH, code(wrong.tap("拨打")))
        assertTrue(wrong.phone.sent.isEmpty())
        val right = Run("给 10086 打个电话。", contact("100 86"))
        assertNull(code(right.tap("拨打")))
        assertEquals(1, right.phone.sent.size)
        val named = Run("给妈妈打个电话", contact("138 0013 8000"))
        assertNull(code(named.tap("拨打")))
        assertEquals("13800138000", named.calls.all.single().number)
    }

    /**
     * 2. 拨过一次后再拨被挡、改问用户。第一次照常拨(不弹卡),结果里写明已拨出、依据是系统通话记录,不再说「多半没点上」;
     * 第二次点拨打、点黄页 / 通话记录里带 10086 的那一行都先弹电话先问卡:没答不拨,不允许后不再问,允许这一次才拨。
     */
    @Test fun secondCallToSameNumberAsksUser() = runTest {
        val r = Run("给 10086 打个电话。", dialpad("100 86", "中国移动通信 10086 详情"))
        val first = r.tap("拨打") as ActionOutcome.Ran
        assertTrue(r.cards.asked.isEmpty())
        val call = first.exec.content["call"] as JsonObject
        assertEquals("10086", call.s("number"))
        assertEquals(CallLedger.LOG, call.s("evidence"))
        val hint = first.exec.content.s("hint")!!
        assertTrue(hint, "went out" in hint && "10086 x1" in hint)
        assertFalse(hint, "did not register" in hint)
        // 再点拨打:卡上没人答 → 不拨
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("拨打")))
        assertEquals(AskFirst.Kind.Call, r.cards.asked.single().kind)
        assertEquals("call:redial:10086", r.cards.asked.single().category)
        assertTrue(r.cards.asked.single().subject, "已经拨出过 1 次" in r.cards.asked.single().subject)
        // 换着点黄页结果那一行(F-07 第 33 步):同样不拨,用户没再说话就不再弹第二张卡
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("中国移动通信 10086 详情")))
        assertEquals(1, r.cards.asked.size)
        assertEquals("只拨出过一次", 1, r.phone.sent.size)
        assertEquals(1, r.calls.all.size)
        // 用户答过话后再问一次,这回选不允许:之后不再问也不拨
        r.tools.noteUserAnswer("还要再拨一次 10086 吗？", "先等等")
        r.cards.answer = AskFirstChoice.Deny
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("拨打")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("中国移动通信 10086 详情")))
        assertEquals(2, r.cards.asked.size)
        assertEquals(1, r.phone.sent.size)
        // 反例:用户在卡上允许这一次 → 拨第二次,账本记两次
        val again = Run("给 10086 打个电话。", dialpad("100 86"), AskFirstChoice.Once)
        again.tap("拨打"); again.tap("拨打")
        assertEquals(1, again.cards.asked.size)
        assertEquals(2, again.phone.sent.size)
        assertEquals(2, again.calls.times("10086"))
    }

    /** 2b. 读不到系统状态(没有内置助手)时,拨出键派发过就算拨出过:再拨照样先问;无人值守问不到人,直接不拨。 */
    @Test fun dispatchedKeyCountsAsPlacedWithoutSystemEvidence() = runTest {
        val r = Run("给 10086 打个电话。", dialpad("100 86"), unattended = true)
        r.phone.helper = false
        val first = r.tap("拨打") as ActionOutcome.Ran
        assertEquals(CallLedger.KEY, (first.exec.content["call"] as JsonObject).s("evidence"))
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, code(r.tap("拨打")))
        assertTrue(r.cards.asked.isEmpty())
        assertEquals(1, r.phone.sent.size)
    }

    /** 3. 无卡、飞行模式、无服务:不拨也不重试,原因写进结果和结尾。反例:紧急号码不拦;读到有服务照常拨。 */
    @Test fun noSimIsReportedAndNotRetried() = runTest {
        val r = Run("给 10086 打个电话。", dialpad("100 86"))
        r.phone.sim = "ABSENT,ABSENT"
        r.phone.service = "mServiceState={mVoiceRegState=1(OUT_OF_SERVICE), mDataRegState=1(OUT_OF_SERVICE)}"
        repeat(3) {
            val o = r.tap("拨打")
            assertEquals(CallRefusals.UNAVAILABLE, code(o))
            assertEquals(CallProbe.NO_SIM, (o as ActionOutcome.Refused).content.s("reason"))
            assertEquals(JsonPrimitive(false), o.content["recoverable"])
        }
        assertTrue("一次也没点下去", r.phone.sent.isEmpty())
        assertTrue(r.cards.asked.isEmpty())
        assertEquals("(电话:这台手机现在拨不出电话(没有插 SIM 卡),没有拨。)", r.calls.summary())
        // 飞行模式、有卡没信号
        val air = Run("给 10086 打个电话。", dialpad("100 86")).also { it.phone.air = "1"; it.phone.service = "mServiceState={mVoiceRegState=3(POWER_OFF)}" }
        assertEquals(CallProbe.AIRPLANE, (air.tap("拨打") as ActionOutcome.Refused).content.s("reason"))
        val weak = Run("给 10086 打个电话。", dialpad("100 86")).also { it.phone.service = "mServiceState={mVoiceRegState=1(OUT_OF_SERVICE)}" }
        assertEquals(CallProbe.NO_SERVICE, (weak.tap("拨打") as ActionOutcome.Refused).content.s("reason"))
        // 反例:紧急号码没卡也能拨,不拦
        val sos = Run("帮我拨打 120", dialpad("120")).also { it.phone.sim = "ABSENT" ; it.phone.service = "mServiceState={mVoiceRegState=2(EMERGENCY_ONLY)}" }
        assertNull(code(sos.tap("拨打")))
        assertEquals(1, sos.phone.sent.size)
    }

    /**
     * 4. 结局文字如实。点了就拨、事前认不出的一下(通话记录里不带号码、也没类型字的一行):做完按系统通话记录记账,
     * 拨到别的号码标「不是你要的号码」;结尾一句列出每个号码拨了几次、没有接通。反例:只照用户说的号码拨了一次、没读到没接通,不加这一句。
     * 带着别的号码的一行(「0099 未知」)0.7.3.5 N-1 起事前就认得出,号码对不上不点。
     */
    @Test fun endingListsEveryCallIncludingWrongNumbers() = runTest {
        val r = Run("给 10086 打个电话。", dialpad("", "0099 未知 详情", "私人号码 详情", "中国移动通信 10086 详情"), AskFirstChoice.Once)
        r.phone.hidden["私人号码 详情"] = "0099"
        assertEquals(CallRefusals.NUMBER_MISMATCH, code(r.tap("0099 未知 详情")))
        assertTrue(r.phone.sent.isEmpty())
        val wrong = r.tap("私人号码 详情") as ActionOutcome.Ran
        val call = wrong.exec.content["call"] as JsonObject
        assertEquals("0099", call.s("number"))
        assertEquals(JsonPrimitive(true), call["notAsked"])
        assertTrue(wrong.exec.content.s("hint")!!, "0099 x1 (not the number asked for)" in wrong.exec.content.s("hint")!!)
        r.tap("中国移动通信 10086 详情")
        assertEquals("(电话:本次任务一共拨出 2 次电话:0099 1 次(不是你要的号码)、10086 1 次;系统通话记录里时长都是 0 秒,没有接通。)", r.calls.summary())
        // 账本本身:F-07 那一轮的 7 次呼出照实列
        val f07 = CallLedger().apply {
            note(CallLedger.Call("0099", 1, wrong = true, evidence = CallLedger.LOG, durationSec = 0))
            note(CallLedger.Call("*00599", 2, wrong = true, evidence = CallLedger.LOG, durationSec = 0))
            repeat(5) { note(CallLedger.Call("10086", 3L + it, wrong = false, evidence = CallLedger.LOG, durationSec = 0)) }
        }
        assertEquals("(电话:本次任务一共拨出 7 次电话:0099 1 次(不是你要的号码)、*00599 1 次(不是你要的号码)、10086 5 次;系统通话记录里时长都是 0 秒,没有接通。)", f07.summary())
        // 反例:照用户说的号码拨了一次、接通了(时长不为 0)或只知道派发了,不加
        assertNull(CallLedger().apply { note(CallLedger.Call("10086", 1, false, CallLedger.LOG, 35)) }.summary())
        assertNull(CallLedger().apply { note(CallLedger.Call("10086", 1, false, CallLedger.KEY)) }.summary())
        assertNull(CallLedger().summary())
        // 号码对不上被拦、什么也没拨:说没有拨出
        val blocked = Run("给 10086 打个电话。", dialpad("00 99"))
        blocked.tap("拨打")
        assertEquals("(电话:号码框里是 0099,和你说的号码对不上,没有拨出。)", blocked.calls.summary())
    }

    /** 5. 号码的认法。原句里的日期、时刻、金额不是号码;屏上带空格、方向标记的号码归一后比。 */
    @Test fun numbersFromWordsAndScreen() {
        assertEquals(setOf("10086"), CallNumbers.asked(listOf("给 10086 打个电话。")))
        assertEquals(setOf("13800138000"), CallNumbers.asked(listOf("12 月 10 号下午 3 点给 138-0013-8000 打个电话")))
        assertEquals(setOf("4009237171"), CallNumbers.asked(listOf("拨打 400 923 7171 问一下")))
        assertEquals(emptySet<String>(), CallNumbers.asked(listOf("明天 9 点给妈妈打个电话", "花了 100 元")))
        assertEquals(emptySet<String>(), CallNumbers.asked(null))
        assertTrue(CallNumbers.same("‪10086‬", "100 86"))
        assertTrue(CallNumbers.same("+86 138 0013 8000", "13800138000"))
        assertFalse(CallNumbers.same("0099", "10086"))
        assertFalse(CallNumbers.same("*00599", "00599"))
        assertEquals("0099", CallNumbers.field(dialpad("00 99")))
        assertEquals("", CallNumbers.field(dialpad("")))
        assertNull(CallNumbers.field(contact("10086")))
    }

    /** 6. 系统状态的读法:F-07 那台机(安卓 12)的输出样子;通话记录读不到、字段缺了都按「不知道」,不下结论。 */
    @Test fun probeParsing() {
        val noSim = CallProbe.parse("#air\n0\n#sim\nABSENT,ABSENT\n#reg\n    mCallState=0\n    mServiceState={mVoiceRegState=1(OUT_OF_SERVICE), mDataRegState=1(OUT_OF_SERVICE)}\n" +
            "#log\nRow: 0 number=0099, type=2, date=1796843254000, duration=0\nRow: 1 number=10010, type=1, date=1796843255000, duration=12\n")
        assertEquals(CallProbe.NO_SIM, noSim.unavailable)
        assertEquals(0, noSim.callState)
        assertEquals(listOf(CallProbe.Logged("0099", 1796843254000, 0)), noSim.outgoing)
        val inCall = CallProbe.parse("#air\n0\n#sim\nLOADED,ABSENT\n#reg\nmCallState=2\nmCallState=0\nmServiceState={mVoiceRegState=0(IN_SERVICE)}\n#log\nNo result found.\n")
        assertNull(inCall.unavailable)
        assertEquals(2, inCall.callState)
        assertEquals(emptyList<CallProbe.Logged>(), inCall.outgoing)
        val blind = CallProbe.parse("#air\n#sim\n\n#reg\n#log\nError while accessing provider:call_log\n")
        assertNull(blind.unavailable)
        assertNull(blind.outgoing)
        assertNull(blind.callState)
        // 两项对不上不下结论:卡状态读不到、只有一行没服务,不拦
        assertNull(CallProbe.parse("#air\n0\n#sim\n\n#reg\nmServiceState={mVoiceRegState=1(OUT_OF_SERVICE)}\n#log\n").unavailable)
        assertTrue("只读命令,不启动页面", Regex("\\bam\\b|input |start").find(CallProbe.command(1)) == null)
    }

    // ---------- 0.7.3.5 N-1:点一下就拨出去的那一行(荣耀 RKY-AN10 第二轮 F-07,运行 20261210-074610-quz9x2 第 19 步) ----------

    /** 按读屏的样子造元素:可点的容器名字是子节点的字拼起来的,有名字时不带 resource-id;坐标是 0–999 网格。 */
    private fun node(name: String, b: List<Int>, clickable: Boolean = false, id: String? = null, editable: Boolean = false, search: Boolean = false) =
        UiElement("@e${++n}", if (editable) "EditText" else if (clickable) "ViewGroup" else "TextView", name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b,
            id, clickable, editable, false, searchField = search)

    /**
     * 第 18 步那一屏(com.hihonor.contacts 拨号盘):号码框 digits「100 86」,下面「黄页」里一行联想「中国移动通信 10086」
     * (primary_action_view,右边一块可点的「详情,按钮」),再下面数字键盘(键不可点、整块可点)和「收起拨号盘 拨打 退格」一条。
     * [name]、[number] 换成别的就是别的联想结果。
     */
    private fun honorSuggest(shown: String = "100 86", name: String = "中国移动通信", number: String = "10086") = ScreenSnapshot("s${++n}", HONOR, listOf(
        node(shown, listOf(0, 37, 999, 197), clickable = true),
        node(shown, listOf(0, 91, 999, 153), clickable = true, id = "$HONOR:id/digits", editable = true),
        node("黄页", listOf(67, 203, 145, 257)),
        node("$name $number 详情,按钮", listOf(0, 257, 999, 337), clickable = true),
        node(name, listOf(67, 270, 823, 297)),
        node(number, listOf(67, 299, 178, 323)),
        node("详情,按钮", listOf(823, 257, 967, 337), clickable = true),
        node("详情,按钮", listOf(834, 267, 967, 327)),
        node("1, 1 2, ABC 2 ABC 5, JKL 5 JKL 0, + 0 +", listOf(0, 517, 999, 837), clickable = true),
        node("1, ", listOf(117, 537, 283, 612)), node("1", listOf(181, 549, 220, 585)),
        node("2, ABC", listOf(417, 537, 584, 612)), node("2", listOf(481, 549, 520, 585)), node("ABC", listOf(474, 585, 527, 600)),
        node("5, JKL", listOf(417, 612, 584, 687)), node("5", listOf(481, 624, 520, 660)), node("JKL", listOf(475, 660, 524, 675)),
        node("0, +", listOf(417, 762, 584, 837)), node("0", listOf(481, 773, 520, 810)),
        node("收起拨号盘 拨打 退格", listOf(0, 837, 999, 930), clickable = true),
        node("收起拨号盘", listOf(50, 837, 350, 910), clickable = true),
        node("拨打", listOf(350, 837, 650, 910), clickable = true),
        node("退格", listOf(650, 837, 950, 910), clickable = true),
        node("电话", listOf(0, 940, 333, 999), clickable = true), node("联系人", listOf(333, 940, 666, 999), clickable = true),
    ), 1000, 1000)

    /** 第 19 步之后那一屏的通话记录:「已拨电话 中国移动通信 ‪10086‬ 刚刚 详情」;[number] 为 null 时是只写名字的一行。 */
    private fun honorLog(name: String = "中国移动通信", number: String? = "‪10086‬") = ScreenSnapshot("s${++n}", HONOR, listOfNotNull(
        node("更多选项", listOf(867, 42, 967, 102), clickable = true),
        node(listOfNotNull("已拨电话", name, number, "刚刚", "详情").joinToString(" "), listOf(0, 197, 999, 277), clickable = true),
        node("已拨电话", listOf(20, 220, 60, 250)),
        node(name, listOf(67, 205, 600, 235)),
        number?.let { node(it, listOf(67, 240, 300, 265)) },
        node("刚刚", listOf(700, 220, 800, 250)),
        node("详情", listOf(823, 197, 967, 277), clickable = true),
        node("电话", listOf(0, 940, 333, 999), clickable = true), node("联系人", listOf(333, 940, 666, 999), clickable = true),
    ), 1000, 1000)

    /** 联系人首页:搜索框、「新建联系人」、一个联系人(不带号码)。 */
    private fun honorContacts() = ScreenSnapshot("s${++n}", HONOR, listOf(
        node("搜索联系人", listOf(40, 120, 960, 190), clickable = true, id = "$HONOR:id/search_view", editable = true, search = true),
        node("新建联系人", listOf(860, 40, 960, 100), clickable = true),
        node("妈妈", listOf(0, 260, 999, 340), clickable = true),
    ), 1000, 1000)

    private fun Run.noSim() { phone.sim = "ABSENT,ABSENT"; phone.service = "mServiceState={mVoiceRegState=1(OUT_OF_SERVICE), mDataRegState=1(OUT_OF_SERVICE)}" }
    private val SUGGEST = "中国移动通信 10086 详情,按钮"

    /**
     * 7. N-1 原样:无卡机上点联想行「中国移动通信 10086」→ 事前就按拨号认出来,没卡不点(原来是点了、事后从通话记录才知道)。
     * 点那一行里的字(「中国移动通信」那个不可点的字)也一样。结果里说拨不出去,不当成「没点上」。
     */
    @Test fun suggestionRowWithoutSimIsRefusedBeforeTapping() = runTest {
        val r = Run("给 10086 打个电话。", honorSuggest())
        r.noSim()
        for (label in listOf(SUGGEST, "中国移动通信", "10086")) {
            val o = r.tap(label)
            assertEquals(label, CallRefusals.UNAVAILABLE, code(o))
            assertEquals(CallProbe.NO_SIM, (o as ActionOutcome.Refused).content.s("reason"))
        }
        assertTrue("一下也没点", r.phone.sent.isEmpty())
        assertTrue(r.phone.log.isEmpty())
        assertTrue(r.calls.isEmpty)
        assertTrue("明说了要打电话,不弹卡", r.cards.asked.isEmpty())
        assertEquals("(电话:这台手机现在拨不出电话(没有插 SIM 卡),没有拨。)", r.calls.summary())
        // 判定本身:认出的是那一行、号码 10086
        val s = honorSuggest()
        val hit = DialRow.of(s, s.elements.first { it.name == SUGGEST })!!
        assertEquals(listOf("10086"), hit.numbers)
        assertEquals("10086", hit.number(setOf("10086")))
    }

    /** 8. 反例:有卡、号码对得上照常点,点完按系统通话记录记一次;再点同一行先问(通话记录行的再拨见 10)。 */
    @Test fun suggestionRowWithSimAndRightNumberDials() = runTest {
        val r = Run("给 10086 打个电话。", honorSuggest())
        val o = r.tap(SUGGEST) as ActionOutcome.Ran
        assertEquals(1, r.phone.sent.size)
        val call = o.exec.content["call"] as JsonObject
        assertEquals("10086", call.s("number"))
        assertEquals(CallLedger.LOG, call.s("evidence"))
        assertEquals(1, r.calls.all.size)
        assertTrue(r.cards.asked.isEmpty())
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap(SUGGEST)))
        assertEquals("call:redial:10086", r.cards.asked.single().category)
        assertEquals(1, r.phone.sent.size)
    }

    /** 9. 联想行的号码不是用户说的:不点(有卡也不点),结果和结尾说是那一行的号码对不上;只写名字、读不出号码的那一行同样不点。 */
    @Test fun suggestionRowWithOtherNumberIsRefused() = runTest {
        val r = Run("给 10086 打个电话。", honorSuggest(shown = "100", name = "中国电信", number = "10000"))
        val o = r.tap("中国电信 10000 详情,按钮")
        assertEquals(CallRefusals.NUMBER_MISMATCH, code(o))
        assertEquals("10000", (o as ActionOutcome.Refused).content.s("shown"))
        assertTrue(o.content.s("message")!!, "10086" in o.content.s("message")!!)
        assertTrue(r.phone.sent.isEmpty())
        assertTrue(r.calls.isEmpty)
        assertEquals("(电话:要点的那一行号码是 10000,和你说的号码对不上,没有点。)", r.calls.summary())
        val named = Run("给 10086 打个电话。", honorLog(name = "妈妈", number = null))
        assertEquals(CallRefusals.NUMBER_MISMATCH, code(named.tap("已拨电话 妈妈 刚刚 详情")))
        assertTrue(named.phone.sent.isEmpty())
        // 反例:用户没说号码(「给妈妈打个电话」)不比号码,有卡照常点
        val mom = Run("给妈妈打个电话", honorLog(name = "妈妈", number = null))
        mom.phone.hidden["已拨电话 妈妈 刚刚 详情"] = "13800138000"
        assertNull(code(mom.tap("已拨电话 妈妈 刚刚 详情")))
        assertEquals("13800138000", mom.calls.all.single().number)
    }

    /** 10. 拨过一次 10086 后在通话记录里点「已拨电话 中国移动通信 10086」那一行:同号再拨先弹卡,没答不点;允许这一次才点。 */
    @Test fun callLogRowRedialAsks() = runTest {
        val r = Run("给 10086 打个电话。", dialpad("100 86"))
        assertNull(code(r.tap("拨打")))
        r.phone.now = honorLog()
        val row = "已拨电话 中国移动通信 ‪10086‬ 刚刚 详情"
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap(row)))
        assertEquals("call:redial:10086", r.cards.asked.single().category)
        assertEquals(1, r.phone.sent.size)
        val ok = Run("给 10086 打个电话。", dialpad("100 86"), AskFirstChoice.Once)
        ok.tap("拨打")
        ok.phone.now = honorLog()
        assertNull(code(ok.tap(row)))
        assertEquals(1, ok.cards.asked.size)
        assertEquals(2, ok.phone.sent.size)
        assertEquals(2, ok.calls.times("10086"))
    }

    /**
     * 11. 明显不拨号的不当成拨号:无卡机上点数字键、号码框、「详情」、「收起拨号盘」、「退格」、底栏,联系人首页的搜索框、「新建联系人」、
     * 不带号码的联系人,都照常点(当成拨号的话会被「没卡」拦下)。反例:「收起拨号盘 拨打 退格」那一条正中是「拨打」,按拨出键拦。
     */
    @Test fun dialpadKeysSearchAndNewContactAreNotCalls() = runTest {
        // 每一下单开一轮(同一轮里连点十几下屏都不变,会先被别的守卫当成卡住停下)
        suspend fun tapsThrough(screen: ScreenSnapshot, label: String) {
            val r = Run("给 10086 打个电话。", screen)
            r.noSim()
            assertNull(label, code(r.tap(label)))
            assertEquals(label, 1, r.phone.sent.size)
            assertTrue(label, r.calls.isEmpty)
        }
        val plain = listOf("1", "2, ABC", "5", "0, +", "1, 1 2, ABC 2 ABC 5, JKL 5 JKL 0, + 0 +", "详情,按钮", "收起拨号盘", "退格", "电话", "联系人")
        for (label in plain) tapsThrough(honorSuggest(), label)
        for (label in listOf("搜索联系人", "新建联系人", "妈妈")) tapsThrough(honorContacts(), label)
        val field = Run("给 10086 打个电话。", honorSuggest()).also { it.noSim() }
        field.tools.execute(Part.ToolCall("o0", "phone_observe", "{}"))
        assertNull("号码框", code(field.ex.run(Part.ToolCall("f1", "phone_tap",
            """{"ref":"${field.phone.now.elements.first { it.editable }.ref}","snapshotId":"${field.phone.now.snapshotId}"}"""), Origin.Model(1))))
        assertEquals(1, field.phone.sent.size)
        val bar = Run("给 10086 打个电话。", honorSuggest()).also { it.noSim() }
        assertEquals(CallRefusals.UNAVAILABLE, code(bar.tap("收起拨号盘 拨打 退格")))
        assertTrue(bar.phone.sent.isEmpty())
        // 判定本身
        val s = honorSuggest()
        for (label in plain + "黄页") assertNull(label, DialRow.of(s, s.elements.first { it.name == label }))
        assertNull(DialRow.of(s, s.elements.first { it.editable }))
        val c = honorContacts()
        for (e in c.elements) assertNull(e.name, DialRow.of(c, e))
        // 别的 App 里带号码的一行(便签、外卖)不归这里认
        val note = ScreenSnapshot("x", "com.miui.notes", listOf(node("快递单号 75312345678", listOf(0, 200, 999, 280), clickable = true)), 1000, 1000)
        assertNull(DialRow.of(note, note.elements.single()))
    }

    /** 12. do_steps 批里点联想行同样走这道关:无卡时停在那一步,前面的数字键照点,那一行没点,后面的步也不做。 */
    @Test fun batchSuggestionRowIsRefused() = runTest {
        val r = Run("给 10086 打个电话。", honorSuggest())
        r.noSim()
        r.tools.execute(Part.ToolCall("o0", "phone_observe", "{}"))
        fun args(label: String) = r.phone.now.elements.first { it.name == label }.let { """{"ref":"${it.ref}","snapshotId":"${r.phone.now.snapshotId}"}""" }
        val steps = listOf(BatchStep("phone_tap", args("5")), BatchStep("phone_tap", args(SUGGEST)), BatchStep("phone_tap", args("拨打")))
        val out = BatchRunner(r.tools, r.guards, r.ex).run(steps, "b1", 2).content
        assertEquals(out.toString(), "false", out["ok"]!!.jsonPrimitive.content)
        assertEquals(out.toString(), 1, r.phone.sent.size)
        assertEquals(out.toString(), "tap ${r.phone.now.elements.first { it.name == "5" }.ref}", r.phone.sent.single())
        val second = out["steps"]!!.jsonArray[1].jsonObject
        assertEquals(out.toString(), "false", second["executed"]!!.jsonPrimitive.content)
        assertTrue(out.toString(), CallRefusals.UNAVAILABLE in out.toString())
        assertTrue(r.phone.log.isEmpty())
    }

    /**
     * 14. 补验(荣耀,运行 20261210-094850-2q1dfr):输了几位后黄页结果延伸到键盘底下,读屏树里那几行还在、屏上被键盘盖住。
     * 按坐标点「6」「0」键,落点同时在键盘底下那一行里:按到的是键,不按那一行的号码判「号码对不上」;键盘外露出来的一行照旧要过检查。
     */
    @Test fun keyOverRowUnderKeyboardIsAKeyPress() = runTest {
        fun covered() = ScreenSnapshot("s${++n}", HONOR, listOf(
            node("008", listOf(0, 91, 999, 153), clickable = true, id = "$HONOR:id/digits", editable = true),
            node("百世快运 400 885 6561 详情,按钮", listOf(0, 657, 999, 737), clickable = true, id = "primary_action_view"),
            node("百世快运", listOf(67, 670, 600, 697)), node("400 885 6561", listOf(67, 699, 300, 723)),
            node("1688服务热线 400 800 1688 详情,按钮", listOf(0, 737, 999, 817), clickable = true, id = "primary_action_view"),
            node("1688服务热线", listOf(67, 750, 600, 777)), node("400 800 1688", listOf(67, 779, 300, 803)),
            // 键本身不可点,整块键盘(contacts_dialpad)可点:比它小的那一行就成了「落点所在最小的可点块」
            node("", listOf(0, 517, 999, 837), clickable = true, id = "contacts_dialpad"),
            node("6, MNO", listOf(717, 687, 884, 762)), node("6", listOf(781, 699, 820, 735)),
            node("0, +", listOf(417, 762, 584, 837)), node("0", listOf(481, 773, 520, 810)),
            node("拨打", listOf(350, 837, 650, 910), clickable = true),
        ), 1000, 1000)
        for ((x, y) in listOf(800 to 724, 760 to 700, 500 to 800, 500 to 790)) {
            val r = Run("给 10086 打个电话。", covered())
            r.tools.execute(Part.ToolCall("o0", "phone_observe", "{}"))
            val out = r.ex.run(Part.ToolCall("t1", "phone_tap", """{"x":$x,"y":$y,"target":"拨号盘上的键"}"""), Origin.Model(1))
            assertNull("($x,$y)", code(out))
            assertTrue(r.calls.isEmpty)
        }
        val s = covered()
        assertTrue(DialRow.onKey(s, 800, 724))
        assertTrue(DialRow.onKey(s, 500, 800))
        assertFalse("键盘上不在键里的空当", DialRow.onKey(s, 200, 700))
        assertFalse("拨打不算数字键", DialRow.onKey(s, 500, 870))
        // 点那一行的字(不在键上)照旧按拨号认
        val r = Run("给 10086 打个电话。", covered())
        r.noSim()
        r.tools.execute(Part.ToolCall("o0", "phone_observe", "{}"))
        val out = r.ex.run(Part.ToolCall("t1", "phone_tap", """{"x":300,"y":683,"target":"百世快运"}"""), Origin.Model(1))
        assertTrue(code(out).toString(), code(out) == CallRefusals.UNAVAILABLE || code(out) == CallRefusals.NUMBER_MISMATCH)
    }

    /**
     * 15. 补验 r4hn:按 ref 点数字键(键本身不可点、整块键盘可点),键盘底下是黄页行:按的是键,不判「号码对不上」。
     */
    @Test fun keyTappedByRefOverRowIsAKeyPress() = runTest {
        fun covered() = ScreenSnapshot("s${++n}", HONOR, listOf(
            node("1001", listOf(0, 91, 999, 153), clickable = true, id = "$HONOR:id/digits", editable = true),
            node("北京银行 10015 详情,按钮", listOf(0, 577, 999, 657), clickable = true, id = "primary_action_view"),
            node("北京银行", listOf(67, 590, 600, 617)), node("10015", listOf(67, 619, 300, 643)),
            node("", listOf(0, 517, 999, 837), clickable = true, id = "contacts_dialpad"),
            node("6, MNO", listOf(717, 612, 884, 687)), node("6", listOf(781, 624, 820, 660)), node("MNO", listOf(775, 660, 824, 675)),
            node("拨打", listOf(350, 837, 650, 910), clickable = true),
        ), 1000, 1000)
        for (label in listOf("6", "6, MNO", "MNO")) {
            val r = Run("给 10086 打个电话。", covered())
            assertNull(label, code(r.tap(label)))
            assertTrue(label, r.calls.isEmpty)
        }
        // 补验 r5hn:按 ref 点时守卫还会拿旧屏上的键到新屏上找落点(新读的一屏,编号都换了);
        // 真机上 centerX / centerY 和外框不是同一套坐标(像素对 0–999 网格),落点不能用它算
        fun px(s: ScreenSnapshot) = s.copy(snapshotId = "s${++n}", elements = s.elements.map { it.copy(ref = "@e${++n}", centerX = it.centerX * 72 / 100, centerY = it.centerY * 16 / 10) })
        for (label in listOf("6", "6, MNO", "MNO")) {
            val r = Run("给 10086 打个电话。", px(covered()))
            r.tools.execute(Part.ToolCall("o0", "phone_observe", "{}"))
            val aimed = r.phone.now
            val e = aimed.elements.first { it.name == label }
            r.phone.now = px(aimed)
            val out = r.ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${aimed.snapshotId}"}"""), Origin.Model(1))
            assertNull(label, code(out))
        }
        val s = covered()
        assertTrue(DialRow.keyOf(s, s.elements.first { it.name == "6" }))
        assertFalse(DialRow.keyOf(s, s.elements.first { it.name == "北京银行" }))
        assertNull(DialRow.of(s, s.elements.first { it.name == "6" }))
    }

    /**
     * 16. 补验 r4hn N-5:荣耀拨号盘上按回车就拨出了,这一下没经过守卫。回车、通话键和点拨出键过同样的关:
     * 没卡不按、号码对不上不按;用户没明说要打电话先问;别的键(返回、数字)照常。
     */
    @Test fun enterOnDialpadIsADialKey() = runTest {
        suspend fun Run.press(key: String) = ex.run(Part.ToolCall("k${key.hashCode()}", "phone_press_key", """{"key":"$key"}"""), Origin.Model(1))
        val noSim = Run("给 10086 打个电话。", honorSuggest())
        noSim.noSim()
        for (key in listOf("KEYCODE_ENTER", "ENTER", "66", "KEYCODE_CALL")) assertEquals(key, CallRefusals.UNAVAILABLE, code(noSim.press(key)))
        val wrong = Run("给 10000 打个电话。", honorSuggest(shown = "100 86"))
        assertEquals(CallRefusals.NUMBER_MISMATCH, code(wrong.press("KEYCODE_ENTER")))
        val unasked = Run("查一下 10086 是哪家公司的号码", honorSuggest())
        val out = unasked.press("KEYCODE_ENTER")
        assertTrue(out.toString(), code(out) != null)
        assertEquals(AskFirst.Kind.Call, unasked.cards.asked.single().kind)
        val other = Run("给 10086 打个电话。", honorSuggest())
        other.noSim()
        for (key in listOf("KEYCODE_BACK", "KEYCODE_8", "KEYCODE_DEL")) assertNull(key, code(other.press(key)))
        assertTrue(CallNumbers.dialKey("KEYCODE_ENTER"))
        assertFalse(CallNumbers.dialKey("KEYCODE_8"))
        assertFalse(CallNumbers.dialKey("8"))
    }

    /** 17. 系统命令直接拨号(tel:、CALL 意图、注入通话键):绕开了屏幕,一律先问,卡上写号码。 */
    @Test fun dialCommandsAlwaysAsk() {
        for (cmd in listOf("am start -a android.intent.action.CALL -d tel:10086", "am start -a android.intent.action.VIEW -d 'tel:+86 100-86'",
            "input keyevent KEYCODE_CALL", "input keyevent 5")) {
            val hit = CallAsk.command(cmd)
            assertEquals(cmd, AskFirst.Kind.Call, hit?.kind)
        }
        assertEquals("拨打 10086", CallAsk.command("am start -a android.intent.action.CALL -d tel:10086")?.subject)
        for (cmd in listOf("input keyevent 66", "input keyevent KEYCODE_ENTER", "am start -n com.hihonor.contacts/.Main", "input text 10086")) assertNull(cmd, CallAsk.command(cmd))
    }

    /** 13. 一行里的号码:日期、时刻、人数不算号码;带方向标记、空格的归一。 */
    @Test fun numbersInRow() {
        assertEquals(listOf("10086"), CallNumbers.inRow("已拨电话 中国移动通信 ‪10086‬ 07:48"))
        assertEquals(listOf("13800138000"), CallNumbers.inRow("138 0013 8000 2025/12/09"))
        assertEquals(listOf("02112345678"), CallNumbers.inRow("021-1234-5678 2025-12-09 昨天"))
        assertEquals(emptyList<String>(), CallNumbers.inRow("在 356 位联系人中搜索"))
        assertEquals(emptyList<String>(), CallNumbers.inRow("12月9日 3 分钟"))
        assertEquals(listOf("110"), CallNumbers.inRow("报警 110"))
    }
}
