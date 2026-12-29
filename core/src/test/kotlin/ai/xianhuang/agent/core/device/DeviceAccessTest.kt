package ai.xianhuang.agent.core.device

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DeviceAccessTest {
    private class Store : DeviceAccessStore {
        override var enabled = true
        override val credentialConfigured get() = kind != null
        override var attemptBlocked = false
        var kind: CredentialKind? = CredentialKind.Pin
        var last: DeviceCredential? = null
        override fun credential() = kind?.let { DeviceCredential(it, if (it == CredentialKind.Pin) "123456".toCharArray() else "Test pass!".toCharArray()).also { last = it } }
        override fun beginAttempt(credential: DeviceCredential): Boolean {
            if (attemptBlocked || !enabled) return false
            attemptBlocked = true
            return true
        }
        override fun completeAttempt(credential: DeviceCredential) { attemptBlocked = false }
    }
    private class Port : DeviceAccessPort {
        var current = DeviceState(false, true, true, true, true, true)
        var wakes = 0
        var dismisses = 0
        var entries = 0
        var inputWorks = true
        var readyTarget = true
        var suspendInput = false
        var falselyReportsWake = false
        var targetHook: () -> Unit = {}
        var visibleKind: CredentialKind? = null
        var detect: (() -> CredentialKind?)? = null
        var hidden = false
        var scans = 0
        var scanCost: () -> Unit = {}
        var panelReveal: suspend (Boolean, () -> Boolean) -> Boolean = { _, _ -> false }
        var panels = 0
        var showing = false
        var dismissHook: () -> Unit = {}
        override val keyguardHidden get() = hidden
        override suspend fun revealCredentialFromLockscreen(afterWake: Boolean, authorized: () -> Boolean) =
            panelReveal(afterWake, authorized).also { panels++ }
        override suspend fun credentialShowing() = showing
        override suspend fun detectedCredentialKind() = detect?.invoke() ?: visibleKind
        override suspend fun state() = current
        var wakeReturns = true
        var wakeHook: () -> Unit = {}
        override suspend fun wake(): Boolean {
            wakes++
            if (!falselyReportsWake) current = current.copy(interactive = true)
            wakeHook()
            return wakeReturns
        }
        override suspend fun dismiss(): Boolean {
            dismisses++
            dismissHook()
            if (!current.secure) current = current.copy(keyguardShowing = false, deviceLocked = false)
            return true
        }
        override suspend fun credentialReady(kind: CredentialKind): Boolean { scans++; scanCost(); targetHook(); return readyTarget && (visibleKind == null || visibleKind == kind) }
        override suspend fun enter(credential: DeviceCredential): Boolean {
            entries++
            if (suspendInput) awaitCancellation()
            delay(20)
            if (inputWorks) current = current.copy(keyguardShowing = false, deviceLocked = false)
            return true
        }
    }

    @Test fun lockscreenPanelCanExposePinBeforeDismissChangesTheWindow() = runTest {
        val p = Port().apply {
            readyTarget = false
            panelReveal = { afterWake, authorized ->
                assertTrue(afterWake)
                assertTrue(authorized())
                readyTarget = true
                true
            }
        }
        assertEquals("unlocked", DeviceAccess(p, Store(), 10, 50).unlock().status)
        assertEquals(0, p.dismisses)
        assertEquals(1, p.entries)
    }

    @Test fun lockscreenPanelActionAloneDoesNotReserveOrSendCredentials() = runTest {
        val p = Port().apply {
            readyTarget = false
            panelReveal = { _, _ -> true }
        }
        val store = Store()
        assertEquals("unsupported_keyguard", DeviceAccess(p, store, 10, 50).unlock().status)
        assertEquals(0, p.entries)
        assertFalse(store.attemptBlocked)
        // 认不出凭据页时补上跳过的 dismiss,再试一次面板动作(移植 Mika #1215)
        assertEquals(1, p.dismisses)
        assertEquals(2, p.panels)
    }

    // 面板动作「发出去了」但凭据页没出来(厂商改了锁屏):开头跳过的 dismiss 要补上,不能就此卡住(移植 Mika #1215)。
    @Test fun panelActionThatRevealsNothingStillGetsTheSkippedDismiss() = runTest {
        val p = Port().apply {
            readyTarget = false
            panelReveal = { _, _ -> true }
            dismissHook = { readyTarget = true }
        }
        assertEquals("unlocked", DeviceAccess(p, Store(), 10, 50).unlock().status)
        assertEquals(1, p.dismisses)
        assertEquals(1, p.panels)
        assertEquals(1, p.entries)
    }

    // 用户自己调出了密码页:不做面板动作、不 dismiss,直接认框输入;认出了但没就绪也不导航(移植 Mika #1215)。
    @Test fun credentialPageAlreadyShowingIsTypedWithoutAnyNavigation() = runTest {
        val p = Port().apply {
            current = current.copy(interactive = true)
            showing = true
        }
        assertEquals("unlocked", DeviceAccess(p, Store(), 10, 50).unlock().status)
        assertEquals(0, p.panels + p.dismisses)
        assertEquals(1, p.entries)
        val unready = Port().apply {
            current = current.copy(interactive = true)
            showing = true
            readyTarget = false
        }
        assertEquals("unsupported_keyguard", DeviceAccess(unready, Store(), 10, 50).unlock().status)
        assertEquals(0, unready.panels + unready.dismisses + unready.entries)
    }

    // dismiss 换成了只等指纹的页:轮询里再试一次不经触摸注入的面板动作,它拉出密码页就输入(移植 Mika #1215)。
    @Test fun fingerprintOnlyPageAfterDismissGetsThePanelActionAgain() = runTest {
        val p = Port().apply {
            readyTarget = false
            panelReveal = { afterWake, _ -> if (afterWake) false else { readyTarget = true; true } }
        }
        assertEquals("unlocked", DeviceAccess(p, Store(), 10, 50).unlock().status)
        assertEquals(1, p.dismisses)
        assertEquals(2, p.panels)
        assertEquals(1, p.entries)
    }

    @Test fun unavailableLockscreenPanelFallsBackToDismiss() = runTest {
        val p = Port().apply {
            current = current.copy(interactive = true)
            panelReveal = { afterWake, authorized ->
                assertFalse(afterWake)
                assertTrue(authorized())
                false
            }
        }
        assertEquals("unlocked", DeviceAccess(p, Store()).unlock().status)
        assertEquals(1, p.dismisses)
    }

    @Test fun swipeLockSkipsTheLockscreenPanel() = runTest {
        var asked = false
        val p = Port().apply {
            current = current.copy(secure = false)
            panelReveal = { _, _ -> asked = true; true }
        }
        assertEquals("unlocked", DeviceAccess(p, Store().apply { kind = null }).unlock().status)
        assertFalse(asked)
        assertEquals(1, p.dismisses)
    }

    @Test fun revocationWhileWaitingForLockscreenPanelPreventsFallbackAndInput() = runTest {
        val store = Store()
        val p = Port().apply {
            panelReveal = { _, authorized ->
                delay(10)
                store.enabled = false
                assertFalse(authorized())
                false
            }
        }
        assertEquals("disabled", DeviceAccess(p, store).unlock().status)
        assertEquals(0, p.dismisses + p.entries)
        assertNull(store.last)
    }

    @Test fun disabledAndUnavailableNeverSendInput() = runTest {
        val p = Port(); val s = Store(); val d = DeviceAccess(p, s)
        s.enabled = false
        assertEquals("disabled", d.unlock().status)
        s.enabled = true; p.current = p.current.copy(helperAvailable = false)
        assertEquals("helper_unavailable", d.unlock().status)
        p.current = p.current.copy(helperAvailable = true, userUnlocked = false)
        assertEquals("first_unlock_required", d.unlock().status)
        assertEquals(0, p.wakes + p.dismisses + p.entries)
    }

    @Test fun wakeIsIdempotentAndDoesNotDismissOrEnter() = runTest {
        val p = Port(); val d = DeviceAccess(p, Store())
        repeat(2) { assertEquals("awake", d.wake().status) }
        assertEquals(1, p.wakes)
        assertEquals(0, p.dismisses + p.entries)
    }

    @Test fun commandSuccessDoesNotMeanTheScreenWoke() = runTest {
        val p = Port().apply { falselyReportsWake = true }
        assertEquals("wake_failed", DeviceAccess(p, Store(), 10, 30).wake().status)
        assertEquals(0, p.entries)
    }

    /** 亮屏请求报失败不等于没亮:有的 ROM 上 wake() 返回 false,屏幕却稍后亮起。成败只按系统状态判(移植 Mika #1153)。 */
    @Test fun wakeReturnValueIsNotTheScreenState() = runTest {
        fun lateLight() = Port().apply {
            wakeReturns = false; falselyReportsWake = true
            wakeHook = { launch { delay(300); current = current.copy(interactive = true) } }
        }
        assertEquals("awake", DeviceAccess(lateLight(), Store()).wake().status)
        val p = lateLight()
        assertEquals("unlocked", DeviceAccess(p, Store()).unlock().status)
        assertEquals(1, p.entries)
        // 报失败且始终没亮:等满时限再报 wake_failed
        val dark = Port().apply { wakeReturns = false; falselyReportsWake = true }
        val start = testScheduler.currentTime
        assertEquals("wake_failed", DeviceAccess(dark, Store(), 10, 30).unlock().status)
        assertTrue(testScheduler.currentTime - start >= 30)
        assertEquals(0, dark.entries)
    }

    @Test fun swipeLockNeedsNoCredential() = runTest {
        val p = Port().apply { current = current.copy(secure = false) }
        val s = Store().apply { kind = null }
        assertEquals("unlocked", DeviceAccess(p, s).unlock().status)
        assertEquals(0, p.entries)
    }

    @Test fun pinAndPasswordAreWipedAfterVerifiedSuccess() = runTest {
        for (kind in CredentialKind.entries) {
            val p = Port(); val s = Store().apply { this.kind = kind }
            assertEquals("unlocked", DeviceAccess(p, s).unlock().status)
            assertEquals(1, p.entries)
            assertFalse(s.attemptBlocked)
            assertTrue(s.last!!.value.all { it == '\u0000' })
            assertFalse(s.last.toString().contains("123456"))
        }
    }

    @Test fun failedAuthenticationIsLatchedAndNeverRetried() = runTest {
        val p = Port().apply { inputWorks = false }; val s = Store(); val d = DeviceAccess(p, s, 10, 30)
        assertEquals("unlock_failed", d.unlock().status)
        assertEquals("attempt_blocked", d.unlock().status)
        assertEquals(1, p.entries)
        assertTrue(s.attemptBlocked)
    }

    @Test fun unknownTargetAndMissingCredentialNeverEnter() = runTest {
        val p = Port().apply { readyTarget = false }; val s = Store(); val d = DeviceAccess(p, s, 10, 30)
        assertEquals("unsupported_keyguard", d.unlock().status)
        assertFalse(s.attemptBlocked)
        s.kind = null
        assertEquals("credential_required", d.unlock().status)
        assertEquals(0, p.entries)
    }

    @Test fun wrongStoredKindIsReportedWithoutSubmittingOrBlockingTheCredential() = runTest {
        for (stored in CredentialKind.entries) {
            val visible = CredentialKind.entries.single { it != stored }
            val p = Port().apply { visibleKind = visible }
            val s = Store().apply { kind = stored }
            val result = DeviceAccess(p, s, 10, 30).unlock()
            assertEquals("credential_kind_mismatch", result.status)
            assertEquals(stored, result.storedKind)
            assertEquals(visible, result.detectedKind)
            val json = result.toJson()
            assertEquals(kotlinx.serialization.json.JsonPrimitive(stored.name.lowercase()), json["stored_kind"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(visible.name.lowercase()), json["detected_kind"])
            assertTrue(json["message"].toString().contains("Re-enter"))
            assertFalse(json.toString().contains("123456"))
            assertFalse(json.toString().contains("Test pass!"))
            assertEquals(0, p.entries)
            assertFalse(s.attemptBlocked)
            assertTrue(s.last!!.value.all { it == '\u0000' })
        }
    }

    @Test fun cancellingTypeDetectionWipesTheCredentialWithoutStartingAnAttempt() = runTest {
        val p = Port().apply {
            readyTarget = false
            detect = { throw kotlinx.coroutines.CancellationException("cancelled") }
        }
        val s = Store()
        try {
            DeviceAccess(p, s, 10, 30).unlock()
            fail("cancellation must propagate")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertEquals(0, p.entries)
        assertFalse(s.attemptBlocked)
        assertTrue(s.last!!.value.all { it == '\u0000' })
    }

    @Test fun typeDetailsAreAbsentFromOrdinaryStateAndWakeResponses() = runTest {
        val d = DeviceAccess(Port(), Store())
        for (r in listOf(d.state(), d.wake())) {
            assertNull(r.storedKind)
            assertNull(r.detectedKind)
            assertFalse(r.toJson().containsKey("stored_kind"))
            assertFalse(r.toJson().containsKey("detected_kind"))
            assertFalse(r.toJson().containsKey("message"))
        }
    }

    @Test fun recognizedButUnreadyMatchingFieldStillReportsUnsupported() = runTest {
        val p = Port().apply { readyTarget = false; visibleKind = CredentialKind.Pin }
        val s = Store()
        assertEquals("unsupported_keyguard", DeviceAccess(p, s, 10, 30).unlock().status)
        assertEquals(0, p.entries)
        assertFalse(s.attemptBlocked)
        assertTrue(s.last!!.value.all { it == '\u0000' })
    }

    @Test fun concurrentRequestsSubmitTheCredentialOnlyOnce() = runTest {
        val p = Port(); val d = DeviceAccess(p, Store())
        val a = async { d.unlock() }; val b = async { d.unlock() }
        assertEquals("unlocked", a.await().status)
        assertEquals("unlocked", b.await().status)
        assertEquals(1, p.entries)
    }

    @Test fun manualUnlockWhileWaitingForTheCredentialPageDoesNotType() = runTest {
        val p = Port().apply {
            readyTarget = false
            targetHook = { current = current.copy(keyguardShowing = false, deviceLocked = false) }
        }
        val s = Store()
        assertEquals("unlocked", DeviceAccess(p, s, 10, 30).unlock().status)
        assertEquals(0, p.entries)
        assertFalse(s.attemptBlocked)
        assertTrue(s.last!!.value.all { it == '\u0000' })
    }

    @Test fun disablingWhileWaitingForTheCredentialPageStopsBeforeInput() = runTest {
        val s = Store(); val p = Port().apply { readyTarget = false; targetHook = { s.enabled = false } }
        assertEquals("disabled", DeviceAccess(p, s, 10, 30).unlock().status)
        assertEquals(0, p.entries)
        assertFalse(s.attemptBlocked)
    }

    @Test fun cancellationAfterStartingInputKeepsTheLatchAndWipesTheCredential() = runTest {
        val p = Port().apply { suspendInput = true }; val s = Store(); val d = DeviceAccess(p, s)
        val job = launch { d.unlock() }
        runCurrent()
        assertEquals(1, p.entries)
        job.cancel(); job.join()
        assertTrue(s.attemptBlocked)
        assertTrue(s.last!!.value.all { it == '\u0000' })
    }

    /** 荣耀 MagicOS 16 锁屏:系统对无障碍藏起锁屏内容,每次读屏阻塞约 5 秒。0.7.2.12 在这里挂了 3 分钟以上。 */
    @Test fun hiddenKeyguardEndsAfterTwoScansWithAClearReason() = runTest {
        val p = Port().apply { readyTarget = false; hidden = true }
        val s = Store()
        val r = DeviceAccess(p, s).unlock()
        assertEquals("unsupported_keyguard", r.status)
        assertEquals(DeviceAccess.KEYGUARD_HIDDEN, r.reason)
        assertEquals(DeviceAccess.KEYGUARD_HIDDEN, r.toJson()["reason"]!!.toString().trim('"'))
        assertEquals(2, p.scans)
        assertEquals(0, p.entries)
        assertFalse(s.attemptBlocked)
        assertTrue(s.last!!.value.all { it == '\u0000' })
    }

    @Test fun slowScansCountTowardsTheWaitByWallClock() = runTest {
        var now = 0L
        val p = Port().apply { readyTarget = false; scanCost = { now += 5_000 } }
        val r = DeviceAccess(p, Store(), pollMs = 150, waitMs = 5_000, clock = { now }).unlock()
        assertEquals("unsupported_keyguard", r.status)
        assertEquals("credential_field_not_found", r.reason)
        assertEquals(1, p.scans)
    }

    @Test fun unlockHasAnOverallTimeoutWithAReason() = runTest {
        val p = Port().apply { readyTarget = false; targetHook = { } ; scanCost = { } }
        val slow = object : DeviceAccessPort by p {
            override suspend fun credentialReady(kind: CredentialKind): Boolean { delay(60_000); return false }
        }
        val r = DeviceAccess(slow, Store(), totalMs = 30_000).unlock()
        assertEquals("timeout", r.status)
        assertEquals("unlock_timed_out_after_30s", r.reason)
        assertEquals(0, p.entries)
    }

    @Test fun otherAppAboveTheKeyguardIsNotReportedAsHidden() = runTest {
        val p = Port().apply { readyTarget = false; hidden = false }
        val r = DeviceAccess(p, Store(), 10, 30).unlock()
        assertEquals("unsupported_keyguard", r.status)
        assertEquals("credential_field_not_found", r.reason)
    }
}
