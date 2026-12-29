package ai.xianhuang.agent.cap.phone.shell

import ai.xianhuang.agent.cap.phone.a11y.AndroidScreen
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import android.hardware.display.DisplayManager
import android.os.Binder
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 只操作测试 APK 的计数器，不登录、不下单、不发信。 */
@RunWith(AndroidJUnit4::class)
class PhoneExecutionDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testPackage = InstrumentationRegistry.getInstrumentation().context.packageName
    private val dm get() = context.getSystemService(DisplayManager::class.java)
    private fun showCounter(id: Int) {
        DeviceSupport.sh("am start --display $id -f 0x18000000 -n $testPackage/ai.xianhuang.agent.cap.phone.a11y.GestureTapTestActivity")
    }

    @Test fun threeDisplaysStayAliveAndReceiveIndependentConcurrentInput() = runBlocking {
        org.junit.Assume.assumeTrue("independent display focus requires Android 14+",
            android.os.Build.VERSION.SDK_INT >= ai.xianhuang.agent.task.ParallelCapability.MIN_SDK)
        val shell = DeviceSupport.shell()
        val displays = mutableListOf<AgentDisplay>()
        try {
            repeat(3) { displays += AgentDisplay(shell, 720, 1600, 320, dm) }
            assertEquals(3, displays.map { it.displayId }.distinct().size)
            displays.forEach { showCounter(it.displayId) }
            val tasks = displays.map { d -> DeviceSupport.pollUntil(5000) { shell.topTaskId(d.displayId).takeIf { it >= 0 } } }
            assertEquals(3, tasks.filterNotNull().distinct().size)
            val start = CompletableDeferred<Unit>()
            val pending = displays.mapIndexed { i, d -> async(Dispatchers.IO) {
                val screen = AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(d))
                withTimeout(5000) {
                    while (screen.snapshot().elements.none { it.name == "taps:0" }) delay(100)
                }
                start.await()
                repeat(i + 1) { assertTrue(screen.tapXY(500, 500) is ai.xianhuang.agent.core.uistate.ActionResult.Ok) }
                val found = withTimeout(5000) {
                    while (screen.snapshot().elements.none { it.name == "taps:${i + 1}" }) delay(100)
                    true
                }
                assertTrue(found)
            } }
            assertTrue(displays.all { dm.getDisplay(it.displayId) != null })
            start.complete(Unit)
            pending.awaitAll()
            println("PHONE_PARALLEL displays=${displays.map { it.displayId }} tasks=$tasks counts=[1,2,3] simultaneous=true")
        } finally { displays.asReversed().forEach { it.release() } }
    }

    @Test fun nativeSmsOpensDraftWithoutSending() = runBlocking {
        val agent = DeviceSupport.newAgent()
        try {
            val body = "Huanger verification draft only - do not send"
            val r = agent.screen.systemAction(ai.xianhuang.agent.core.uistate.SystemAction.ComposeSms("+12025550100", body))
            assertTrue("native SMS editor unavailable: ${r.result}", r.result is ai.xianhuang.agent.core.uistate.ActionResult.Ok)
            assertNotNull(r.handledBy)
            val visible = withTimeoutOrNull(5000) {
                while (agent.screen.snapshot().elements.none { it.name.contains(body) }) delay(100)
                true
            } ?: false
            assertTrue("native editor did not display the requested draft", visible)
            println("PHONE_SMS handledBy=${r.handledBy} draftVisible=$visible sent=false delivered=false")
        } finally { agent.release() }
    }

    @Test fun foregroundLeaseCreatesNoDisplayAndHandsBackWithoutMovingTasks() = runBlocking {
        val shell = DeviceSupport.shell()
        val owner = Binder()
        val before = dm.displays.map { it.displayId }.toSet()
        assertTrue(shell.beginForegroundControl(owner))
        assertFalse(shell.beginForegroundControl(Binder()))
        val m = context.resources.displayMetrics
        val d = AgentDisplay(shell, m.widthPixels, m.heightPixels, m.densityDpi, dm, foreground = true)
        try {
            assertEquals(Display.DEFAULT_DISPLAY, d.displayId)
            assertEquals(before, dm.displays.map { it.displayId }.toSet())
            showCounter(0)
            val screen = AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(d))
            withTimeout(5000) { while (screen.snapshot().elements.none { it.name == "taps:0" }) delay(100) }
            assertTrue(screen.tapXY(500, 500) is ai.xianhuang.agent.core.uistate.ActionResult.Ok)
            withTimeout(5000) { while (screen.snapshot().elements.none { it.name == "taps:1" }) delay(100) }
            val task = shell.topTaskId(0)
            assertEquals(0, d.beginTakeover())
            assertFalse(d.endTakeover())
            assertEquals(task, shell.topTaskId(0))
            assertEquals(before, dm.displays.map { it.displayId }.toSet())
            DeviceSupport.sh("am start --display 0 -n $testPackage/ai.xianhuang.agent.cap.phone.a11y.FieldsTestActivity")
            val form = withTimeout(5000) {
                while (screen.snapshot().elements.none { it.editable }) delay(100)
                screen.snapshot()
            }
            val field = form.elements.first { it.editable }
            val typed = screen.typeText(field.ref, form.snapshotId, "前台输入 Huanger")
            assertTrue("shell text input: $typed", typed is ai.xianhuang.agent.core.uistate.ActionResult.Ok)
            assertTrue(screen.snapshot().elements.any { it.name.contains("前台输入 Huanger") })
            val multi = screen.gesture(listOf(listOf(100 to 100, 200 to 200), listOf(300 to 300, 400 to 400)), 300)
            assertEquals("foreground_multitouch_unavailable", (multi as? ai.xianhuang.agent.core.uistate.ActionResult.Failed)?.reason)
            println("PHONE_FOREGROUND display=0 noSecondary=true shellInput=true shellText=true takeoverTaskUnchanged=true multiTouchRequiresUser=true")
        } finally {
            d.release()
            shell.endForegroundControl(owner)
            assertNotNull(dm.getDisplay(0))
            assertFalse(shell.injectTap(0, 1, 1))
        }
    }
}
