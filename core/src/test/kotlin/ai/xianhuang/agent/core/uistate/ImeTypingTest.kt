package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.prompt.Feedback
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * N12(QQ 浏览器搜索框打不进字)的输入法通道:
 * 回退顺序(原来的打字在前、输入法在后)、只在读回不一致 / 确实没打进去时启用、切回原输入法、没启用时的说明。
 */
class ImeTypingTest {

    /** 假的输入连接:[text] 是框里的字,选区 [sel];[accepts] 为 false 时交出的字不进框(像 QQ 自绘框对粘贴那样)。 */
    private class FakeLink(
        var text: String = "",
        override var packageName: String? = "com.tencent.mtt",
        override val password: Boolean = false,
        val readable: Boolean = true,
        val accepts: Boolean = true,
        /** 每次核对「编辑器在晃儿正操作的屏和目标窗口上」依次给出的答案;用完沿用最后一个。 */
        val targets: List<Boolean> = listOf(true),
    ) : ImeTyping.EditorLink {
        var sel = text.length to text.length
        val commits = mutableListOf<String>()
        var reads = 0
        var targetChecks = 0
        override fun onTarget(): Boolean = targets[minOf(targetChecks++, targets.size - 1)]
        override fun read() = also { reads++ }.let { if (readable) ImeTyping.Surrounding(text, sel.first, sel.second) else null }
        override fun select(start: Int, end: Int): Boolean { sel = start to end; return true }
        override fun selectAll(): Boolean { sel = 0 to text.length; return true }
        override fun commit(text: String): Boolean {
            commits += text
            if (accepts) {
                this.text = this.text.substring(0, sel.first) + text + this.text.substring(sel.second)
                sel = (sel.first + text.length).let { it to it }
            }
            return true
        }
    }

    // ---------- 只在确实没打进去时启用 ----------

    @Test fun matchedTypingNeverUsesIme() {
        assertEquals(ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Ok(verification = Verification.MATCH), replace = true))
        assertEquals(ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Ok(), replace = true))
    }

    @Test fun readbackMismatchUsesIme() {
        assertEquals(ImeTyping.Need.TYPE, ImeTyping.need(ActionResult.Ok(verification = Verification.MISMATCH, readback = "旧词"), replace = true))
    }

    /** 0.7.3.8 回归 pld 上 QQ 浏览器那 10 次的失败原因:都算确实没打进去。 */
    @Test fun qqBrowserFailuresUseIme() {
        for (reason in listOf("no_focus", "point_not_typed", "input_not_sent", "paste_unavailable")) {
            assertEquals(reason, ImeTyping.Need.TYPE, ImeTyping.need(ActionResult.Failed(reason), replace = true))
        }
    }

    @Test fun stopsAndUnsafeFailuresDoNotUseIme() {
        for (reason in listOf("dispatch_target_changed", "editor_not_visible", "key_input_unconfirmed", "ref_expired", "element_not_found")) {
            assertEquals(reason, ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Failed(reason), replace = true))
        }
    }

    @Test fun unknownReadbackOnlyChecksWhenReplacing() {
        assertEquals(ImeTyping.Need.CHECK, ImeTyping.need(ActionResult.Ok(verification = Verification.UNKNOWN), replace = true))
        assertEquals(ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Ok(verification = Verification.UNKNOWN), replace = false))
    }

    /** 追加时发出去过的(粘了但没看到变化)不再写一次,免得重复;什么都没发出去的才写。 */
    @Test fun appendOnlyWhenNothingWasSent() {
        assertEquals(ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Failed("point_not_typed"), replace = false))
        assertEquals(ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Ok(verification = Verification.MISMATCH), replace = false))
        assertEquals(ImeTyping.Need.TYPE, ImeTyping.need(ActionResult.Failed("input_not_sent"), replace = false))
        assertEquals(ImeTyping.Need.TYPE, ImeTyping.need(ActionResult.Failed("paste_unavailable"), replace = false))
    }

    @Test fun secretOrSwitchedResultsNeverUseIme() {
        assertEquals(ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Ok(verification = Verification.UNKNOWN, secret = true), replace = true))
        assertEquals(ImeTyping.Need.NONE, ImeTyping.need(ActionResult.Ok(verification = Verification.MISMATCH, appSwitched = "com.other"), replace = true))
    }

    // ---------- 回退顺序 ----------

    @Test fun existingChannelsRunFirstAndImeIsSkippedWhenTheyWork() = runTest {
        val order = mutableListOf<String>()
        val r = ImeTyping.withFallback(true, { order += "typed"; ActionResult.Ok(verification = Verification.MATCH) }) {
            order += "ime"; ImeTyping.Attempt(ImeTyping.Route.A11Y, ImeTyping.Outcome.Typed(Verification.MATCH))
        }
        assertEquals(listOf("typed"), order)
        assertEquals(Verification.MATCH, (r as ActionResult.Ok).verification)
    }

    @Test fun imeRunsAfterExistingChannelsFail() = runTest {
        val order = mutableListOf<String>()
        val r = ImeTyping.withFallback(true, { order += "typed"; ActionResult.Failed("paste_unavailable", "clipboard") }) { need ->
            order += "ime:$need"; ImeTyping.Attempt(ImeTyping.Route.A11Y, ImeTyping.Outcome.Typed(Verification.MATCH))
        }
        assertEquals(listOf("typed", "ime:TYPE"), order)
        r as ActionResult.Ok
        assertEquals(Verification.MATCH, r.verification)
        assertEquals(Feedback["type.ime_typed"], r.hint)
    }

    @Test fun noImeAttemptKeepsOriginalResult() = runTest {
        val original = ActionResult.Failed("no_focus", "tap it")
        assertEquals(original, ImeTyping.withFallback(true, { original }) { null })
    }

    // ---------- 走哪条路 ----------

    @Test fun routeByVersionAndSetting() {
        assertEquals(ImeTyping.Route.A11Y, ImeTyping.route(36, a11yIme = true, ownImeDeclared = false, ownImeEnabled = false, servesTarget = true))
        assertEquals(ImeTyping.Route.SWITCH, ImeTyping.route(31, a11yIme = false, ownImeDeclared = true, ownImeEnabled = true, servesTarget = true))
        assertEquals(ImeTyping.Route.NOT_ENABLED, ImeTyping.route(31, a11yIme = false, ownImeDeclared = true, ownImeEnabled = false, servesTarget = true))
        // 安卓 13 起系统没给无障碍输入法能力时退到「晃儿代打」
        assertEquals(ImeTyping.Route.SWITCH, ImeTyping.route(34, a11yIme = false, ownImeDeclared = true, ownImeEnabled = true, servesTarget = true))
        // 商店包不带输入法;安卓 10 不能切输入法
        assertEquals(ImeTyping.Route.UNAVAILABLE, ImeTyping.route(31, a11yIme = false, ownImeDeclared = false, ownImeEnabled = false, servesTarget = true))
        assertEquals(ImeTyping.Route.UNAVAILABLE, ImeTyping.route(29, a11yIme = false, ownImeDeclared = true, ownImeEnabled = true, servesTarget = true))
    }

    // ---------- 写入与读回 ----------

    @Test fun replacesOldWordAndReadsBack() {
        val link = FakeLink(text = "东湖绿道门票")
        val o = ImeTyping.write(link, "com.tencent.mtt", "武汉天气", replace = true)
        assertEquals(ImeTyping.Outcome.Typed(Verification.MATCH), o)
        assertEquals("武汉天气", link.text)
    }

    @Test fun unreadableBoxUsesSelectAllAndReportsUnknown() {
        val link = FakeLink(text = "旧词", readable = false)
        val o = ImeTyping.write(link, "com.tencent.mtt", "武汉天气", replace = true)
        assertEquals(ImeTyping.Outcome.Typed(Verification.UNKNOWN), o)
        assertEquals("武汉天气", link.text)
    }

    @Test fun boxThatIgnoresCommitIsMismatch() {
        val link = FakeLink(text = "旧词", accepts = false)
        val o = ImeTyping.write(link, "com.tencent.mtt", "武汉天气", replace = true)
        assertEquals(ImeTyping.Outcome.Typed(Verification.MISMATCH, "旧词"), o)
    }

    @Test fun appendsAtCursor() {
        val link = FakeLink(text = "武汉")
        assertEquals(ImeTyping.Outcome.Typed(Verification.MATCH), ImeTyping.write(link, "com.tencent.mtt", "天气", replace = false))
        assertEquals("武汉天气", link.text)
    }

    /** 输入法连着的是用户自己在用的 App(不是晃儿屏上的目标 App):一个字也不写。 */
    @Test fun otherAppsEditorIsNeverWritten() {
        val link = FakeLink(packageName = "com.tencent.mm")
        assertEquals(ImeTyping.Outcome.WrongEditor("com.tencent.mm"), ImeTyping.write(link, "com.tencent.mtt", "武汉天气", replace = true))
        assertTrue(link.commits.isEmpty())
        assertEquals(ImeTyping.Outcome.NoEditor, ImeTyping.write(FakeLink(packageName = null), "com.tencent.mtt", "x", replace = true))
        assertEquals(ImeTyping.Outcome.WrongEditor("com.tencent.mtt"), ImeTyping.write(FakeLink(), null, "x", replace = true))
    }

    @Test fun passwordBoxIsNeverWritten() {
        val link = FakeLink(password = true)
        assertEquals(ImeTyping.Outcome.Password, ImeTyping.write(link, "com.tencent.mtt", "123456", replace = true))
        assertTrue(link.commits.isEmpty())
    }

    /** 原来的结果核实不了:框里已是要的字就不再写;读不回也不写(可能已经写进去了)。 */
    @Test fun checkDoesNotWriteTwice() {
        val there = FakeLink(text = "武汉天气")
        assertEquals(ImeTyping.Outcome.AlreadyThere, ImeTyping.write(there, "com.tencent.mtt", "武汉天气", replace = true, check = true))
        assertTrue(there.commits.isEmpty())
        val unread = FakeLink(text = "武汉天气", readable = false)
        assertEquals(ImeTyping.Outcome.Unread, ImeTyping.write(unread, "com.tencent.mtt", "武汉天气", replace = true, check = true))
        assertTrue(unread.commits.isEmpty())
        val wrong = FakeLink(text = "旧词")
        assertEquals(ImeTyping.Outcome.Typed(Verification.MATCH), ImeTyping.write(wrong, "com.tencent.mtt", "武汉天气", replace = true, check = true))
    }

    // ---------- 没启用时的说明 ----------

    @Test fun notEnabledKeepsFailureAndGuidesOnce() {
        val original = ActionResult.Failed("paste_unavailable", "The clipboard could not be used safely right now.")
        val first = ImeTyping.merge(original, ImeTyping.Route.NOT_ENABLED, null, guideFirst = true) as ActionResult.Failed
        assertEquals("paste_unavailable", first.reason)
        assertTrue(first.hint!!.endsWith(Feedback["type.ime_off_guide"]))
        assertTrue(Feedback["type.ime_off_guide"].contains("晃儿代打"))
        val later = ImeTyping.merge(original, ImeTyping.Route.NOT_ENABLED, null, guideFirst = false) as ActionResult.Failed
        assertTrue(later.hint!!.endsWith(Feedback["type.ime_off"]))
        assertFalse(later.hint!!.contains(Feedback["type.ime_off_guide"]))
    }

    @Test fun unavailableOrPasswordLeavesResultUntouched() {
        val original = ActionResult.Failed("no_focus")
        assertEquals(original, ImeTyping.merge(original, ImeTyping.Route.UNAVAILABLE, null))
        assertEquals(original, ImeTyping.merge(original, ImeTyping.Route.A11Y, ImeTyping.Outcome.Password))
    }

    @Test fun noEditorAddsWhyImeAlsoFailed() {
        val r = ImeTyping.merge(ActionResult.Failed("no_focus", "tap it"), ImeTyping.Route.A11Y, ImeTyping.Outcome.NoEditor) as ActionResult.Failed
        assertEquals("no_focus", r.reason)
        assertEquals("tap it " + Feedback["type.ime_no_editor"], r.hint)
    }

    @Test fun alreadyThereUpgradesUnknownToMatch() {
        val r = ImeTyping.merge(ActionResult.Ok(verification = Verification.UNKNOWN, hint = "pasted"), ImeTyping.Route.A11Y, ImeTyping.Outcome.AlreadyThere)
        assertEquals(Verification.MATCH, (r as ActionResult.Ok).verification)
    }

    // ---------- 切回原输入法 ----------

    private class FakePort(var current: String?, var enabled: List<String>, var switchWorks: Boolean = true) : ImeSwitch.Port {
        var ledger: String? = null
        val switches = mutableListOf<String>()
        var sessionOn = false
        val sessionLog = mutableListOf<Boolean>()
        override fun current() = current
        override fun enabled() = enabled
        override fun switchTo(id: String): Boolean { switches += id; if (switchWorks) current = id; return switchWorks }
        override fun awaitCurrent(id: String) = current == id
        override fun awaitLink(): ImeTyping.EditorLink? = FakeLink()
        override fun saved() = ledger
        override fun save(id: String) { ledger = id }
        override fun clear() { ledger = null }
        override fun session(on: Boolean) { sessionOn = on; sessionLog += on }
    }

    private val ours = "xianhuang.mobile/ai.xianhuang.agent.cap.phone.ime.HuangerTypingIme"
    private val sogou = "com.sohu.inputmethod.sogou/.SogouIME"

    @Test fun switchesBackToOriginalAfterTyping() {
        val port = FakePort(current = sogou, enabled = listOf(sogou, ours))
        var ledgerWhileTyping: String? = null
        val o = ImeSwitch.run(port, ours, "none") { ledgerWhileTyping = port.ledger; "typed" }
        assertEquals("typed", o)
        assertEquals(sogou, ledgerWhileTyping)
        assertEquals(listOf(ours, sogou), port.switches)
        assertEquals(sogou, port.current)
        assertNull(port.ledger)
        assertEquals(listOf(true, false), port.sessionLog)
    }

    /** 打字时任务被停(抛出):照样切回原输入法。 */
    @Test fun switchesBackEvenWhenTypingThrows() {
        val port = FakePort(current = sogou, enabled = listOf(sogou, ours))
        runCatching { ImeSwitch.run(port, ours, "none") { throw IllegalStateException("stopped") } }
        assertEquals(sogou, port.current)
        assertNull(port.ledger)
        assertFalse(port.sessionOn)
    }

    /** 切回没确认:记录留着,下次启动(无障碍连上)再切回。 */
    @Test fun unconfirmedRestoreLeavesLedgerForRecovery() {
        val fake = FakePort(current = sogou, enabled = listOf(sogou, ours))
        var allowBack = false
        val stubborn = object : ImeSwitch.Port by fake {
            override fun switchTo(id: String): Boolean = if (id == ours || allowBack) fake.switchTo(id) else false
        }
        ImeSwitch.run(stubborn, ours, "none") { "typed" }
        assertEquals(ours, fake.current)
        assertEquals(sogou, fake.ledger)
        // 进程被杀后重启:无障碍连上时恢复
        allowBack = true
        ImeSwitch.recover(stubborn, ours)
        assertEquals(sogou, fake.current)
        assertNull(fake.ledger)
    }

    @Test fun switchFailureTypesNothingAndKeepsUserIme() {
        val port = FakePort(current = sogou, enabled = listOf(sogou, ours), switchWorks = false)
        assertEquals("none", ImeSwitch.run(port, ours, "none") { "typed" })
        assertEquals(sogou, port.current)
        assertNull(port.ledger)
    }

    /** 上次没切回、这次又要切:原输入法用记录里的,不把「晃儿代打」当成原输入法。 */
    @Test fun leftoverSwitchUsesSavedOriginal() {
        assertEquals(sogou, ImeSwitch.originalOf(current = ours, saved = sogou, ours = ours, enabled = listOf(ours, sogou)))
        assertEquals(sogou, ImeSwitch.originalOf(current = ours, saved = null, ours = ours, enabled = listOf(ours, sogou)))
        assertNull(ImeSwitch.originalOf(current = ours, saved = null, ours = ours, enabled = listOf(ours)))
    }

    @Test fun restoreDecisions() {
        // 用户已经自己换了输入法:不动,清记录
        assertEquals(ImeRestore.Decision.Clear, ImeRestore.decide(sogou, "com.baidu/.Ime", ours, listOf(sogou, ours)))
        assertEquals(ImeRestore.Decision.SwitchTo(sogou), ImeRestore.decide(sogou, ours, ours, listOf(sogou, ours)))
        // 原输入法被停用了:换成别的启用着的
        assertEquals(ImeRestore.Decision.SwitchTo("com.baidu/.Ime"), ImeRestore.decide(sogou, ours, ours, listOf(ours, "com.baidu/.Ime")))
        assertEquals(ImeRestore.Decision.Clear, ImeRestore.decide(null, ours, ours, listOf(ours)))
    }

    // ---------- 只在输入法正服务晃儿正操作的那块屏时才走(N12 复查) ----------

    @Test fun notServingAgentScreenIsUnavailableEvenWithEverythingOn() {
        // 晃儿的屏不是最上层焦点屏:输入法连不上屏上的框,一律 UNAVAILABLE,安卓 11/12 也不引导启用
        assertEquals(ImeTyping.Route.UNAVAILABLE, ImeTyping.route(36, a11yIme = true, ownImeDeclared = true, ownImeEnabled = true, servesTarget = false))
        assertEquals(ImeTyping.Route.UNAVAILABLE, ImeTyping.route(31, a11yIme = false, ownImeDeclared = true, ownImeEnabled = true, servesTarget = false))
        assertEquals(ImeTyping.Route.UNAVAILABLE, ImeTyping.route(31, a11yIme = false, ownImeDeclared = true, ownImeEnabled = false, servesTarget = false))
        // 该走的照走
        assertEquals(ImeTyping.Route.NOT_ENABLED, ImeTyping.route(31, a11yIme = false, ownImeDeclared = true, ownImeEnabled = false, servesTarget = true))
    }

    @Test fun unavailableAddsNothingForTheModel() {
        val original = ActionResult.Failed("point_not_typed", "orig")
        assertSame(original, ImeTyping.merge(original, ImeTyping.Route.UNAVAILABLE, null, guideFirst = true))
    }

    @Test fun editorOffTargetScreenOrWindowIsNotWrittenOrRead() {
        // 包名对上了,但编辑器不在晃儿正操作的屏或目标窗口上(例如用户主屏上同一个 App):不读、不写
        val link = FakeLink(text = "user draft", targets = listOf(false))
        val out = ImeTyping.write(link, "com.tencent.mtt", "武汉天气", replace = true)
        assertTrue(out is ImeTyping.Outcome.WrongEditor)
        assertTrue(link.commits.isEmpty())
        assertEquals(0, link.reads)
    }

    @Test fun editorMovingOffTargetBeforeCommitIsNotWritten() {
        // 读完、选好之后编辑器换了(焦点跑到别的屏或窗口):交出前再核对一次,对不上不写
        val link = FakeLink(text = "", targets = listOf(true, false))
        val out = ImeTyping.write(link, "com.tencent.mtt", "武汉天气", replace = true)
        assertTrue(out is ImeTyping.Outcome.WrongEditor)
        assertTrue(link.commits.isEmpty())
    }

    @Test fun onTargetEditorStillWritten() {
        val link = FakeLink(text = "")
        val out = ImeTyping.write(link, "com.tencent.mtt", "武汉天气", replace = true)
        assertEquals(ImeTyping.Outcome.Typed(Verification.MATCH), out)
        assertEquals(listOf("武汉天气"), link.commits)
        assertTrue(link.targetChecks >= 2)
    }

    @Test fun fullWidthReadbackCountsAsTheSameText() {
        org.junit.Assert.assertTrue(ImeTyping.same("ＷＬＡＮ １２", "WLAN 12"))
        org.junit.Assert.assertFalse(ImeTyping.same("WLAN 13", "WLAN 12"))
    }
}
