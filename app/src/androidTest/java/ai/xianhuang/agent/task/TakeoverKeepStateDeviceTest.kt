package ai.xianhuang.agent.task

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.DeviceTaskState
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.pollUntil
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.sh
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.takeover.Takeover
import android.content.Intent
import android.graphics.Rect
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机测试(0.7.1.2 接管继承状态):目标 App 在副屏上停在搜索结果页并往下滑过一段,晃儿请求接管(hand_to_user),
 * 点「我来操作」后 App 到主屏;交回后回到副屏。每一步核对:任务号、进程号不变,页面没被系统销毁重建
 * (events 日志里没有这个包的 wm_relaunch / wm_create_activity),搜索词还在,滑到的那几行字还在。
 * 参数:pkg(默认 B 站,首页推荐流滑到中间)、url(可选,先打开这一页,如搜索结果页)、keyword(可选,页面上必须有的词)、swipes。
 * 每步截图到 /sdcard/takeover-keep/<步>.png;小窗画面存到 App 外部目录 takeover-keep/<步>-pip.png。
 * 需要内置助手在运行、Huanger 无障碍服务已开启;会在主屏上显示目标 App,用专用测试机。
 */
@RunWith(AndroidJUnit4::class)
class TakeoverKeepStateDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val pkg = args.getString("pkg") ?: "tv.danmaku.bili"
    private val keyword = args.getString("keyword").orEmpty()
    private val url = args.getString("url").orEmpty()
    /** 往下滑几次(滚动位置);0 不滑。 */
    private val swipes = args.getString("swipes")?.toIntOrNull() ?: 2
    private val model = ScriptedModel()

    @Before
    fun setUp() {
        DeviceSupport.shell()
        DeviceSupport.service()
        model.intent = "ACT"
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> null }
        testTasks.visionModelFactory = { _, _ -> null }
        sh("am force-stop $pkg")
        context.startActivity(Intent(context, ai.xianhuang.agent.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1_500)
        sh("mkdir -p /sdcard/takeover-keep")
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

    private data class Where(val task: Int, val display: Int, val pid: String) {
        override fun toString() = "task=$task display=$display pid=$pid"
    }

    private fun where(): Where {
        val flat = DeviceSupport.shell().tasksOfPackage(pkg)?.toList().orEmpty()
        return Where(flat.getOrNull(0) ?: -1, flat.getOrNull(1) ?: -1, sh("pidof $pkg").trim())
    }

    /** 屏上目标 App 窗口里看得见的字(从上到下),拿来比「还是那一页、还滑在那里」。 */
    private fun texts(displayId: Int): List<String> {
        val out = ArrayList<Pair<Int, String>>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            n ?: return
            if (depth > 60) return
            if (n.packageName?.toString() == pkg && n.isVisibleToUser) {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim()
                if (!t.isNullOrEmpty() && t.length in 2..60) out += Rect().also(n::getBoundsInScreen).top to t
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        DeviceSupport.service().windowsOn(displayId).forEach { walk(it.root, 0) }
        return out.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun savePip(run: TaskRun, name: String) {
        val bitmap = run.frames.value ?: return
        val dir = java.io.File(context.getExternalFilesDir(null), "takeover-keep").apply { mkdirs() }
        java.io.File(dir, "$name-pip.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** events 日志里这个包页面被重建(relaunch)、新建(create)或主进程重启的行(WebView 沙箱这类子进程不算)。 */
    private fun recreated(): List<String> = sh("logcat -d -b events").lines()
        .filter { l -> pkg in l && ("wm_relaunch" in l || "wm_create_activity" in l || ("am_proc_start" in l && ",$pkg," in l)) }

    private fun step(name: String, run: TaskRun, displayId: Int): Pair<Where, List<String>> {
        Thread.sleep(1_500)
        sh("screencap -p /sdcard/takeover-keep/$name.png")
        savePip(run, name)
        val w = where()
        val t = texts(displayId)
        Log.i(TAG, "[$name] $w texts=${t.take(14)}")
        return w to t
    }

    /** 前后两屏看得见的字至少有一半对得上(状态栏、徽标会变,不要求全等)。 */
    private fun assertSamePage(name: String, before: List<String>, after: List<String>) {
        assertTrue("$name: search keyword gone ($after)", keyword.isEmpty() || after.any { keyword in it })
        val common = before.intersect(after.toSet()).size
        assertTrue("$name: page or scroll position changed: before=$before after=$after", common * 2 >= before.size.coerceAtLeast(2))
    }

    /** 主屏上闲晃界面的「我来操作」按钮;没有就 null(用 TaskService 同一个入口)。 */
    private fun takeOverButton(): Rect? {
        var found: Rect? = null
        fun walk(n: AccessibilityNodeInfo?) {
            n ?: return
            if (found != null) return
            if (n.packageName?.toString() == context.packageName && n.text?.toString() == "我来操作" && n.isVisibleToUser) {
                found = Rect().also(n::getBoundsInScreen); return
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        DeviceSupport.service().windowsOn(Display.DEFAULT_DISPLAY).forEach { walk(it.root) }
        return found
    }

    @Test
    fun takeOverKeepsPageAndScrollThenHandBack() {
        TaskService.start(context, "测试任务:接管继承副屏状态")
        for (i in 1..3) {
            model.awaitCall()
            if (testTasks.agentDisplayId.value > 0) break
            model.feed("phone_launch_app", """{"package":"$pkg"}""")
        }
        val displayId = pollUntil(15_000) { testTasks.agentDisplayId.value.takeIf { it > 0 } } ?: error("no display")
        Thread.sleep(4_000)
        if (url.isNotEmpty()) sh("am start --display $displayId -a android.intent.action.VIEW -d '$url' -p $pkg")
        Thread.sleep(6_000)
        val run = pollUntil(5_000) { DeviceTaskState.conversationId.value?.let { DeviceTaskState.run(it) } } ?: error("no run")
        val d = DeviceSupport.shell()
        repeat(swipes) {
            d.runCommand("input -d $displayId swipe 540 1700 540 900 400")
            Thread.sleep(1_500)
        }
        sh("logcat -c -b events")
        val (start, startTexts) = step("00-agent-display", run, displayId)
        assertTrue("target app not on Huanger's display: $start", start.task > 0 && start.display == displayId)
        assertTrue("not on the search page: $startTexts", keyword.isEmpty() || startTexts.any { keyword in it })

        // 晃儿请求接管
        model.feed("hand_to_user", """{"reason":"other","message":"请你看一下这一页"}""")
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf { it is TaskState.WaitingTakeover } } ?: error("no takeover: ${DeviceTaskState.state.value}")
        Thread.sleep(2_000)
        sh("screencap -p /sdcard/takeover-keep/01-card.png")
        val button = takeOverButton()
        Log.i(TAG, "takeover button on main: $button")
        if (button != null) sh("input -d 0 tap ${button.centerX()} ${button.centerY()}")
        else TaskService.takeOver(context)
        assertEquals(Takeover.Stage.HandedOver, pollUntil(10_000) { run.takeoverStage.value.takeIf { it == Takeover.Stage.HandedOver } })
        pollUntil(10_000) { where().takeIf { it.display == Display.DEFAULT_DISPLAY } } ?: error("not on main: ${where()}")
        val (main, mainTexts) = step("02-on-main", run, Display.DEFAULT_DISPLAY)
        val gone = recreated()
        gone.forEach { Log.i(TAG, "[02-on-main events] $it") }
        Log.i(TAG, "problem=${run.takeover?.problem?.value}")
        assertEquals("task changed", start.task, main.task)
        assertEquals("process restarted", start.pid, main.pid)
        assertTrue("page recreated on the way to main: $gone", gone.isEmpty())
        assertSamePage("02-on-main", startTexts, mainTexts)
        assertNull(run.takeover?.problem?.value)

        // 交回:同一个任务原样回到副屏
        sh("logcat -c -b events")
        TaskService.handBack(context)
        model.awaitCall()
        val agentNow = run.contentDisplayId
        pollUntil(10_000) { where().takeIf { it.display == agentNow } } ?: error("not back on agent display: ${where()}")
        val (back, backTexts) = step("03-handed-back", run, agentNow)
        val gone2 = recreated()
        gone2.forEach { Log.i(TAG, "[03-handed-back events] $it") }
        assertEquals("task changed on hand back", start.task, back.task)
        assertEquals("process restarted on hand back", start.pid, back.pid)
        assertTrue("page recreated on hand back: $gone2", gone2.isEmpty())
        assertSamePage("03-handed-back", mainTexts, backTexts)
        Log.i(TAG, "done: task ${start.task} kept page through takeover and hand back")
    }

    companion object { private const val TAG = "TakeoverKeep" }
}
