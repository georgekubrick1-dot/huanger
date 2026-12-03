package ai.xianhuang.agent.rn

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.hamcrest.Matchers.allOf
import org.junit.*
import org.junit.runner.RunWith
import java.io.File

/** Synthetic offline data through a test-only native bridge, real bundled XhPlan/Hermes UI.
 * PM alone installs/runs on Agenda_Isolated emulator-5584. No real account/order/HTTP/scheduler.
 */
@RunWith(AndroidJUnit4::class)
class AgendaPlanDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var fixture: AutoCloseable? = null
    private var texts: AgendaFixtureTexts? = null
    private val runId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
    private var dark by mutableStateOf(false)

    private fun page(empty: Boolean = false) {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        check(instrumentation is AgendaFixtureRunner) { "Build with -PagendaFixtureInstrumentation and use AgendaFixtureRunner" }
        check(instrumentation.plainApplicationCreated)
        check(compose.activity.application.javaClass == android.app.Application::class.java)
        check(compose.activity.application === instrumentation.targetApplication)
        val target = instrumentation.targetContext
        val receiver = android.content.ComponentName(target.packageName, "ai.xianhuang.agent.setup.BootRestoreReceiver")
        @Suppress("DEPRECATION")
        val receiverInfo = target.packageManager.getReceiverInfo(receiver, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS)
        check(!receiverInfo.enabled) { "Fixture target manifest must disable BootRestoreReceiver before installation" }
        check(target.packageManager.getComponentEnabledSetting(receiver) != android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            "Receiver has a runtime enabled override; refuse fixture"
        }
        // Exact Application class + runner-controlled construction/onCreate: HuangerApp was never constructed.
        check(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("agendaFixtureTarget") == "Agenda_Isolated:emulator-5584") {
            "PM must verify serial and pass -e agendaFixtureTarget Agenda_Isolated:emulator-5584"
        }
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk")) { "Emulator only" }
        val network = instrumentation.targetContext.getSystemService(android.net.ConnectivityManager::class.java)
        check(network.activeNetwork == null) { "Offline emulator required; fixture will not change connectivity" }
        val targetTexts = AgendaFixtureTexts.acquire(target).also { texts = it }
        AgendaFixtureHost.empty = empty
        fixture = AgendaFixtureHost.install(compose.activity.application, targetTexts.expectedLabels)
        compose.setContent { HuangerTheme(dark = dark) { RnPage("XhPlan", onBack = {}) } }
        compose.waitUntil(30000) {
            AgendaFixtureHost.bridgeError?.let { throw AssertionError("Actual getPlans bridge failed", it) }
            AgendaFixtureHost.resolvedJson != null
        }
        AgendaFixtureHost.assertSnapshot(requireNotNull(AgendaFixtureHost.resolvedJson), empty, targetTexts.expectedLabels)
    }
    private fun label(key: String): String = requireNotNull(texts).expectedLabels.getValue(key)

    @After fun cleanup() {
        try {
            try {
                compose.runOnUiThread { compose.activity.setContentView(android.widget.FrameLayout(compose.activity)) }
                compose.waitForIdle()
            } finally {
                fixture?.close()
            }
        } finally {
            try {
                texts?.close()
            } finally {
                val restoration = texts?.summary()
                    ?: "texts not acquired; source=${ai.xianhuang.agent.i18n.UiText.source}"
                android.util.Log.i("AgendaFixture", "run=$runId post-restore: $restoration")
                File(evidenceDir(), "source-restoration.txt").writeText("run=$runId\n$restoration\n")
            }
        }
    }
    private fun waitText(text: String) {
        val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        compose.waitUntil(30000) {
            fun has(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.text?.contains(text) == true || node.contentDescription?.contains(text) == true) return true
                return (0 until node.childCount).any { has(node.getChild(it)) }
            }
            has(automation.rootInActiveWindow) || automation.windows.any { has(it.root) }
        }
    }
    private fun tap(text: String) {
        // RN sheet translation can still be running after its button becomes visible to Espresso.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(300, 3000)
        onView(allOf(withText(text), isDisplayed())).perform(click())
    }
    private fun tapCard(id: String) = onView(allOf(
        withTagKey(com.facebook.react.R.id.react_test_id, org.hamcrest.Matchers.`is`(id as Any)), isDisplayed()
    )).perform(click())
    private fun tapObservedCard(id: String) {
        onView(allOf(
            withTagKey(com.facebook.react.R.id.react_test_id, org.hamcrest.Matchers.`is`(id as Any)),
            isDisplayed()
        )).perform(object : androidx.test.espresso.ViewAction {
            override fun getConstraints(): org.hamcrest.Matcher<android.view.View> = isDisplayed()
            override fun getDescription() = "stable-frame observed single native tap for $id"
            override fun perform(ui: androidx.test.espresso.UiController, view: android.view.View) {
                fun geometry(): String {
                    val rect = android.graphics.Rect()
                    val visible = view.getGlobalVisibleRect(rect)
                    val xy = IntArray(2); view.getLocationOnScreen(xy)
                    val root = IntArray(2); view.rootView.getLocationOnScreen(root)
                    return "visible=$visible rect=$rect xy=${xy.toList()} root=${root.toList()} focus=${view.hasWindowFocus()} enabled=${view.isEnabled} clickable=${view.isClickable} size=${view.resources.displayMetrics.widthPixels}x${view.resources.displayMetrics.heightPixels}"
                }
                val deadline = android.os.SystemClock.uptimeMillis() + 5000
                var previous = geometry()
                var stableFrames = 0
                while (stableFrames < 2 && android.os.SystemClock.uptimeMillis() < deadline) {
                    var framed = false
                    val callback = android.view.Choreographer.FrameCallback { framed = true }
                    android.view.Choreographer.getInstance().postFrameCallback(callback)
                    while (!framed && android.os.SystemClock.uptimeMillis() < deadline) {
                        ui.loopMainThreadForAtLeast(16)
                    }
                    android.view.Choreographer.getInstance().removeFrameCallback(callback)
                    val current = geometry()
                    AgendaFixtureHost.bridgeEvents.add("native-frame:$id:${android.os.SystemClock.uptimeMillis()}:$current")
                    stableFrames = if (framed && current == previous && view.hasWindowFocus() && view.isEnabled) stableFrames + 1 else 0
                    previous = current
                }
                check(stableFrames == 2) { "Card $id geometry/focus did not stabilize over two frames" }
                val coordinates = androidx.test.espresso.action.CoordinatesProvider { target ->
                    androidx.test.espresso.action.GeneralLocation.CENTER.calculateCoordinates(target).also {
                        AgendaFixtureHost.bridgeEvents.add("native-tap:$id:${android.os.SystemClock.uptimeMillis()}:tag=${target.getTag(com.facebook.react.R.id.react_test_id)} class=${target.javaClass.name} downUp=${it.toList()} $previous")
                    }
                }
                val xy = coordinates.calculateCoordinates(view)
                val downAt = android.os.SystemClock.uptimeMillis()
                val down = android.view.MotionEvent.obtain(downAt, downAt, android.view.MotionEvent.ACTION_DOWN, xy[0], xy[1], 0)
                down.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                val downAccepted: Boolean
                var upAccepted = false
                try {
                    downAccepted = ui.injectMotionEvent(down)
                    ui.loopMainThreadForAtLeast(60)
                } finally {
                    val upAt = android.os.SystemClock.uptimeMillis()
                    val up = android.view.MotionEvent.obtain(downAt, upAt, android.view.MotionEvent.ACTION_UP, xy[0], xy[1], 0)
                    up.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try {
                        upAccepted = ui.injectMotionEvent(up)
                        AgendaFixtureHost.bridgeEvents.add("native-up:$id:$upAt:accepted=$upAccepted")
                    } finally {
                        up.recycle(); down.recycle()
                    }
                }
                check(downAccepted && upAccepted) { "Single touch injection rejected for $id" }
                ui.loopMainThreadUntilIdle()
            }
        })
    }
    internal companion object {
        internal enum class CardObservation { PRESENT, ABSENT, UNKNOWN }
        internal data class ObservedRoot(
            val pkg: String?,
            val visible: Boolean,
            val nonEmptyBounds: Boolean,
            val isActiveWindow: Boolean,
            val visibleIds: Set<String>
        )

        internal fun classifyCardObservation(
            targetPkg: String,
            activeRoot: ObservedRoot?,
            windowRoots: List<ObservedRoot?>,
            id: String,
            readError: Boolean = false
        ): CardObservation {
            if (readError) return CardObservation.UNKNOWN
            val allRoots = buildList {
                if (activeRoot != null) add(activeRoot)
                windowRoots.filterNotNull().forEach { add(it) }
            }
            val validTargetRoots = allRoots.filter {
                it.pkg == targetPkg && it.visible && it.nonEmptyBounds
            }
            val hasValidActiveTargetRoot = validTargetRoots.any { it.isActiveWindow }
            if (!hasValidActiveTargetRoot || validTargetRoots.isEmpty()) {
                return CardObservation.UNKNOWN
            }
            return if (validTargetRoots.any { id in it.visibleIds }) {
                CardObservation.PRESENT
            } else {
                CardObservation.ABSENT
            }
        }

        internal fun evaluateCardDisplayedCondition(
            targetPkg: String,
            activeRoot: ObservedRoot?,
            windowRoots: List<ObservedRoot?>,
            id: String,
            displayed: Boolean,
            readError: Boolean = false
        ): Boolean = when (classifyCardObservation(targetPkg, activeRoot, windowRoots, id, readError)) {
            CardObservation.PRESENT -> displayed
            CardObservation.ABSENT -> !displayed
            CardObservation.UNKNOWN -> false
        }

        internal fun verifyFailClosedCounterexamples(targetPkg: String = "xianhuang.mobile") {
            // 1. activeRoot = null and windows = empty -> UNKNOWN (must fail closed for both displayed=false and true)
            check(classifyCardObservation(targetPkg, null, emptyList(), "plan-agenda-sheet") == CardObservation.UNKNOWN)
            check(!evaluateCardDisplayedCondition(targetPkg, null, emptyList(), "plan-agenda-sheet", displayed = false))
            check(!evaluateCardDisplayedCondition(targetPkg, null, emptyList(), "plan-agenda-sheet", displayed = true))
            // 2. activeRoot = null and windows = all-null roots -> UNKNOWN
            check(classifyCardObservation(targetPkg, null, listOf(null, null), "plan-agenda-sheet") == CardObservation.UNKNOWN)
            check(!evaluateCardDisplayedCondition(targetPkg, null, listOf(null, null), "plan-agenda-sheet", displayed = false))
            // 3. Only foreign package (e.g. SystemUI) visible -> UNKNOWN
            val sysUi = ObservedRoot("com.android.systemui", visible = true, nonEmptyBounds = true, isActiveWindow = true, visibleIds = emptySet())
            check(classifyCardObservation(targetPkg, sysUi, listOf(sysUi), "plan-agenda-sheet") == CardObservation.UNKNOWN)
            check(!evaluateCardDisplayedCondition(targetPkg, sysUi, listOf(sysUi), "plan-agenda-sheet", displayed = false))
            // 4. Read error / exception during window inspection -> UNKNOWN
            val validActive = ObservedRoot(targetPkg, visible = true, nonEmptyBounds = true, isActiveWindow = true, visibleIds = setOf("plan-agenda-delete"))
            check(classifyCardObservation(targetPkg, validActive, listOf(validActive), "plan-agenda-sheet", readError = true) == CardObservation.UNKNOWN)
            check(!evaluateCardDisplayedCondition(targetPkg, validActive, listOf(validActive), "plan-agenda-sheet", displayed = false, readError = true))
            // 5. Cross-Modal focus transition: active target Modal (plan-agenda-delete) holds focus while BASE_APPLICATION lost focus -> sheet is ABSENT, delete is PRESENT
            check(classifyCardObservation(targetPkg, validActive, listOf(validActive), "plan-agenda-sheet") == CardObservation.ABSENT)
            check(evaluateCardDisplayedCondition(targetPkg, validActive, listOf(validActive), "plan-agenda-sheet", displayed = false))
            check(classifyCardObservation(targetPkg, validActive, listOf(validActive), "plan-agenda-delete") == CardObservation.PRESENT)
            check(evaluateCardDisplayedCondition(targetPkg, validActive, listOf(validActive), "plan-agenda-delete", displayed = true))
            // 6. Target still present -> PRESENT (displayed=false must be false)
            val sheetOpen = ObservedRoot(targetPkg, visible = true, nonEmptyBounds = true, isActiveWindow = true, visibleIds = setOf("plan-agenda-sheet", "plan-agenda-sheet-2"))
            check(classifyCardObservation(targetPkg, sheetOpen, listOf(sheetOpen), "plan-agenda-sheet") == CardObservation.PRESENT)
            check(!evaluateCardDisplayedCondition(targetPkg, sheetOpen, listOf(sheetOpen), "plan-agenda-sheet", displayed = false))
        }
    }
    private fun waitCardDisplayed(id: String, displayed: Boolean = true) {
        // Check interactive accessibility windows directly so checking absence of a closed Modal
        // while another Modal holds focus never triggers Espresso RootViewWithoutFocusException on BASE_APPLICATION,
        // while requiring a valid active targetPackage root so null/empty/all-null/error states classify as UNKNOWN and fail closed.
        val inst = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val targetPkg = inst.targetContext.packageName
        val automation = inst.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        verifyFailClosedCounterexamples(targetPkg)
        compose.waitUntil(5000) {
            fun collectVisibleIds(node: android.view.accessibility.AccessibilityNodeInfo?, out: MutableSet<String>) {
                if (node == null) return
                val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                val viewId = node.viewIdResourceName
                if (!viewId.isNullOrEmpty() && node.isVisibleToUser && !bounds.isEmpty) {
                    out.add(viewId)
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i)
                    try { collectVisibleIds(child, out) } finally { child?.recycle() }
                }
            }
            fun inspectRoot(root: android.view.accessibility.AccessibilityNodeInfo?, isActiveWindow: Boolean): ObservedRoot? {
                if (root == null) return null
                return try {
                    val bounds = android.graphics.Rect().also { root.getBoundsInScreen(it) }
                    val visible = root.isVisibleToUser
                    val nonEmpty = !bounds.isEmpty
                    val ids = mutableSetOf<String>()
                    if (visible && nonEmpty) {
                        collectVisibleIds(root, ids)
                    }
                    ObservedRoot(
                        pkg = root.packageName?.toString(),
                        visible = visible,
                        nonEmptyBounds = nonEmpty,
                        isActiveWindow = isActiveWindow,
                        visibleIds = ids
                    )
                } finally {
                    runCatching { root.recycle() }
                }
            }
            var readError = false
            val activeObserved = try {
                inspectRoot(automation.rootInActiveWindow, isActiveWindow = true)
            } catch (_: Throwable) {
                readError = true
                null
            }
            val windowObserved = try {
                automation.windows.map { w ->
                    try {
                        inspectRoot(w.root, isActiveWindow = w.isActive)
                    } catch (_: Throwable) {
                        readError = true
                        null
                    }
                }
            } catch (_: Throwable) {
                readError = true
                emptyList()
            }
            evaluateCardDisplayedCondition(targetPkg, activeObserved, windowObserved, id, displayed, readError)
        }
    }
    private fun assertCardAbsent(id: String) = onView(
        withTagKey(com.facebook.react.R.id.react_test_id, org.hamcrest.Matchers.`is`(id as Any))
    ).check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
    private fun evidenceDir(): File {
        val target = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        return File(requireNotNull(target.getExternalFilesDir(null)), "agenda-fixture-shots/$runId").apply {
            check(isDirectory || mkdirs()) { "Cannot create evidence directory: $this" }
        }
    }
    private fun shot(name: String) {
        compose.waitForIdle()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(300, 3000)
        captureScreenshot(File(evidenceDir(), "$name.png"))
    }
    private fun waitKeyboard(visible: Boolean) {
        compose.waitUntil(5000) {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.windows.any {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
            } == visible
        }
    }
    private fun captureScreenshot(file: File) {
        val bmp = requireNotNull(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            file.outputStream().use { check(bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bmp.recycle()
        }
    }
    private fun captureFailure(original: Throwable) {
        val failures = mutableListOf<String>()
        fun capture(name: String, block: () -> Unit) {
            try { block() } catch (error: Throwable) {
                original.addSuppressed(error)
                failures.add("$name: ${error.stackTraceToString()}")
                android.util.Log.e("AgendaFixture", "Failure capture $name", error)
            }
        }
        // No Compose idle wait here: a broken RN/Compose render must not prevent evidence.
        capture("exception") { File(evidenceDir(), "failure.txt").writeText(original.stackTraceToString()) }
        capture("bridge") {
            File(evidenceDir(), "bridge.txt").writeText(buildString {
                appendLine("run=$runId package=${androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.packageName}")
                appendLine(texts?.summary() ?: "texts not acquired; source=${ai.xianhuang.agent.i18n.UiText.source?.javaClass?.name}")
                appendLine("preflight=${AgendaFixtureHost.preflightJson}")
                appendLine("resolved=${AgendaFixtureHost.resolvedJson}")
                appendLine("error=${AgendaFixtureHost.bridgeError?.stackTraceToString()}")
                appendLine("calls=${AgendaFixtureHost.calls}")
                AgendaFixtureHost.bridgeEvents.forEach { appendLine(it) }
            })
        }
        capture("windows") {
            val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            File(evidenceDir(), "windows.txt").bufferedWriter().use { writer ->
                fun tree(node: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
                    if (node == null) { writer.appendLine("null root/child"); return }
                    val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                    writer.appendLine("${"  ".repeat(depth)}class=${node.className} text=${node.text} desc=${node.contentDescription} id=${node.viewIdResourceName} bounds=$bounds clickable=${node.isClickable}")
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i)
                        try { tree(child, depth + 1) } finally { child?.recycle() }
                    }
                }
                val windows = automation.windows
                writer.appendLine("windowCount=${windows.size}")
                windows.forEach { window ->
                    writer.appendLine("window id=${window.id} type=${window.type} title=${window.title} active=${window.isActive}")
                    capture("window-${window.id}") {
                        val root = window.root
                        try { tree(root, 0) } finally { root?.recycle() }
                    }
                }
                val root = automation.rootInActiveWindow
                try { writer.appendLine("activeRoot:"); tree(root, 0) } finally { root?.recycle() }
            }
        }
        capture("screenshot") { captureScreenshot(File(evidenceDir(), "failure.png")) }
        capture("capture-errors") { File(evidenceDir(), "capture-errors.txt").writeText(failures.joinToString("\n").ifEmpty { "none" }) }
    }

    @Test fun realPlanListSheetDeleteAndTheme() {
        try {
        page()
        waitText("合成待用餐券")
        // RN cards.ts currently owns this literal, not an Android resource (do not invent an ID).
        waitText("同步冲突")
        shot("01-list-light")
        tapCard("plan-agenda")
        waitText(label("openChat"))
        shot("02-agenda-actions")
        tap(label("openChat"))
        compose.waitUntil(5000) { AgendaFixtureHost.calls.contains("conversation:synthetic-thread") }
        // The fixture only records navigation: this is not proof of a real conversation page.
        waitCardDisplayed("plan-agenda-sheet", displayed = false)
        tapCard("plan-agenda")
        waitCardDisplayed("plan-agenda-sheet-2")
        tapObservedCard("plan-agenda-sheet-2")
        waitCardDisplayed("plan-agenda-sheet", displayed = false)
        waitCardDisplayed("plan-agenda-delete")
        // Agenda has its own title; schedule.deleteTitle is a different dialog contract.
        waitText("删除这项安排?")
        waitCardDisplayed("plan-agenda-delete-confirm")
        shot("03-delete-confirm")
        tapObservedCard("plan-agenda-delete-confirm")
        compose.waitUntil(5000) { AgendaFixtureHost.calls.contains("delete:fixture-ready") }
        waitCardDisplayed("plan-agenda-delete", displayed = false)
        waitText("合成本地提醒")
        waitCardDisplayed("plan-agenda", displayed = false)
        assertCardAbsent("plan-agenda")
        shot("04-after-delete")
        compose.runOnIdle { dark = true }
        waitCardDisplayed("plan-dark-header")
        shot("05-host-dark")
        Assert.assertTrue(AgendaFixtureHost.calls.filter { it.startsWith("http:") }.all { it.startsWith("http:GET:") })
        } catch (error: Throwable) {
            try { captureFailure(error) } catch (captureError: Throwable) {
                error.addSuppressed(captureError)
                android.util.Log.e("AgendaFixture", "Unexpected failure capturing run=$runId", captureError)
            }
            throw error
        }
    }

    @Test fun emptyPlanHasNoSyntheticCards() {
        try {
            page(empty = true)
            // release/1111's timeline has its own empty copy, rather than the old native label.
            waitText("还没有安排。跟晃儿说「明早 8 点提醒我…」或让它规划一条路线，就会出现在这里")
            assertCardAbsent("plan-agenda")
            assertCardAbsent("plan-schedule-fixture-reminder")
            shot("06-empty")
        } catch (error: Throwable) {
            captureFailure(error)
            throw error
        }
    }

    @Test fun localReminderEditKeyboard() {
        try {
        page()
        waitText("合成本地提醒")
        tapCard("plan-schedule-fixture-reminder")
        tap(label("editTime"))
        waitText(label("editTitle"))
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(300, 3000)
        onView(allOf(isAssignableFrom(android.widget.EditText::class.java), isDisplayed())).perform(click())
        waitKeyboard(visible = true)
        shot("07-edit-keyboard")
        onView(allOf(isAssignableFrom(android.widget.EditText::class.java), isDisplayed())).perform(closeSoftKeyboard())
        waitKeyboard(visible = false)
        shot("08-edit-keyboard-closed")
        tap(label("cancel"))
        } catch (error: Throwable) {
            captureFailure(error)
            throw error
        }
    }
}
