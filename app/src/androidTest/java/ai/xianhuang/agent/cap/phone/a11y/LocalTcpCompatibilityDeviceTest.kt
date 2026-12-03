package ai.xianhuang.agent.cap.phone.a11y

import android.hardware.display.DisplayManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.HelperRestart
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.Verification
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.selfcheck.SelfCheckTargetActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Only the TCP port is activated externally. The App supplies its own ADB identity and authenticated Binder handoff. */
@RunWith(AndroidJUnit4::class)
class LocalTcpCompatibilityDeviceTest {
    @Test
    fun localTcpHelperAndFramesWithoutAccessibility() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val phone = PhoneServices.of(context)
        val port = InstrumentationRegistry.getArguments().getString("localTcpPort", "5555").toInt()
        phone.shellManager.start()
        phone.shellManager.connectLocalTcp(port)
        assertEquals(BuiltinShellStatus.Running, phone.shellControl.status.value)
        assertEquals(HelperRestart.LocalTcp, phone.shellControl.restart)
        val shell = DeviceSupport.shell()
        assertTrue(shell.asBinder().pingBinder())
        val manager = context.getSystemService(DisplayManager::class.java)
        val display = AgentDisplay(shell, 720, 1600, 320, manager)
        try {
            assertTrue(display.displayId > 0)
            assertEquals(0, shell.startSystemAction(display.displayId, SelfCheckTargetActivity.intent(context), null))
            assertNotNull("task query", DeviceSupport.pollUntil(10_000) { shell.topTaskId(display.displayId).takeIf { it >= 0 } })
            var lastPng: ByteArray? = null
            val png = DeviceSupport.pollUntil(10_000) {
                display.latestFramePng()?.also { lastPng = it }?.takeIf { bytes ->
                    val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    try {
                        assertEquals(720, bitmap.width)
                        assertEquals(1600, bitmap.height)
                        val colors = mutableSetOf<Int>()
                        for (y in 0 until bitmap.height step 40) for (x in 0 until bitmap.width step 40) colors += bitmap.getPixel(x, y)
                        colors.size > 3
                    } finally { bitmap.recycle() }
                }
            }
            lastPng?.let { java.io.File(context.getExternalFilesDir(null), "local-tcp-secondary.png").writeBytes(it) }
            assertNotNull("secondary screen must contain real pixels", png)
        } finally {
            val id = display.displayId
            display.release()
            assertNull("display not cleaned up", manager.getDisplay(id))
        }
    }

    @Test
    fun localTcpHelperDisplayAndSafeAutomation() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val phone = PhoneServices.of(context)
        val port = InstrumentationRegistry.getArguments().getString("localTcpPort", "5555").toInt()
        val key = "enabled_accessibility_services"
        val originalServices = DeviceSupport.sh("settings get secure $key").trim()
        val originalEnabled = DeviceSupport.sh("settings get secure accessibility_enabled").trim()
        val ownService = "${context.packageName}/ai.xianhuang.agent.a11y.HuangerAccessibilityService"
        val services = originalServices.takeUnless { it == "null" }.orEmpty().split(':').filter { it.isNotBlank() }
        fun restore(key: String, value: String) {
            if (value == "null" || value.isEmpty()) DeviceSupport.sh("settings delete secure $key")
            else DeviceSupport.sh("settings put secure $key $value")
        }
        try {
            // Start instrumentation with this service disabled on API30: force-stop during binding
            // can strand AOSP's binding set even after a settings toggle. Do not race a second bind.
            DeviceSupport.sh("settings put secure $key ${(services + ownService).distinct().joinToString(":")}")
            DeviceSupport.sh("settings put secure accessibility_enabled 1")
            assertNotNull("accessibility service did not bind", DeviceSupport.pollUntil(15_000) {
                ScreenAccessibility.instance.value
            })
            verifyChain(phone, port)
        } finally {
            restore(key, originalServices)
            restore("accessibility_enabled", originalEnabled)
        }
    }

    private suspend fun verifyChain(phone: PhoneServices, port: Int) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        phone.shellManager.start()
        phone.shellManager.connectLocalTcp(port)
        assertEquals(BuiltinShellStatus.Running, phone.shellControl.status.value)
        assertEquals(HelperRestart.LocalTcp, phone.shellControl.restart)
        val shell = DeviceSupport.shell()
        assertTrue(shell.asBinder().pingBinder())
        try {
            assertEquals("legacy clipboard set/read", 0, shell.setClipText("LOCAL_TCP_CLIPBOARD_TEST"))
        } finally {
            assertTrue("legacy clipboard restore", shell.restoreClip())
        }
        assertNull("clipboard backup must be cleared after restore", shell.savedClipText())
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val display = AgentDisplay(shell, 720, 1600, 320, displayManager)
        val id = display.displayId
        try {
            assertTrue(id > 0)
            assertEquals(0, shell.startSystemAction(id, SelfCheckTargetActivity.intent(context), null))
            assertNotNull("task query on legacy system", DeviceSupport.pollUntil(10_000) { shell.topTaskId(id).takeIf { it >= 0 } })
            assertNotNull("display did not produce a frame", DeviceSupport.pollUntil(10_000) { display.latestFramePng() })
            val service = DeviceSupport.service()
            val screen = AndroidScreen(service, shell, DeviceSupport.ready(display))
            if (Build.VERSION.SDK_INT < 30) {
                assertTrue(service.windowsOn(id).isEmpty())
                try {
                    assertTrue("API29 must not dispatch without a verified window", screen.tapXY(360, 400) is ActionResult.Failed)
                } catch (stopped: ai.xianhuang.agent.core.action.DispatchStopped) {
                    assertEquals("dispatch_target_changed", stopped.reason)
                }
                return
            }
            fun snapshot(predicate: (ScreenSnapshot) -> Boolean): ScreenSnapshot =
                DeviceSupport.pollUntil(10_000) { runBlocking { screen.snapshot() }.takeIf(predicate) }
                    ?: error("virtual display accessibility snapshot never matched: ${runBlocking { screen.snapshot() }}")
            var snap = snapshot { it.packageName == context.packageName && it.elements.any { e -> e.name == tr(R.string.selfcheck_target_button) } }
            val button = snap.elements.first { it.name == tr(R.string.selfcheck_target_button) && it.clickable }
            assertTrue(screen.tapRef(button.ref, snap.snapshotId) is ActionResult.Ok)
            snap = snapshot { it.elements.any { e -> e.name == tr(R.string.selfcheck_target_taps, 1) } }
            val input = snap.elements.first { it.editable }
            assertTrue(screen.tapXY(input.centerX, input.centerY) is ActionResult.Ok)
            snap = snapshot { it.elements.any { e -> e.editable && e.focused } }
            val focusedInput = snap.elements.first { it.editable && it.focused }
            val typed = screen.typeText(focusedInput.ref, snap.snapshotId, "API30_LOCAL_TCP")
            assertTrue("typeText=$typed", typed is ActionResult.Ok)
            assertEquals(Verification.MATCH, (typed as ActionResult.Ok).verification)
            snap = snapshot { it.elements.any { e -> e.editable && e.name == "API30_LOCAL_TCP" } }
            val list = snap.elements.first { it.scrollable }
            assertTrue(screen.swipe(list.centerX, list.centerY + 100, list.centerX, list.centerY - 100) is ActionResult.Ok)
            assertTrue(screen.back() is ActionResult.Ok)
            assertEquals(id, display.beginTakeover())
            display.endTakeover()
            assertTrue(shell.topTaskId(id) >= 0)
        } finally {
            display.release()
            assertNull("display not cleaned up", displayManager.getDisplay(id))
        }
    }
}
