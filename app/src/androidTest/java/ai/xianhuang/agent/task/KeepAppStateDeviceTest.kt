package ai.xianhuang.agent.task

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.DeviceTaskState
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.pollUntil
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.sh
import ai.xianhuang.agent.core.agent.TaskState
import android.content.Intent
import android.util.Log
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机测试(0.6.16.1 换屏不重开):目标 App 在副屏上停在搜索结果页,依次 接管 → 交回、拉到主屏 → 拉回副屏,
 * 每一步前后核对:任务号不变、最上面的页面不变(没回首页)、进程号不变(没被结束重启)。
 * 目标 App 用参数 pkg(默认百度地图),搜索结果页用参数 url 打开(默认百度地图的地点搜索)。
 * 每一步把任务号、页面、进程号、所在屏打到 logcat(标签 KeepAppState),并在主屏截图到 /sdcard/keep-app-state/<步>.png。
 * 需要内置助手在运行、Huanger 无障碍服务已开启;会在主屏上显示目标 App,用专用测试机。
 */
@RunWith(AndroidJUnit4::class)
class KeepAppStateDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val pkg = args.getString("pkg") ?: "com.baidu.BaiduMap"
    private val url = args.getString("url") ?: "baidumap://map/place/search?query=%E5%92%96%E5%95%A1&src=andr.xianhuang.test"
    private val model = ScriptedModel()

    @Before
    fun setUp() {
        DeviceSupport.shell()
        DeviceSupport.service()
        model.intent = "ACT"
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> null }
        testTasks.visionModelFactory = { _, _ -> null }
        context.startActivity(Intent(context, ai.xianhuang.agent.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1_500)
        sh("mkdir -p /sdcard/keep-app-state")
    }

    @After
    fun tearDown() {
        TaskService.cancel(context)
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf { it is TaskState.Succeeded || it is TaskState.Failed || it is TaskState.Cancelled } }
        pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
        testTasks.modelFactory = TaskEnvironment.defaultModelFactory
        testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
        testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
    }

    /** 目标 App 此刻的任务:任务号、所在屏、最上面的页面;从 dumpsys activity activities 里取(和人工核对用的同一份)。 */
    private data class Where(val task: Int, val display: Int, val top: String, val pid: String) {
        override fun toString() = "task=$task display=$display top=$top pid=$pid"
    }

    private fun where(): Where {
        val shell = DeviceSupport.shell()
        val flat = shell.tasksOfPackage(pkg)?.toList().orEmpty()
        val task = flat.getOrNull(0) ?: -1
        val display = flat.getOrNull(1) ?: -1
        val top = sh("dumpsys activity activities").lines().map { it.trim() }
            .firstOrNull { it.startsWith("* Task{") && "#$task " in it }?.let { line ->
                Regex("A=\\S+").find(line)?.value ?: line.take(80)
            }.orEmpty() + " " + (shell.topActivity(display.takeIf { it > 0 } ?: -1) ?: topOnMain(task))
        return Where(task, display, top.trim(), sh("pidof $pkg").trim())
    }

    /** 主屏上这个任务最上面的页面(topActivity 只给 Huanger 自己的屏;主屏上从 dumpsys 读)。 */
    private fun topOnMain(task: Int): String = sh("dumpsys activity activities").lines().map { it.trim() }
        .dropWhile { !(it.startsWith("* Task{") && "#$task " in it) }.firstOrNull { it.startsWith("topResumedActivity=") || it.startsWith("* Hist") }
        ?.let { Regex("\\{[^ ]+ [^ ]+ ([^ ]+)").find(it)?.groupValues?.get(1) }.orEmpty()

    /** 屏 [displayId] 上目标 App 的窗口里有没有 [text](搜索结果页的搜索框里是「咖啡」;首页没有)。 */
    private fun shows(displayId: Int, text: String): Boolean = DeviceSupport.service().windowsOn(displayId).any { w ->
        fun find(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int = 0): Boolean {
            n ?: return false
            if (depth > 40) return false
            if (n.packageName == pkg && (n.text?.toString() == text || n.contentDescription?.toString() == text)) return true
            return (0 until n.childCount).any { find(n.getChild(it), depth + 1) }
        }
        find(w.root)
    }

    /** 小窗里此刻的画面(副屏内容),存成 png 以便和主屏截图一起看。 */
    private fun savePip(run: TaskRun, name: String) {
        val bitmap = run.frames.value ?: return
        val dir = java.io.File(context.getExternalFilesDir(null), "keep-app-state").apply { mkdirs() }
        java.io.File(dir, "$name-pip.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun step(name: String, run: TaskRun? = null): Where {
        Thread.sleep(1_000)
        sh("screencap -p /sdcard/keep-app-state/$name.png")
        run?.let { savePip(it, name) }
        // 原始证据:这一步的 dumpsys activity activities 里屏、任务、页面那几行
        val raw = sh("dumpsys activity activities").lines().filter { l ->
            listOf("Display #", "* Task{", "* Hist", "ResumedActivity", "mFocusedApp").any { it in l }
        }
        raw.forEach { Log.i(TAG, "[$name dumpsys] ${it.trim()}") }
        return where().also { Log.i(TAG, "[$name] $it searchPage=${shows(it.display, keyword)}") }
    }

    /** 搜索结果页的标志:搜索框里的词(参数 keyword,默认「咖啡」,和默认 url 一致)。 */
    private val keyword = args.getString("keyword") ?: "咖啡"

    private fun assertSearchPage(name: String, w: Where) =
        assertTrue("$name: search results gone, app back on its home page? ($w)", pollUntil(5_000) { shows(w.display, keyword).takeIf { it } } == true)

    private fun assertSame(name: String, before: Where, after: Where) {
        assertEquals("$name: task id changed ($before -> $after)", before.task, after.task)
        assertEquals("$name: process restarted ($before -> $after)", before.pid, after.pid)
        // 副屏上 topActivity 给类名,主屏上 dumpsys 给「包/类」:都只比类名
        fun page(w: Where) = w.top.substringAfterLast(' ').substringAfterLast('/')
        assertEquals("$name: page changed ($before -> $after)", page(before), page(after))
    }

    @Test
    fun takeoverHandBackAndMoveToMainAndBackKeepThePage() {
        TaskService.start(context, "测试任务:换屏不重开")
        // 头一两次调用不一定轮到开 App(同 TakeoverImeDeviceTest.startWithFieldsOpen):每次被叫到都开,直到有了副屏
        for (i in 1..3) {
            val call = model.awaitCall()
            Log.i(TAG, "model call ${call.number}: ${call.messages.lastOrNull()?.toString()?.takeLast(300)}")
            if (testTasks.agentDisplayId.value > 0) break
            model.feed("phone_launch_app", """{"package":"$pkg"}""")
        }
        val displayId = pollUntil(15_000) { testTasks.agentDisplayId.value.takeIf { it > 0 } }
            ?: error("no display (foregroundPhone=${ai.xianhuang.agent.settings.FeatureFlags.get(context).foregroundPhone()}, state=${DeviceTaskState.state.value})")
        // 到搜索结果页:App 自己的链接,落在同一个任务里
        sh("am start --display $displayId -a android.intent.action.VIEW -d '$url' -p $pkg")
        Thread.sleep(5_000)
        val run = pollUntil(5_000) { DeviceTaskState.conversationId.value?.let { DeviceTaskState.run(it) } } ?: error("no run")
        val start = step("00-search-results", run)
        assertTrue("target app not on Huanger's display: $start", start.task > 0 && start.display == displayId)
        assertSearchPage("start", start)

        // 接管 → 交回
        InstrumentationRegistry.getInstrumentation().runOnMainSync { run.handControl(true) }
        Thread.sleep(3_000)
        val taken = step("01-takeover", run)
        assertSearchPage("01-takeover", taken)
        assertSame("takeover", start, taken)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { run.handControl(false) }
        // 交回后核对出帧(最多约 2.5 秒,换屏再等一轮)
        Thread.sleep(8_000)
        val back = step("02-handback", run)
        assertSearchPage("02-handback", back)
        assertSame("hand back", start, back)
        assertEquals("hand back: not on Huanger's display", displayId, back.display)

        // 拉到主屏 → 拉回副屏(模型下一个改动屏幕的工具之前,关卡把它挪回来)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { run.grab() }
        pollUntil(10_000) { where().takeIf { it.display == Display.DEFAULT_DISPLAY } } ?: error("not moved to main: ${where()}")
        val main = step("03-on-main", run)
        assertSearchPage("03-on-main", main)
        assertSame("move to main", start, main)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { run.resume() }
        model.feed("phone_scroll", """{"direction":"down","amount":0.3}""")
        pollUntil(15_000) { where().takeIf { it.display > 0 } } ?: error("not moved back: ${where()}")
        val again = step("04-back-on-second", run)
        assertSearchPage("04-back-on-second", again)
        assertSame("move back", start, again)
        Log.i(TAG, "done: same task ${start.task} through takeover, hand back, main and back")
    }

    companion object { private const val TAG = "KeepAppState" }
}
