package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.USER_PROMPT
import ai.xianhuang.agent.core.tool.UserPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** record_route:对话里确认之后才开副屏录;确认卡片上带「左上角交还」的提醒;敏感的字、不认识的 App 不录。 */
class RecordRouteToolTest {
    private class Port(private val recordingTurn: Boolean = false) : RouteRecordingPort {
        override fun recordingConversation() = recordingTurn
        var recorded: RecordingBrief? = null
        var result: RecordingResult = RecordingResult.Draft(5, true, "看到了车次列表")
        override suspend fun apps() = listOf("com.example.rail" to "示例铁路")
        override fun confirmText(brief: RecordingBrief) = "在${brief.appLabel}里${brief.goal}。录制结束后点左上角交还"
        override fun startLabel() = "开始录制"
        override fun editLabel() = "再改改"
        override suspend fun record(brief: RecordingBrief): RecordingResult { recorded = brief; return result }
    }

    private fun call(port: Port, args: String, answer: String?, asked: MutableList<String> = mutableListOf()) = runBlocking {
        val d = toolDispatcher(FakeScreen(), routeRecording = port)
        d.ctx[USER_PROMPT] = UserPrompt { p, options -> asked += p; assertEquals(listOf("开始录制", "再改改"), options); answer }
        d.execute(Part.ToolCall("c1", "record_route", args), ActionPass()).content
    }

    private val args = """{"app":"铁路","goal":"查到上海的车票","done_when":"看到车次列表","stops":["提交订单前"]}"""

    @Test fun recordsOnlyAfterUserConfirms() {
        val port = Port()
        val asked = mutableListOf<String>()
        val r = call(port, args, "开始录制", asked)
        assertTrue(asked.single().contains("左上角交还"))
        assertEquals(JsonPrimitive(true), r["recorded"])
        assertEquals(JsonPrimitive(5), r["steps"])
        assertEquals("com.example.rail", port.recorded!!.packageName)
        assertEquals(listOf("提交订单前"), port.recorded!!.stops)
    }

    @Test fun editOrNoAnswerDoesNotRecord() {
        val port = Port()
        assertEquals(JsonPrimitive(false), call(port, args, "再改改")["started"])
        assertEquals(JsonPrimitive(false), call(port, args, null)["ok"])
        assertNull(port.recorded)
    }

    @Test fun unknownAppAndSensitiveTextAreRefused() {
        val port = Port()
        assertEquals(JsonPrimitive("app_not_found"), call(port, """{"app":"不存在","goal":"x","done_when":"y"}""", "开始录制")["error"])
        assertEquals(JsonPrimitive("sensitive"), call(port, """{"app":"铁路","goal":"密码是 Abc123456","done_when":"y"}""", "开始录制")["error"])
        assertNull(port.recorded)
    }

    @Test fun rejectedRecordingIsReported() {
        val port = Port().also { it.result = RecordingResult.Rejected(RecordedRoute.Why.Payment) }
        val r = call(port, args, "开始录制")
        assertEquals(JsonPrimitive(false), r["ok"])
        assertEquals(JsonPrimitive("not_shareable"), r["error"])
    }

    @Test fun rejectionAfterMovingForTypingSaysSo() {
        // 0.6.14 Play7T:挪到主屏打字后没计步,不能让模型归因成用户点「录完了」太早
        val port = Port().also {
            it.result = RecordingResult.Rejected(RecordedRoute.Why.TooShort, RecordingResult.MOVED_FOR_TYPING)
        }
        val r = call(port, args, "开始录制")
        assertEquals(JsonPrimitive("not_shareable"), r["error"])
        assertEquals(JsonPrimitive("moved_to_main_for_typing"), r["cause"])
    }

    @Test fun tooShortCarriesHowItEndedAndStepsWithoutBlame() {
        // 0.6.14 Play7T RC1:前台录制点了「录完了」只录到 1 步,模型说成「操作太快、跳了步骤」;带上结束方式和步数,提示词不许归咎
        val port = Port().also {
            it.result = RecordingResult.Rejected(RecordedRoute.Why.TooShort, RecordingResult.FINISHED_BY_USER, steps = 1)
        }
        val r = call(port, args, "开始录制")
        assertEquals(JsonPrimitive("finished_by_user"), r["cause"])
        assertEquals(JsonPrimitive(1), r["steps"])
        val message = (r["message"] as JsonPrimitive).content
        assertTrue(message.contains("finished_by_user"))
        assertTrue(message.contains("went too fast, skipped steps"))
    }

    @Test fun noScreenCarriesTheReadableCause() {
        // 0.6.13 OPPO 回归 P2:只回 NoScreen 时模型只能说「副屏显示不出来」;带上卡在哪一步和那次失败的说明
        val port = Port().also {
            it.result = RecordingResult.NotStarted(StartRefusal.NoScreen, "app_not_in_front", "前台是 com.oplus.battery")
        }
        val r = call(port, args, "开始录制")
        assertEquals(JsonPrimitive("not_started"), r["error"])
        assertEquals(JsonPrimitive("app_not_in_front"), r["cause"])
        assertEquals(JsonPrimitive("前台是 com.oplus.battery"), r["cause_hint"])
        assertTrue(r["message"].toString().contains("app_not_in_front"))
    }

    @Test fun refusalWithoutCauseKeepsTheOldShape() {
        val port = Port().also { it.result = RecordingResult.NotStarted(StartRefusal.NoAccessibility) }
        val r = call(port, args, "开始录制")
        assertEquals(JsonPrimitive("not_started"), r["error"])
        assertNull(r["cause"])
    }

    @Test fun notOfferedWithoutPort() = runBlocking {
        assertFalse(toolDispatcher(FakeScreen()).definitions().any { it.name == "record_route" })
        assertTrue(toolDispatcher(FakeScreen(), routeRecording = Port()).definitions().any { it.name == "record_route" })
    }

    /** 录制对话(「给陈东发微信」):不给任何屏幕工具,晃儿不能自己去 App 里做,只能交给用户录。 */
    @Test fun recordingConversationOffersNoScreenTools() {
        val normal = toolDispatcher(FakeScreen(), routeRecording = Port()).definitions().map { it.name }
        assertTrue(normal.any { it.startsWith("phone_") })
        val port = object : RouteRecordingPort by Port() { override fun recordingConversation() = true }
        val names = toolDispatcher(FakeScreen(), routeRecording = port).definitions().map { it.name }
        assertTrue("record_route" in names)
        assertTrue(names.toString(), names.none { it.startsWith("phone_") || it.startsWith("web_") || it.startsWith("sandbox_") })
    }

    @Test fun kickoffMarksRecordingConversation() {
        val kick = setOf("我想用闲晃的「录制路书」：在副屏上亲手示范一遍，生成一本路书", "I want to record")
        val first = ai.xianhuang.agent.core.agent.Turn(kick.first(), "要录哪个 App？", "succeeded")
        // 第一句就是入口那句
        assertTrue(RecordingKickoff.isRecordingConversation(kick, kick.first(), emptyList()))
        // 接着说的「我要发个微信，给陈东」仍在录制对话里
        assertTrue(RecordingKickoff.isRecordingConversation(kick, "我要发个微信。给陈东。", listOf(first)))
        // 普通对话不是
        assertFalse(RecordingKickoff.isRecordingConversation(kick, "我要发个微信。给陈东。", emptyList()))
        // 已经录成一次之后,接下来的话按普通任务做
        val recorded = first.copy(shareRoute = RecordedRoute.ROUTE_PREFIX + "abc")
        assertFalse(RecordingKickoff.isRecordingConversation(kick, "帮我发出去", listOf(recorded)))
    }

    /**
     * 用户反馈 XH2-006 / XH3-002:从「录制路书」入口进来没录成,之后在同一段对话里说的普通任务也一直没有手机工具。
     * 录制只管开头那几轮:被停下、没做成、来回几轮还没录成,都退出录制。
     */
    @Test fun recordingEndsWhenUserMovesOn() {
        val kick = setOf("我想用闲晃的「录制路书」：在副屏上亲手示范一遍，生成一本路书")
        val first = ai.xianhuang.agent.core.agent.Turn(kick.first(), "要录哪个 App？", "succeeded")
        // kickoff 那轮被停下(没回答 App 就取消):接着说的「用高德打车去中山公园」按普通任务做
        val stopped = first.copy(outcome = "已取消", status = "cancelled")
        assertFalse(RecordingKickoff.isRecordingConversation(kick, "用高德打车去中山公园。", listOf(stopped)))
        // kickoff 那轮没做成(record_route 没开始、出错)
        assertFalse(RecordingKickoff.isRecordingConversation(kick, "帮我在大众点评查一下套餐", listOf(first.copy(status = "failed"))))
        // 「再改改」之后再说一遍:仍在录制
        val edit = ai.xianhuang.agent.core.agent.Turn("我要发个微信给陈东", "要改什么？", "succeeded")
        assertTrue(RecordingKickoff.isRecordingConversation(kick, "改成发给王五", listOf(first, edit)))
        // 来回好几轮还没录成:早就在说别的事了
        val chat = ai.xianhuang.agent.core.agent.Turn("推荐武汉的餐馆", "推荐了三家", "succeeded")
        assertFalse(RecordingKickoff.isRecordingConversation(kick, "这两个店的套餐怎么样", listOf(first, edit, chat)))
    }

    /** 录制那几轮:屏幕工具故意不给,系统提示词如实说明,模型不再编「手机没连上」。 */
    @Test fun recordingConversationExplainsMissingTools() {
        val port = object : RouteRecordingPort by Port() { override fun recordingConversation() = true }
        val d = toolDispatcher(FakeScreen(), routeRecording = port)
        val prompt = d.promptSections(d.definitions(), all = true).joinToString("\n")
        assertTrue(prompt, "「录制路书」" in prompt && "never say it is disconnected" in prompt)
        val normal = toolDispatcher(FakeScreen(), routeRecording = Port())
        assertFalse(normal.promptSections(normal.definitions(), all = true).joinToString("\n").contains("「录制路书」 button"))
    }

    /** 0.6.18.3:录制对话里 ask_user 不给猜出来的选项(不出决策卡),只问开放问题;普通对话照常给选项。 */
    @Test fun recordingConversationAsksWithoutGuessedChoices() = runBlocking {
        val ask = """{"prompt":"要录哪个 App?","options":["微信","支付宝"]}"""
        val rec = toolDispatcher(FakeScreen(), routeRecording = Port(recordingTurn = true))
        val r = rec.execute(Part.ToolCall("c", "ask_user", ask), ActionPass())
        assertNull((r.outcome as ai.xianhuang.agent.core.tool.Outcome.Input).options)
        assertTrue(r.content["note"].toString().contains("open question"))
        val plain = toolDispatcher(FakeScreen(), routeRecording = Port())
        val p = plain.execute(Part.ToolCall("c", "ask_user", ask), ActionPass())
        assertEquals(listOf("微信", "支付宝"), (p.outcome as ai.xianhuang.agent.core.tool.Outcome.Input).options)
    }
}
