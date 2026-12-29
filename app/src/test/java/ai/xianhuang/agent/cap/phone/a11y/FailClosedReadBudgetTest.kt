package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchStopped
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.vault.SecretText
import ai.xianhuang.agent.core.vault.VaultFillTarget
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * C-2 5 条强制 Fail-Closed CI 回归单测 (#45 §2B / 总体方案 §4.2-A-2):
 * 1. inputFocusIdentity (L304) 收到 cut=true, entries=empty -> opaque=false -> null -> dispatch_input_focus_unknown
 * 2. somethingHoldsInputFocus (L2736) 收到 cut=true, entries=empty -> false -> NO_FOCUS
 * 3. needsUserWindow (L2307) & needsUser (L2447) 收到 cut=true, passwordField=false -> true (禁止拉入虚拟屏) + 记 needsUser_cut_left_on_user_screen 埋点
 * 4. fillSecret L982 / L983 截断 -> VAULT_NO_FIELD / VAULT_KEYPAD_UNREADABLE (零 unlock / setText / touch)
 * 5. fillSecret 聊天框 L995 截断 -> 在 unlock(target) 前拒绝填密 (零 unlock, 绝不带 recipient=null 放行)
 */
class FailClosedReadBudgetTest {
    private fun cutEmptyRead() = ScreenRead(
        entries = emptyList(),
        hash = 0L,
        texts = emptyList(),
        passwordField = false,
        hasAppWindow = true,
        topPackage = "com.eg.android.AlipayGphone",
        cut = true,
        nodes = 42,
    )

    private fun fullEmptyRead() = ScreenRead(
        entries = emptyList(),
        hash = 0L,
        texts = emptyList(),
        passwordField = false,
        hasAppWindow = true,
        topPackage = "com.tencent.mm",
        cut = false,
        nodes = 1,
    )

    @Test fun test1_inputFocusIdentityFailClosedOnCutRead() = runTest {
        val cutRead = cutEmptyRead()
        // 纯函数 opaqueUnlessCut 必须对截断树返回 false
        assertFalse(opaqueUnlessCut(cutRead))
        assertTrue(opaqueUnlessCut(fullEmptyRead()))

        val focusKey = InputFocusKey.resolveFocusedWindow(
            windowId = 77,
            windowType = DispatchWindow.TYPE_APPLICATION,
            boundWindowId = 77,
            hasRoot = true,
            validFocusNode = null,
            isWindowOpaque = { opaqueUnlessCut(cutRead) },
        )
        assertNull("cut read must not be treated as opaque window", focusKey)

        val target = DispatchTarget(display = 2, task = 10, packageName = "com.eg.android.AlipayGphone", user = 0, window = 77, focus = null)
        val boundary = AndroidDispatchBoundary(target) { target }
        withContext(boundary) {
            try {
                boundary.bindInput { focusKey }
                fail("must throw DispatchStopped(dispatch_input_focus_unknown)")
            } catch (e: DispatchStopped) {
                assertEquals("dispatch_input_focus_unknown", e.reason)
            }
        }

        // 对照：未截断且确实为空的透明/自绘应用窗，仍按 opaque 正常放行
        val okKey = InputFocusKey.resolveFocusedWindow(
            windowId = 77,
            windowType = DispatchWindow.TYPE_APPLICATION,
            boundWindowId = 77,
            hasRoot = true,
            validFocusNode = null,
            isWindowOpaque = { opaqueUnlessCut(fullEmptyRead()) },
        )
        assertEquals("77:opaque", okKey)
    }

    @Test fun test2_somethingHoldsInputFocusFailClosedOnCutRead() {
        val cutRead = cutEmptyRead()
        val allowed = InputFocusKey.canAttemptUnseenInput(
            hasIme = false,
            hasFocusedInputNode = false,
            focusedAppWindowOpaque = { opaqueUnlessCut(cutRead) },
        )
        assertFalse("cut read must deny unseen input (leads to NO_FOCUS)", allowed)

        // 对照：未截断的空树仍允许走 UnseenField 兜底
        val allowedFull = InputFocusKey.canAttemptUnseenInput(
            hasIme = false,
            hasFocusedInputNode = false,
            focusedAppWindowOpaque = { opaqueUnlessCut(fullEmptyRead()) },
        )
        assertTrue(allowedFull)
    }

    @Test fun test3_needsUserWindowAndNeedsUserFailClosedOnCutAndRecordTelemetry() {
        SecurityReadGate.resetNeedsUserCutCountForTest()
        val events = mutableListOf<Long>()

        // L2307 needsUserWindow: cut=true 且 passwordField=false -> 必须返回 true (留在用户屏，BLOCK 拉取)
        val leave1 = SecurityReadGate.needsUserWindow(cutEmptyRead()) { count -> events += count }
        assertTrue("cut read must leave popup on user screen", leave1)
        assertEquals(1L, SecurityReadGate.needsUserCutCount())
        assertEquals(listOf(1L), events)

        // L2447 needsUser: cut=true -> 必须返回 true (留在用户屏，BLOCK 拉取)
        val leave2 = SecurityReadGate.needsUserCut(cutEmptyRead()) { count -> events += count }
        assertTrue("cut read in needsUser must leave popup on user screen", leave2)
        assertEquals(2L, SecurityReadGate.needsUserCutCount())
        assertEquals(listOf(1L, 2L), events)

        // 对照：未截断且无密码框 -> 返回 false，不计埋点
        assertFalse(SecurityReadGate.needsUserWindow(fullEmptyRead()) { events += it })
        assertFalse(SecurityReadGate.needsUserCut(fullEmptyRead()) { events += it })
        assertEquals(2L, SecurityReadGate.needsUserCutCount())
    }

    @Test fun test4_fillSecretL982AndL983FailClosedWithZeroUnlockSetTextOrTouch() = runTest {
        var unlocks = 0
        var fills = 0

        // Case 4A: L982 (密码框搜索读屏) 截断 -> VAULT_NO_FIELD，零 unlock / setText / touch
        val res982 = SecurityReadGate.prepareFillSecret<String>(
            knownField = null,
            readFieldScreen = { cutEmptyRead() },
            extractSinglePasswordField = { "unexpected-field" },
            readKeypadScreen = { fail("L983 must not run after L982 cut"); fullEmptyRead() },
            isProtected = { false },
            screenHeight = 2400,
            resolveTarget = { _, _ -> VaultFillTarget("com.eg.android.AlipayGphone", password = true, hints = emptyList(), label = null, keypad = false) },
            readChatScreen = { fullEmptyRead() },
            unlock = { unlocks++; SecretText("123456".toCharArray()) },
            performFill = { _, _, _ -> fills++; ActionResult.Ok() },
        )
        assertEquals(ActionResult.Failed(SecurityReadGate.VAULT_NO_FIELD), res982)
        assertEquals(0, unlocks)
        assertEquals(0, fills)

        // Case 4B: L982 正常读完(未找到密码框)，L983 (数字键盘读屏) 截断 -> VAULT_KEYPAD_UNREADABLE，零 unlock / setText / touch
        val res983 = SecurityReadGate.prepareFillSecret<String>(
            knownField = null,
            readFieldScreen = { fullEmptyRead() },
            extractSinglePasswordField = { null },
            readKeypadScreen = { cutEmptyRead() },
            isProtected = { false },
            screenHeight = 2400,
            resolveTarget = { _, _ -> VaultFillTarget("com.eg.android.AlipayGphone", password = false, hints = emptyList(), label = null, keypad = true) },
            readChatScreen = { fullEmptyRead() },
            unlock = { unlocks++; SecretText("123456".toCharArray()) },
            performFill = { _, _, _ -> fills++; ActionResult.Ok() },
        )
        assertEquals(ActionResult.Failed(SecurityReadGate.VAULT_KEYPAD_UNREADABLE), res983)
        assertEquals(0, unlocks)
        assertEquals(0, fills)
    }

    @Test fun test5_fillSecretChatFieldL995FailClosedBeforeUnlock() = runTest {
        var unlocks = 0
        var fills = 0

        // 聊天应用(如微信)非密码输入框 -> VaultFillTargets.chatField(target) == true
        // L995 收件人读屏截断 -> 必须在调用 unlock(target) 前拒绝 (VAULT_NO_FIELD)，绝不以 recipient=null 放行
        val res995 = SecurityReadGate.prepareFillSecret<String>(
            knownField = "chat-input-node",
            readFieldScreen = { fail("L982 must not run when field is known"); fullEmptyRead() },
            extractSinglePasswordField = { null },
            readKeypadScreen = { fail("L983 must not run when field is known"); fullEmptyRead() },
            isProtected = { false },
            screenHeight = 2400,
            resolveTarget = { _, _ ->
                VaultFillTarget(
                    packageName = "com.tencent.mm",
                    password = false,
                    hints = listOf("发送消息"),
                    label = "消息",
                    keypad = false,
                )
            },
            readChatScreen = { cutEmptyRead() },
            unlock = { unlocks++; SecretText("secret-note".toCharArray()) },
            performFill = { _, _, _ -> fills++; ActionResult.Ok() },
        )
        assertEquals(ActionResult.Failed(SecurityReadGate.VAULT_NO_FIELD), res995)
        assertEquals("unlock must NOT be called when L995 chat recipient read is cut", 0, unlocks)
        assertEquals("fill must NOT execute when L995 chat recipient read is cut", 0, fills)

        // 对照：L995 未截断时正常读出收件人并调用 unlock
        var unlockedTarget: VaultFillTarget? = null
        val okChatRead = ScreenRead(
            entries = emptyList(),
            hash = 0L,
            texts = emptyList(),
            passwordField = false,
            hasAppWindow = true,
            topPackage = "com.tencent.mm",
            cut = false,
        )
        val resOk = SecurityReadGate.prepareFillSecret<String>(
            knownField = "chat-input-node",
            readFieldScreen = { fullEmptyRead() },
            extractSinglePasswordField = { null },
            readKeypadScreen = { fullEmptyRead() },
            isProtected = { false },
            screenHeight = 2400,
            resolveTarget = { _, _ ->
                VaultFillTarget("com.tencent.mm", password = false, hints = listOf("发送消息"), label = "消息", keypad = false)
            },
            readChatScreen = { okChatRead },
            unlock = { t -> unlockedTarget = t; SecretText("ok".toCharArray()) },
            performFill = { _, _, _ -> fills++; ActionResult.Ok() },
        )
        assertTrue(resOk is ActionResult.Ok)
        assertNotNull(unlockedTarget)
        assertEquals(1, fills)
    }
}
