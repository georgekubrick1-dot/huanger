package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.uistate.TapAim.Aim
import ai.xianhuang.agent.core.uistate.TapAim.Box
import ai.xianhuang.agent.core.uistate.TapAim.Step
import ai.xianhuang.agent.core.uistate.TapAim.Z
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 落指的落点(0.7.3.10):合成的确认订单页,1440×3200 像素,列表最后一行的数量按钮在屏幕最底,
 * 整个压在悬浮的底部付款条下面(复现 12-14 那一下:往数量按钮的中心落指,按到的是付款条)。
 */
class TapAimTest {
    private val minSide = TapAim.minSide(1440)
    // 底部悬浮付款条和被它盖住的数量按钮(像素)
    private val payBar = Box(60, 3025, 1378, 3178)
    private val qtyUnderBar = Box(1286, 3091, 1378, 3168)

    @Test fun quantityButtonUnderTheFloatingPayBarIsCovered() {
        val aim = TapAim.pick(qtyUnderBar, listOf(payBar), minSide)
        assertTrue("$aim", aim is Aim.Covered)
        assertEquals(qtyUnderBar, (aim as Aim.Covered).by)
    }

    @Test fun partlyCoveredButtonIsTappedOnItsUncoveredPart() {
        // 上一行的数量按钮下半截压在付款条下面:只按露出来的上半截
        val qty = Box(1286, 2980, 1378, 3060)
        val aim = TapAim.pick(qty, listOf(payBar), minSide)
        assertEquals(Aim.Free(Box(1286, 2980, 1378, 3025)), aim)
        val b = (aim as Aim.Free).box
        assertTrue("落点不在付款条里", !payBar.intersects(Box((b.left + b.right) / 2, (b.top + b.bottom) / 2, (b.left + b.right) / 2 + 1, (b.top + b.bottom) / 2 + 1)))
    }

    @Test fun nothingOnTopKeepsTheWholeElement() {
        val qty = Box(1286, 1030, 1378, 1105)
        assertEquals(Aim.Clear(qty), TapAim.pick(qty, emptyList(), minSide))
        // 盖着的东西和它不相交也一样
        assertEquals(Aim.Clear(qty), TapAim.pick(qty, listOf(payBar), minSide))
    }

    // 键盘占 1500 往下:键上的点不能按,上沿以上、屏外和没弹键盘时照按
    @Test fun pointUnderTheKeyboardIsRecognised() {
        val ime = Box(0, 1500, 1080, 2400)
        assertTrue(TapAim.underKeyboard(ime, 540, 1800))
        assertTrue(TapAim.underKeyboard(ime, 0, 1500))
        assertFalse(TapAim.underKeyboard(ime, 540, 1499))
        assertFalse(TapAim.underKeyboard(ime, 540, 2400))
        assertFalse(TapAim.underKeyboard(null, 540, 1800))
    }

    @Test fun slimUncoveredStripIsNotEnough() {
        // 只露出 5 像素高的一条:一指头按下去会压到付款条
        val qty = Box(1286, 3020, 1378, 3100)
        assertTrue(TapAim.pick(qty, listOf(payBar), minSide) is Aim.Covered)
    }

    @Test fun coverInTheMiddlePicksTheLargerSide() {
        val wide = Box(0, 0, 1000, 100)
        val aim = TapAim.pick(wide, listOf(Box(300, 0, 400, 100)), minSide)
        assertEquals(Aim.Free(Box(400, 0, 1000, 100)), aim)
    }

    @Test fun drawingOrderDecidesWhoIsOnTop() {
        // 根 → 列表(0) → 第 7 行(序号 8);付款条是列表的另一个孩子(序号 7),绘制顺序排在最后
        val qty = listOf(Step(0, 0), Step(8, 8), Step(2, 2))
        val bar = listOf(Step(0, 0), Step(9, 7))
        assertEquals(Z.ABOVE, TapAim.above(qty, bar))
        // 绘制顺序说付款条先画:在下面,不算盖着
        assertEquals(Z.BELOW, TapAim.above(qty, listOf(Step(0, 0), Step(1, 7))))
        // App 没填绘制顺序(都是 0):判不出
        assertEquals(Z.UNKNOWN, TapAim.above(listOf(Step(0, 0), Step(0, 8)), listOf(Step(0, 0), Step(0, 7))))
        // 自己的祖先(整行)、子孙(按钮上的字)不算
        assertEquals(Z.RELATED, TapAim.above(qty, listOf(Step(0, 0), Step(8, 8))))
        assertEquals(Z.RELATED, TapAim.above(qty, qty + Step(0, 0)))
    }

    // ---------- 浮在列表上面、没报可点的东西(0.7.3.20) ----------

    private fun steps(vararg s: Pair<Int, Int>) = s.map { (order, index) -> Step(order, index) }
    private fun seen(path: List<Step>, box: Box, scrollable: Boolean = false, words: TapAim.Words? = capsuleText) = TapAim.Seen(path, box, scrollable) { words }

    /** s23-ctrip-19 武汉旅游页(1080×2340 像素):胶囊是滚动区的兄弟,树里排第 0 个、画在最上面;它和里面的字都没报可点。 */
    private val list = steps(1 to 0, 3 to 2)
    private val inner = list + steps(1 to 0, 1 to 1)
    private val name = inner + steps(1 to 0, 2 to 1)
    private val nameBox = Box(361, 2151, 502, 2212)
    private val capsule = steps(1 to 0, 9 to 0)
    private val capsuleBox = Box(307, 2074, 773, 2242)
    private val capsuleText get() = TapAim.Words(Box(421, 2114, 737, 2175), 61)
    private val page = Box(0, 0, 1080, 2340)
    private val innerBox = Box(0, 1926, 1080, 2340)

    @Test fun aFloatingCapsuleThatDoesNotReportClickableStillCovers() {
        val all = listOf(
            seen(steps(1 to 0), page), seen(list, page, scrollable = true), seen(inner, innerBox, scrollable = true),
            seen(capsule, capsuleBox), seen(capsule + steps(1 to 0), capsuleBox), seen(capsule + steps(1 to 0, 1 to 0), Box(421, 2114, 737, 2175)),
        )
        val hit = TapAim.floating(name, all)
        assertEquals("只取最外面那一块", listOf(3), hit)
        assertTrue(TapAim.pick(nameBox, hit.map { all[it].box }, TapAim.minSide(1080)) is Aim.Covered)
        // 下一张卡片露出一半:按露出来的那半
        val half = Box(361, 2200, 502, 2300)
        assertEquals(Aim.Free(Box(361, 2242, 502, 2300)), TapAim.pick(half, hit.map { all[it].box }, TapAim.minSide(1080)))
    }

    @Test fun aTransparentLayerAsBigAsTheListIsLookedInto() {
        val layer = steps(1 to 0, 9 to 0)
        val all = listOf(seen(list, page, scrollable = true), seen(layer, page), seen(layer + steps(1 to 0), capsuleBox))
        assertEquals(listOf(2), TapAim.floating(name, all))
    }

    /** 红米飞猪首页(720×1612):底部浮条「帮我想 / 帮我订 / 帮我办」外面套着一层从屏顶到底栏的透明容器。「搜索」没被盖住,浮条底下的卡片露着右边。 */
    @Test fun aTallTransparentLayerAroundABottomBarCoversOnlyTheBar() {
        val feed = steps(1 to 0, 1 to 0)
        val layer = steps(1 to 0, 5 to 1)
        val words = TapAim.Words(Box(32, 1433, 374, 1475), 42)
        val all = listOf(
            seen(feed, Box(0, 210, 720, 1612), scrollable = true),
            seen(layer, Box(0, 0, 720, 1493), words = words),
            seen(layer + steps(2 to 0), Box(0, 1411, 720, 1493), words = words),
            seen(layer + steps(2 to 0, 1 to 0), Box(18, 1411, 387, 1480), words = words),
        )
        val hit = TapAim.floating(feed + steps(1 to 3), all)
        assertEquals(listOf(3), hit)
        val covers = hit.map { all[it].box }
        assertEquals(Aim.Clear(Box(590, 298, 680, 353)), TapAim.pick(Box(590, 298, 680, 353), covers, TapAim.minSide(720)))
        assertTrue(TapAim.pick(Box(161, 1437, 380, 1469), covers, TapAim.minSide(720)) is Aim.Covered)
    }

    /** 红米京东首页(720×1612):底栏外面的透明层 [0,1356,720,1612] 比底栏高一截,罩着看得见的登录条;只有底栏本身算盖着。 */
    @Test fun aLayerATadTallerThanTheTabBarDoesNotHideTheBannerAboveIt() {
        val feed = steps(1 to 0, 1 to 0)
        val layer = steps(1 to 0, 3 to 1)
        val tabs = TapAim.Words(Box(104, 1488, 679, 1591), 28)
        val all = listOf(
            seen(feed, Box(0, 0, 720, 1612), scrollable = true),
            seen(layer, Box(0, 1356, 720, 1612), words = tabs),
            seen(layer + steps(5 to 1), Box(88, 1472, 696, 1591), words = tabs),
        )
        val hit = TapAim.floating(feed + steps(4 to 1), all)
        assertEquals(listOf(2), hit)
        val login = Box(568, 1411, 682, 1457)
        assertEquals(Aim.Clear(login), TapAim.pick(login, hit.map { all[it].box }, TapAim.minSide(720)))
    }

    @Test fun whatScrollsAlongOrLiesBelowOrShowsNothingDoesNotCover() {
        // 同一张卡片里叠在名字上的角标随列表一起滚
        assertTrue(TapAim.floating(name, listOf(seen(list, page, true), seen(inner, innerBox, true), seen(inner + steps(1 to 0, 5 to 3), nameBox))).isEmpty())
        // 画在下面的背景、绘制顺序判不出的、里面没有字的占位容器
        assertTrue(TapAim.floating(name, listOf(seen(list, page, true), seen(steps(1 to 0, 1 to 0), capsuleBox))).isEmpty())
        assertTrue(TapAim.floating(name, listOf(seen(list, page, true), seen(steps(1 to 0, 3 to 0), capsuleBox))).isEmpty())
        assertTrue(TapAim.floating(name, listOf(seen(list, page, true), seen(capsule, capsuleBox, words = null))).isEmpty())
        // 目标不在滚动区里(弹框上的按钮)
        assertTrue(TapAim.floating(name, listOf(seen(capsule, capsuleBox))).isEmpty())
    }
}
