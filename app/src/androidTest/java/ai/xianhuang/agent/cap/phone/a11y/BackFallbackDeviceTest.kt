package ai.xianhuang.agent.cap.phone.a11y

import android.content.Context
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.sh
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.cap.phone.shell.ShellProbe
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.shell.IHuangerShell
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * 返回键注入失效时的降级(移植上游 Mika cd578ebc1):外壳的 injectKey 报「发出去了」却什么都没发(模拟注入通道失效),
 * 探针页上没有返回控件可点,这时 AndroidScreen.back 应改用无障碍全局返回,探针页收到 BACK。
 * 焦点在用户主屏时不发全局返回(GlobalBackGate),不在主屏上按返回。
 * 仅设备测试,不在合版门禁里。
 */
@RunWith(AndroidJUnit4::class)
class BackFallbackDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var probe: ShellProbe
    private var display: AgentDisplay? = null
    private val swallowed = mutableListOf<Int>()

    @Before fun setUp() { probe = ShellProbe(context) }

    @After fun tearDown() {
        runCatching { display?.release() }
        runCatching { probe.close() }
    }

    /**
     * 真外壳,只把按键换成「报已发出、实际不发」(模拟注入通道失效)。AndroidScreen 的按键走 dispatchCheckedInput(kind=key),
     * 直接调的 injectKey 也一并拦下;探测(kind=probe)和其他输入照常转给真外壳。
     */
    private fun deadKeys(real: IHuangerShell): IHuangerShell =
        Proxy.newProxyInstance(IHuangerShell::class.java.classLoader, arrayOf(IHuangerShell::class.java)) { _, m, args ->
            val req = args?.firstOrNull() as? Bundle
            when {
                m.name == "injectKey" -> { swallowed += (args!![1] as Int); true }
                m.name == "dispatchCheckedInput" && req?.getString("kind") == "key" -> {
                    swallowed += req.getInt("key")
                    Bundle().apply { putInt("version", 1); putBoolean("stopped", false); putBoolean("attempted", true); putInt("value", 1) }
                }
                else -> try { m.invoke(real, *(args ?: emptyArray())) } catch (e: InvocationTargetException) { throw e.targetException }
            }
        } as IHuangerShell

    private lateinit var real: IHuangerShell

    private fun screenWithDeadKeys(): Pair<AndroidScreen, Int> {
        real = DeviceSupport.shell()
        val d = AgentDisplay(real, 720, 1600, 320, context.getSystemService(android.hardware.display.DisplayManager::class.java))
        display = d
        return AndroidScreen(DeviceSupport.service(), deadKeys(real), DeviceSupport.ready(d)) to d.displayId
    }

    private fun focusedProbeOn(displayId: Int) {
        sh("am start --display $displayId -f 0x18000000 -n ${ShellProbe.COMPONENT}")
        val up = probe.await { it.kind == ShellProbe.RESUMED && it.display == displayId } ?: error("probe did not come up: ${probe.all()}")
        assertNotNull("probe never got focus", probe.await { it.kind == ShellProbe.FOCUSED && it.task == up.task })
    }

    /**
     * 能当系统焦点屏的屏上(安卓 13 及以前的副屏、不可信屏、接管屏;这里用接管屏模拟,它不带 STEAL_TOP_FOCUS_DISABLED):
     * 按键注入失效、屏上没有返回控件时,无障碍全局返回送到这块屏上的 App。
     */
    @Test
    fun deadKeyInjectionFallsBackToAccessibilityBack() = runBlocking<Unit> {
        val (screen, home) = screenWithDeadKeys()
        val id = display!!.beginTakeover()
        org.junit.Assume.assumeTrue("no takeover display on this system", id > 0 && id != home)
        focusedProbeOn(id)
        // 在这块屏上点一下探针页(它不响应点击):系统焦点屏换成这块屏
        assertTrue(real.injectTap(id, 360, 800))
        assertNotNull("display $id never became the top focused display",
            DeviceSupport.pollUntil(3_000) { sh("dumpsys window").lines().firstOrNull { it.trim() == "mTopFocusedDisplayId=$id" } })
        Thread.sleep(500)
        probe.clear()
        val r = screen.back()
        assertTrue("back: $r", r is ActionResult.Ok)
        assertEquals("injectKey was called (and swallowed)", listOf(KeyEvent.KEYCODE_BACK), swallowed)
        assertNotNull("accessibility global back never reached the probe on display $id: ${probe.all()}",
            probe.await(5_000) { it.kind == ShellProbe.KEY && it.keyCode == KeyEvent.KEYCODE_BACK && it.display == id })
        display!!.endTakeover()
    }

    /** 安卓 14 起 Huanger 的可信副屏不抢焦点(STEAL_TOP_FOCUS_DISABLED):焦点一直在主屏,全局返回不发,主屏不被按返回。 */
    @Test
    fun noGlobalBackOnNonFocusableAgentDisplay() = runBlocking<Unit> {
        val (screen, id) = screenWithDeadKeys()
        focusedProbeOn(id)
        assertTrue(real.injectTap(id, 360, 800))
        Thread.sleep(800)
        val mainBefore = DeviceSupport.mainScreenState(real)
        probe.clear()
        screen.back()
        Thread.sleep(1_500)
        assertTrue("probe got a key: ${probe.all()}", probe.all().none { it.kind == ShellProbe.KEY })
        assertEquals("main screen changed", mainBefore, DeviceSupport.mainScreenState(real))
    }

    @Test
    fun noGlobalBackWhileMainScreenHasFocus() = runBlocking<Unit> {
        val (screen, id) = screenWithDeadKeys()
        focusedProbeOn(id)
        // 用户在主屏上点一下:焦点屏换成主屏,全局返回会投到主屏,所以不该发
        sh("input -d ${Display.DEFAULT_DISPLAY} tap 1 1")
        Thread.sleep(800)
        probe.clear()
        screen.back()
        Thread.sleep(1_500)
        assertTrue("probe got a key although focus was on the main screen: ${probe.all()}",
            probe.all().none { it.kind == ShellProbe.KEY })
    }
}
