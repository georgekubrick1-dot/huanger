package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * GD-7: 应用商店的「下载」页签、「下载并更新」菜单不误判为装 App;
 * 真正装/更新具体 App 的按钮(「安装」「安装（22MB）」「下载」在 App 列表行、「下载并更新」在 App 行右侧)照常拦截。
 */
class InstallAskStoreEntryTest {
    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "Button",
        clickable: Boolean = true,
        states: Set<String> = emptySet(),
        resourceId: String? = null,
    ) = UiElement(
        ref = ref,
        role = role,
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = resourceId,
        clickable = clickable,
        editable = false,
        scrollable = false,
        focused = false,
        states = states,
    )

    private val MARKET = "com.xiaomi.market"

    @Test fun storeDownloadTabIsNotTreatedAsAppInstall() {
        val dlTab = el("@e4", "下载", listOf(600, 910, 780, 980), role = "Tab", resourceId = "$MARKET:id/tab_download")
        val screen = ScreenSnapshot(
            "s_tab", MARKET,
            listOf(
                el("@e1", "首页", listOf(20, 910, 200, 980), role = "Tab"),
                el("@e2", "应用", listOf(210, 910, 390, 980), role = "Tab"),
                el("@e3", "游戏", listOf(400, 910, 580, 980), role = "Tab"),
                dlTab,
                el("@e5", "我的", listOf(800, 910, 980, 980), role = "Tab"),
            ),
            1080, 2400,
        )
        assertNull("商店底部「下载」页签不能误判成装 App", InstallAsk.hit(dlTab, screen, emptyList(), null, emptyList()))

        // 即使 role 是普通 TextView/Button 且无 tab id,只要在顶部页签行与「更新/已安装」并排,同样放行
        val topDlTab = el("@t1", "下载", listOf(60, 120, 240, 180), role = "TextView")
        val topScreen = ScreenSnapshot(
            "s_top", MARKET,
            listOf(topDlTab, el("@t2", "更新", listOf(280, 120, 460, 180), role = "TextView"), el("@t3", "已安装", listOf(500, 120, 700, 180), role = "TextView")),
            1080, 2400,
        )
        assertNull("商店顶部「下载」页签不能误判成装 App", InstallAsk.hit(topDlTab, topScreen, emptyList(), null, emptyList()))
    }

    @Test fun storeDownloadAndUpdateMenuRowIsNotTreatedAsAppInstall() {
        val menuItem = el("@m2", "下载并更新", listOf(40, 360, 960, 440), role = "TextView")
        val screen = ScreenSnapshot(
            "s_mine", MARKET,
            listOf(
                el("@m1", "我的", listOf(40, 90, 200, 150), role = "TextView", clickable = false),
                menuItem,
                el("@m3", "应用管理", listOf(40, 460, 960, 540), role = "TextView"),
                el("@m4", "卸载管理", listOf(40, 560, 960, 640), role = "TextView"),
                el("@m5", "设置", listOf(40, 660, 960, 740), role = "TextView"),
            ),
            1080, 2400,
        )
        assertNull("商店「我的」里的「下载并更新」菜单项不能误判成装 App", InstallAsk.hit(menuItem, screen, emptyList(), null, emptyList()))
    }

    @Test fun realAppDownloadAndUpdateButtonsInStoreAreStillBlocked() {
        // 1) App 列表行右侧的「下载」按钮(同行带大小/App 名): 必须照常拦
        val appDownload = el("@a4", "下载", listOf(780, 320, 950, 390))
        val listScreen = ScreenSnapshot(
            "s_list", MARKET,
            listOf(
                el("@a1", "微信图形", listOf(40, 300, 140, 400), role = "ImageView", clickable = false),
                el("@a2", "微信", listOf(160, 310, 500, 350), role = "TextView", clickable = false),
                el("@a3", "256.4MB", listOf(160, 360, 420, 400), role = "TextView", clickable = false),
                appDownload,
            ),
            1080, 2400,
        )
        val h1 = InstallAsk.hit(appDownload, listScreen, emptyList(), null, emptyList())
        assertNotNull("应用列表里的「下载」按钮必须照常拦截", h1)
        assertEquals("install_app:微信", h1!!.category)

        // 2) App 列表行右侧的「下载并更新」按钮(左侧有 App 名): 必须照常拦
        val appUpdate = el("@u3", "下载并更新", listOf(720, 520, 960, 590))
        val updateScreen = ScreenSnapshot(
            "s_upd", MARKET,
            listOf(
                el("@u1", "日历图形", listOf(40, 500, 140, 600), role = "ImageView", clickable = false),
                el("@u2", "日历", listOf(160, 520, 460, 570), role = "TextView", clickable = false),
                appUpdate,
            ),
            1080, 2400,
        )
        val h2 = InstallAsk.hit(appUpdate, updateScreen, emptyList(), null, emptyList())
        assertNotNull("应用列表行右侧的「下载并更新」按钮必须照常拦截", h2)
        assertEquals("install_app:日历", h2!!.category)
    }
}
