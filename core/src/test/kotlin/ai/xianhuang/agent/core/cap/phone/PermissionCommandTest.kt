package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.uistate.PackageDumpFixture
import ai.xianhuang.agent.core.uistate.PackageDumpQuery
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 OPPO S7:模型用命令授定位,exit 0 但 dumpsys 里仍是 granted=false,当成了成功。 */
class PermissionCommandTest {
    private fun dump(granted: Boolean, user: Int = 0) = """
        Packages:
          Package [com.baidu.BaiduMap] (c0ffee):
            userId=10234
            User $user: ceDataInode=1 installed=true hidden=false
              runtime permissions:
                android.permission.ACCESS_FINE_LOCATION: granted=$granted, flags=[ USER_SET ]
                android.permission.ACCESS_COARSE_LOCATION: granted=$granted, flags=[ USER_SET ]
          Package [com.other] (beef):
            User $user: installed=true
              runtime permissions:
                android.permission.ACCESS_FINE_LOCATION: granted=${!granted}, flags=[ ]
    """.trimIndent()

    @Test fun parsesGrantRevokeAndAppops() {
        assertEquals(listOf(PermissionCommand.Change.Runtime("com.baidu.BaiduMap", "android.permission.ACCESS_FINE_LOCATION", true, 0)),
            PermissionCommand.parse("pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION"))
        assertEquals(listOf(
            PermissionCommand.Change.Runtime("com.baidu.BaiduMap", "android.permission.ACCESS_FINE_LOCATION", true, 10),
            PermissionCommand.Change.Runtime("com.baidu.BaiduMap", "ACCESS_COARSE_LOCATION", false, 0),
        ), PermissionCommand.parse("pm grant --user 10 com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION && cmd package revoke com.baidu.BaiduMap ACCESS_COARSE_LOCATION"))
        assertEquals(listOf(PermissionCommand.Change.AppOp("com.baidu.BaiduMap", "COARSE_LOCATION", "allow", 0)),
            PermissionCommand.parse("appops set com.baidu.BaiduMap COARSE_LOCATION allow"))
        // 0.7.3.20 Fold7:写成 cmd appops set 的也核对,不然设成了还说「没能确认」
        assertEquals(listOf(PermissionCommand.Change.AppOp("com.alibaba.wireless", "QUERY_ALL_PACKAGES", "ignore", 0)),
            PermissionCommand.parse("cmd appops set --user 0 com.alibaba.wireless QUERY_ALL_PACKAGES ignore"))
        assertTrue(PermissionCommand.parse("cmd appops get --user 0 com.alibaba.wireless QUERY_ALL_PACKAGES").isEmpty())
        // 只读或别的命令不核对
        assertTrue(PermissionCommand.parse("dumpsys package com.baidu.BaiduMap | grep granted").isEmpty())
        assertTrue(PermissionCommand.parse("pm list packages").isEmpty())
    }

    @Test fun readsGrantedForTheRightPackageAndUser() {
        assertEquals(false, PermissionCommand.runtimeGranted(dump(false), "com.baidu.BaiduMap", "android.permission.ACCESS_FINE_LOCATION", 0))
        assertEquals(true, PermissionCommand.runtimeGranted(dump(true), "com.baidu.BaiduMap", "ACCESS_FINE_LOCATION", 0))
        assertNull(PermissionCommand.runtimeGranted(dump(true), "com.baidu.BaiduMap", "ACCESS_FINE_LOCATION", 10))
        assertNull(PermissionCommand.runtimeGranted(null, "com.baidu.BaiduMap", "ACCESS_FINE_LOCATION", 0))
        assertEquals("ignore", PermissionCommand.appOpMode("COARSE_LOCATION: ignore; time=+1m", "COARSE_LOCATION"))
    }

    /** 跑授权命令,之后的 dumpsys 回 [after]。 */
    private class Shell(val after: String) : ScreenPort by FakeScreen() {
        val ran = mutableListOf<String>()
        override suspend fun systemCommand(command: String): SystemCommandResult {
            ran += command
            return if (command.startsWith("dumpsys package")) SystemCommandResult(0, PackageDumpFixture.shell(command, after)) else SystemCommandResult(0, "")
        }
    }

    private suspend fun run(screen: ScreenPort, command: String) =
        PhoneCommand.execute(Args(PhoneCommand.def, buildJsonObject { put("command", command) }), toolDispatcher(screen).ctx)

    @Test fun grantThatDidNotTakeIsReportedAsFailure() = runTest {
        val shell = Shell(dump(granted = false))
        val r = run(shell, "pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION")
        assertEquals("false", r.content["ok"]!!.jsonPrimitive.content)
        assertEquals("permission_not_changed", r.content["error"]!!.jsonPrimitive.content)
        val reason = r.content["reason"]!!.jsonPrimitive.content
        assertTrue(reason, "granted=false" in reason && "expected granted=true" in reason)
        assertEquals(Feedback["system_command.permission_unchanged"], r.content["hint"]!!.jsonPrimitive.content)
        assertEquals(listOf("pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION", 
            PackageDumpQuery.command("com.baidu.BaiduMap", listOf("android.permission.ACCESS_FINE_LOCATION"))), shell.ran)
    }

    @Test fun grantThatTookIsReportedVerified() = runTest {
        val r = run(Shell(dump(granted = true)), "pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION")
        assertEquals("true", r.content["ok"]!!.jsonPrimitive.content)
        assertEquals("true", r.content["verified"]!!.jsonPrimitive.content)
        // 撤销后仍是 granted=true:失败
        val revoke = run(Shell(dump(granted = true)), "pm revoke com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION")
        assertEquals("permission_not_changed", revoke.content["error"]!!.jsonPrimitive.content)
    }

    @Test fun unreadableStateIsAFailureToo() = runTest {
        val r = run(Shell("Unknown package"), "pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION")
        assertEquals("permission_not_changed", r.content["error"]!!.jsonPrimitive.content)
        assertTrue("unreadable" in r.content["reason"]!!.jsonPrimitive.content)
    }

    @Test fun otherCommandsAreNotVerified() = runTest {
        val shell = Shell(dump(false))
        val r = run(shell, "settings get secure location_mode")
        assertEquals("true", r.content["ok"]!!.jsonPrimitive.content)
        assertNull(r.content["verified"])
        assertEquals(listOf("settings get secure location_mode"), shell.ran)
    }

    /**
     * 0.6.14 RC0 荣耀 X60 GT(run 20261113-033724-nockbn):pm grant 已生效,dumpsys 里是 granted=true,
     * 但整份输出 21 万字节,读回来只有前 64KB,包段不在里面,回查报成 unreadable。
     */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun honorHugeDumpIsReadThroughTheFilteredQuery() = runTest {
        val full = PackageDumpFixture.honorBaiduMap
        assertTrue(full.length > 200_000)
        // 旧做法:整份读,被输出上限截断,包段读不到
        assertNull(PermissionCommand.runtimeGranted(full.take(64 * 1024), "com.baidu.BaiduMap", "ACCESS_FINE_LOCATION", 0))
        val shell = Shell(full)
        val fine = run(shell, "pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION")
        assertEquals("true", fine.content["ok"]!!.jsonPrimitive.content)
        assertEquals("true", fine.content["verified"]!!.jsonPrimitive.content)
        val coarse = run(Shell(full), "pm grant com.baidu.BaiduMap ACCESS_COARSE_LOCATION")
        assertEquals("true", coarse.content["verified"]!!.jsonPrimitive.content)
        // 过滤后的读回只有几十行,远在上限以内
        val filtered = PackageDumpFixture.shell(shell.ran.last(), full)
        assertTrue(filtered.length.toString(), filtered.length < 4_000)
        // 撤销没生效时照样报失败,不因过滤放过
        val revoke = run(Shell(full), "pm revoke com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION")
        assertEquals("permission_not_changed", revoke.content["error"]!!.jsonPrimitive.content)
        assertTrue("granted=true" in revoke.content["reason"]!!.jsonPrimitive.content)
    }

    /** 包段之后的顶格段(荣耀的 Queries: 里还有一行 `User 0:`)不算进包段。 */
    @Test fun topLevelSectionEndsThePackage() {
        val dump = dump(true).replace("          Package [com.other] (beef):", "Queries:")
        assertEquals(true, PermissionCommand.runtimeGranted(dump, "com.baidu.BaiduMap", "ACCESS_FINE_LOCATION", 0))
    }
}
