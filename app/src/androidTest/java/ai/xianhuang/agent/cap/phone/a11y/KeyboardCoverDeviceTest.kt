package ai.xianhuang.agent.cap.phone.a11y

import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Binder
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.Verification
import ai.xianhuang.agent.task.ScreenWakeLock
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机测试(0.7.3.16):坐标落在输入法键盘下面时不点、不打字、不清空;收起键盘后同一个位置照常能点。
 * 顺带验打字的两处改动:追加输入不丢草稿,全角半角之分不算打错。
 */
@RunWith(AndroidJUnit4::class)
class KeyboardCoverDeviceTest {
    private val owner = Binder()

    /** 前台模式(主屏):Huanger 的虚拟屏上键盘弹不出,只有主屏上会有键盘盖住落点。 */
    private val agent = run {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = ctx.getSystemService(DisplayManager::class.java)
        val m = DisplayMetrics().also {
            @Suppress("DEPRECATION")
            manager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        val shell = DeviceSupport.shell()
        assertTrue("another task holds the main screen", shell.beginForegroundControl(owner))
        val d = AgentDisplay(shell, m.widthPixels, m.heightPixels, m.densityDpi, manager, foreground = true)
        DeviceSupport.Agent(d, AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(d)))
    }
    private val screen get() = agent.screen

    @After
    fun tearDown() {
        agent.release()
        DeviceSupport.shell().endForegroundControl(owner)
        // 测试页开在主屏上:回桌面(不能强停测试包,测试自己就跑在里面)
        DeviceSupport.sh("input keyevent 3")
    }

    private fun snapUntil(timeoutMs: Long = 8_000, test: (ScreenSnapshot) -> Boolean): ScreenSnapshot = runBlocking {
        val end = System.currentTimeMillis() + timeoutMs
        var s = screen.snapshot()
        while (!test(s) && System.currentTimeMillis() < end) {
            Thread.sleep(200)
            s = screen.snapshot()
        }
        assertTrue("screen never matched: ${s.elements.map { it.name }}", test(s))
        s
    }

    /** 在主屏上打开测试页,等转场走完再动手(转场中窗口还在变,落指前后的目标核对会停下)。 */
    private fun open(activity: Class<out android.app.Activity>): ScreenSnapshot {
        DeviceSupport.startTestActivity(agent.display.displayId, activity)
        snapUntil { s -> s.packageName == DeviceSupport.TEST_PACKAGE && s.elements.any { it.editable } }
        Thread.sleep(1_500)
        return snapUntil { s -> s.elements.any { it.editable } }
    }

    private fun keyboard(): Rect? = DeviceSupport.service().windowsOn(agent.display.displayId)
        .firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { w -> Rect().also(w::getBoundsInScreen).takeUnless { it.isEmpty } }

    private fun code(r: ActionResult) = (r as? ActionResult.Failed)?.reason

    @Test
    fun coordinatesUnderTheKeyboardDoNothing() = runBlocking<Unit> {
        val field = open(FieldsTestActivity::class.java).elements.first { it.editable }
        screen.tapXY(field.centerX, field.centerY)
        val ime = DeviceSupport.pollUntil(8_000) { keyboard() }
        assertNotNull("the keyboard did not come up on Huanger's screen", ime)
        Thread.sleep(600)
        val box = keyboard() ?: ime!!
        println("keyboard=$box")
        val before = screen.snapshot().elements.filter { it.editable }.map { it.name }

        assertEquals("keyboard_covered", code(screen.tapXY(box.centerX(), box.centerY())))
        assertEquals("keyboard_covered", code(screen.doubleTapXY(box.centerX(), box.centerY())))
        assertEquals("keyboard_covered", code(screen.typeAt(box.centerX(), box.centerY(), "abc")))
        assertEquals("keyboard_covered", code(screen.clearAt(box.centerX(), box.centerY())))
        assertEquals(before, screen.snapshot().elements.filter { it.editable }.map { it.name })

        // 键盘上方照常能点
        assertFalse("keyboard_covered" == code(screen.tapXY(field.centerX, field.centerY)))
        // 收起键盘后,同一个位置不再拦
        screen.back()
        DeviceSupport.pollUntil(5_000) { true.takeIf { keyboard() == null } }
        assertEquals("BACK did not hide the keyboard", null, keyboard())
        assertFalse("keyboard_covered" == code(screen.tapXY(box.centerX(), box.centerY())))
    }

    /** 前台模式下原生框和网页框走同一条写入路径(粘贴、按键,不用 SET_TEXT)。 */
    @Test
    fun appendKeepsTheDraft() = runBlocking<Unit> {
        val s = open(FieldsTestActivity::class.java)
        screen.typeText(s.elements.first { it.editable }.ref, s.snapshotId, "草稿")
        val typed = snapUntil { snap -> snap.elements.first { it.editable }.name == "草稿" }
        val r = screen.typeText(typed.elements.first { it.editable }.ref, typed.snapshotId, "续写", replace = false)
        println("append: $r")
        snapUntil { snap -> snap.elements.first { it.editable }.name == "草稿续写" }
    }

    @Test
    fun fullWidthTextIsVerifiedAndNotTypedTwice() = runBlocking<Unit> {
        val s = open(FieldsTestActivity::class.java)
        val r = screen.typeText(s.elements.first { it.editable }.ref, s.snapshotId, "ＡＢ１２（测试）")
        println("full width: $r")
        assertEquals(Verification.MATCH, (r as ActionResult.Ok).verification)
        snapUntil { snap -> snap.elements.first { it.editable }.name == "ＡＢ１２（测试）" }
    }

    /** 屏幕锁真的拿得到、放得掉、放掉后能再拿。 */
    @Test
    fun theScreenLockCanBeTakenAgainAfterRelease() {
        fun held() = DeviceSupport.sh("dumpsys power").lines().any { "Huanger:task" in it && "SCREEN_DIM_WAKE_LOCK" in it }
        val lock = ScreenWakeLock(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            repeat(2) {
                lock.acquire()
                assertTrue(held())
                lock.release()
                assertFalse(held())
            }
        } finally {
            lock.release()
        }
    }
}
