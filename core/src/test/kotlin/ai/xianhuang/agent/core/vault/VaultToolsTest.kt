package ai.xianhuang.agent.core.vault

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 密码箱:两个工具只在用户当面在对话里发起的任务里有;明文不进工具结果、运行记录和发给模型的历史;
 * 不授权、锁定、找不到框时什么也不填,明文用完清零。
 */
class VaultToolsTest {
    /** 测试用的假密码(不是任何真实密码)。 */
    private val fake = "975318"

    private class Port(var unlockAs: (VaultUseRequest) -> VaultUnlock, var saveAs: VaultSave = VaultSave.Saved(false)) : VaultPort {
        val asked = mutableListOf<VaultUseRequest>()
        val saved = mutableListOf<VaultSaveRequest>()
        val issued = mutableListOf<SecretText>()
        override suspend fun entries() = listOf("支付宝支付密码")
        override suspend fun save(request: VaultSaveRequest): VaultSave { saved += request; return saveAs }
        override suspend fun unlock(request: VaultUseRequest): VaultUnlock { asked += request; return unlockAs(request).also { if (it is VaultUnlock.Granted) issued += it.secret } }
        override suspend fun appLabel(packageName: String) = "支付宝"
    }

    /** 记下填进去的字;[field] 为 false 时屏上没有能填的地方(不问用户)。 */
    private class Screen(private val field: Boolean = true) : ScreenPort by FakeScreen() {
        var typed: String? = null
        override suspend fun fillSecret(ref: String?, snapshotId: String?, plain: Boolean, unlock: suspend (VaultFillTarget) -> SecretText?): ActionResult {
            if (!field) return ActionResult.Failed("vault_no_field")
            val s = unlock(VaultFillTarget("com.eg.android.AlipayGphone", password = true)) ?: return ActionResult.Failed("not_authorized")
            typed = s.withChars { String(it) }
            return ActionResult.Ok(changed = true, hint = "keypad", secret = true)
        }
    }

    private fun spec(origin: RunOrigin = RunOrigin.Ui, attendance: Attendance = Attendance.Present, readOnly: Boolean = false, parent: RunId? = null) =
        RunSpec(RunId("r"), "付款", "t", provenance = RunProvenance(origin, attendance), readOnly = readOnly, parent = parent)

    private fun granted(): (VaultUseRequest) -> VaultUnlock = { VaultUnlock.Granted(SecretText(fake.toCharArray())) }

    private fun names(spec: RunSpec, port: VaultPort? = Port(granted())) =
        toolDispatcher(Screen(), runSpec = spec, vault = port).definitions().map { it.name }.toSet()

    @Test fun offeredOnlyWhenTheUserIsHereInTheChat() {
        val both = setOf("vault_save", "phone_vault_fill")
        assertEquals(both, names(spec()) intersect both)
        assertTrue(names(spec(), port = null).intersect(both).isEmpty())
        for (s in listOf(
            spec(origin = RunOrigin.Trigger), spec(origin = RunOrigin.Mcp), spec(origin = RunOrigin.Channel),
            spec(attendance = Attendance.Unattended), spec(attendance = Attendance.Reachable),
            spec(readOnly = true), spec(parent = RunId("p")),
        )) assertTrue("$s", names(s).intersect(both).isEmpty())
    }

    @Test fun fillNeverPutsThePasswordInTheResult() = runBlocking {
        val port = Port(granted())
        val screen = Screen()
        val d = toolDispatcher(screen, runSpec = spec(), vault = port)
        val r = d.execute(Part.ToolCall("c", "phone_vault_fill", """{"entry":"支付宝支付密码","reason":"为 ¥36.50 的订单付款"}"""), ActionPass())
        assertEquals(JsonPrimitive(true), r.content["filled"])
        assertEquals(JsonPrimitive("keypad"), r.content["how"])
        assertEquals(fake, screen.typed)
        assertFalse(r.content.toString().contains(fake))
        assertFalse(r.record.toString().contains(fake))
        // 卡片上写在哪个 App、哪一项、为什么
        val asked = port.asked.single()
        assertEquals("支付宝", asked.app); assertEquals("支付宝支付密码", asked.entry); assertEquals("为 ¥36.50 的订单付款", asked.reason)
        // 用完清零
        assertTrue(port.issued.single().wiped)
    }

    @Test fun declinedLockedAndUnavailableEnterNothing() = runBlocking {
        for ((answer, code) in listOf(
            VaultUnlock.Declined to "vault_declined", VaultUnlock.Locked(null) to "vault_locked",
            VaultUnlock.Locked(1_000L) to "vault_locked", VaultUnlock.Unavailable("key_invalidated") to "vault_unavailable",
        )) {
            val screen = Screen()
            val r = toolDispatcher(screen, runSpec = spec(), vault = Port({ answer }))
                .execute(Part.ToolCall("c", "phone_vault_fill", """{"entry":"支付宝支付密码","reason":"付款"}"""), ActionPass())
            assertEquals(JsonPrimitive(code), r.content["error"])
            assertNull(screen.typed)
        }
    }

    @Test fun noFieldMeansTheUserIsNotAsked() = runBlocking {
        val port = Port(granted())
        val r = toolDispatcher(Screen(field = false), runSpec = spec(), vault = port)
            .execute(Part.ToolCall("c", "phone_vault_fill", """{"entry":"支付宝支付密码","reason":"付款"}"""), ActionPass())
        assertEquals(JsonPrimitive("vault_no_field"), r.content["error"])
        assertTrue(port.asked.isEmpty())
    }

    @Test fun unknownEntryListsNamesWithoutAsking() = runBlocking {
        val port = Port(granted())
        val r = toolDispatcher(Screen(), runSpec = spec(), vault = port)
            .execute(Part.ToolCall("c", "phone_vault_fill", """{"entry":"微信支付密码","reason":"付款"}"""), ActionPass())
        assertEquals(JsonPrimitive("vault_missing"), r.content["error"])
        assertTrue(r.content.toString().contains("支付宝支付密码"))
        assertTrue(port.asked.isEmpty())
    }

    @Test fun loginWithoutSavedPasswordIsSteeredToSaveOnceNotHandOver() = runBlocking {
        // 0.6.16 小米 14(代码推断、未见现场):12306 没登录直接交回用户,没走密码箱。没存过:提示先 vault_save 让用户录一次再填
        val port = Port(granted())
        val d = toolDispatcher(Screen(), runSpec = spec(), vault = port)
        val r = d.execute(Part.ToolCall("c", "phone_vault_fill", """{"entry":"12306登录密码","reason":"登录 12306 查看本人车票"}"""), ActionPass())
        assertEquals(JsonPrimitive("vault_missing"), r.content["error"])
        val msg = r.content.toString()
        assertTrue(msg, "vault_save" in msg && "login" in msg)
        assertTrue(port.asked.isEmpty())
        val saved = d.execute(Part.ToolCall("c2", "vault_save", """{"entry":"12306登录密码","type":"digits"}"""), ActionPass())
        assertEquals(JsonPrimitive(true), saved.content["saved"])
        assertEquals("12306登录密码", port.saved.single().entry)
        // App 名字里的号码不算密码;真像密码的长数字照旧不收
        assertEquals("交管12123登录密码", VaultLabels.clean("交管12123登录密码"))
        assertNull(VaultLabels.clean("12306密码 975318"))
        assertNull(VaultLabels.clean("123067"))
        // 工具说明:登录墙先用密码箱,只有短信码、人脸、验证码交人
        val defs = d.definitions().associate { it.name to it.description }
        assertTrue("login" in defs.getValue("phone_vault_fill") && "vault_save" in defs.getValue("phone_vault_fill"))
        assertTrue("login" in defs.getValue("vault_save"))
    }

    /** 0729 审查 P-L8:type 必填,不再默认当纯数字支付密码收(身份证号会卡在数字键盘上)。 */
    @Test fun saveRequiresAType() = runBlocking {
        val port = Port(granted())
        val d = toolDispatcher(Screen(), runSpec = spec(), vault = port)
        val missing = d.execute(Part.ToolCall("c", "vault_save", """{"entry":"身份证"}"""), ActionPass())
        assertTrue(missing.content.toString(), missing.content.toString().contains("type"))
        assertTrue(port.saved.isEmpty())
        d.execute(Part.ToolCall("c2", "vault_save", """{"entry":"身份证","type":"id_number"}"""), ActionPass())
        assertEquals(ai.xianhuang.agent.core.vault.VaultKind.of("id_number"), port.saved.single().kind)
    }

    @Test fun saveTakesANameNeverThePassword() = runBlocking {
        val port = Port(granted())
        val d = toolDispatcher(Screen(), runSpec = spec(), vault = port)
        val ok = d.execute(Part.ToolCall("c", "vault_save", """{"entry":"支付宝支付密码","type":"digits"}"""), ActionPass())
        assertEquals(JsonPrimitive(true), ok.content["saved"])
        // 模型把密码当名字传进来:不收,也不出卡片
        val bad = d.execute(Part.ToolCall("c2", "vault_save", """{"entry":"支付密码 975318","type":"digits"}"""), ActionPass())
        assertEquals(JsonPrimitive("vault_bad_name"), bad.content["error"])
        assertEquals(1, port.saved.size)
        port.saveAs = VaultSave.Declined
        assertEquals(JsonPrimitive("vault_declined"), d.execute(Part.ToolCall("c3", "vault_save", """{"entry":"银行卡密码","type":"digits"}"""), ActionPass()).content["error"])
    }

    private fun msg(r: ai.xianhuang.agent.core.tool.ToolExecution) = (r.content["message"] as JsonPrimitive).content

    @Test fun savedResultSaysSavedAndHowToUseItWithoutThePassword() = runBlocking {
        val port = Port(granted(), saveAs = VaultSave.Saved(replaced = true))
        val r = toolDispatcher(Screen(), runSpec = spec(), vault = port)
            .execute(Part.ToolCall("c", "vault_save", """{"entry":"支付宝支付密码","purpose":"支付宝付款","type":"digits"}"""), ActionPass())
        assertEquals(JsonPrimitive(true), r.content["ok"])
        assertEquals(JsonPrimitive(true), r.content["saved"])
        assertEquals(JsonPrimitive("支付宝支付密码"), r.content["entry"])
        assertEquals(JsonPrimitive(true), r.content["replaced"])
        val m = msg(r)
        assertTrue(m, m.contains("已存入密码箱：支付宝支付密码"))
        assertTrue(m, m.contains("Saved successfully"))
        assertTrue(m, m.contains("phone_vault_fill"))
        // 不能让模型以为没存上
        assertTrue(m, m.contains("not a sign that saving failed"))
        assertFalse(r.content.toString().contains(fake))
        assertFalse(r.record.toString().contains(fake))
    }

    @Test fun eachSaveFailureSaysNothingWasSavedAndWhy() = runBlocking {
        for ((answer, expect) in listOf(
            VaultSave.Declined to Triple("vault_declined", "cancelled", true),
            VaultSave.TimedOut to Triple("vault_timeout", "waited too long", true),
            VaultSave.Locked(60_000L) to Triple("vault_locked", "cooling down", true),
            VaultSave.Locked(null) to Triple("vault_locked", "clear the vault in Settings", false),
            VaultSave.Unavailable("key_invalidated") to Triple("vault_unavailable", "(key_invalidated)", false),
        )) {
            val r = toolDispatcher(Screen(), runSpec = spec(), vault = Port(granted(), saveAs = answer))
                .execute(Part.ToolCall("c", "vault_save", """{"entry":"支付宝支付密码","type":"digits"}"""), ActionPass())
            val (code, why, recoverable) = expect
            assertEquals("$answer", JsonPrimitive(false), r.content["ok"])
            assertEquals("$answer", JsonPrimitive(code), r.content["error"])
            assertEquals("$answer", JsonPrimitive(recoverable), r.content["recoverable"])
            val m = msg(r)
            assertTrue(m, m.startsWith("Nothing was saved"))
            assertTrue(m, m.contains(why))
            assertFalse(m, m.contains("已存入"))
            assertNull(r.content["saved"])
        }
    }

    @Test fun passwordStaysOutOfEventsAndModelHistory() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val m = FakeModel(
            ModelReply(listOf(Part.ToolCall("v1", "phone_vault_fill", """{"entry":"支付宝支付密码","reason":"付款"}""")), StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("已经输好了"),
            ai.xianhuang.agent.core.testing.answerReply("已经输好了"),
        )
        val screen = Screen()
        AgentLoop(m, toolDispatcher(screen, runSpec = spec(), vault = Port(granted())), "BASE", sink = sink).run("用密码箱付款")
        assertEquals(fake, screen.typed)
        assertFalse(events.toString().contains(fake))
        assertFalse(m.requests.toString().contains(fake))
        assertTrue(events.any { it is RunEvent.ToolResult && it.tool == "phone_vault_fill" })
    }

    @Test fun lockoutCountsAndCooldown() {
        assertNull(VaultLockout.blockedUntil(VaultLockout.FREE_TRIES, 0, 1))
        assertEquals(60_000L, VaultLockout.blockedUntil(VaultLockout.FREE_TRIES + 1, 0, 1))
        assertEquals(120_000L, VaultLockout.blockedUntil(VaultLockout.FREE_TRIES + 2, 0, 1))
        assertNull(VaultLockout.blockedUntil(VaultLockout.FREE_TRIES + 1, 0, 60_000))
        assertEquals(Long.MAX_VALUE, VaultLockout.blockedUntil(VaultLockout.MAX_FAILURES, 0, Long.MAX_VALUE - 1))
        assertTrue(VaultLockout.validPin("012345".toCharArray()))
        assertFalse(VaultLockout.validPin("12345".toCharArray()))
        assertFalse(VaultLockout.validPin("12345a".toCharArray()))
    }

    @Test fun secretTextHidesAndWipes() {
        val s = SecretText(fake.toCharArray())
        assertFalse(s.toString().contains(fake))
        assertFalse("$s".contains(fake))
        s.wipe()
        assertTrue(s.wiped)
        assertTrue((0 until s.length).all { s[it] == '\u0000' })
    }

    @Test fun keypadNeedsAllTenDigitsInTheLowerHalf() {
        fun key(d: Int, x: Int, y: Int) = UiElement("@e$d", "button", "$d", x, y, listOf(0, 0, 100, 60), null, true, false, false)
        val keys = (0..9).map { key(it, 100 + it * 50, 2000) }
        assertEquals(10, VaultKeypad.find(keys, 2400)!!.size)
        assertNull(VaultKeypad.find(keys.drop(1), 2400))
        assertNull(VaultKeypad.find(keys.map { it.copy(centerY = 300) }, 2400))
    }
}
