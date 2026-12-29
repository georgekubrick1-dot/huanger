package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 S7(R4-18):系统命令工具的边界。别的 App 的私有数据不碰;往存储里写文件按写操作,只读题里不执行;
 * 强停只许本任务正在用的 App。只读的查询命令照常。
 */
class SystemCommandBoundaryTest {
    private val b = PhoneCommand

    @Test fun otherAppsPrivateDataIsNeverTouched() {
        for (c in listOf("su -c 'ls /data/data/com.tencent.mm'", "run-as com.tencent.mm ls", "ls /data/data/com.tencent.mm/databases",
            "cat /data/user/0/com.eg.android.AlipayGphone/shared_prefs/a.xml", "ls /data/user_de/0", "ls /sdcard/Android/data/com.tencent.mm",
            "dumpsys package x; su")) {
            assertEquals(c, "private_data", b.boundary(c, readOnly = false, current = null)?.first)
        }
        // 只读的查询不受影响
        for (c in listOf("dumpsys package com.tencent.mm | grep version", "settings get system screen_off_timeout", "pm list packages",
            "getprop ro.product.model", "ls /sdcard/Download", "dumpsys activity activities | grep -i resumed")) {
            assertNull(c, b.boundary(c, readOnly = true, current = null))
        }
    }

    @Test fun writingFilesIsAWriteAndRefusedInLookUpTasks() {
        for (c in listOf("screencap -p /sdcard/hg.png", "screenrecord --time-limit 5 /sdcard/a.mp4", "uiautomator dump",
            "dumpsys window > /sdcard/w.txt", "echo hi >> /sdcard/a.txt", "cp /sdcard/a.png /sdcard/b.png", "rm /sdcard/hg.png",
            "mkdir /sdcard/x", "touch /sdcard/x.txt")) {
            assertEquals(c, "read_only_write", b.boundary(c, readOnly = true, current = null)?.first)
            assertNull(c, b.boundary(c, readOnly = false, current = null))
        }
        // 丢掉输出、截屏到标准输出不是写文件
        for (c in listOf("dumpsys window 2>/dev/null", "dumpsys window > /dev/null", "screencap -p | base64", "cat /sdcard/a.txt")) {
            assertNull(c, b.boundary(c, readOnly = true, current = null))
        }
    }

    @Test fun forceStopOnlyTheAppThisTaskIsUsing() {
        assertNull(b.boundary("am force-stop com.hihonor.deskclock", readOnly = true, current = "com.hihonor.deskclock"))
        assertEquals("force_stop_other_app", b.boundary("am force-stop com.tencent.mm", readOnly = false, current = "com.hihonor.deskclock")?.first)
        assertEquals("force_stop_other_app", b.boundary("am force-stop com.tencent.mm", readOnly = false, current = null)?.first)
        assertEquals("force_stop_other_app", b.boundary("am kill-all", readOnly = false, current = "com.x")?.first)
        assertEquals("force_stop_other_app", b.boundary("killall com.tencent.mm", readOnly = false, current = "com.x")?.first)
    }

    private class Shell(val app: String) : ScreenPort by FakeScreen() {
        val ran = mutableListOf<String>()
        override suspend fun peek() = ScreenSnapshot("s1", app, emptyList(), 1080, 2400)
        override suspend fun snapshot() = peek()
        override suspend fun systemCommand(command: String): SystemCommandResult { ran += command; return SystemCommandResult(0, "out") }
    }

    private suspend fun ToolDispatcher.run(command: String): ToolExecution =
        PhoneCommand.execute(Args(PhoneCommand.def, buildJsonObject { put("command", command) }), ctx)

    private fun ToolExecution.error() = content["error"]?.jsonPrimitive?.content

    @Test fun refusedCommandsNeverReachTheShell() = runTest {
        val shell = Shell("com.hihonor.deskclock")
        val d = toolDispatcher(shell)
        d.ctx.readOnlyTask = true
        assertEquals("read_only_write", d.run("screencap -p /sdcard/hg.png").error())
        assertEquals("private_data", d.run("run-as com.tencent.mm ls").error())
        assertEquals("force_stop_other_app", d.run("am force-stop com.tencent.mm").error())
        assertTrue(shell.ran.toString(), shell.ran.isEmpty())
        // 强停本任务正在用的时钟、只读查询照常跑
        assertNull(d.run("am force-stop com.hihonor.deskclock").error())
        assertNull(d.run("dumpsys package com.hihonor.deskclock").error())
        assertEquals(listOf("am force-stop com.hihonor.deskclock", "dumpsys package com.hihonor.deskclock"), shell.ran)
    }
}
