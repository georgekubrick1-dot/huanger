package ai.xianhuang.agent.task

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.DeviceTaskState
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.capsule.CapsuleMode
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.settings.FeatureFlags
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** 真实 TaskService、主屏、系统胶囊及可见接管按钮；脚本模型只打开设置，不修改设置。 */
@RunWith(AndroidJUnit4::class)
class ForegroundPhoneTaskDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun find(node: AccessibilityNodeInfo?, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isVisibleToUser && test(node)) return node
        for (i in 0 until node.childCount) find(node.getChild(i), test)?.let { return it }
        return null
    }

    private fun ownNode(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        DeviceSupport.service().windowsOn(0).filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .firstNotNullOfOrNull { w -> find(w.root) { it.packageName == context.packageName && test(it) } }

    private fun tap(node: AccessibilityNodeInfo) {
        check(node.refresh()) { "control disappeared before tap" }
        var bounds = Rect().also(node::getBoundsInScreen)
        check(!bounds.isEmpty)
        // Expanding the card and showing/hiding the IME both reposition its native window.
        // Use stable live coordinates, not the semantics snapshot found during that layout.
        val settled = DeviceSupport.pollUntil(5000) {
            Thread.sleep(300)
            check(node.refresh()) { "control disappeared while settling" }
            val now = Rect().also(node::getBoundsInScreen)
            now.takeIf { it == bounds }.also { bounds = now }
        } ?: error("control did not settle")
        println("PHONE_FOREGROUND_TAP window=${node.windowId} text=${node.text} bounds=$settled")
        val result = DeviceSupport.sh("input tap ${settled.centerX()} ${settled.centerY()}")
        check("SecurityException" !in result) { result }
    }

    private fun capture(name: String) {
        val bitmap = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot()
        assertNotNull(bitmap)
        val file = File(context.getExternalFilesDir(null), "qa/$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap!!.recycle()
    }

    private fun activateVisibleButton(node: AccessibilityNodeInfo) {
        // Honor retains old boundsInScreen after the accessibility overlay's native window
        // moves above the IME. Invoke the actual visible button's accessibility click instead
        // of tapping those cached coordinates (which can hit "back to Huanger"). This still
        // executes the production Compose OnClick, not TaskService or a test callback.
        val button = generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
            ?: error("no clickable parent for ${node.text}")
        assertTrue(button.isVisibleToUser)
        assertTrue(button.isEnabled)
        assertEquals(context.packageName, button.packageName?.toString())
        println("PHONE_FOREGROUND_BUTTON window=${button.windowId} label=${node.text} action=ACTION_CLICK")
        assertTrue("visible button rejected click", button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    @Test fun mainScreenKeepsProgressAndVisibleTakeoverWithoutCreatingDisplay() {
        assertFalse("another task must not be interrupted", DeviceTaskState.busy.value)
        val flags = FeatureFlags.get(context)
        val priorForeground = flags.foregroundPhone()
        val priorCapsule = flags.capsuleMode()
        val model = ScriptedModel().apply { intent = "ACT" }
        val shell = DeviceSupport.shell()
        DeviceSupport.service()
        val dm = context.getSystemService(DisplayManager::class.java)
        val before = dm.displays.map { it.displayId }.toSet()
        val center = (context.applicationContext as HuangerApp).taskState
        try {
            flags.setForegroundPhone(true)
            flags.setCapsuleMode(CapsuleMode.DuringTasks)
            testTasks.modelFactory = { _, _ -> model }
            testTasks.lightModelFactory = { _, _ -> null }
            testTasks.visionModelFactory = { _, _ -> null }
            context.startActivity(Intent(context, ai.xianhuang.agent.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            TaskService.start(context, "测试前台模式，只打开系统设置，不修改任何设置", "foreground-test-${UUID.randomUUID()}")
            // The first model call writes TaskSpec; the next one is the actual execution loop.
            model.awaitCall()
            model.answer("""{"intent":"act","goal":"只打开系统设置，不修改设置","tier":"quick","app_hint":"com.android.settings"}""")
            model.awaitCall()
            model.feed("phone_launch_app", """{"package":"com.android.settings"}""")
            val afterLaunch = model.awaitCall()
            val run = center.runs.value.single()
            assertEquals("launch feedback: ${afterLaunch.messages.lastOrNull()}", 0, testTasks.agentDisplayId.value)
            assertEquals(before, dm.displays.map { it.displayId }.toSet())
            assertNotNull(DeviceSupport.pollUntil(5000) { center.frames.value })
            val task = shell.topTaskId(0)
            assertEquals("com.android.settings", shell.packageOfTask(task))
            val capsule = DeviceSupport.pollUntil(5000) { ownNode { n ->
                n.isClickable && (n.contentDescription?.contains("闲晃") == true || n.contentDescription?.contains("晃儿") == true)
            } } ?: run {
                capture("foreground-missing-capsule")
                val app = context.applicationContext as HuangerApp
                fun dump(n: AccessibilityNodeInfo?, out: MutableList<String>) {
                    n ?: return
                    if (n.text != null || n.contentDescription != null) out += "${n.text}|${n.contentDescription}|click=${n.isClickable}|vis=${n.isVisibleToUser}"
                    for (i in 0 until n.childCount) dump(n.getChild(i), out)
                }
                val nodes = mutableListOf<String>().also { out ->
                    DeviceSupport.service().windowsOn(0).filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.forEach { dump(it.root, out) }
                }
                println("PHONE_FOREGROUND_NO_CAPSULE locale=${context.getSystemService(android.app.LocaleManager::class.java).applicationLocales} " +
                    "res=${context.resources.getString(R.string.ui_locale)} showing=${app.capsule.showing.value} mode=${flags.capsuleMode()} state=${run.state.value} " +
                    "overlayNodes=$nodes windows=${DeviceSupport.service().windowsOn(0).map { "${it.type}:${it.root?.packageName}" }}")
                error("no visible system capsule for display 0")
            }
            tap(capsule)
            val control = DeviceSupport.pollUntil(5000) { ownNode { it.text?.toString() == context.getString(R.string.pip_hand_control) } }
                ?: run { capture("foreground-missing-control"); error("no visible takeover entry for display 0") }
            capture("foreground-progress")
            assertTrue(run.state.value is TaskState.Running)
            activateVisibleButton(control)
            val held = DeviceSupport.pollUntil(5000) { run.handControlActive.value.takeIf { it } }
            println("PHONE_FOREGROUND_CONTROL run=${run.key} state=${run.state.value} display=${run.displayId.value} own=${run.handControlActive.value} shown=${center.handControl.value}")
            if (held != true) capture("foreground-control-failed")
            assertEquals(true, held)
            assertTrue(center.handControl.value)
            assertNotNull(DeviceSupport.pollUntil(5000) { run.state.value.takeIf { it is TaskState.Held } })
            assertEquals(task, shell.topTaskId(0))
            assertEquals(before, dm.displays.map { it.displayId }.toSet())
            // Taking control collapses the card so the user can use the real main screen;
            // the existing top hand-back bar remains visible over it.
            val back = DeviceSupport.pollUntil(5000) { ownNode { it.text?.toString() == context.getString(R.string.action_hand_back) } }
                ?: error("no visible hand-back entry")
            capture("foreground-takeover")
            activateVisibleButton(back)
            assertEquals(false, DeviceSupport.pollUntil(5000) { run.handControlActive.value.takeIf { !it } })
            assertFalse(center.handControl.value)
            assertEquals(task, shell.topTaskId(0))
            capture("foreground-handed-back")
            println("PHONE_FOREGROUND_TASK display=0 noSecondary=true capsuleVisible=true takeoverEntryVisible=true handback=true")
        } finally {
            TaskService.cancel(context)
            DeviceSupport.pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
            testTasks.modelFactory = TaskEnvironment.defaultModelFactory
            testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
            testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
            flags.setForegroundPhone(priorForeground)
            flags.setCapsuleMode(priorCapsule)
        }
    }

    /**
     * 前台模式下 hand_to_user →「我来处理」→「已完成，交回」(0.6.14 荣耀 S2 路径 B):
     * 以前挪屏被系统拒绝(任务已在 display 0),退回等待、点了没反应。现在直接交到用户手上,
     * 主屏上的设置不动;连点几次只记一条「我来操作」;交回后 Agent 收到 complete、任务接着走。
     */
    @Test fun foregroundTakeOverAndHandBackResumes() {
        assertFalse("another task must not be interrupted", DeviceTaskState.busy.value)
        val flags = FeatureFlags.get(context)
        val priorForeground = flags.foregroundPhone()
        val model = ScriptedModel().apply { intent = "ACT" }
        val shell = DeviceSupport.shell()
        DeviceSupport.service()
        val center = (context.applicationContext as HuangerApp).taskState
        try {
            flags.setForegroundPhone(true)
            testTasks.modelFactory = { _, _ -> model }
            testTasks.lightModelFactory = { _, _ -> null }
            testTasks.visionModelFactory = { _, _ -> null }
            TaskService.start(context, "测试前台模式接管，只打开系统设置，不修改任何设置", "foreground-takeover-${UUID.randomUUID()}")
            model.awaitCall()
            model.answer("""{"intent":"act","goal":"只打开系统设置，不修改设置","tier":"quick","app_hint":"com.android.settings"}""")
            model.awaitCall()
            model.feed("phone_launch_app", """{"package":"com.android.settings"}""")
            model.awaitCall()
            assertEquals(0, testTasks.agentDisplayId.value)
            val task = shell.topTaskId(0)
            assertEquals("com.android.settings", shell.packageOfTask(task))
            model.feed("hand_to_user", """{"reason":"other","message":"请确认一下设置首页"}""")
            assertNotNull(DeviceSupport.pollUntil(10_000) { DeviceTaskState.state.value.takeIf { it is TaskState.WaitingTakeover } })
            val run = center.runs.value.single()
            // 连点三次「我来处理」(对话卡片、胶囊卡都走这里)
            repeat(3) { TaskService.takeOver(context, waitKey = run.takeover?.waitKey, runKey = run.key); Thread.sleep(300) }
            val stage = DeviceSupport.pollUntil(5000) { run.takeoverStage.value.takeIf { it == ai.xianhuang.agent.takeover.Takeover.Stage.HandedOver } }
            println("PHONE_FOREGROUND_HANDOVER stage=${run.takeoverStage.value} problem=${run.takeover?.problem?.value} top=${shell.topTaskId(0)}")
            assertEquals(ai.xianhuang.agent.takeover.Takeover.Stage.HandedOver, stage)
            assertNull(run.takeover?.problem?.value)
            assertEquals(task, shell.topTaskId(0))
            val taken = run.interactions.count { it.kind == "takeover" && it.answer == "我来操作" }
            println("PHONE_FOREGROUND_TAKEOVER_NOTES count=$taken all=${run.interactions.map { it.kind to it.answer }}")
            assertEquals(1, taken)
            capture("foreground-handed-over")

            TaskService.handBack(context, runKey = run.key)
            val history = model.awaitCall().messages
            val result = history.last { it.role == ai.xianhuang.agent.core.model.Role.Tool }
                .parts.filterIsInstance<ai.xianhuang.agent.core.model.Part.ToolResult>().single().content
            println("PHONE_FOREGROUND_HANDBACK result=${result.take(300)}")
            assertTrue(result, "\"outcome\":\"complete\"" in result)
            assertEquals(task, shell.topTaskId(0))
            // 交回后任务接着走:下一步读屏照常执行,读到的就是主屏上的设置
            model.feed("phone_observe")
            val observed = model.awaitCall().messages.last { it.role == ai.xianhuang.agent.core.model.Role.Tool }
                .parts.filterIsInstance<ai.xianhuang.agent.core.model.Part.ToolResult>().single().content
            println("PHONE_FOREGROUND_CONTINUE state=${DeviceTaskState.state.value} observe=${observed.take(200)}")
            assertTrue(observed, "\"currentApp\":\"com.android.settings\"" in observed)
            assertTrue(DeviceTaskState.state.value !is TaskState.WaitingTakeover)
        } finally {
            TaskService.cancel(context)
            DeviceSupport.pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
            testTasks.modelFactory = TaskEnvironment.defaultModelFactory
            testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
            testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
            flags.setForegroundPhone(priorForeground)
        }
    }
}
