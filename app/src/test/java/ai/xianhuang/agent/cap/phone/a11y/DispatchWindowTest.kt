package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.14 荣耀 S2:设置首页上弹出「任意门」功能引导(com.hihonor.hnmagicportal,TYPE_SYSTEM 窗口,设置自己的应用窗口不在列表里),
 * 晃儿点「跳过」两次都停在 dispatch_target_changed:投递边界只认应用窗口,绑不上就不投。现场窗口(run 20261112-202530-pzoye9 step 9):
 * 482 systemui 导航栏 layer 2、484 systemui layer 1、496 hnmagicportal layer 0。
 * 另见 0.6.14 OPPO S7 的系统权限框(下面 permission 几个用例)。
 */
class DispatchWindowTest {
    private val app = DispatchWindow.TYPE_APPLICATION
    private val sys = DispatchWindow.TYPE_SYSTEM
    private val honorPortal = listOf(
        WindowIdentity(482, sys, 2, "com.android.systemui"),
        WindowIdentity(484, sys, 1, "com.android.systemui"),
        WindowIdentity(496, sys, 0, "com.hihonor.hnmagicportal"),
    )

    @Test fun systemOverlayWithoutAppWindowIsBound() {
        val pick = DispatchWindow.pick(honorPortal, "com.android.settings")!!
        assertEquals(496, pick.window.id)
        assertTrue(pick.overlay)
    }

    @Test fun appWindowStillWinsAndMustBeTheTaskPackage() {
        val withApp = honorPortal + WindowIdentity(500, app, 0, "com.android.settings")
        val pick = DispatchWindow.pick(withApp, "com.android.settings")!!
        assertEquals(500, pick.window.id)
        assertFalse(pick.overlay)
        // 最上面的应用窗口不是最上面任务的包:照旧不绑(不投递)
        assertNull(DispatchWindow.pick(withApp, "com.tencent.mm"))
    }

    @Test fun onlySystemUiOrNothingIsNotBound() {
        assertNull(DispatchWindow.pick(honorPortal.take(2), "com.android.settings"))
        assertNull(DispatchWindow.pick(emptyList(), "com.android.settings"))
        assertNull(DispatchWindow.pick(listOf(WindowIdentity(9, sys, 0, null)), "com.android.settings"))
    }

    /**
     * 0.6.14 OPPO S7(run 20261113-001134-a0stej):百度地图在 display 36 上请求定位,最上面的任务换成
     * com.android.permissioncontroller/GrantPermissionsActivity,它的应用窗口读不到根节点(包名为空)。
     */
    private val permissionWindow = listOf(
        WindowIdentity(1700, app, 0, "com.baidu.BaiduMap"),
        WindowIdentity(1727, app, 1, null),
    )

    @Test fun systemPermissionDialogOnTaskDisplayIsBound() {
        val pick = DispatchWindow.pick(permissionWindow, "com.android.permissioncontroller") { true }!!
        assertEquals(1727, pick.window.id)
        assertTrue(pick.permission)
        assertFalse(pick.overlay)
        // 读得到包的权限框窗口也照样标成权限框
        val readable = DispatchWindow.pick(listOf(WindowIdentity(1727, app, 1, "com.android.permissioncontroller")), "com.android.permissioncontroller") { true }!!
        assertTrue(readable.permission)
    }

    @Test fun otherSystemWindowsAndOtherAppsStayBlocked() {
        // 不是权限框(别的系统页、别的 App 的任务):读不到包的窗口照旧不绑
        assertNull(DispatchWindow.pick(permissionWindow, "com.android.permissioncontroller") { false })
        assertNull(DispatchWindow.pick(permissionWindow, "com.android.settings") { false })
        // 是权限框,但最上面的应用窗口读得到、是别的 App:不绑(焦点换了照样停)
        val other = permissionWindow + WindowIdentity(1800, app, 2, "com.tencent.mm")
        assertNull(DispatchWindow.pick(other, "com.android.permissioncontroller") { true })
        // 只盖着系统界面:照旧不绑
        assertNull(DispatchWindow.pick(honorPortal.take(2), "com.android.permissioncontroller") { true })
    }

    @Test fun permissionDialogIsOnlyAskedWhenNeeded() {
        var asked = 0
        DispatchWindow.pick(listOf(WindowIdentity(9, app, 0, "com.tencent.mm")), "com.android.permissioncontroller") { asked++; true }
        assertEquals(0, asked)
    }

    @Test fun constantsMatchAndroid() {
        assertEquals(android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION, DispatchWindow.TYPE_APPLICATION)
        assertEquals(android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM, DispatchWindow.TYPE_SYSTEM)
    }

    /**
     * 0.6.14 RC0 荣耀 X60 GT(run 20261113-032733-audzuq step 21):设置里进到「百度地图权限 › 查看所有权限」,
     * 最上面的任务换成 com.android.permissioncontroller/ManagePermissionsActivity,唯一的应用窗口(1227,标题「百度地图权限」)读不到包。
     * 调用方认出这块屏最上面是系统权限控制器后照样绑这个窗口。
     */
    @Test fun permissionControllerManagementPageIsBound() {
        val manage = listOf(WindowIdentity(1227, app, 0, null))
        val pick = DispatchWindow.pick(manage, "com.android.permissioncontroller") { true }!!
        assertEquals(1227, pick.window.id)
        assertTrue(pick.permission)
        assertNull(DispatchWindow.pick(manage, "com.android.settings") { false })
    }

    /** 0.6.14 联想铺量 C5-a:小红书搜索页上盖着闲晃自己的 Presentation(应用窗口,layer 更高)。 */
    @Test fun ownPresentationAboveTaskIsIgnored() {
        val windows = listOf(
            WindowIdentity(17, app, 0, "com.xingin.xhs"),
            WindowIdentity(18, app, 1, "xianhuang.mobile"),
        )
        assertNull(DispatchWindow.pick(windows, "com.xingin.xhs"))
        assertEquals(17, DispatchWindow.pick(windows, "com.xingin.xhs", self = "xianhuang.mobile")!!.window.id)
        assertEquals(18, DispatchWindow.pick(windows, "xianhuang.mobile", self = "xianhuang.mobile")!!.window.id)
        assertNull(DispatchWindow.pick(listOf(WindowIdentity(18, app, 1, "xianhuang.mobile")), "com.xingin.xhs", self = "xianhuang.mobile"))
    }

    /** 0.7.1.0 s45 联想多窗口:me.ele 上盖着 systemui 的标题条应用窗口(layer 更高、不拿焦点)。 */
    @Test fun systemUiCaptionAboveTaskIsIgnored() {
        val windows = listOf(
            WindowIdentity(30, app, 0, "me.ele"),
            WindowIdentity(31, app, 1, "com.android.systemui"),
        )
        assertEquals(30, DispatchWindow.pick(windows, "me.ele")!!.window.id)
        // 任务自己没有应用窗口时不放宽
        assertNull(DispatchWindow.pick(listOf(WindowIdentity(31, app, 1, "com.android.systemui")), "me.ele"))
        // systemui 本身是任务时照常绑它
        assertEquals(31, DispatchWindow.pick(listOf(WindowIdentity(31, app, 1, "com.android.systemui")), "com.android.systemui")!!.window.id)
    }

    /**
     * App 自己弹的确认框(0.7.2.1 荣耀 AGI-AN00 系统时钟「是否删除此闹钟？」,取消 / 删除):它是同一个任务、同一个包的
     * 第二个应用窗口,盖在编辑页上面。无障碍按屏给窗口,弹窗跟它的 Activity 在同一块屏上,所以读得到它时绑的就是它,
     * 点「删除」发得出去;弹窗一出、一关,窗口换了,手里还绑着旧窗口的那一下照样停(改不了的,也不该改)。
     * 这一条只固定「弹窗本身不会被排除」:荣耀上到底是读不到弹窗的根节点,还是确认卡的同意在弹窗这一步对不上,
     * 要拿到那次运行的 events 才分得清(见第二批交回)。
     */
    @Test fun theAppsOwnDialogAboveItsPageIsTheWindowThatGetsBound() {
        val page = WindowIdentity(40, app, 0, "clock.example")
        val dialog = WindowIdentity(41, app, 1, "clock.example")
        assertEquals(41, DispatchWindow.pick(listOf(page, dialog), "clock.example")!!.window.id)
        assertEquals(40, DispatchWindow.pick(listOf(page), "clock.example")!!.window.id)
    }

    /**
     * 弹窗的根节点读不到(包名为空)时不绑,这一下不投递:不知道最上面那个窗口是谁的,不能当成任务的弹窗去点。
     * 13R 副屏上 App 窗口读不到根节点、点按全停在 dispatch_target_changed 就是这一条;这里不放宽
     * (放宽等于往认不出归属的窗口里点「删除」)。连着被拦由 dispatch_blocked 提醒重开、叫停。
     */
    @Test fun aDialogWhoseRootCannotBeReadIsNotBound() {
        val page = WindowIdentity(40, app, 0, "clock.example")
        assertNull(DispatchWindow.pick(listOf(page, WindowIdentity(41, app, 1, null)), "clock.example"))
        // 别的 App 的窗口盖在上面同样不绑
        assertNull(DispatchWindow.pick(listOf(page, WindowIdentity(41, app, 1, "launcher.example")), "clock.example"))
    }

    /**
     * 0.7.3.12 Redmi Note 13R(整机睡):息屏后无障碍这块屏的窗口列表停更,只剩根节点为空的旧窗口(或空表),
     * 设置题 74 个动作被拦 43 个。主屏熄着时改由助手认最上面那一页;亮着、读得到别的包、收银台、助手也读不到时都不走。
     */
    @Test fun asleepStaleListFallsBackToWhatTheHelperSees() {
        val stale = listOf(WindowIdentity(40, app, 0, null))
        val top = "com.android.settings.SubSettings"
        assertEquals("asleep:$top", DispatchWindow.asleepFocus(stale, "xianhuang.mobile", mainScreenOff = true, cashier = false, topActivity = top))
        assertEquals("asleep:$top", DispatchWindow.asleepFocus(emptyList(), "xianhuang.mobile", mainScreenOff = true, cashier = false, topActivity = top))
        // 闲晃自己挂的窗口不算「读得到的应用窗口」
        assertEquals("asleep:$top", DispatchWindow.asleepFocus(stale + WindowIdentity(41, app, 1, "xianhuang.mobile"), "xianhuang.mobile", true, false, top))
        // 主屏亮着:列表是活的,读不到就是读不到
        assertNull(DispatchWindow.asleepFocus(stale, "xianhuang.mobile", mainScreenOff = false, cashier = false, topActivity = top))
        // 读得到包的应用窗口在(任务自己的走 pick;别的 App 的是真被盖住)
        assertNull(DispatchWindow.asleepFocus(stale + WindowIdentity(41, app, 1, "launcher.example"), "xianhuang.mobile", true, false, top))
        // 收银台一类的包不走退路
        assertNull(DispatchWindow.asleepFocus(stale, "xianhuang.mobile", mainScreenOff = true, cashier = true, topActivity = top))
        // 助手也读不到最上面那一页
        assertNull(DispatchWindow.asleepFocus(stale, "xianhuang.mobile", mainScreenOff = true, cashier = false, topActivity = null))
        assertNull(DispatchWindow.asleepFocus(stale, "xianhuang.mobile", mainScreenOff = true, cashier = false, topActivity = " "))
    }

    /** 走退路认出的两个目标:页没换就相等(照常投递),换了页就不等(投递前重验照样停)。 */
    @Test fun asleepTargetStopsWhenThePageChanges() {
        fun target(top: String) = DispatchTarget(930, 5918, "com.android.settings", 0, DispatchWindow.ASLEEP_WINDOW,
            DispatchWindow.asleepFocus(emptyList(), null, true, false, top))
        assertEquals(target("a.Main"), target("a.Main"))
        assertTrue(target("a.Main") != target("a.Sub"))
    }
}
