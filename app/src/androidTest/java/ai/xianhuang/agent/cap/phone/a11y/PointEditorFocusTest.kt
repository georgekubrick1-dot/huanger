package ai.xianhuang.agent.cap.phone.a11y

import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PointEditorFocusTest {
    @Test fun pointTypeRejectsAnotherVisibleFocusedEditor() = rejects { screen, target ->
        screen.typeAt(target.centerX, target.centerY, "New draft")
    }

    @Test fun pointClearRejectsAnotherVisibleFocusedEditor() = rejects { screen, target ->
        screen.clearAt(target.centerX, target.centerY)
    }

    /** 点完冒出 App 自己的小浮窗(新窗口,不拿焦点):焦点还在另一个框上,一样不许写进去。 */
    @Test fun pointTypeRejectsAnotherFocusedEditorUnderAPopup() = rejects(PointFocusPopupActivity::class.java) { screen, target ->
        screen.typeAt(target.centerX, target.centerY, "New draft")
    }

    @Test fun pointClearRejectsAnotherFocusedEditorUnderAPopup() = rejects(PointFocusPopupActivity::class.java) { screen, target ->
        screen.clearAt(target.centerX, target.centerY)
    }

    private fun rejects(
        page: Class<out PointFocusEditorActivity> = PointFocusEditorActivity::class.java,
        action: suspend (AndroidScreen, UiElement) -> ActionResult,
    ) = runBlocking {
        val agent = DeviceSupport.newAgent()
        try {
            DeviceSupport.startTestActivity(agent.display.displayId, page)
            val a11y = DeviceSupport.service()
            withTimeout(8_000) {
                while (true) {
                    val focus = a11y.windowsOn(agent.display.displayId).firstNotNullOfOrNull {
                        it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    }
                    if (focus?.text?.toString() == "Focused original") break
                    delay(100)
                }
            }
            val screen = agent.screen
            val before = snapshotWithEditors(screen)
            val target = before.elements.single { it.name == "Target original" }
            val result = action(screen, target)
            assertEquals(result.toString(), "input_not_sent", (result as? ActionResult.Failed)?.reason)
            val after = snapshotWithEditors(screen)
            assertTrue(after.elements.any { it.name == "Target original" })
            assertTrue(after.elements.any { it.name == "Focused original" })
        } finally {
            agent.release()
        }
    }

    private suspend fun snapshotWithEditors(screen: AndroidScreen): ScreenSnapshot = withTimeout(8_000) {
        var snapshot = screen.snapshot()
        while (listOf("Target original", "Focused original").any { expected ->
                snapshot.elements.none { it.name == expected }
            }
        ) {
            delay(100)
            snapshot = screen.snapshot()
        }
        snapshot
    }
}
