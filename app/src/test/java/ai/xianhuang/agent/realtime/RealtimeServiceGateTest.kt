package ai.xianhuang.agent.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class RealtimeServiceGateTest {
    private var clock = 0L
    private fun gate(sdk: Int = 34, instrumented: Boolean = false) = RealtimeServiceGate(sdk, instrumented) { clock }

    @Test
    fun backgroundOnAndroid12PlusWaitsForForegroundInsteadOfStarting() {
        val g = gate()
        assertEquals(RealtimeServiceGate.Start.WaitForeground, g.decideStart(signedIn = true, appVisible = false))
        assertTrue(g.waitingForeground)
        assertFalse(g.pendingForeground)
        // 界面回到前台:补起
        assertEquals(RealtimeServiceGate.Start.Launch, g.decideStart(signedIn = true, appVisible = true))
        assertFalse(g.waitingForeground)
        assertTrue(g.pendingForeground)
    }

    @Test
    fun android10And11MayStartFromBackground() {
        assertEquals(RealtimeServiceGate.Start.Launch, gate(sdk = 30).decideStart(signedIn = true, appVisible = false))
    }

    @Test
    fun instrumentedOrEvalProcessNeverStarts() {
        val g = gate(instrumented = true)
        assertEquals(RealtimeServiceGate.Start.Never, g.decideStart(signedIn = true, appVisible = true))
        assertEquals(RealtimeServiceGate.Start.Never, g.decideStart(signedIn = true, appVisible = false))
        assertFalse(g.waitingForeground)
    }

    @Test
    fun signedOutNeverStarts() {
        assertEquals(RealtimeServiceGate.Start.Never, gate().decideStart(signedIn = false, appVisible = true))
    }

    @Test
    fun rejectedLaunchFallsBackToWaitingForForeground() {
        val g = gate()
        assertEquals(RealtimeServiceGate.Start.Launch, g.decideStart(true, true))
        g.onLaunchRejected() // ForegroundServiceStartNotAllowedException
        assertTrue(g.waitingForeground)
        assertFalse(g.pendingForeground)
        assertEquals(RealtimeServiceGate.Start.Launch, g.decideStart(true, true))
    }

    @Test
    fun doesNotStartTwiceWhilePendingOrRunning() {
        val g = gate()
        assertEquals(RealtimeServiceGate.Start.Launch, g.decideStart(true, true))
        assertEquals(RealtimeServiceGate.Start.Never, g.decideStart(true, true))
        g.onEnteredForeground()
        assertTrue(g.running)
        assertEquals(RealtimeServiceGate.Start.Never, g.decideStart(true, true))
        g.onServiceGone()
        assertEquals(RealtimeServiceGate.Start.Launch, g.decideStart(true, true))
    }

    @Test
    fun staleLaunchThatNeverArrivedCanBeRetried() {
        val g = gate()
        assertEquals(RealtimeServiceGate.Start.Launch, g.decideStart(true, true))
        clock += RealtimeServiceGate.PENDING_STALE_MS + 1
        assertEquals(RealtimeServiceGate.Start.Launch, g.decideStart(true, true))
    }

    @Test
    fun stopBeforeServiceEnteredForegroundLetsServiceExitItself() {
        val g = gate()
        g.decideStart(true, true)
        // 还没 startForeground 就 stopService 会被系统判 did-not-call-startForeground
        assertEquals(RealtimeServiceGate.Stop.LetServiceExit, g.decideStop())
        g.onEnteredForeground()
        assertEquals(RealtimeServiceGate.Stop.StopNow, g.decideStop())
        g.onServiceGone()
        assertEquals(RealtimeServiceGate.Stop.Nothing, g.decideStop())
    }

    @Test
    fun stopClearsAWaitingStart() {
        val g = gate()
        g.decideStart(true, appVisible = false)
        assertEquals(RealtimeServiceGate.Stop.Nothing, g.decideStop())
        assertFalse(g.waitingForeground)
    }

    @Test
    fun instrumentationProbeFindsRunnerClassesOnlyWhenPresent() {
        val loader = javaClass.classLoader
        assertFalse(InstrumentationProbe.isInstrumented(loader, listOf("androidx.test.does.not.Exist")))
        assertTrue(InstrumentationProbe.isInstrumented(loader, listOf("org.junit.Test")))
    }

    @Test
    fun manifestDeclaresSpecialUseMatchingStartForegroundType() {
        val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File).first { it.exists() }
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest)
        val ns = "http://schemas.android.com/apk/res/android"
        val services = doc.getElementsByTagName("service")
        val svc = (0 until services.length).map { services.item(it) as org.w3c.dom.Element }
            .single { it.getAttributeNS(ns, "name") == ".realtime.RealtimeService" }
        assertEquals("specialUse", svc.getAttributeNS(ns, "foregroundServiceType"))
        assertEquals("false", svc.getAttributeNS(ns, "exported"))
        val props = svc.getElementsByTagName("property")
        assertTrue((0 until props.length).any {
            (props.item(it) as org.w3c.dom.Element).getAttributeNS(ns, "name") == "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        })
        // 代码里 startForeground 用的类型:ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE = 1 shl 30
        val source = listOf("src/main/java", "app/src/main/java").map { File(it, "ai/xianhuang/agent/realtime/RealtimeService.kt") }.first { it.exists() }.readText()
        assertTrue(source.contains("const val FGS_TYPE = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE"))
        assertTrue(source.contains("startForeground(NOTIFICATION_ID, notification(), FGS_TYPE)"))
        val perms = doc.getElementsByTagName("uses-permission")
        assertTrue((0 until perms.length).any {
            (perms.item(it) as org.w3c.dom.Element).getAttributeNS(ns, "name") == "android.permission.FOREGROUND_SERVICE_SPECIAL_USE"
        })
    }

    @Test
    fun serviceEntersForegroundInOnCreateBeforeAnythingElse() {
        val source = listOf("src/main/java", "app/src/main/java").map { File(it, "ai/xianhuang/agent/realtime/RealtimeService.kt") }.first { it.exists() }.readText()
        val onCreate = source.substringAfter("override fun onCreate() {").substringBefore("}")
        val lines = onCreate.lines().map { it.trim() }.filter { it.isNotEmpty() }
        assertEquals(listOf("super.onCreate()", "inForeground = enterForeground()"), lines)
        // onStartCommand 里取 Hub(会触发懒加载)在补进前台之后
        val cmd = source.substringAfter("override fun onStartCommand").substringBefore("hub.ensureConnected()")
        assertTrue(cmd.indexOf("enterForeground()") in 0 until cmd.indexOf(".realtime"))
    }
}
