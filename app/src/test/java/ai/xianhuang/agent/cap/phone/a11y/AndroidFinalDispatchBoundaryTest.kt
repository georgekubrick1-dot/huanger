package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchStopped
import ai.xianhuang.agent.core.action.FinalDispatchBoundary
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AndroidFinalDispatchBoundaryTest {
    private val target = DispatchTarget(4, 10, "com.example.app", 128, 7, null)

    @Test fun targetAxesChangeAfterWaitingPreventsEveryNextSideEffect() = runBlocking {
        val variants = listOf<DispatchTarget?>(null, target.copy(display = 5), target.copy(task = 20),
            target.copy(packageName = "com.other.app"), target.copy(user = 0), target.copy(window = 8))
        for (changed in variants) {
            var observed: DispatchTarget? = target
            var sent = 0
            withContext(AndroidDispatchBoundary(target) { observed }) {
                AndroidDispatchBoundary.check()
                yield() // models a suspension, not a production Android integration assertion
                observed = changed
                assertStopped { AndroidDispatchBoundary.check(); sent++ }
            }
            assertEquals(0, sent)
        }
    }

    @Test fun stableTargetKeepsSuccessAndFocusChangeStopsRemainingTextStages() = runBlocking {
        var focus: String? = "window7:editor1"
        var selection = 0
        var paste = 0
        val boundary = AndroidDispatchBoundary(target) { target }
        withContext(boundary) {
            boundary.bindInput { focus }
            boundary.checkInput(); selection++
            focus = "window7:editor2"
            assertStopped { boundary.checkInput(); paste++ }
        }
        assertEquals(1, selection); assertEquals(0, paste)
    }

    @Test fun originalCancellationAfterConnectionOrOverlayWaitStopsSend() = runBlocking {
        val owner = Job()
        val task = FinalDispatchBoundary.capture(coroutineContext + owner)
        var sends = 0
        withContext(task + AndroidDispatchBoundary(target) { target } + NonCancellable) {
            AndroidDispatchBoundary.check()
            yield()
            owner.cancel()
            assertStopped { AndroidDispatchBoundary.check(); sends++ }
        }
        assertEquals(0, sends)
    }

    @Test fun fallbackRechecksTargetRatherThanReusingNativeEntryPermission() = runBlocking {
        var observed = target
        var native = 0
        var fallback = 0
        withContext(AndroidDispatchBoundary(target) { observed }) {
            AndroidDispatchBoundary.check(); native++
            // Native explicitly not dispatched, but the target changed before fallback.
            observed = target.copy(window = 9)
            assertStopped { AndroidDispatchBoundary.check(); fallback++ }
        }
        assertEquals(1, native); assertEquals(0, fallback)
    }

    @Test fun productionSendSeamCountsAllKindsAndCatchNeverSwallowsStop() = runBlocking {
        for (kind in listOf("node", "gesture", "drag", "key", "selection", "paste", "setText")) {
            var observed = target
            var sends = 0
            var fallback = 0
            withContext(AndroidDispatchBoundary(target) { observed }) {
                assertTrue(checkedDispatch { sends++; true })
                observed = target.copy(task = 99)
                assertStopped {
                    dispatchCatching { checkedDispatch { sends++; true } }.getOrElse { fallback++; false }
                }
            }
            assertEquals(kind, 1, sends)
            assertEquals(kind, 0, fallback)
        }
    }

    @Test fun binderThreadUsesCapturedTaskAndTargetWithoutThreadLocalPermission() = runBlocking {
        val owner = Job()
        val task = FinalDispatchBoundary.capture(coroutineContext + owner)
        var observed = target
        val boundary = AndroidDispatchBoundary(target) { observed }
        var sends = 0
        val first = Thread { boundary.checkFromCallback(task); sends++ }
        first.start(); first.join(2000)
        assertFalse(first.isAlive); assertEquals(1, sends)
        owner.cancel()
        val denied = java.util.concurrent.atomic.AtomicBoolean()
        val second = Thread {
            try { boundary.checkFromCallback(task); sends++ } catch (_: DispatchStopped) { denied.set(true) }
        }
        second.start(); second.join(2000)
        assertFalse(second.isAlive); assertTrue(denied.get()); assertEquals(1, sends)
        observed = target.copy(user = 0)
        assertStopped { boundary.checkFromCallback(null) }
    }

    /** 0.7.3.20 红米 13R 微信长按会话:logcat 里 expected 与 observed 只差窗口号(30594 → 30595「弹出式窗口」)。 */
    @Test fun longPressMenuOfTheSameAppLetsTheHoldFinish() = runBlocking {
        val chat = DispatchTarget(1367, 7959, "com.tencent.mm", 0, 30594, null)
        var observed: DispatchTarget? = chat
        val boundary = AndroidDispatchBoundary(chat) { observed }
        assertFalse(boundary.checkHeld(null))
        observed = chat.copy(window = 30595)
        assertTrue(boundary.checkHeld(null))
        // 按下之前(和点按、滑动一样)窗口号变了照旧停
        assertStopped { boundary.checkFromCallback(null) }
    }

    @Test fun holdStillStopsWhenAnythingButTheWindowChanges() = runBlocking {
        val chat = DispatchTarget(1367, 7959, "com.tencent.mm", 0, 30594, null)
        for (other in listOf(
            null,
            chat.copy(packageName = "com.eg.android.AlipayGphone", window = 30595),
            chat.copy(task = 7960, window = 30595),
            chat.copy(user = 999, window = 30595),
            chat.copy(display = 0, window = 30595),
            chat.copy(window = 30595, focus = "overlay:com.miui.securitycenter"),
            chat.copy(window = 30595, focus = "permission:com.tencent.mm"),
        )) assertStopped { AndroidDispatchBoundary(chat) { other }.checkHeld(null) }
        // 一开始就没认出目标、任务已经停了,都不往下按
        assertStopped { AndroidDispatchBoundary(null) { chat }.checkHeld(null) }
        val owner = Job()
        val task = FinalDispatchBoundary.capture(coroutineContext + owner)
        owner.cancel()
        assertStopped { AndroidDispatchBoundary(chat) { chat.copy(window = 30595) }.checkHeld(task) }
    }

    /** 0.7.3.20 OPPO 大麦:点首页搜索栏打开了自己的搜索页(窗口 74518 → 74519),接着往里打字不该停。 */
    @Test fun typingFollowsTheSearchPageTheAppOpened() = runBlocking {
        val home = DispatchTarget(2082, 18149, "cn.damai", 0, 74518, null)
        var observed: DispatchTarget? = home
        withContext(AndroidDispatchBoundary(home) { observed }) {
            val boundary = AndroidDispatchBoundary.current()!!
            observed = home.copy(window = 74519)
            assertStopped { AndroidDispatchBoundary.check() }
            assertTrue(boundary.followOwnWindow())
            assertFalse("已经认了就不算又换了一次", boundary.followOwnWindow())
            AndroidDispatchBoundary.check()
            assertEquals(74519, boundary.targetWindowId)
            // 准备阶段之后窗口再变,照旧停
            observed = home.copy(window = 74520)
            assertStopped { AndroidDispatchBoundary.check() }
        }
    }

    @Test fun typingNeverFollowsIntoAnotherAppOrAfterInputIsBound() = runBlocking {
        val home = DispatchTarget(2082, 18149, "cn.damai", 0, 74518, null)
        for (other in listOf(null, home.copy(packageName = "com.eg.android.AlipayGphone", window = 1), home.copy(task = 1, window = 1),
            home.copy(window = 1, focus = "overlay:x"), home.copy(user = 999, window = 1))) {
            var observed: DispatchTarget? = home
            withContext(AndroidDispatchBoundary(home) { observed }) {
                observed = other
                assertFalse(AndroidDispatchBoundary.current()!!.followOwnWindow())
                assertStopped { AndroidDispatchBoundary.check() }
            }
        }
        var observed: DispatchTarget? = home
        withContext(AndroidDispatchBoundary(home) { observed }) {
            val boundary = AndroidDispatchBoundary.current()!!
            boundary.bindInput { "74518:field" }
            observed = home.copy(window = 74519)
            boundary.followOwnWindow()
            assertStopped { AndroidDispatchBoundary.check() }
        }
    }

    @Test fun oldHelperNeverExecutesAndLostReplyNeverRetries() {
        for (version in listOf<Int?>(null, 0, 2)) {
            var calls = 0
            assertStopped { negotiateCheckedInput({ version }) { calls++; false to (true to 1) } }
            assertEquals(0, calls)
        }
        var calls = 0
        assertStopped { negotiateCheckedInput({ throw IllegalStateException("unknown transaction") }) { calls++; null } }
        assertEquals(0, calls)
        assertStopped { negotiateCheckedInput({ 1 }) { calls++; throw IllegalStateException("reply lost") } }
        assertEquals(1, calls)
        assertEquals(1, negotiateCheckedInput({ 1 }) { false to (true to 1) })
        for (attempted in listOf(false, true)) {
            try {
                negotiateCheckedInput({ 1 }) { true to (attempted to 2) }
                fail("stop required")
            } catch (e: DispatchStopped) {
                assertEquals(if (attempted) "guarded_input_partial_or_unknown" else "guarded_input_denied_before_first", e.reason)
            }
        }
    }

    @Test fun malformedExecutionReplyIsPartialAndNeverRetried() {
        val invalid = listOf(false to -1, true to 3, true to 0, false to 1, false to 2)
        for ((attempted, value) in invalid) {
            var calls = 0
            try {
                negotiateCheckedInput({ 1 }) { calls++; false to (attempted to value) }
                fail("malformed reply must stop")
            } catch (e: DispatchStopped) {
                assertEquals("guarded_input_partial_or_unknown", e.reason)
            }
            assertEquals(1, calls)
        }
        assertEquals(0, negotiateCheckedInput({ 1 }) { false to (false to 0) })
        assertEquals(2, negotiateCheckedInput({ 1 }) { false to (true to 2) })
    }

    @Test fun opaqueFocusedWindowBindsWindowSoUnseenEditorPasteIsDispatched() = runBlocking {
        // 微信聊天页(0.6.16.1 小米 run 20261114-141513-uua0sp):拿着焦点的窗口读屏读不出任何元素,树里找不到焦点节点。
        assertEquals("7:opaque", InputFocusKey.of(7, true, null))
        assertEquals("7:42", InputFocusKey.of(7, true, "42"))
        // 读得到内容却没有焦点节点、没有焦点窗口:仍是焦点不明,不投递
        assertNull(InputFocusKey.of(7, false, null))
        assertNull(InputFocusKey.of(null, true, null))

        var window: Int? = 7
        var selectAll = 0
        var paste = 0
        val boundary = AndroidDispatchBoundary(target) { target }
        withContext(boundary) {
            boundary.bindInput { InputFocusKey.of(window, true, null) }
            boundary.checkInput(); selectAll++
            boundary.checkInput(); paste++
            // 焦点换到别的窗口:剩下的阶段照样停
            window = 8
            assertStopped { boundary.checkInput(); paste++ }
        }
        assertEquals(1, selectAll); assertEquals(1, paste)
    }

    @Test fun opaqueFocusedWindowWithInvisibleFocusRootBindsOpaqueAndStopsOnWindowOrFocusLoss() = runBlocking {
        // 0.7.0.1 小米 24031PN0DC run 20261118-191604-ovtnw5:微信聊天页与搜索页整窗 entries 为空,
        // 但 root.findFocus(FOCUS_INPUT) 返回了 isVisibleToUser=false 的顶层自绘容器(validFocusNode = null)。
        val wechatTarget = DispatchTarget(4, 10, "com.tencent.mm", 0, 4360, null)
        var focusedWindowId: Int? = 4360
        val boundary = AndroidDispatchBoundary(wechatTarget) { wechatTarget }
        var selectAll = 0
        var paste = 0
        withContext(boundary) {
            fun currentFocus(): String? {
                val wid = focusedWindowId ?: return null
                return InputFocusKey.resolveFocusedWindow(
                    windowId = wid,
                    windowType = DispatchWindow.TYPE_APPLICATION,
                    boundWindowId = AndroidDispatchBoundary.current()?.targetWindowId,
                    hasRoot = true,
                    validFocusNode = null, // findFocus 返回的节点 !isVisibleToUser
                    isWindowOpaque = { true },
                )
            }
            assertEquals("4360:opaque", currentFocus())
            boundary.bindInput(::currentFocus)
            boundary.checkInput(); selectAll++
            boundary.checkInput(); paste++

            // 窗口切换时阻断
            focusedWindowId = 4361
            try {
                boundary.checkInput()
                fail("must stop on window switch")
            } catch (e: DispatchStopped) {
                assertEquals("dispatch_input_focus_changed", e.reason)
            }

            // 窗口失焦(没有 isFocused 窗口)时同样阻断
            focusedWindowId = null
            try {
                boundary.checkInput()
                fail("must stop on focus loss")
            } catch (e: DispatchStopped) {
                assertEquals("dispatch_input_focus_changed", e.reason)
            }
        }
        assertEquals(1, selectAll)
        assertEquals(1, paste)
    }

    @Test fun nullRootVsReadableWindowWithInvisibleFocusBoundaries() = runBlocking {
        // 正向边界 1:焦点应用窗口 root == null(整窗天然不可读),退回绑 "${windowId}:opaque",不调 isWindowOpaque
        var readCalled = 0
        assertEquals(
            "4360:opaque",
            InputFocusKey.resolveFocusedWindow(
                windowId = 4360,
                windowType = DispatchWindow.TYPE_APPLICATION,
                boundWindowId = 4360,
                hasRoot = false,
                validFocusNode = null,
                isWindowOpaque = { readCalled++; false },
            ),
        )
        assertEquals(0, readCalled)

        // 正向边界 2:有合法可见焦点节点时,始终优先绑具体节点而非 opaque
        assertEquals(
            "4360:node99",
            InputFocusKey.resolveFocusedWindow(
                windowId = 4360,
                windowType = DispatchWindow.TYPE_APPLICATION,
                boundWindowId = 4360,
                hasRoot = true,
                validFocusNode = "node99",
                isWindowOpaque = { readCalled++; true },
            ),
        )
        assertEquals(0, readCalled)

        // 反向边界 1:焦点窗口可读(entries 非空,isWindowOpaque = false),但 findFocus 节点不可见/无效 -> 必须返回 null 阻断!
        val readableInvalidFocus = InputFocusKey.resolveFocusedWindow(
            windowId = 7,
            windowType = DispatchWindow.TYPE_APPLICATION,
            boundWindowId = 7,
            hasRoot = true,
            validFocusNode = null,
            isWindowOpaque = { false },
        )
        assertNull(readableInvalidFocus)
        val boundary = AndroidDispatchBoundary(target) { target }
        withContext(boundary) {
            try {
                boundary.bindInput { readableInvalidFocus }
                fail("readable window with invalid focus must be rejected")
            } catch (e: DispatchStopped) {
                assertEquals("dispatch_input_focus_unknown", e.reason)
            }
        }

        // 反向边界 2:非应用窗口且并非当前 DispatchTarget 绑定的窗口(例如未绑定的系统浮层抢走焦点),即使不可读也不放行 opaque
        assertNull(
            InputFocusKey.resolveFocusedWindow(
                windowId = 999,
                windowType = DispatchWindow.TYPE_SYSTEM,
                boundWindowId = 7,
                hasRoot = false,
                validFocusNode = null,
                isWindowOpaque = { true },
            ),
        )
        // 若该非应用窗口本身就是 DispatchTarget 明确绑定的窗口(如系统引导浮层),且整窗不可读则允许绑自身窗口号
        assertEquals(
            "496:opaque",
            InputFocusKey.resolveFocusedWindow(
                windowId = 496,
                windowType = DispatchWindow.TYPE_SYSTEM,
                boundWindowId = 496,
                hasRoot = false,
                validFocusNode = null,
                isWindowOpaque = { true },
            ),
        )
    }

    @Test fun unseenInputGateAllowsOpaqueFocusedAppWindowAndBlocksReadableUnfocusedWindow() {
        var opaqueChecked = 0
        // 有输入法或有 FOCUS_INPUT 节点时直接放行,无需重读窗口
        assertTrue(InputFocusKey.canAttemptUnseenInput(hasIme = true, hasFocusedInputNode = false) { opaqueChecked++; false })
        assertTrue(InputFocusKey.canAttemptUnseenInput(hasIme = false, hasFocusedInputNode = true) { opaqueChecked++; false })
        assertEquals(0, opaqueChecked)

        // 虚拟屏无输入法且微信自绘未报 FOCUS_INPUT,但焦点应用窗口整窗 opaque:允许走 typeUnseen
        assertTrue(InputFocusKey.canAttemptUnseenInput(hasIme = false, hasFocusedInputNode = false) { true })
        // 正常可读窗口既无输入法也无 FOCUS_INPUT:拒绝盲粘,照旧报 no_focus
        assertFalse(InputFocusKey.canAttemptUnseenInput(hasIme = false, hasFocusedInputNode = false) { false })
    }

    private fun assertStopped(block: () -> Unit) {
        try { block(); fail("must stop") } catch (_: DispatchStopped) { }
    }
}
