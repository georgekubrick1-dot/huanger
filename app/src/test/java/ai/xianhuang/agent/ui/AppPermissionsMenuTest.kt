package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ResFileTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 0.7.2.1 用户要求:安全中心 › 应用权限 是二级菜单,三项顺序固定(应用系统授权、以后都允许、应用访问);
 * 设置里的「应用访问」删掉,旧入口(设置 › 应用访问 / 设置 › 应用权限)重定向到 安全中心 › 应用权限,不断;
 * 10 种语言文案齐全;提示词和报错里的路径改成新位置。
 */
class AppPermissionsMenuTest {
    private val src = "src/main/java/ai/xianhuang/agent/ui"
    private val screen get() = File("$src/AppPermissionsScreen.kt").readText()
    private val settings get() = File("$src/SettingsScreen.kt").readText()
    private val main get() = File("$src/MainActivity.kt").readText()
    private val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")

    /**
     * 0.7.2.2 用户要求:应用权限一页铺开,从上到下:「允许晃儿智能授权」总开关(带小字)、应用授权列表入口、应用访问入口;
     * 不再分「应用系统授权 / 以后都允许」子页。应用访问和它的二级页不变。
     */
    @Test fun onePageInFixedOrder() {
        assertEquals(listOf("Menu", "List", "Access"), AppPermPage.entries.map { it.name })
        val main = screen.substringAfter("fun AppPermissionsMain(").substringBefore("\n}\n")
        val order = listOf("R.string.app_perm_smart_title)", "R.string.app_perm_list_title)", "R.string.appaccess_title)", "OtherGrants(").map { main.indexOf(it) }
        assertTrue(order.toString(), order.all { it > 0 } && order == order.sorted())
        assertTrue("R.string.app_perm_smart_sub" in main)
        assertTrue("store.setSmartGrant(" in main)
        for (p in listOf("List", "Access")) assertTrue(p, "onOpen(AppPermPage.$p)" in main)
        assertTrue(screen.contains("AppPermPage.Access -> AppAccessScreen(onBack = toMenu, classifyApps = classifyApps)"))
        assertTrue(screen.contains("AppPermPage.List -> AppGrantListScreen(onBack = toMenu"))
        assertFalse(screen.contains("AppSystemGrantsScreen") || screen.contains("AlwaysAllowedScreen"))
        // 以前选过的「以后都允许」的撤销能力保留
        assertTrue(screen.contains("store.revoke(e.category)") && screen.contains("store::revokeAll"))
        // 列表三类
        val list = screen.substringAfter("fun AppGrantListScreen(").substringBefore("\n}\n")
        for (k in listOf("app_perm_list_granted", "app_perm_list_huanger", "app_perm_list_smart")) assertTrue(k, "R.string.$k" in list)
    }

    @Test fun settingsNoLongerListsAppAccessAndOldEntriesRedirect() {
        val home = settings.substringAfter("fun SettingsContent(").substringBefore("fun AdvancedSettingsContent(")
        assertFalse(home.contains("R.string.appaccess_title"))
        assertFalse(home.contains("onOpenAppAccess"))
        // 运行记录还在
        assertTrue(home.contains("stringResource(R.string.dev_run_log)"))
        // 旧子页重定向到 安全中心 › 应用权限 的对应页
        assertEquals(AppPermPage.Access, appPermRedirect(SettingsPage.AppAccess))
        assertEquals(AppPermPage.Menu, appPermRedirect(SettingsPage.AskFirst))
        assertNull(appPermRedirect(SettingsPage.RunRecords))
        assertTrue(settings.contains("SettingsPage.AppAccess, SettingsPage.AskFirst -> LaunchedEffect(visiblePage)"))
        assertFalse(settings.contains("AppAccessScreen("))
        assertTrue(main.contains("onOpenAppPermissions = openAppPermissions,"))
        assertTrue(main.contains("Route.AppPermissions -> {"))
        assertTrue(main.contains("onOpenAppPermissions = { openAppPermissions(AppPermPage.Menu) }"))
    }

    @Test fun copyInTenLanguages() {
        val keys = listOf("app_perm_title", "app_perm_sub", "app_perm_smart_title", "app_perm_smart_sub", "app_perm_list_title", "app_perm_list_sub",
            "app_perm_list_intro", "app_perm_list_loading", "app_perm_list_empty", "app_perm_list_none", "app_perm_list_granted", "app_perm_list_huanger",
            "app_perm_list_smart", "app_perm_other_label", "app_perm_other_note", "app_perm_by_smart", "appaccess_title", "app_perm_menu_access_sub",
            "askfirst_always_permission")
        folders.forEach { f ->
            val t = ResFileTexts(f, Locale.ROOT).strings
            keys.forEach { k -> assertTrue("$f $k", t[k].orEmpty().isNotBlank()) }
            // 决策卡第二项和总开关同名;不再带权限名占位
            assertEquals(f, t["app_perm_smart_title"], t["askfirst_always_permission"])
            assertFalse(f, t.getValue("askfirst_always_permission").contains("%1"))
        }
        val zh = ResFileTexts("values-zh", Locale.ROOT).strings
        assertEquals("允许晃儿智能授权", zh["app_perm_smart_title"])
        assertEquals("允许晃儿根据App的场景判断进行最小化授权，比如地图、打车、点餐类软件，晃儿给它们授权位置", zh["app_perm_smart_sub"])
        assertEquals("应用授权列表", zh["app_perm_list_title"])
        assertEquals("已授权", zh["app_perm_list_granted"])
        assertEquals("晃儿授权的", zh["app_perm_list_huanger"])
        assertEquals("以后允许智能授权的", zh["app_perm_list_smart"])
        assertEquals("应用访问", zh["appaccess_title"])
    }

    @Test fun pathToAppAccessPointsAtSafetyCenter() {
        folders.forEach { f ->
            val t = ResFileTexts(f, Locale.ROOT).strings
            for (k in listOf("task_app_blocked", "task_app_access_unavailable", "askfirst_detail_app_step")) {
                val title = t.getValue("safety_center_title")
                assertTrue("$f $k: ${t[k]}", title in t.getValue(k))
            }
        }
        val zh = ResFileTexts("values-zh", Locale.ROOT).strings
        assertFalse(zh.getValue("task_app_blocked").contains("设置 › 应用访问"))
        assertTrue(zh.getValue("task_app_blocked").contains("安全中心 › 应用权限 › 应用访问"))
    }
}
