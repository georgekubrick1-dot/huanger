package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ThirdPartyLocationLaunchTest {
    private val pkg = "com.sankuai.meituan"
    private inner class Screen(var observed: AppInstance?) : ScreenPort by FakeScreen() {
        val commands = mutableListOf<String>()
        var observations = 0
        var switchAfterProbe = false
        override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = ActionResult.Ok()
        override suspend fun observedAppInstance(): AppInstance? {
            observations++
            return if (switchAfterProbe && observations > 1) observed?.copy(userId = 0) else observed
        }
        override suspend fun systemCommand(command: String): SystemCommandResult {
            commands += command
            return SystemCommandResult(0, when {
                command.startsWith("cmd package list") -> "package:$pkg"
                command.startsWith("dumpsys package") -> PackageDumpFixture.shell(command, """
                    Package [$pkg] (abc):
                      User 0: installed=true
                        runtime permissions:
                          android.permission.ACCESS_FINE_LOCATION: granted=true, flags=[]
                          android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[]
                      User 128: installed=true
                        runtime permissions:
                          android.permission.ACCESS_FINE_LOCATION: granted=false, flags=[]
                          android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[]
                """.trimIndent())
                command == "cmd location help" -> "  is-location-enabled [--user USER_ID]"
                command == "cmd location is-location-enabled --user 128" -> "true"
                else -> error("unexpected command $command")
            })
        }
    }

    @Test fun successfulLaunchAutomaticallyDiagnosesActualInstanceWithoutModelUser() = runTest {
        val screen = Screen(AppInstance(pkg, 128))
        val result = toolDispatcher(screen).execute(Part.ToolCall("launch", "phone_launch_app", """{"package":"$pkg"}"""))
        val diagnostic = result.content.getValue("locationDiagnostics").jsonObject
        assertEquals(128, diagnostic.getValue("user").jsonPrimitive.int)
        assertEquals("approximate_permission", diagnostic.getValue("precision").jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), diagnostic["locationFixVerified"])
        assertEquals(listOf("cmd package list packages --user 128 $pkg", dump, "cmd location help", "cmd location is-location-enabled --user 128"), screen.commands)
    }

    @Test fun unknownOrWrongPackageNeverUsesHostUserAndChangedInstanceDiscardsResult() = runTest {
        for (instance in listOf(null, AppInstance("other.app", 0), AppInstance(pkg, -1))) {
            val screen = Screen(instance)
            val result = toolDispatcher(screen).execute(Part.ToolCall("launch", "phone_launch_app", """{"package":"$pkg"}"""))
            assertNull(result.content["locationDiagnostics"])
            assertTrue(screen.commands.isEmpty())
        }
        val changed = Screen(AppInstance(pkg, 128)).apply { switchAfterProbe = true }
        val result = toolDispatcher(changed).execute(Part.ToolCall("launch", "phone_launch_app", """{"package":"$pkg"}"""))
        assertNull(result.content["locationDiagnostics"])
        assertEquals(4, changed.commands.size)
    }

    @Test fun explicitCopyMismatchStopsBeforeAnyProbe() = runTest {
        val screen = Screen(AppInstance(pkg, 0))
        assertNull(ThirdPartyLocation.observe(screen, pkg, expectedUser = 128))
        assertTrue(screen.commands.isEmpty())
    }

    @Test fun unsupportedLocationReadNeverGuessesAnotherCommand() = runTest {
        val commands = mutableListOf<String>()
        val state = ThirdPartyLocation.probe(pkg, 128) { command ->
            commands += command
            SystemCommandResult(0, when (command) {
                "cmd package list packages --user 128 $pkg" -> "package:$pkg"
                dump -> "[output truncated]"
                "cmd location help" -> "Location service commands:\n  providers"
                else -> error("unsupported read must not be dispatched")
            })
        }
        assertEquals(LocationTruth.Yes, state.installed)
        assertEquals(LocationTruth.Unknown, state.fine)
        assertEquals(LocationTruth.Unknown, state.coarse)
        assertEquals(LocationTruth.Unknown, state.systemEnabled)
        assertEquals(3, commands.size)
    }

    @Test fun cancellationDoesNotBecomeUnknownOrContinueReading() = runTest {
        val commands = mutableListOf<String>()
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun observedAppInstance() = AppInstance(pkg, 128)
            override suspend fun systemCommand(command: String): SystemCommandResult {
                commands += command
                throw kotlinx.coroutines.CancellationException("probe cancelled")
            }
        }
        val failure = runCatching { ThirdPartyLocation.observe(screen, pkg) }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        assertEquals(listOf("cmd package list packages --user 128 $pkg"), commands)
    }

    private val dump = PackageDumpQuery.command(pkg, listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"))

    /** 0.6.14 RC0 荣耀 X60 GT:dumpsys package 21 万字节,整份读会被截断;过滤后读得出。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun honorHugeDumpIsReadThroughTheFilteredQuery() = runTest {
        val full = PackageDumpFixture.honorBaiduMap
        val state = ThirdPartyLocation.probe("com.baidu.BaiduMap", 0) { command ->
            SystemCommandResult(0, when {
                command.startsWith("cmd package list") -> "package:com.baidu.BaiduMap"
                command.startsWith("dumpsys package") -> PackageDumpFixture.shell(command, full)
                command == "cmd location help" -> "  is-location-enabled [--user USER_ID]"
                else -> "true"
            })
        }
        assertEquals(LocationTruth.Yes, state.fine)
        assertEquals(LocationTruth.Yes, state.coarse)
    }
}
