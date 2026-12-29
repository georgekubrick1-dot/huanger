package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.action.execution
import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.sandbox.CommandResult
import ai.xianhuang.agent.core.cap.sandbox.FakeSandbox
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import ai.xianhuang.agent.core.cap.web.WebScriptTool
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.Verification
import ai.xianhuang.agent.core.workspace.WorkspacePathCheck
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * F3/E B3:网页、沙箱工具的显式 status(三条模式:派发 → dispatched,自核 → done_verified,拒绝 → refused),
 * 以及 web_interact 回车提交命中不可逆时进账本。在 on 档看给模型的结果;另有一条确认影子档模型看到的不变。
 */
class WebSandboxStatusTest {
    @Before fun on() { Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.On) } }
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private var n = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++n}", name, args)
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content
    private fun web(port: FakeWebPort = FakeWebPort(), ws: ((String) -> WorkspacePathCheck)? = { WorkspacePathCheck.Ok }) =
        toolDispatcher(FakeScreen(), web = port, workspacePath = ws)

    // ---------- web_navigate / web_tabs / web_keep_open:自核,不记账 ----------

    @Test fun navigateLoadedIsVerifiedButNotLedgered() = runTest {
        val d = web()
        val r = d.execute(call("web_navigate", """{"url":"https://shop.example.com/a"}""")).content
        assertEquals("done_verified", r.s("status")); assertEquals("true", r.s("executed"))
        assertTrue(r[ToolStatus.EVIDENCE]!!.jsonObject.s("what")!!.contains("https://shop.example.com/a"))
        assertNull("no_ledger 不给模型看", r[NO_LEDGER])
        assertTrue("导航不进账", d.ctx.effects.isEmpty)
    }

    @Test fun navigateToAppLinkIsRefusedNotFailed() = runTest {
        // 反例:跳 App 的链接没打开,是拒绝,不是 failed
        val r = web().execute(call("web_navigate", """{"url":"https://apps.apple.com/app/id1"}""")).content
        if (r.s("error") == "external_app_link") { assertEquals("refused", r.s("status")); assertEquals("false", r.s("executed")) }
    }

    @Test fun tabsSwitchVerifiedUnknownTabFailed() = runTest {
        val d = web()
        assertEquals("done_verified", d.execute(call("web_tabs", """{"action":"switch","tabId":"t2"}""")).content.s("status"))
        // 反例:没有这个标签
        val bad = d.execute(call("web_tabs", """{"action":"close","tabId":"zz"}""")).content
        assertEquals("failed", bad.s("status"))
        assertTrue(d.ctx.effects.isEmpty)
    }

    @Test fun keepOpenVerified() = runTest {
        val r = web(FakeWebPort().apply { keepAvailable = true }).execute(call("web_keep_open", """{"reason":"用户要视频接着播"}""")).content
        assertEquals("done_verified", r.s("status"))
    }

    // ---------- web_interact ----------

    @Test fun selectWithReadbackIsVerifiedAndLedgered() = runTest {
        val port = FakeWebPort().apply { result = ActionResult.Ok(changed = true, verification = Verification.MATCH) }
        val d = web(port)
        d.execute(call("web_navigate", """{"url":"https://shop.example.com/cart"}"""))
        val sid = d.execute(call("web_observe")).content.s("snapshotId")
        val r = d.execute(call("web_interact", """{"action":"select","ref":"@e2","snapshotId":"$sid","option":"上海"}""")).content
        assertEquals("done_verified", r.s("status"))
        val e = d.ctx.effects.all.single()
        assertEquals(EffectKind.Set, e.kind); assertEquals("web_interact", e.tool)
    }

    @Test fun selectWithoutReadbackOnlyDispatched() = runTest {
        // 反例:端口没回查(verification 为空)的选择只是派发
        val d = web()
        d.execute(call("web_navigate", """{"url":"https://shop.example.com/cart"}"""))
        val sid = d.execute(call("web_observe")).content.s("snapshotId")
        val r = d.execute(call("web_interact", """{"action":"select","ref":"@e2","snapshotId":"$sid","option":"上海"}""")).content
        assertEquals("dispatched", r.s("status"))
        assertTrue(d.ctx.effects.isEmpty)
    }

    private val field = UiElement("@e1", "edit", "明天下午三点到", 500, 500, listOf(0, 400, 999, 600), null, true, true, false, focused = true)

    private fun executor(d: ToolDispatcher) = ai.xianhuang.agent.core.action.ActionExecutor(d, ai.xianhuang.agent.core.guard.OperationGuards(), null,
        gate = {}, recorder = ai.xianhuang.agent.core.action.ActionRecorder(object : ai.xianhuang.agent.core.record.RunSink {
            override fun event(e: ai.xianhuang.agent.core.record.RunEvent) = Unit
        }), autonomous = true, askFirstConfirm = ai.xianhuang.agent.core.action.AskFirstConfirm { ai.xianhuang.agent.core.action.AskFirstChoice.Once })

    @Test fun enterSubmitHitsIrreversibleAndIsLedgered() = runTest {
        // 原句:留言框里打了「明天下午三点到」再回车——是发送,经执行入口进账一次,期望之后读到这段字(工具给的更具体的期望)
        val d = web(FakeWebPort().apply { elements = listOf(field) })
        d.execute(call("web_navigate", """{"url":"https://shop.example.com/cart"}"""))
        d.execute(call("web_observe"))
        val enter = call("web_interact", """{"action":"key","key":"Enter"}""")
        val r = executor(d).run(enter, ai.xianhuang.agent.core.action.Origin.Model(3)).execution().content
        assertEquals("dispatched", r.s("status"))
        val e = d.ctx.effects.all.single()
        assertEquals(EffectKind.Send, e.kind)
        assertEquals(enter.id, e.callId)
        assertEquals("出现「明天下午三点到」", e.expect.describe())
    }

    @Test fun enterSubmitIsLedgeredOnlyOncePerCallId() = runTest {
        // 集成(B2+B3):工具在结果里带期望并标 no_ledger,分发器不记;执行入口经 noteIrreversible 记且只记一条
        val d = web(FakeWebPort().apply { elements = listOf(field) })
        d.execute(call("web_navigate", """{"url":"https://shop.example.com/cart"}"""))
        d.execute(call("web_observe"))
        // 只经分发器(没有执行入口):不进账
        d.execute(call("web_interact", """{"action":"key","key":"Enter"}"""))
        assertTrue("工具自己不记,不可逆那一笔归执行入口", d.ctx.effects.isEmpty)
        val enter = call("web_interact", """{"action":"key","key":"Enter"}""")
        executor(d).run(enter, ai.xianhuang.agent.core.action.Origin.Model(4))
        assertEquals(1, d.ctx.effects.all.count { it.callId == enter.id })
        assertEquals(1, d.ctx.effects.all.size)
        // 反例:Escape 经执行入口也不记
        executor(d).run(call("web_interact", """{"action":"key","key":"Escape"}"""), ai.xianhuang.agent.core.action.Origin.Model(5))
        assertEquals(1, d.ctx.effects.all.size)
    }

    @Test fun harmlessKeyNotLedgered() = runTest {
        // 反例:Escape 不会提交,只派发、不进账
        val d = web(FakeWebPort().apply { elements = listOf(field) })
        d.execute(call("web_navigate", """{"url":"https://shop.example.com/cart"}"""))
        d.execute(call("web_observe"))
        assertEquals("dispatched", d.execute(call("web_interact", """{"action":"key","key":"Escape"}""")).content.s("status"))
        assertTrue(d.ctx.effects.isEmpty)
    }

    @Test fun phoneNotFromUserIsRefused() = runTest {
        val port = FakeWebPort().apply { dialog = ai.xianhuang.agent.core.uistate.PageDialog(ai.xianhuang.agent.core.uistate.PageDialog.PROMPT, "请输入手机号") }
        val d = toolDispatcher(FakeScreen(), web = port, utterances = ai.xianhuang.agent.core.memory.UserUtterances().apply { add("看看这个页面") })
        val r = d.execute(call("web_interact", """{"action":"dialog","answer":"accept","text":"18512345028"}""")).content
        assertEquals("refused", r.s("status")); assertEquals("false", r.s("executed"))
    }

    // ---------- web_upload ----------

    @Test fun uploadDispatchedOutsideRefused() = runTest {
        val d = web()
        d.execute(call("web_navigate", """{"url":"https://shop.example.com/cart"}"""))
        val sid = d.execute(call("web_observe")).content.s("snapshotId")
        val ok = d.execute(call("web_upload", """{"ref":"@e2","snapshotId":"$sid","paths":["/workspace/inbox/发票.pdf"]}""")).content
        assertEquals("dispatched", ok.s("status"))
        assertEquals("出现「发票.pdf」", d.ctx.effects.all.single().expect.describe())
        // 反例:工作区外的文件被拒,没执行
        val bad = d.execute(call("web_upload", """{"ref":"@e2","snapshotId":"$sid","paths":["/sdcard/a.jpg"]}""")).content
        assertEquals("refused", bad.s("status")); assertEquals(1, d.ctx.effects.all.size)
    }

    // ---------- web_script 汇总 ----------

    private fun exec(ok: Boolean, extra: Map<String, JsonPrimitive> = emptyMap()) =
        ToolExecution(JsonObject(mapOf("ok" to JsonPrimitive(ok)) + extra))

    @Test fun scriptSummarizesWriteSteps() {
        assertEquals("done_verified", WebScriptTool.summarize(exec(true), emptyList()).content.s("status"))
        assertEquals("done_verified", WebScriptTool.summarize(exec(true), listOf(ToolStatusKind.DoneVerified)).content.s("status"))
        // 反例:有一步只是派发,整体只是派发
        assertEquals("dispatched", WebScriptTool.summarize(exec(true), listOf(ToolStatusKind.DoneVerified, ToolStatusKind.Dispatched)).content.s("status"))
        assertEquals("partial", WebScriptTool.summarize(exec(true), listOf(ToolStatusKind.Dispatched, ToolStatusKind.Failed)).content.s("status"))
        val stopped = WebScriptTool.summarize(exec(false, mapOf("counts_as_failure" to JsonPrimitive(false))), emptyList()).content
        assertEquals("refused", stopped.s("status"))
        val broke = WebScriptTool.summarize(exec(false), listOf(ToolStatusKind.Dispatched)).content
        assertEquals("failed", broke.s("status")); assertEquals("true", broke.s("executed"))
    }

    // ---------- 沙箱 ----------

    private fun box(sb: FakeSandbox = FakeSandbox()) = toolDispatcher(FakeScreen(), sandbox = sb, workspace = { "w" })

    @Test fun runCommandDispatchedNotLedgered() = runTest {
        val sb = FakeSandbox().apply { next = { CommandResult(0, false, false, 5, "ok", 0, false) } }
        val d = box(sb)
        assertEquals("dispatched", d.execute(call("run_command", """{"command":"echo ok"}""")).content.s("status"))
        // 反例:退出码非 0 是 failed,命令已经跑了
        sb.next = { CommandResult(2, false, false, 5, "err", 0, false) }
        val bad = d.execute(call("run_command", """{"command":"false"}""")).content
        assertEquals("failed", bad.s("status")); assertEquals("true", bad.s("executed"))
        assertTrue(d.ctx.effects.isEmpty)
    }

    @Test fun writeFileVerifiedBySize() = runTest {
        val d = box()
        val r = d.execute(call("write_file", buildJsonObject { put("path", "a.txt"); put("content", "你好") }.toString())).content
        assertEquals("done_verified", r.s("status"))
        assertTrue("沙箱里的写不进用户可见账本", d.ctx.effects.isEmpty)
        // 反例:工作区外拒绝
        val bad = d.execute(call("write_file", buildJsonObject { put("path", "/etc/x"); put("content", "1") }.toString())).content
        assertEquals("refused", bad.s("status"))
    }

    @Test fun shareFileVerifiedByStoreId() = runTest {
        val sb = FakeSandbox()
        java.io.File(sb.workspaceDir("w"), "r.csv").writeText("a,b")
        val d = box(sb)
        val r = d.execute(call("share_file", """{"path":"r.csv"}""")).content
        assertEquals("done_verified", r.s("status"))
        assertEquals("store_id", r[ToolStatus.EVIDENCE]!!.jsonObject.s("by"))
        assertEquals(EffectKind.Create, d.ctx.effects.all.single().kind)
    }

    @Test fun shadowHidesStatusFromModel() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.STATUS_TEXT to Tier.Shadow) }
        val d = box()
        val r = d.execute(call("write_file", buildJsonObject { put("path", "a.txt"); put("content", "1") }.toString()))
        assertNull(r.content["status"]); assertNull(r.content[NO_LEDGER])
        assertEquals("done_verified", r.record[STATUS_RECORD]!!.jsonObject.s("status"))
    }
}
