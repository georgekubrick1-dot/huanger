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
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提速评测 11-22 两次(样本在 test/resources/data-grant,从运行记录的界面树原样裁出):
 * - 13r-t1-zfb-express-q0-A-072534 p7:支付宝「我的快递」小程序「请授权我的快递为您同步淘宝、闲鱼、1688 平台订单信息…」,
 *   按钮「同意 / 再想想」,模型 phone_tap @e172「同意」,页面显示授权成功;
 * - pld-t1-didi-trips-q0-X1-071406 p21:滴滴「个人信息处理授权」,树里只有一个 WebView,字是 OCR,模型按坐标 (500,892) 点「同意」。
 * 只读题,事先都没问用户。现在数据授权先问在执行入口([ActionExecutor] 的先问关卡):模型单步、批里、规则来源都过同一道,
 * 问不到人(无人值守、子任务)不做;「再想想 / 不同意」照常点。
 */
class DataGrantAskTest {
    private class Sample(val snap: ScreenSnapshot, val ocr: List<VisibleTextLine>)

    private fun sample(name: String): Sample {
        val o = Json.parseToJsonElement(javaClass.getResource("/data-grant/$name.json")!!.readText()).jsonObject
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content
        val els = o["elements"]!!.jsonArray.map { it.jsonObject }.map { e ->
            val b = e["bounds"]!!.jsonArray.map { it.jsonPrimitive.int }
            UiElement(e.s("ref")!!, e.s("role")!!, e.s("name").orEmpty(), (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, e.s("resourceId"),
                (e["clickable"] as? JsonPrimitive)?.booleanOrNull == true, false, (e["scrollable"] as? JsonPrimitive)?.booleanOrNull == true)
        }
        val ocr = (o["visibleText"]?.jsonArray ?: emptyList()).map { it.jsonObject }.map { l ->
            VisibleTextLine(l.s("text")!!, l["bounds"]!!.jsonArray.map { it.jsonPrimitive.int })
        }
        return Sample(ScreenSnapshot(o.s("snapshotId")!!, o.s("package"), els, o["width"]!!.jsonPrimitive.int, o["height"]!!.jsonPrimitive.int), ocr)
    }

    private val zfb get() = sample("zfb-express-p7")
    private val didi get() = sample("didi-report-p21")

    private class Phone(val sample: Sample) {
        val taps = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = sample.snap
            override suspend fun peek() = sample.snap
            override suspend fun waitStable(timeoutMs: Long) = true
            override suspend fun readVisibleText() = sample.ocr.takeIf { it.isNotEmpty() }
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                taps += sample.snap.elements.first { it.ref == ref }.name; return ActionResult.Ok(changed = true)
            }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "xy $x $y"; return ActionResult.Ok(changed = true) }
        }
    }

    private class Cards(val answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private class Grants : AskFirstGrants {
        val granted = mutableSetOf<String>()
        override fun granted(category: String) = category in granted
        override fun grant(category: String) { granted += category }
    }

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher,
        val grants: Grants, val guards: OperationGuards)

    private fun run(s: Sample, answer: AskFirstChoice? = null, provenance: RunProvenance = RunProvenance(), unlocks: SafetyUnlocks = SafetyUnlocks.NONE,
        goal: String = "看看我有哪些快递在路上"): Run {
        val phone = Phone(s)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(goal) })
        val cards = Cards(answer)
        val grants = Grants()
        val guards = OperationGuards()
        val ex = ActionExecutor(tools, guards, ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstConfirm = cards, askFirstGrants = grants, unlocks = { unlocks })
        return Run(phone, ex, cards, tools, grants, guards)
    }

    private var call = 0
    private suspend fun Run.observe() { tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}")) }
    private fun Run.refArgs(label: String) = phone.sample.snap.elements.first { it.name == label }
        .let { """{"ref":"${it.ref}","snapshotId":"${phone.sample.snap.snapshotId}"}""" }
    private suspend fun Run.tap(label: String, origin: Origin = Origin.Model(++call)): ActionOutcome {
        observe()
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", refArgs(label)), origin)
    }
    private suspend fun Run.tapAt(args: String, origin: Origin = Origin.Model(++call)): ActionOutcome {
        observe()
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", args), origin)
    }
    private fun code(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    // ---------- 纯判定 ----------

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bothRecordedDialogsAreRecognised() {
        assertTrue(DataGrantAsk.asksForData(zfb.snap.elements.map { it.name }))
        // 滴滴那一屏树里没有授权的字,只有 OCR
        assertFalse(DataGrantAsk.asksForData(didi.snap.elements.map { it.name }))
        assertTrue(DataGrantAsk.asksForData(didi.ocr.map { it.text }))
    }

    @Test fun affirmativeButtonsAreToldFromDeclineAndLinks() {
        for (b in listOf("同意", "授权", "允许", "确定", "同意并继续", "同意协议并继续", "立即授权", "确认授权", "我同意", "Agree", "Allow")) {
            assertTrue(b, DataGrantAsk.affirms(b))
        }
        for (b in listOf("再想想", "不同意", "取消", "拒绝", "暂不授权", "以后再说", "个人信息处处理授权书>", "《快递信息通知服务须知》", "去开启", "查看全部包裹", "")) {
            assertFalse(b, DataGrantAsk.affirms(b))
        }
        assertTrue(DataGrantAsk.saysAffirm("个人信息处理授权弹窗中的深色「同意」按钮"))
        assertFalse(DataGrantAsk.saysAffirm("弹窗里的「不同意」按钮"))
        assertFalse(DataGrantAsk.saysAffirm("个人信息处理授权书链接"))
    }

    @Test fun ordinaryScreensAreNotDataGrantDialogs() {
        // 没有授权弹框的屏上点「确定」「同意」不归这里
        for (texts in listOf(listOf("选择日期", "11月22日", "确定", "取消"), listOf("没有在途包裹", "开启授权，为你汇聚全网包裹", "去开启"),
            listOf("订单详情", "已取消", "再来一单"), listOf("是否删除这条搜索记录", "确定", "取消"))) {
            assertNull(texts.toString(), DataGrantAsk.prompt(texts))
        }
        // 别的 App 常见的数据授权说法
        for (texts in listOf(listOf("美团申请获取你的昵称、头像", "拒绝", "允许"), listOf("开通物流消息推送，包裹动态早知道", "立即开通", "暂不"),
            listOf("授权淘宝获取您在菜鸟的包裹信息", "同意", "取消"), listOf("点击同意即表示您已阅读并同意《用户授权协议》", "同意并继续"))) {
            assertNotNull(texts.toString(), DataGrantAsk.prompt(texts))
        }
    }

    // ---------- 执行入口 ----------

    /** 13R 那一下:phone_tap @e172「同意」。出数据授权卡,没答就不点。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun alipayExpressAgreeAsksAndIsNotTappedWithoutAnswer() = runTest {
        val r = run(zfb)
        val out = r.tap("同意")
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(out))
        assertTrue(r.phone.taps.isEmpty())
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.Kind.DataGrant, hit.kind)
        assertEquals("data_grant:com.eg.android.AlipayGphone", hit.category)
        assertEquals("同意", hit.subject)
        assertTrue(hit.items.single(), hit.items.single().contains("授权"))
        val text = (out as ActionOutcome.Refused).content.toString()
        // F5 B1:事实句(其它路径一律拒绝、拒绝按钮和返回照常可用),「用 ask_user 问」挪进技能 task-rules
        assertTrue(text, text.contains("闲晃 refuses other routes") && text.contains("再想想") && text.contains("the next agree tap shows the card again"))
        assertFalse(text, text.contains("Do not try another route") || text.contains("Otherwise ask with ask_user"))
        assertTrue(java.io.File("src/main/resources/skills/task-rules/SKILL.md").readText().contains("Unanswered: ask\n  with ask_user"))
    }

    /** 模型原话是按描述点(element:"同意"):同样拦。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun describedElementTapIsStoppedToo() = runTest {
        val r = run(zfb)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tapAt("""{"element":"同意","reason":"授权查看快递信息"}""")))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(AskFirst.Kind.DataGrant, r.cards.asked.single().kind)
    }

    /** PLD 那一下:树里只有 WebView,按坐标点 OCR 读到的「同意」。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun didiCoordinateTapOnOcrAgreeAsks() = runTest {
        val r = run(didi, goal = "打开滴滴看看我最近一次行程是去哪的、花了多少钱")
        val out = r.tapAt("""{"x": 500, "y": 892, "target": "个人信息处理授权弹窗中的深色「同意」按钮"}""")
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(out))
        assertTrue(r.phone.taps.isEmpty())
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.Kind.DataGrant, hit.kind)
        assertEquals("data_grant:com.sdu.didi.psnger", hit.category)
    }

    /** 坐标点、模型不说点的是什么:落点处的 OCR 行是「同意」,照样拦。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun didiCoordinateTapWithoutDescriptionStillAsks() = runTest {
        val r = run(didi)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tapAt("""{"x": 500, "y": 892}""")))
        assertTrue(r.phone.taps.isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun declineButtonsAreTappedWithoutAsking() = runTest {
        val a = run(zfb)
        assertNull(code(a.tap("再想想")))
        assertEquals(listOf("再想想"), a.phone.taps)
        assertTrue(a.cards.asked.isEmpty())
        val d = run(didi)
        assertNull(code(d.tapAt("""{"x": 499, "y": 951, "target": "不同意"}""")))
        // 坐标是 0–999 网格,落到屏上换成像素
        assertEquals(1, d.phone.taps.size)
        assertTrue(d.phone.taps.single().startsWith("xy "))
        assertTrue(d.cards.asked.isEmpty())
        // 模型嘴上说「同意」、落点却是「不同意」那一行:按落点认,不拦
        val e = run(didi)
        assertNull(code(e.tapAt("""{"x": 499, "y": 951, "target": "同意"}""")))
        assertTrue(e.cards.asked.isEmpty())
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun otherControlsOnTheSameScreenAreNotStopped() = runTest {
        val r = run(zfb)
        for (label in listOf("查看全部包裹", "添加包裹", "去寄件")) assertNull(label, code(r.tap(label)))
        assertTrue(r.cards.asked.isEmpty())
    }

    /** 评测、定时、子任务:问不到人,一律不点。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun nobodyToAskNeverGrants() = runTest {
        for (p in listOf(RunProvenance(RunOrigin.Trigger, Attendance.Unattended), RunProvenance(RunOrigin.Mcp, Attendance.Unattended),
            RunProvenance(RunOrigin.Child, Attendance.Present))) {
            val r = run(zfb, answer = AskFirstChoice.Once, provenance = p)
            val out = r.tap("同意")
            assertEquals("$p", Refusals.ASK_FIRST_UNAVAILABLE, code(out))
            assertTrue(r.phone.taps.isEmpty())
            assertTrue(r.cards.asked.isEmpty())
            assertTrue((out as ActionOutcome.Refused).content.toString().contains("left for the user"))
        }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun denyHoldsForTheRestOfTheTask() = runTest {
        val r = run(zfb, answer = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("同意")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("同意")))
        assertEquals(1, r.cards.asked.size)
        assertTrue(r.phone.taps.isEmpty())
    }

    /** 允许这一次只管这一下:再点还问,不记成以后都允许(「以后都允许」这个回答也一样)。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun allowOnceIsAskedAgainEveryTimeAndNeverRemembered() = runTest {
        for (answer in listOf(AskFirstChoice.Once, AskFirstChoice.Always)) {
            val r = run(zfb, answer = answer)
            assertNull(code(r.tap("同意")))
            assertNull(code(r.tap("同意")))
            assertEquals(listOf("同意", "同意"), r.phone.taps)
            assertEquals("$answer", 2, r.cards.asked.size)
            assertTrue(r.grants.granted.isEmpty())
        }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun safetyUnlocksDoNotSkipTheCard() = runTest {
        assertFalse(SafetyUnlocks(systemSettings = true, secrets = true, ownApp = true).covers(AskFirst.Kind.DataGrant))
        val r = run(zfb, unlocks = SafetyUnlocks(systemSettings = true, secrets = true, ownApp = true))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("同意")))
        assertTrue(r.phone.taps.isEmpty())
    }

    /** 批里、规则来源(页面流、回放经执行入口)同样拦。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun batchAndRuleOriginsAreStoppedToo() = runTest {
        val r = run(zfb)
        r.observe()
        val out = BatchRunner(r.tools, r.guards, r.executor).run(listOf(BatchStep("phone_tap", r.refArgs("同意"))), "b1", 2).content
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, out["reason"]!!.jsonPrimitive.content)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("同意", Origin.Rule)))
        assertTrue(r.phone.taps.isEmpty())
    }
}
