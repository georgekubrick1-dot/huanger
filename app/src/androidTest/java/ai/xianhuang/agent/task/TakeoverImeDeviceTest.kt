package ai.xianhuang.agent.task

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.DeviceTaskState
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.pollUntil
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport.sh
import ai.xianhuang.agent.cap.phone.a11y.FieldsTestActivity
import ai.xianhuang.agent.core.agent.TaskState
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机测试:用户在小窗里接管副屏(TaskRun.handControl(true),「我来操作」或一碰画面)时,点副屏上的输入框输入法弹得出来
 * (弹在主屏上,字进副屏的框);交回、任务取消后最上层焦点屏回到主屏、输入法下去;Huanger 自己操作时不抢主屏的焦点和输入法。
 * 录制路书走同一条路(record_route 里也是 handControl(true))。
 *
 * 打字用主屏键盘上的 q、w 两个键,坐标是 1080x2400 模拟器上 Gboard 的位置(emulator-5554);别的机型只核对焦点和键盘是否弹出,
 * 由参数 typeKeys=false 关掉打字核对。会弹主屏输入法,用专用测试机。需要内置助手在运行、Huanger 无障碍服务已开启。
 * 每一步把 dumpsys window / input_method 的关键几行打到 logcat(标签 TakeoverIme),作为前后对比的证据。
 */
@RunWith(AndroidJUnit4::class)
@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
class TakeoverImeDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testPackage = InstrumentationRegistry.getInstrumentation().context.packageName
    private val model = ScriptedModel()
    private val typeKeys = InstrumentationRegistry.getArguments().getString("typeKeys") != "false"

    @Before
    fun setUp() {
        DeviceSupport.shell()
        DeviceSupport.service()
        model.intent = "ACT"
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> null }
        testTasks.visionModelFactory = { _, _ -> null }
        // 主屏上是闲晃的对话页(录制要求画面在用户眼前;也是「主屏 App」的参照)
        context.startActivity(Intent(context, ai.xianhuang.agent.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1_500)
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

    /** 最上层焦点屏、输入法是否显示、输入法连着谁(屏号、uid),从 dumpsys 里取。 */
    private data class Focus(val top: Int, val shown: Boolean, val tokenDisplay: Int, val client: String) {
        override fun toString() = "mTopFocusedDisplayId=$top mInputShown=$shown mCurTokenDisplayId=$tokenDisplay mCurClient=$client"
    }

    private fun focus(): Focus {
        // 机器忙时 UiAutomation 的 shell 偶尔整份读空(读成 -99、?):空的再读,至多三次
        fun read(cmd: String, key: String) = (1..3).firstNotNullOfOrNull { attempt ->
            sh(cmd).takeIf { key in it } ?: run { if (attempt < 3) Thread.sleep(300); null }
        }.orEmpty().lines().map { it.trim() }
        val wm = read("dumpsys window", "mTopFocusedDisplayId=")
        val ime = read("dumpsys input_method", "mCurTokenDisplayId=")
        fun intAfter(lines: List<String>, key: String) = lines.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.takeWhile { it.isDigit() || it == '-' }?.toIntOrNull() ?: -99
        val client = ime.firstOrNull { it.startsWith("mCurClient=") }?.let { c ->
            Regex("mUid=(\\d+).*mSelfReportedDisplayId=(-?\\d+)").find(c)?.let { "uid=${it.groupValues[1]}@display${it.groupValues[2]}" } ?: c.take(80)
        } ?: "?"
        return Focus(intAfter(wm, "mTopFocusedDisplayId"), ime.any { it == "mInputShown=true" }, intAfter(ime, "mCurTokenDisplayId"), client)
    }

    private fun log(step: String): Focus = focus().also { Log.i(TAG, "[$step] $it") }

    private fun field(displayId: Int, focused: Boolean = false): AccessibilityNodeInfo? =
        DeviceSupport.service().windowsOn(displayId).firstNotNullOfOrNull { w ->
            fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                n ?: return null
                if (n.packageName == testPackage && n.isEditable && (!focused || n.isFocused)) return n
                for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
                return null
            }
            find(w.root)
        }

    /**
     * 输入框在屏上的位置,等它停稳了再取:刚 am start 的页面还在入场动画里(Flyme 上从右边滑进来),
     * 那时无障碍报的位置是动画中的,点它的中心会点到框外。连着两次一样、而且整个落在屏里才算。
     */
    private fun fieldRect(displayId: Int): Rect {
        val width = context.resources.displayMetrics.widthPixels
        var last: Rect? = null
        return pollUntil(10_000) {
            val r = field(displayId)?.let { n -> Rect().also { n.getBoundsInScreen(it) } }
            val stable = r?.takeIf { it == last && it.left >= 0 && it.right <= width && !it.isEmpty }
            last = r
            if (stable == null) Thread.sleep(150)
            stable
        } ?: error("no settled field on $displayId (last $last)")
    }

    /** 开任务,让它在副屏上打开带输入框的测试页;返回任务和屏号。此时模型等着第二步。 */
    private fun startWithFieldsOpen(): Pair<TaskRun, Int> {
        TaskService.start(context, "测试任务")
        for (i in 1..3) {
            val call = model.awaitCall()
            Log.i(TAG, "model call ${call.number}: ${call.messages.lastOrNull()?.toString()?.takeLast(300)}")
            if (testTasks.agentDisplayId.value > 0) break
            model.feed("phone_launch_app", """{"package":"${DeviceSupport.SETTINGS}"}""")
        }
        val displayId = pollUntil(10_000) { testTasks.agentDisplayId.value.takeIf { it > 0 } } ?: error("no display")
        // 测试包没有桌面入口:任务先开设置,再在副屏上换到输入框页(和 App 自己开新页面一样)
        // 每个测试一个新的测试 App 进程:前一个测试接管过的进程里输入法已记着别的屏,会让「第一次接管」变成第二次
        sh("am kill $testPackage")
        sh("am start --activity-clear-task --display $displayId -n $testPackage/${FieldsTestActivity::class.java.name}")
        fieldRect(displayId)
        val run = pollUntil(5_000) { DeviceTaskState.conversationId.value?.let { DeviceTaskState.run(it) } } ?: error("no run")
        return run to displayId
    }

    /** 和小窗(AgentPip)走同一个入口:相对位置,一碰就算接管。 */
    private fun tapInPip(run: TaskRun, displayId: Int, r: Rect) {
        // Huanger 的屏和主屏一样大;小窗交给 touch 的是 0..1 的相对位置
        val metrics = context.resources.displayMetrics
        val (sw, sh) = metrics.widthPixels.toFloat() to metrics.heightPixels.toFloat()
        Log.i(TAG, "pip tap at $r of display $displayId")
        val down = SystemClock.uptimeMillis()
        run.touch(MotionEvent.ACTION_DOWN, r.exactCenterX() / sw, r.exactCenterY() / sh, down, down)
        Thread.sleep(60)
        run.touch(MotionEvent.ACTION_UP, r.exactCenterX() / sw, r.exactCenterY() / sh, down, SystemClock.uptimeMillis())
    }

    private fun handControl(run: TaskRun, on: Boolean) = InstrumentationRegistry.getInstrumentation().runOnMainSync { run.handControl(on) }

    /** 点了输入框之后键盘是怎么出来的。 */
    private enum class Path { OnSecondScreen, MovedToMain }

    /**
     * 用户在小窗里点输入框:键盘弹在主屏,而且一定连着那个框——要么字直接进副屏(接管屏)上的框,要么兜底把 App 挪到了主屏
     * (TaskRun.watchKeyboard),框在主屏上。两种都核对打的字真进了框;绝不能是键盘弹了却连着别人。
     */
    private fun tapFieldAndType(run: TaskRun, step: String, expect: Path? = null): Path {
        val content = pollUntil(5_000) { run.contentDisplayId.takeIf { it > 0 } } ?: error("no content display")
        tapInPip(run, content, fieldRect(content))
        // 兜底要 1.5 秒加挪屏(模拟器忙时挪屏本身要好几秒);最多等 15 秒
        // 键盘要连着测试 App 的窗口(副屏上,或兜底挪到主屏后)
        val testUid = context.packageManager.getApplicationInfo(testPackage, 0).uid
        val f0 = pollUntil(15_000) { focus().takeIf { it.shown && it.client.startsWith("uid=$testUid@") && when (expect) {
            // 兜底:键盘在副屏可能真的闪一下又被收起,只认挪到主屏之后的那次
            Path.MovedToMain -> it.client.endsWith("@display0") && field(Display.DEFAULT_DISPLAY) != null
            Path.OnSecondScreen -> it.client.endsWith("@display$content")
            null -> it.client.endsWith("@display$content") || it.client.endsWith("@display0")
        } } }
        val f = log("$step: tap field")
        assertTrue("keyboard not shown: $f", f0 != null)
        assertEquals("keyboard must be on the main screen: $f", 0, f.tokenDisplay)
        val path = if (f.client.endsWith("@display$content")) Path.OnSecondScreen else Path.MovedToMain
        val typingOn = if (path == Path.OnSecondScreen) content else Display.DEFAULT_DISPLAY
        Log.i(TAG, "[$step: path] $path (field on display $typingOn, state ${DeviceTaskState.state.value})")
        if (path == Path.MovedToMain) assertTrue("app not on the main screen", field(Display.DEFAULT_DISPLAY) != null)
        expect?.let { assertEquals(f.toString(), it, path) }
        if (!typeKeys) return path
        // 等键盘的弹出动画走完再点键;每个键按完等键盘把字交给输入框(连着按,Gboard 会把第二下当成同一次按键的一部分丢掉)
        // 机器忙时键盘窗口画出来比 mInputShown 晚:等输入法窗口真的可见再点
        pollUntil(5_000) { sh("dumpsys window InputMethod").takeIf { "isVisible=true" in it } }
        Thread.sleep(1_500)
        fun typed() = field(typingOn, focused = true)?.takeIf { !it.isShowingHintText }?.text?.toString()
        var typed: String? = null
        for (attempt in 1..2) {
            sh("input -d 0 tap 58 1710"); Thread.sleep(800); sh("input -d 0 tap 165 1710")
            typed = pollUntil(6_000) { typed()?.takeIf { it.length >= 2 } }
            // 一个字都没进(键盘还没接住点击)才重来一次;进了一半不重来,照实断言
            if (typed != null || typed() != null) break
            Log.i(TAG, "[$step: nothing typed, retrying] ${focus()}")
        }
        typed = typed ?: typed()
        Log.i(TAG, "[$step: typed] '$typed' on display $typingOn")
        assertEquals("qw", typed)
        return path
    }

    /** 交回、取消之后:最上层焦点屏回到主屏,键盘下去,输入法连回主屏的 App。 */
    private fun assertFocusBack(step: String, @Suppress("UNUSED_PARAMETER") main: Focus) {
        // 输入法连回主屏上的窗口(哪个 App 看主屏当时最上面是谁)
        val back = pollUntil(5_000) { focus().takeIf { it.top == Display.DEFAULT_DISPLAY && !it.shown && it.client.endsWith("@display0") } }
        val f = log(step)
        assertTrue("focus not back on the main screen: $f (main was $main)", back != null)
    }

    @Test
    fun s1_huangerAloneDoesNotTakeMainFocus() {
        log("alone: before task")
        val (run, displayId) = startWithFieldsOpen()
        val main = log("alone: app open on $displayId")
        assertTrue(main.toString(), main.client.endsWith("@display0"))
        // Huanger 自己点输入框(和 phone_tap 同一个注入入口,不经过小窗):主屏焦点、输入法都不动
        val r = fieldRect(displayId)
        assertTrue(DeviceSupport.shell().injectTap(displayId, r.centerX(), r.centerY()))
        Thread.sleep(1_500)
        val f = log("alone: huanger tapped field")
        assertEquals(f.toString(), Display.DEFAULT_DISPLAY, f.top)
        assertEquals(f.toString(), main.client, f.client)
        assertTrue(f.toString(), !f.shown)
        assertEquals(displayId, run.contentDisplayId)
    }

    @Test
    fun s2_takeoverShowsKeyboardAndHandBackRestoresFocus() {
        val main = log("takeover: before task")
        val (run, displayId) = startWithFieldsOpen()
        log("takeover: app open on $displayId")
        handControl(run, true)
        val content = pollUntil(5_000) { run.contentDisplayId.takeIf { it != displayId } } ?: error("no takeover display")
        val f = log("takeover: 我来操作 (app on $content)")
        // 刚接管、还没碰输入框:焦点仍在主屏
        assertEquals(f.toString(), Display.DEFAULT_DISPLAY, f.top)
        tapFieldAndType(run, "takeover")
        handControl(run, false)
        assertFocusBack("takeover: hand back", main)
        assertEquals(displayId, pollUntil(5_000) { run.contentDisplayId.takeIf { it == displayId } })
        // App 回到原屏、留着打的字;Huanger 接着读屏、点,不再抢焦点
        val r = fieldRect(displayId)
        assertTrue(DeviceSupport.shell().injectTap(displayId, r.centerX(), r.centerY()))
        Thread.sleep(1_000)
        val after = log("takeover: huanger taps after hand back")
        assertEquals(after.toString(), Display.DEFAULT_DISPLAY, after.top)
        assertTrue(after.toString(), !after.shown)
        // 接管屏已经放掉
        val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        assertTrue("takeover display $content still there", pollUntil(3_000) { (dm.getDisplay(content) == null).takeIf { it } } == true)
    }

    @Test
    fun s3_secondTakeoverOfTheSameAppStillGetsAKeyboard() {
        val main = log("second: before task")
        val (run, displayId) = startWithFieldsOpen()
        handControl(run, true)
        pollUntil(5_000) { run.contentDisplayId.takeIf { it != displayId } } ?: error("no takeover display")
        log("second: first takeover")
        tapFieldAndType(run, "second#1")
        handControl(run, false)
        assertFocusBack("second: first hand back", main)
        handControl(run, true)
        pollUntil(5_000) { run.contentDisplayId.takeIf { it != displayId } } ?: error("no takeover display")
        log("second: second takeover")
        // 同一个 App 进程再接管:输入法认不上挪过来的窗口(display ID mismatch),兜底挪到主屏;两条路都算键盘可用
        val path = tapFieldAndType(run, "second#2")
        if (path == Path.MovedToMain) {
            val tip = DeviceTaskState.state.value
            assertTrue("no tip for moving to main: $tip", tip.toString().contains(context.getString(R.string.gate_moved_for_typing)))
        }
        handControl(run, false)
        assertFocusBack("second: second hand back", main)
        // App 回到副屏,Huanger 接着能读到那个框
        assertTrue("app not back on the second screen", pollUntil(5_000) { field(run.contentDisplayId) } != null)
        assertTrue("app still on the main screen", field(Display.DEFAULT_DISPLAY) == null)
        log("second: back on display ${run.contentDisplayId}")
    }

    /** 兜底:键盘弹不出(这里由测试开关模拟)就把 App 挪到主屏、提示一句、键盘连着那个框;交回挪回副屏,焦点回主屏。 */
    @Test
    fun s3b_keyboardFailureMovesTheAppToTheMainScreen() {
        val main = log("fallback: before task")
        val (run, displayId) = startWithFieldsOpen()
        handControl(run, true)
        pollUntil(5_000) { run.contentDisplayId.takeIf { it != displayId } } ?: error("no takeover display")
        run.assumeKeyboardFails = true
        try {
            log("fallback: takeover")
            tapFieldAndType(run, "fallback", Path.MovedToMain)
            val tip = pollUntil(3_000) { DeviceTaskState.state.value.takeIf { it.toString().contains(context.getString(R.string.gate_moved_for_typing)) } }
            Log.i(TAG, "[fallback: tip] $tip")
            assertTrue("no tip for moving to main: ${DeviceTaskState.state.value}", tip != null)
        } finally {
            run.assumeKeyboardFails = false
        }
        handControl(run, false)
        assertFocusBack("fallback: hand back", main)
        assertTrue("app not back on the second screen", pollUntil(5_000) { field(run.contentDisplayId) } != null)
        assertTrue("app still on the main screen", field(Display.DEFAULT_DISPLAY) == null)
        log("fallback: back on display ${run.contentDisplayId}")
    }

    @Test
    fun s4_touchInPipTakesOverAndCancelRestoresFocus() {
        val main = log("cancel: before task")
        val (run, displayId) = startWithFieldsOpen()
        log("cancel: app open on $displayId")
        // 没点「我来操作」,直接在小窗里碰输入框:先接管再转发
        tapInPip(run, displayId, fieldRect(displayId))
        pollUntil(5_000) { run.contentDisplayId.takeIf { it != displayId } } ?: error("no takeover display")
        // 第一下落在换屏之前还是之后都行;再点一下,键盘必须弹出来
        tapFieldAndType(run, "cancel")
        assertNotEquals(displayId, run.contentDisplayId)
        TaskService.cancel(context)
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf { it is TaskState.Cancelled || it is TaskState.Failed || it is TaskState.Succeeded } }
        assertFocusBack("cancel: task cancelled during takeover", main)
    }

    @Test
    fun s5_recordingShowsKeyboardAndHandBackRestoresFocus() {
        val main = log("record: before task")
        val (run, _) = startRecordingOnFields()
        tapFieldAndType(run, "record")
        // 交回:录完
        handControl(run, false)
        assertFocusBack("record: hand back", main)
    }

    /** 录制时键盘弹不出(测试开关模拟):同样挪到主屏打字、提示一句;交回(录完)挪回副屏,焦点回主屏。 */
    @Test
    fun s5b_recordingKeyboardFailureMovesTheAppToTheMainScreen() {
        val main = log("record-fallback: before task")
        val (run, _) = startRecordingOnFields()
        run.assumeKeyboardFails = true
        try {
            tapFieldAndType(run, "record-fallback", Path.MovedToMain)
            val tip = pollUntil(3_000) { DeviceTaskState.state.value.takeIf { it.toString().contains(context.getString(R.string.gate_moved_for_typing)) } }
            Log.i(TAG, "[record-fallback: tip] $tip")
            assertTrue("no tip for moving to main: ${DeviceTaskState.state.value}", tip != null)
        } finally {
            run.assumeKeyboardFails = false
        }
        handControl(run, false)
        assertFocusBack("record-fallback: hand back", main)
        assertTrue("app still on the main screen", pollUntil(5_000) { (field(Display.DEFAULT_DISPLAY) == null).takeIf { it } } == true)
    }

    /**
     * 0.6.14 荣耀 Play7T:录制中为打字挪到主屏后,用户回到小窗点一下就把 App 挪回副屏,
     * 这一下和之后的点照常转发、记步(以前一直「已录 1 步」,小窗点了没反应)。
     */
    @Test
    fun s5c_recordingPipTouchAfterMovingForTypingReturnsAndCounts() {
        val (run, c) = startRecordingOnFields()
        run.assumeKeyboardFails = true
        try {
            tapFieldAndType(run, "record-return", Path.MovedToMain)
        } finally {
            run.assumeKeyboardFails = false
        }
        val center = (context.applicationContext as HuangerApp).taskState
        val steps0 = center.recordingSteps.value ?: 0
        val mid = Rect(400, 1000, 680, 1400)
        tapInPip(run, c, mid)
        val back = pollUntil(5_000) { field(c)?.let { true } }
        Log.i(TAG, "[record-return] app back on $c: $back main=${field(Display.DEFAULT_DISPLAY) != null}")
        assertEquals("app not returned to the second screen after a pip touch", true, back)
        repeat(2) { Thread.sleep(900); tapInPip(run, c, mid) }
        val steps = pollUntil(5_000) { center.recordingSteps.value?.takeIf { it >= steps0 + 3 } }
        Log.i(TAG, "[record-return] steps $steps0 -> ${center.recordingSteps.value} state=${DeviceTaskState.state.value}")
        assertTrue("pip taps after returning not recorded: $steps0 -> ${center.recordingSteps.value}", steps != null)
        handControl(run, false)
    }

    /** 从「录制路书」开对话、确认开始,录制在接管屏上开起来,用户走到有输入框的页面;返回任务和接管屏号。 */
    private fun startRecordingOnFields(): Pair<TaskRun, Int> {
        TaskService.start(context, context.getString(R.string.rec_kickoff))
        // app 是用户说的 App 名字,按名字找包(给包名找不到)
        val label = context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(DeviceSupport.SETTINGS, 0)).toString()
        // 头一两次调用不一定是提议工具的那一次(同 startWithFieldsOpen):每次被叫到都给 record_route,直到出确认卡片
        for (i in 1..3) {
            model.awaitCall()
            model.feed("record_route", """{"app":"$label","goal":"在输入框里打字","done_when":"打完字","stops":[]}""")
            if (pollUntil(8_000) { DeviceTaskState.state.value.takeIf { it is TaskState.WaitingInput } } != null) break
        }
        assertTrue("no confirmation card: ${DeviceTaskState.state.value}", DeviceTaskState.state.value is TaskState.WaitingInput)
        TaskService.answer(context, context.getString(R.string.rec_start))
        val run = pollUntil(10_000) { DeviceTaskState.conversationId.value?.let { DeviceTaskState.run(it) } } ?: error("no run")
        val displayId = pollUntil(15_000) { testTasks.agentDisplayId.value.takeIf { it > 0 } } ?: error("no display")
        assertEquals(true, pollUntil(10_000) { (context.applicationContext as HuangerApp).taskState.handControl.value.takeIf { it } })
        val content = pollUntil(5_000) { run.contentDisplayId.takeIf { it != displayId } } ?: error("no takeover display")
        val f = log("record: recording started (display $displayId, app on $content)")
        assertEquals(f.toString(), Display.DEFAULT_DISPLAY, f.top)
        // 用户在副屏上走到有输入框的页面
        sh("am start --activity-clear-task --display $content -n $testPackage/${FieldsTestActivity::class.java.name}")
        fieldRect(content)
        return run to content
    }

    /** 这次运行的副屏生命周期事件(DisplayLifecycle):name → detail 列表,按时间。 */
    private fun displayEvents(run: TaskRun): List<Pair<String, String>> {
        val id = run.runId.value ?: return emptyList()
        val names = setOf("display_created", "display_released", "surface_bound", "task_moved", "frame_black", "frame_check", "apps_after_task")
        return ai.xianhuang.agent.record.RunStore(context).events(id)
            .filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>().filter { it.name in names }.map { it.name to it.detail }
            .onEach { Log.i(TAG, "[events ${run.runId.value}] ${it.first} ${it.second}") }
    }

    /** 从录制入口开一轮录制,出确认卡片后点「开始录制」;返回这一轮的任务。[goal] 为空是开场白。 */
    private fun startRecording(goal: String?, conversationId: String?): TaskRun {
        if (goal == null) TaskService.start(context, context.getString(R.string.rec_kickoff))
        else TaskService.start(context, goal, conversationId)
        val label = context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(DeviceSupport.SETTINGS, 0)).toString()
        for (i in 1..3) {
            model.awaitCall()
            model.feed("record_route", """{"app":"$label","goal":"在输入框里打字","done_when":"打完字","stops":[]}""")
            if (pollUntil(8_000) { DeviceTaskState.state.value.takeIf { it is TaskState.WaitingInput } } != null) break
        }
        assertTrue("no confirmation card: ${DeviceTaskState.state.value}", DeviceTaskState.state.value is TaskState.WaitingInput)
        TaskService.answer(context, context.getString(R.string.rec_start))
        val run = pollUntil(10_000) { DeviceTaskState.conversationId.value?.let { DeviceTaskState.run(it) }?.takeIf { it.goal == (goal ?: it.goal) } } ?: error("no run")
        assertEquals(true, pollUntil(15_000) { (context.applicationContext as HuangerApp).taskState.handControl.value.takeIf { it } })
        return run
    }

    /** 小窗此刻有画面而且不是全黑。 */
    private fun pipShowsSomething(run: TaskRun): Boolean = run.frames.value?.let { b ->
        !ai.xianhuang.agent.cap.phone.display.FrameMath.isBlack(b.width, b.height, b::getPixel)
    } == true

    /**
     * 反馈 XH2-005:录制中取消,再「从断点继续」重新录,小窗要有画面、能录到 3 步以上;
     * 运行记录里有副屏生命周期事件(建屏、小窗画面在哪块屏、出帧核对)。
     */
    @Test
    fun s6_resumeAfterCancelledRecordingShowsFramesAndRecordsSteps() {
        val first = startRecording(null, null)
        val conversation = first.conversationId
        val c1 = pollUntil(5_000) { first.contentDisplayId.takeIf { it > 0 } } ?: error("no display")
        sh("am start --activity-clear-task --display $c1 -n $testPackage/${FieldsTestActivity::class.java.name}")
        tapInPip(first, c1, fieldRect(c1))
        // 用户停下这一轮(录制中取消)
        TaskService.cancel(context)
        pollUntil(15_000) { DeviceTaskState.state.value.takeIf { it is TaskState.Cancelled || it is TaskState.Failed || it is TaskState.Succeeded } }
        pollUntil(15_000) { DeviceTaskState.busy.value.takeIf { !it } }
        val e1 = displayEvents(first)
        assertTrue("no display_created in the first run: $e1", e1.any { it.first == "display_created" })
        assertTrue("no display_released in the first run: $e1", e1.any { it.first == "display_released" })
        // 从断点继续:同一个对话里新开一轮
        val second = startRecording(context.getString(R.string.chat_resume_request, first.goal), conversation)
        assertTrue("pip blank after resume", pollUntil(5_000) { pipShowsSomething(second).takeIf { it } } == true)
        val c2 = pollUntil(5_000) { second.contentDisplayId.takeIf { it > 0 } } ?: error("no display")
        sh("am start --activity-clear-task --display $c2 -n $testPackage/${FieldsTestActivity::class.java.name}")
        val r = fieldRect(c2)
        repeat(4) { tapInPip(second, c2, r); Thread.sleep(700) }
        assertTrue("pip blank while recording", pipShowsSomething(second))
        handControl(second, false)
        // record_route 的结果交回模型:录到了,不是 TooShort
        var result: String? = null
        for (i in 1..4) {
            val call = model.awaitCall()
            val text = call.messages.lastOrNull()?.toString().orEmpty()
            Log.i(TAG, "[resume: call ${call.number}] ${text.takeLast(300)}")
            if ("record_route" in text || "not_shareable" in text || "\"recorded\"" in text || "not_started" in text) { result = text; break }
            model.answer(ScriptedModel.PASS)
        }
        model.answer("好了")
        assertTrue("record result missing", result != null)
        assertTrue("recording too short / not started: ${result!!.takeLast(300)}", "TooShort" !in result && "not_started" !in result)
        val e2 = displayEvents(second)
        assertTrue("no surface_bound in the resumed run: $e2", e2.any { it.first == "surface_bound" })
        val check = e2.firstOrNull { it.first == "frame_check" && "phase=record_start" in it.second }
        assertTrue("no frame_check at record start: $e2", check != null)
    }

    /**
     * 反馈 XH2-005 的另一半:接管 → 交回后副屏只出黑帧(调试开关 debug.huanger.black_display 造出来),
     * 交回时认出黑帧、换一块屏把 App 挪过去,Agent 再读屏不报 display_capture_unavailable。
     */
    @Test
    fun s7_blackFramesAfterHandBackRebuildTheDisplay() {
        val (run, displayId) = startWithFieldsOpen()
        handControl(run, true)
        pollUntil(5_000) { run.contentDisplayId.takeIf { it != displayId } } ?: error("no takeover display")
        // 交回后原屏只出黑帧
        sh("setprop debug.huanger.black_display $displayId")
        try {
            handControl(run, false)
            val moved = pollUntil(15_000) { run.contentDisplayId.takeIf { it > 0 && it != displayId } }
            assertTrue("display not rebuilt after black frames (still $displayId)", moved != null)
        } finally {
            sh("setprop debug.huanger.black_display -1")
        }
        assertTrue("app not on the rebuilt display", pollUntil(10_000) { field(run.contentDisplayId) } != null)
        // Agent 接着读屏:不再是画面不可用
        model.feed("phone_observe")
        val call = model.awaitCall()
        val text = call.messages.lastOrNull()?.toString().orEmpty()
        Log.i(TAG, "[black: observe] ${text.takeLast(400)}")
        assertTrue("capture still unavailable: ${text.takeLast(300)}", "display_capture_unavailable" !in text && "captureError" !in text)
        model.answer("好了")
        val e = displayEvents(run)
        assertTrue("no rebuild check: $e", e.any { it.first == "frame_check" && "action=rebuild" in it.second })
        assertTrue("no rebuilt display: $e", e.any { it.first == "display_created" && "reason=rebuild" in it.second })
        assertTrue("app move not recorded: $e", e.any { it.first == "task_moved" && "reason=rebuild" in it.second })
    }

    /** 屏 [displayId] 上探针页 GestureTapTestActivity 记下的点按次数;没读到为 null。 */
    private fun probeTaps(displayId: Int): Int? = DeviceSupport.service().windowsOn(displayId).firstNotNullOfOrNull { w ->
        fun find(n: AccessibilityNodeInfo?): Int? {
            n ?: return null
            n.text?.toString()?.takeIf { it.startsWith("taps:") }?.let { return it.removePrefix("taps:").toIntOrNull() }
            for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
            return null
        }
        find(w.root)
    }

    /**
     * 0.6.14 荣耀 S5 第二条:录制中第一次跨 task(从一个任务栈跳进另一个)之后,小窗里的点按还要转发到副屏、照常记步。
     * 先在输入框页点一下框(焦点留在框上),再在副屏上开一个新任务的探针页,在小窗里点三下:探针页收到三下,录制步数跟着涨。
     */
    @Test
    fun s8_recordingKeepsForwardingAfterSwitchingTask() {
        val (run, c) = startRecordingOnFields()
        tapInPip(run, c, fieldRect(c))
        Thread.sleep(2_500)
        val before = run.contentDisplayId
        val taskBefore = DeviceSupport.shell().topTaskId(before)
        // 新任务(NEW_TASK | MULTIPLE_TASK):和刚才那页不在同一个任务栈
        sh("am start -f 0x18000000 --display $before -n $testPackage/${ai.xianhuang.agent.cap.phone.a11y.GestureTapTestActivity::class.java.name}")
        assertEquals(0, pollUntil(10_000) { probeTaps(run.contentDisplayId) })
        val taskAfter = DeviceSupport.shell().topTaskId(run.contentDisplayId)
        Log.i(TAG, "[cross-task] task $taskBefore -> $taskAfter on ${run.contentDisplayId}")
        assertNotEquals("probe opened in the same task", taskBefore, taskAfter)
        val center = (context.applicationContext as HuangerApp).taskState
        val steps0 = center.recordingSteps.value ?: 0
        val mid = Rect(400, 1000, 680, 1400)
        repeat(3) { tapInPip(run, run.contentDisplayId, mid); Thread.sleep(900) }
        val taps = pollUntil(5_000) { probeTaps(run.contentDisplayId)?.takeIf { it >= 3 } }
        val steps = center.recordingSteps.value ?: 0
        Log.i(TAG, "[cross-task] probe taps=$taps steps $steps0 -> $steps state=${DeviceTaskState.state.value}")
        assertEquals("pip taps not forwarded after switching task", 3, taps)
        assertTrue("steps not recorded after switching task: $steps0 -> $steps", steps >= steps0 + 3)
        handControl(run, false)
    }

    /**
     * 0.6.14 荣耀 S5 第一条:前台模式下录制,Agent 屏就是主屏,App 开在主屏、闲晃在后台,
     * 录制照常开始(不再 NoScreen cause=app_background),主屏上点的记步,交回即录完。
     */
    @Test
    fun s9_foregroundModeRecordingStartsOnTheMainScreen() {
        val flags = ai.xianhuang.agent.settings.FeatureFlags.get(context)
        val prior = flags.foregroundPhone()
        flags.setForegroundPhone(true)
        try {
            val run = startRecording(null, null)
            assertEquals(0, testTasks.agentDisplayId.value)
            assertEquals(DeviceSupport.SETTINGS, DeviceSupport.shell().packageOfTask(DeviceSupport.shell().topTaskId(0)))
            // 用户在主屏上示范:换到探针页(同一个测试 App,不是闲晃),点三下
            sh("am start -f 0x18000000 --display 0 -n $testPackage/${ai.xianhuang.agent.cap.phone.a11y.GestureTapTestActivity::class.java.name}")
            assertEquals(0, pollUntil(10_000) { probeTaps(0) })
            repeat(3) { sh("input -d 0 tap 540 1200"); Thread.sleep(900) }
            assertEquals(3, pollUntil(5_000) { probeTaps(0)?.takeIf { it >= 3 } })
            val center = (context.applicationContext as HuangerApp).taskState
            val steps = pollUntil(5_000) { center.recordingSteps.value?.takeIf { it >= 3 } }
            Log.i(TAG, "[foreground] steps=${center.recordingSteps.value} state=${DeviceTaskState.state.value}")
            assertTrue("main-screen taps not recorded: ${center.recordingSteps.value}", steps != null)
            handControl(run, false)
            var result: String? = null
            for (i in 1..4) {
                val text = model.awaitCall().messages.lastOrNull()?.toString().orEmpty()
                Log.i(TAG, "[foreground: call] ${text.takeLast(300)}")
                if ("record_route" in text || "not_shareable" in text || "\"recorded\"" in text || "not_started" in text) { result = text; break }
                model.answer(ScriptedModel.PASS)
            }
            model.answer("好了")
            assertTrue("record result missing", result != null)
            assertTrue("foreground recording not started: ${result!!.takeLast(300)}", "not_started" !in result && "app_background" !in result)
        } finally {
            flags.setForegroundPhone(prior)
        }
    }

    companion object { const val TAG = "TakeoverIme" }
}
