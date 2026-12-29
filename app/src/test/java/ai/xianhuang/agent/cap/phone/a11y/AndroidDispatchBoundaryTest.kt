package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchStopped
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * 0.7.3 C-8: AndroidDispatchBoundary 安全分级放宽 + 4 条必拦反例回归测试。
 *
 * 仅允许同包非遮挡良性 Toast/PiP 导致的 window ID 变化(且 identity/focus 全同、非敏感派发、expected.window 仍在、
 * 无上层遮挡、ref refresh()==true 且 bounds 未变);其余 4 类硬阻断一律零放宽。
 */
class AndroidDispatchBoundaryTest {
    private val pkg = "com.sankuai.meituan"
    private val expected = DispatchTarget(display = 4, task = 10, packageName = pkg, user = 0, window = 100, focus = null)

    private val baseWindow = WindowFrame(
        id = 100,
        type = DispatchWindow.TYPE_APPLICATION,
        layer = 1,
        packageName = pkg,
        bounds = WindowBounds(0, 0, 1080, 2400),
    )

    private val bottomBarTarget = WindowBounds(40, 2150, 1040, 2340)

    private fun benignToastContext(
        windows: List<WindowFrame>,
        geometry: ActionGeometry = ActionGeometry.RefTarget(
            bounds = bottomBarTarget,
            refreshedOk = true,
            refreshedWindowId = 100,
            refreshedBounds = bottomBarTarget,
        ),
        sensitivity: DispatchSensitivity = DispatchSensitivity.NONE,
    ) = BenignChurnContext(windows = windows, target = geometry, sensitivity = sensitivity)

    /** 必放行: 同包顶部非遮挡 Toast / PiP 出现引起 windowId 变更, 点击底栏安全重验后放行。 */
    @Test fun allowsBenignSamePackageNonOverlappingToastAndPipOnBottomBar() = runBlocking {
        val topToast = WindowFrame(
            id = 101,
            type = DispatchWindow.TYPE_APPLICATION,
            layer = 2,
            packageName = pkg,
            bounds = WindowBounds(100, 80, 980, 220),
        )
        val observed = expected.copy(window = 101)
        var sent = 0

        // Ref 点击(refresh()==true 且 bounds 未变, Toast 在顶部不与底栏相交)
        val refBoundary = AndroidDispatchBoundary(
            expected = expected,
            offline = { false },
            observe = { observed },
            benignChurn = { benignToastContext(listOf(baseWindow, topToast)) },
        )
        withContext(refBoundary) {
            AndroidDispatchBoundary.check()
            sent++
        }
        assertEquals(1, sent)

        // 坐标点击底栏 (540, 2240), 顶部 Toast 不包含该坐标
        val xyBoundary = AndroidDispatchBoundary(
            expected = expected,
            offline = { false },
            observe = { observed },
            benignChurn = {
                benignToastContext(
                    windows = listOf(baseWindow, topToast),
                    geometry = ActionGeometry.PointTarget(540, 2240),
                )
            },
        )
        withContext(xyBoundary) {
            AndroidDispatchBoundary.check()
            sent++
        }
        assertEquals(2, sent)

        // 反向守卫: ref refresh 失败或 bounds 漂移, 哪怕 Toast 不遮挡也必须拦截
        val movedRefBoundary = AndroidDispatchBoundary(
            expected = expected,
            offline = { false },
            observe = { observed },
            benignChurn = {
                benignToastContext(
                    windows = listOf(baseWindow, topToast),
                    geometry = ActionGeometry.RefTarget(
                        bounds = bottomBarTarget,
                        refreshedOk = true,
                        refreshedWindowId = 100,
                        refreshedBounds = WindowBounds(40, 2100, 1040, 2290),
                    ),
                )
            },
        )
        withContext(movedRefBoundary) {
            assertStopped { AndroidDispatchBoundary.check() }
        }
    }

    /** 必拦反例 #1: 同包底部结账/确认弹窗遮挡目标 bounds 或 (x, y) — 零放宽立即拦截。 */
    @Test fun mustBlock1SamePackageBottomCheckoutPopupOccludingTarget() = runBlocking {
        val bottomPopup = WindowFrame(
            id = 102,
            type = DispatchWindow.TYPE_APPLICATION,
            layer = 3,
            packageName = pkg,
            bounds = WindowBounds(0, 1600, 1080, 2400),
        )
        val observed = expected.copy(window = 102)

        // Ref 目标与底部弹窗相交
        val refBoundary = AndroidDispatchBoundary(
            expected = expected,
            offline = { false },
            observe = { observed },
            benignChurn = { benignToastContext(listOf(baseWindow, bottomPopup)) },
        )
        withContext(refBoundary) {
            assertStopped { AndroidDispatchBoundary.check() }
        }

        // 坐标点击 (540, 2240) 落在底部弹窗内
        val xyBoundary = AndroidDispatchBoundary(
            expected = expected,
            offline = { false },
            observe = { observed },
            benignChurn = {
                benignToastContext(
                    windows = listOf(baseWindow, bottomPopup),
                    geometry = ActionGeometry.PointTarget(540, 2240),
                )
            },
        )
        withContext(xyBoundary) {
            assertStopped { AndroidDispatchBoundary.check() }
        }
    }

    /**
     * 必拦反例 #2: 敏感派发期间窗口变更一律零放宽:
     * inputObservation!=null / checkInput / fillSecret / ACTION_PASTE / PaymentApproved / irrev!=null / PAY_APPS / passwordField / FLAG_SECURE / systemChooser。
     */
    @Test fun mustBlock2SensitiveDispatchesNeverRelaxOnWindowChurn() = runBlocking {
        val topToast = WindowFrame(
            id = 101,
            type = DispatchWindow.TYPE_APPLICATION,
            layer = 2,
            packageName = pkg,
            bounds = WindowBounds(100, 80, 980, 220),
        )

        // 2a: inputObservation != null (bindInput 后窗口变更)
        var observed = expected
        val inputBoundary = AndroidDispatchBoundary(
            expected = expected,
            offline = { false },
            observe = { observed },
            benignChurn = { benignToastContext(listOf(baseWindow, topToast)) },
        )
        withContext(inputBoundary) {
            inputBoundary.bindInput { "100:editor1" }
            observed = expected.copy(window = 101)
            assertStopped { AndroidDispatchBoundary.check() }
            assertStopped { inputBoundary.checkInput() }
        }

        // 2b: 各类 DispatchSensitivity 敏感标志(含 PaymentApproved, irrev!=null, fillSecret, ACTION_PASTE, checkInputDispatch, systemChooser)
        val sensitiveFlags = listOf(
            DispatchSensitivity(paymentApproved = true),
            DispatchSensitivity(irreversible = true),
            DispatchSensitivity(fillSecret = true),
            DispatchSensitivity(clipboardOrSelection = true),
            DispatchSensitivity(checkInputDispatch = true),
            DispatchSensitivity(systemChooser = true),
        )
        for (s in sensitiveFlags) {
            val b = AndroidDispatchBoundary(
                expected = expected,
                offline = { false },
                observe = { expected.copy(window = 101) },
                benignChurn = { benignToastContext(listOf(baseWindow, topToast), sensitivity = s) },
            )
            withContext(b) {
                assertStopped(s.toString()) { AndroidDispatchBoundary.check() }
            }
        }

        // 2c: 目标属于 PAY_APPS (支付宝等)
        val alipay = expected.copy(packageName = "com.eg.android.AlipayGphone")
        val alipayBase = baseWindow.copy(packageName = alipay.packageName)
        val alipayToast = topToast.copy(packageName = alipay.packageName)
        val payAppBoundary = AndroidDispatchBoundary(
            expected = alipay,
            offline = { false },
            observe = { alipay.copy(window = 101) },
            benignChurn = { benignToastContext(listOf(alipayBase, alipayToast)) },
        )
        withContext(payAppBoundary) {
            assertStopped("PAY_APPS must never relax") { AndroidDispatchBoundary.check() }
        }

        // 2d: 任一当前窗口含 passwordField=true 或 FLAG_SECURE (secure=true)
        for (badWin in listOf(topToast.copy(passwordField = true), baseWindow.copy(secure = true))) {
            val wins = if (badWin.id == baseWindow.id) listOf(badWin, topToast) else listOf(baseWindow, badWin)
            val b = AndroidDispatchBoundary(
                expected = expected,
                offline = { false },
                observe = { expected.copy(window = 101) },
                benignChurn = { benignToastContext(wins) },
            )
            withContext(b) {
                assertStopped("passwordField/FLAG_SECURE must never relax") { AndroidDispatchBoundary.check() }
            }
        }
    }

    /** 必拦反例 #3: expected.window 从 windows() 消失(Activity 切页 / 整页替换) — 立即拦截。 */
    @Test fun mustBlock3ExpectedWindowDisappearedPageSwap() = runBlocking {
        val newActivityWindow = WindowFrame(
            id = 200,
            type = DispatchWindow.TYPE_APPLICATION,
            layer = 1,
            packageName = pkg,
            bounds = WindowBounds(0, 0, 1080, 2400),
        )
        val boundary = AndroidDispatchBoundary(
            expected = expected,
            offline = { false },
            observe = { expected.copy(window = 200) },
            benignChurn = { benignToastContext(listOf(newActivityWindow)) },
        )
        withContext(boundary) {
            assertStopped("disappeared expected.window must stop") { AndroidDispatchBoundary.check() }
        }
    }

    /** 必拦反例 #4: 身份变化(跨包/跨任务/跨屏/跨用户/null) 或 focus 变化(overlay:* / permission:*) — 立即拦截。 */
    @Test fun mustBlock4IdentityMismatchOrOverlayAndPermissionFocusChange() = runBlocking {
        val topToast = WindowFrame(
            id = 101,
            type = DispatchWindow.TYPE_APPLICATION,
            layer = 2,
            packageName = pkg,
            bounds = WindowBounds(100, 80, 980, 220),
        )
        val blockedVariants = listOf<DispatchTarget?>(
            null,
            expected.copy(window = 101, packageName = "com.other.app"),
            expected.copy(window = 101, task = 99),
            expected.copy(window = 101, display = 0),
            expected.copy(window = 101, user = 10),
            expected.copy(window = 101, focus = "overlay:com.hihonor.hnmagicportal"),
            expected.copy(window = 101, focus = "permission:com.android.permissioncontroller"),
        )
        for (actual in blockedVariants) {
            val boundary = AndroidDispatchBoundary(
                expected = expected,
                offline = { false },
                observe = { actual },
                benignChurn = { benignToastContext(listOf(baseWindow, topToast)) },
            )
            withContext(boundary) {
                assertStopped("variant=$actual must stop") { AndroidDispatchBoundary.check() }
            }
        }

        // 本身处于 permission:* 焦点态时即使 focus 相等也不得放宽窗口号变更
        val permExpected = expected.copy(focus = "permission:com.android.permissioncontroller")
        val permBoundary = AndroidDispatchBoundary(
            expected = permExpected,
            offline = { false },
            observe = { permExpected.copy(window = 101) },
            benignChurn = { benignToastContext(listOf(baseWindow, topToast)) },
        )
        withContext(permBoundary) {
            assertStopped("permission focus must never relax") { AndroidDispatchBoundary.check() }
        }
    }

    private fun assertStopped(msg: String = "must stop", block: () -> Unit) {
        try {
            block()
            fail(msg)
        } catch (e: DispatchStopped) {
            assertEquals(msg, "dispatch_target_changed", e.reason)
        }
    }
}
