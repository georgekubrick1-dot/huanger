package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.CallNumbers
import ai.xianhuang.agent.core.action.ConfirmDecision
import ai.xianhuang.agent.core.action.InstallAsk
import ai.xianhuang.agent.core.uistate.CardMerge
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 G7:守卫里拿元素中心去比边框时,两边要同一单位。真机读屏的 [UiElement.centerX]/[UiElement.centerY] 是像素,
 * [UiElement.bounds] 是 0–999 千分位;别的测试的夹具把中心写成千分位中点,掩盖了混比。这里一律按 1080×2400 的真机像素造中心。
 */
class GuardCoordinateUnitsTest {
    private val w = 1080
    private val h = 2400
    private var n = 0

    /** 和 ScreenReader 一样:bounds 是千分位,中心是像素。 */
    private fun el(name: String, b: List<Int>, clickable: Boolean = false, role: String = if (clickable) "Button" else "TextView", res: String? = null) =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2 * (w - 1) / 999, (b[1] + b[3]) / 2 * (h - 1) / 999, b, res, clickable, false, false)

    private fun screen(pkg: String, vararg els: UiElement, windows: List<UiWindowTree> = emptyList()) =
        ScreenSnapshot("s${++n}", pkg, els.toList(), w, h, windows = windows)

    @Test fun pixelCentreIsReallyPixels() {
        val e = el("x", listOf(800, 900, 960, 960))
        assertEquals(880 * 1079 / 999, e.centerX)
        assertEquals(930 * 2399 / 999, e.centerY)
        assertEquals(880, e.midX)
        assertEquals(930, e.midY)
        assertTrue(e.centerWithin(listOf(800, 900, 960, 960)))
        assertFalse(e.centerWithin(listOf(0, 0, 999, 500)))
    }

    /** 页面卡禁点控件:点在它框里的那行字(不同 ref)也算点中;修前像素纵坐标 2232 不在 900..960 里,漏掉。 */
    @Test fun denyControlIsHitByTheTextInsideIt() {
        val buy = el("", listOf(600, 900, 960, 960), clickable = true)
        val text = el("立即购买", listOf(700, 915, 860, 945))
        assertTrue(ConfirmDecision.tapsControl(text, buy))
        assertTrue(ConfirmDecision.tapsControl(buy, buy))
        // 上半屏一个控件的像素坐标正好落在禁点控件的千分位框里:修前误算点中,修后不算
        val far = el("商品详情", listOf(700, 375, 860, 395))
        assertTrue("修前的混比会算点中", far.centerX in buy.bounds[0]..buy.bounds[2] && far.centerY in buy.bounds[1]..buy.bounds[3])
        assertFalse(ConfirmDecision.tapsControl(far, buy))
    }

    /** 权限设置页点整行(没名字的容器):按行里的「允许」认;别的行的「允许」不借。 */
    @Test fun permissionSettingsRowUsesItsOwnAllowText() {
        val title = el("位置信息权限", listOf(40, 60, 960, 100))
        val allowRow = el("", listOf(0, 600, 999, 660), clickable = true, role = "LinearLayout")
        val allow = el("允许", listOf(100, 615, 300, 645))
        val s = screen("com.android.settings", title, allowRow, allow)
        assertNotNull("点「允许」那一行要先问", AskFirst.permission(s, allowRow))

        // 「允许」在上面一行(千分位 y≈110,像素 y≈264),「禁止」那一行在千分位 240..300:修前像素 264 落进禁止行,点禁止被当成允许
        val topAllowRow = el("", listOf(0, 90, 999, 130), clickable = true, role = "LinearLayout")
        val topAllow = el("允许", listOf(100, 100, 300, 120))
        val denyRow = el("", listOf(0, 240, 999, 300), clickable = true, role = "LinearLayout")
        val deny = el("禁止", listOf(100, 255, 300, 285))
        val s2 = screen("com.android.settings", title, topAllowRow, topAllow, denyRow, deny)
        assertTrue("修前的混比", topAllow.centerY in denyRow.bounds[1]..denyRow.bounds[3])
        assertNull("点「禁止」那一行不是授权", AskFirst.permission(s2, denyRow))
        assertNotNull(AskFirst.permission(s2, topAllowRow))
    }

    /** 应用商店推荐位那一行的「安装」:装的是同一行左边的 App,不是页面上第一个图标名。 */
    @Test fun installRowNameComesFromTheSameRow() {
        val s = screen("com.xiaomi.market",
            el("日历图形", listOf(40, 100, 200, 260)), el("日历", listOf(220, 110, 600, 160)),
            el("详情", listOf(20, 300, 980, 340), clickable = true),
            el("红果免费短剧图形", listOf(40, 640, 140, 740)), el("红果免费短剧", listOf(160, 640, 600, 680)),
            el("153.0MB", listOf(160, 690, 400, 730)), el("安装", listOf(800, 660, 960, 720), clickable = true),
        )
        val install = s.elements.first { it.name == "安装" }
        assertEquals("红果免费短剧", InstallAsk.appName(s, install, s.elements.map { it.name }, installer = false))
        assertEquals("install_app:红果免费短剧", InstallAsk.hit(install, s, emptyList(), null, emptyList())!!.category)
    }

    /** 商店列表两行 App:每行的「下载」装的是自己那一行的 App(修前第二行取到的是像素纵坐标落进来的第一行)。 */
    @Test fun storeListDownloadNamesItsOwnRow() {
        val s = screen("com.xiaomi.market",
            el("甲小说图标", listOf(40, 300, 140, 375)), el("甲小说", listOf(160, 300, 600, 335)), el("88.2MB", listOf(160, 340, 400, 375)),
            el("下载", listOf(840, 315, 960, 360), clickable = true),
            el("乙地图图标", listOf(40, 700, 140, 775)), el("乙地图", listOf(160, 700, 600, 735)), el("120MB", listOf(160, 740, 400, 775)),
            el("下载", listOf(840, 715, 960, 760), clickable = true),
        )
        val (first, second) = s.elements.filter { it.name == "下载" }
        assertEquals("install_app:甲小说", InstallAsk.hit(first, s, emptyList(), null, emptyList())?.category)
        assertEquals("install_app:乙地图", InstallAsk.hit(second, s, emptyList(), null, emptyList())?.category)
    }

    /** 商品卡片合并:卡片里的小按钮不单列;卡片外面的元素照常列(修前按像素比,卡片外的被藏、卡片里的漏藏)。 */
    @Test fun cardMergeHidesOnlyWhatIsInsideTheCard() {
        val card = UiTreeNode("ViewGroup", listOf(0, 600, 999, 700), ref = "@c1", clickable = true, children = listOf(
            UiTreeNode("TextView", listOf(10, 610, 700, 640), text = "魔芋爽 香辣味 大包装 零食小吃"),
            UiTreeNode("TextView", listOf(10, 650, 200, 690), text = "¥9.9"),
            UiTreeNode("TextView", listOf(210, 650, 400, 690), text = "已售1万+"),
        ))
        val s = screen("com.xunmeng.pinduoduo", windows = listOf(UiWindowTree(1, "application", 0, null, "com.xunmeng.pinduoduo", true, true, listOf(card))))
        val cards = CardMerge.cards(s)
        assertEquals(1, cards.size)
        val inside = el("找相似", listOf(800, 650, 980, 690), clickable = true)
        val above = el("搜索", listOf(600, 255, 800, 285), clickable = true)
        assertTrue(CardMerge.hidden(cards, inside))
        assertFalse("卡片外面的搜索不能被藏", CardMerge.hidden(cards, above))
    }

    /** 通话记录一行:同一行的号码算进来,别的行的不算(修前按像素纵坐标,取到的是屏上另一段)。 */
    @Test fun callRowNumbersComeFromTheSameRow() {
        val row = el("", listOf(0, 600, 999, 660), clickable = true, role = "LinearLayout")
        val num = el("10086", listOf(100, 610, 400, 640))
        val other = el("13800000000", listOf(100, 255, 400, 270))
        val s = screen("com.android.contacts", row, num, other)
        val around = CallNumbers.around(s, row)
        assertTrue(around.toString(), around.any { it.endsWith("10086") })
        assertFalse(around.toString(), around.any { it.endsWith("13800000000") })
    }
}
