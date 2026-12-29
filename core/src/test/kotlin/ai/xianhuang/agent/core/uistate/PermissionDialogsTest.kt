package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 OPPO S7(run 20261113-001134-a0stej):副屏上的系统定位授权框。 */
class PermissionDialogsTest {
    private val system: (String) -> Boolean = { true }

    @Test fun recognisesRuntimePermissionDialogsAcrossVendors() {
        for (pkg in listOf(
            "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.packageinstaller",
            "com.lbe.security.miui", "com.coloros.securitypermission", "com.oplus.securitypermission",
            "com.vivo.permissionmanager", "com.hihonor.permissioncontroller", "com.huawei.permissioncontroller",
        )) assertTrue(pkg, PermissionDialogs.isRuntimePermissionDialog(pkg, "com.android.permissioncontroller.permission.ui.GrantPermissionsActivity", system))
        assertTrue(PermissionDialogs.isRuntimePermissionDialog("com.lbe.security.miui", "com.android.packageinstaller.permission.ui.GrantPermissionsActivity", system))
        assertTrue(PermissionDialogs.isGrantActivity("com.vivo.permissionmanager.activity.PermissionRequestDialogActivity"))
    }

    @Test fun permissionSettingsPagesAndOtherAppsAreNotDialogs() {
        // 同一个包里的权限管理设置页不算
        assertFalse(PermissionDialogs.isRuntimePermissionDialog("com.android.permissioncontroller", "com.android.permissioncontroller.permission.ui.ManagePermissionsActivity", system))
        assertFalse(PermissionDialogs.isRuntimePermissionDialog("com.android.permissioncontroller", null, system))
        // 别的系统窗口、别的 App 不算
        assertFalse(PermissionDialogs.isRuntimePermissionDialog("com.android.systemui", "GrantPermissionsActivity", system))
        assertFalse(PermissionDialogs.isRuntimePermissionDialog("com.android.settings", "GrantPermissionsActivity", system))
        assertFalse(PermissionDialogs.isRuntimePermissionDialog("com.baidu.BaiduMap", "GrantPermissionsActivity", system))
        // 包名对得上但不是系统自带的(第三方起这样的名字)不算
        assertFalse(PermissionDialogs.isRuntimePermissionDialog("com.android.permissioncontroller", "GrantPermissionsActivity") { false })
    }

    @Test fun kindFollowsDialogTitleFirst() {
        assertEquals(PermissionDialogs.Kind.Location, PermissionDialogs.kindOf(listOf("允许“百度地图”使用位置信息?")))
        assertEquals(PermissionDialogs.Kind.Camera, PermissionDialogs.kindOf(listOf("Allow Maps to take pictures and record video? camera")))
        assertEquals(PermissionDialogs.Kind.Microphone, PermissionDialogs.kindOf(listOf(null, "", "要允许“微信”录制音频吗?")))
        assertEquals(PermissionDialogs.Kind.Notifications, PermissionDialogs.kindOf(listOf("允许“美团”向您发送通知吗?")))
        // 标题认不出时看后面的(模型的话)
        assertEquals(PermissionDialogs.Kind.Location, PermissionDialogs.kindOf(listOf("允许“X”?", "请点「使用时允许」授权定位")))
        assertNull(PermissionDialogs.kindOf(listOf("允许吗?")))
    }

    private fun dialog(title: String?) = object : ScreenPort by FakeScreen() {
        override suspend fun peek() = ScreenSnapshot("p", null, emptyList(), 720, 1604, unreadableApp = "com.android.permissioncontroller",
            windows = listOf(UiWindowTree(1727, "application", 0, title, null, active = true, focused = true, nodes = emptyList())))
    }

    @Test fun takeoverOnPermissionDialogCarriesKind() = runTest {
        val d = toolDispatcher(dialog("允许“百度地图”使用位置信息?"))
        val r = d.execute(Part.ToolCall("c1", "hand_to_user", """{"reason":"access_blocked","message":"请你点一下「使用时允许」"}"""))
        assertEquals("location", (r.outcome as Outcome.Takeover).permission)
        // 认不出种类也标成权限框,不按原因写成风控验证
        val any = toolDispatcher(dialog("允许吗?")).execute(Part.ToolCall("c2", "hand_to_user", """{"reason":"other","message":"请点允许"}"""))
        assertEquals(PermissionDialogs.ANY, (any.outcome as Outcome.Takeover).permission)
    }

    @Test fun takeoverElsewhereHasNoPermissionKind() = runTest {
        val r = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c1", "hand_to_user", """{"reason":"access_blocked","message":"位置被风控"}"""))
        assertNull((r.outcome as Outcome.Takeover).permission)
        // 登录、付款照原因写
        val login = toolDispatcher(dialog("允许“百度地图”使用位置信息?")).execute(Part.ToolCall("c2", "hand_to_user", """{"reason":"login","message":"m"}"""))
        assertNull((login.outcome as Outcome.Takeover).permission)
    }
}
