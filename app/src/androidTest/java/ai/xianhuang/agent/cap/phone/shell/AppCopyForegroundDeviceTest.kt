package ai.xianhuang.agent.cap.phone.shell

import ai.xianhuang.agent.cap.phone.a11y.AndroidScreen
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.core.uistate.ActionResult
import android.hardware.display.DisplayManager
import android.os.Binder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit foreground mode: prove actual clone targeting without promising independent focus on Android 12. */
@RunWith(AndroidJUnit4::class)
class AppCopyForegroundDeviceTest {
    @Test fun opensRequestedCopyOnMainScreenWithoutCreatingOrMovingDisplays() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val packageName = args.getString("copyPackage") ?: "com.tencent.mm"
        val user = args.getString("copyUser")?.toIntOrNull() ?: 128
        val shell = DeviceSupport.shell()
        assumeTrue("requested system clone not available", shell.appCopyUsers()?.getIntArray(ShellService.KEY_COPY_USERS)?.contains(user) == true)
        val owner = Binder()
        assertTrue(shell.beginForegroundControl(owner))
        val dm = context.getSystemService(DisplayManager::class.java)
        val before = dm.displays.map { it.displayId }.toSet()
        val m = context.resources.displayMetrics
        val display = AgentDisplay(shell, m.widthPixels, m.heightPixels, m.densityDpi, dm, foreground = true)
        try {
            val screen = AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(display))
            val opened = screen.openAppCopy(packageName, user)
            assertTrue(opened.toString(), opened is ActionResult.Ok)
            assertEquals(user, (opened as ActionResult.Ok).profileUser)
            val task = shell.topTaskId(0)
            assertEquals(packageName, shell.packageOfTask(task))
            assertEquals(user, shell.userOfTask(task))
            assertEquals(user, screen.target.value?.userId)
            assertEquals(before, dm.displays.map { it.displayId }.toSet())
            display.release()
            assertEquals(task, shell.topTaskId(0))
            println("PHONE_COPY_FOREGROUND display=0 user=$user task=$task noSecondary=true releasedTaskUnchanged=true loginOrChatOperations=false businessFlowVerified=false")
        } finally {
            display.release()
            shell.endForegroundControl(owner)
        }
    }
}
