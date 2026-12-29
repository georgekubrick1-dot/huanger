package ai.xianhuang.agent.settings

import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_HIGH
import android.app.NotificationManager.IMPORTANCE_LOW
import android.app.NotificationManager.IMPORTANCE_NONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 0.7.3.8 用户(小米 HyperOS):「每次进系统设置都要高亮显示引导要点击的选项」;回归 N1(荣耀)、N2(三星 One UI 8)。
 * 这里测选择逻辑:缺哪一项 → 跳哪一页 → 那一页上框哪一行、换页时框怎么办。
 *
 * 固件(测试资源 settings-spot 目录下的 xml)是真机上的节点树(uiautomator 格式):
 * - `honor-*`、`s23-*-a11y`、`s23-exact-alarm` 等是闲晃自己的无障碍服务读到的(荣耀上不跑 uiautomator);
 *   有的系统不把授权开关那一行交给无障碍服务,树里没有这一行(ADR 0065);
 * - `s23-channel.xml`、`mi-exact-alarm.xml` 是回归时 uiautomator 抓的(看得到开关那一行)。
 * - `mi-*-ocr.txt` 是 13r 上闲晃截这一页的窗口、本机认字的结果(这两页整页不交给无障碍,回归 N9),认错的字照原样留着。
 * 都只有设置页自己的内容,没有个人信息。
 */
class SettingsSpotTest {
    private val honorHeight = 2664
    private val s23Height = 2340
    private val miHeight = 2460

    private fun tree(name: String): SpotNode {
        val stream = requireNotNull(javaClass.classLoader!!.getResourceAsStream("settings-spot/$name.xml")) { name }
        val root = stream.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }.documentElement
        val top = root.childNodes.let { list -> (0 until list.length).map(list::item).filterIsInstance<Element>().single { it.tagName == "node" } }
        return node(top)
    }

    private fun node(e: Element): SpotNode {
        val b = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""").find(e.getAttribute("bounds"))!!.groupValues.drop(1).map(String::toInt)
        val kids = (0 until e.childNodes.length).map(e.childNodes::item).filterIsInstance<Element>().filter { it.tagName == "node" }.map(::node)
        return SpotNode(
            text = e.getAttribute("text").ifEmpty { null },
            desc = e.getAttribute("content-desc").ifEmpty { null },
            cls = e.getAttribute("class"),
            id = e.getAttribute("resource-id").ifEmpty { null },
            bounds = SpotRect(b[0], b[1], b[2], b[3]),
            clickable = e.getAttribute("clickable") == "true",
            checkable = e.getAttribute("checkable") == "true",
            checked = e.getAttribute("checked") == "true",
            visible = e.getAttribute("visible-to-user") != "false",
            children = kids,
        )
    }

    private fun find(name: String, height: Int, spot: SettingsSpot, home: Boolean = true, viewBottom: Int = height, allOff: Boolean = false): SpotFind {
        val t = tree(name).let { if (allOff) off(it) else it }
        return SpotMatch.find(SpotRows.page(t, height), spot, 0, viewBottom, home)
    }

    /** 把页上的开关、单选都拨成关着(uiautomator 抓的那两页抓的时候开关是开着的)。 */
    private fun off(n: SpotNode): SpotNode = n.copy(checked = false, children = n.children.map(::off))

    private fun frame(found: SpotFind): SpotFind.Frame {
        assertTrue("应画框,实际 $found", found is SpotFind.Frame)
        return found as SpotFind.Frame
    }

    private fun SpotFind.Frame.bounds() = SpotRect(row.left, row.top, row.right, row.bottom)

    // —— 荣耀(N1) ——

    /** 「闹钟和提醒」页:开关那一行没交给无障碍,列表里空着一行;框那一行(不是页头的应用名)。 */
    @Test fun honorExactAlarmFramesTheHiddenSwitchRow() {
        val f = frame(find("honor-exact-alarm", honorHeight, SettingsSpots.exactAlarm("闲晃0738")))
        assertEquals("hidden", f.how)
        assertEquals(SpotRect(0, 610, 1200, 766), f.bounds())
    }

    /** 频道页:「横幅通知」勾选框在一张卡片里和「锁屏通知」(已勾)并排;框「横幅通知」那一整列,不当成「已经开着」。 */
    @Test fun honorChannelFramesTheBannerColumn() {
        val f = frame(find("honor-channel", honorHeight, SettingsSpots.channel(HeadsUpSwitch.HuaweiHonor, IMPORTANCE_DEFAULT)))
        assertEquals("横幅通知", f.row.text)
        assertEquals(SpotRect(600, 1280, 1122, 2000), f.bounds())
    }

    @Test fun honorAppNotificationsFramesTheMainSwitch() {
        assertEquals("显示通知", frame(find("honor-app-notifications", honorHeight, SettingsSpots.appNotifications("闲晃0738"))).row.text)
    }

    @Test fun honorUnknownSourcesFramesTheHiddenSwitchRow() {
        val f = frame(find("honor-unknown-sources", honorHeight, SettingsSpots.unknownSources))
        assertEquals("hidden", f.how)
        assertTrue(f.row.top >= 500)
    }

    // —— 三星 One UI 8(N2) ——

    /** 「闹钟和提醒」页:开关那一行叫「允许权限」且没交给无障碍;框空出的那一行,不框页头「闲晃0738 / 版本0.7.3.8」。 */
    @Test fun samsungExactAlarmFramesTheRowNotTheHeader() {
        val f = frame(find("s23-exact-alarm", s23Height, SettingsSpots.exactAlarm("闲晃0738")))
        assertEquals(SpotRect(30, 516, 1050, 684), f.bounds())
    }

    /**
     * 频道页(uiautomator 看得到开关;抓的时候开着,这里拨成关着):框「显示为弹出窗口」;
     * 旧叫法表里没有这个名字时,靠「共有的字」(弹出)也认得出。
     */
    @Test fun samsungChannelFramesShowAsPopUp() {
        val f = frame(find("s23-channel", s23Height, SettingsSpots.channel(HeadsUpSwitch.Samsung, IMPORTANCE_DEFAULT), allOff = true))
        assertEquals("显示为弹出窗口", f.row.text)
        val oldNames = SettingsSpot(listOf("弹出式通知", "Show as pop-up", "悬浮通知", "横幅通知", "在屏幕上弹出"))
        val g = frame(find("s23-channel", s23Height, oldNames, allOff = true))
        assertEquals("显示为弹出窗口", g.row.text)
        assertEquals("shared", g.how)
    }

    /** 同一页在闲晃的无障碍服务眼里:开关那几行都没交出来、空着两行,认不出是哪一行:不画(不去框「提醒」「声音」)。 */
    @Test fun samsungChannelWithHiddenSwitchesDrawsNothing() {
        assertEquals(SpotFind.Nothing, find("s23-channel-a11y", s23Height, SettingsSpots.channel(HeadsUpSwitch.Samsung, IMPORTANCE_DEFAULT)))
    }

    /** 频道被关(此类别的通知被阻止):框页首的「允许通知」。 */
    @Test fun samsungBlockedChannelFramesItsMainSwitch() {
        assertEquals("允许通知", frame(find("s23-channel-blocked", s23Height, SettingsSpots.channel(HeadsUpSwitch.Samsung, IMPORTANCE_NONE))).row.text)
    }

    @Test fun samsungAppNotificationsFramesTheMainSwitch() {
        assertEquals("允许通知", frame(find("s23-app-notifications", s23Height, SettingsSpots.appNotifications("闲晃0738"))).row.text)
    }

    // —— 小米(回归第 6 行的 uiautomator 树) ——

    @Test fun xiaomiExactAlarmFramesTheOnlySwitch() {
        assertEquals("允许设置闹钟和提醒", frame(find("mi-exact-alarm", miHeight, SettingsSpots.exactAlarm("闲晃"), allOff = true)).row.text)
    }

    /** 已经开着(这两页抓的时候就开着):不画(画了会让人以为要去关),也不往后指别的。 */
    @Test fun aSwitchAlreadyOnIsNotPointedAt() {
        assertEquals(SpotFind.AlreadyOn, find("mi-exact-alarm", miHeight, SettingsSpots.exactAlarm("闲晃")))
        assertEquals(SpotFind.AlreadyOn, find("s23-channel", s23Height, SettingsSpots.channel(HeadsUpSwitch.Samsung, IMPORTANCE_DEFAULT)))
    }

    // —— 一页一页领过去 ——

    /** 麦克风:应用信息页框「权限」那一行(两台都是);权限页整页不交给无障碍(三星只给一个空的根),不画。 */
    @Test fun microphonePathLeadsToPermissionsThenStopsWhereItCannotSee() {
        assertEquals("权限", frame(find("honor-app-info", honorHeight, SettingsSpots.microphone)).row.text)
        assertEquals("权限", frame(find("s23-app-info", s23Height, SettingsSpots.microphone)).row.text)
        assertEquals(SpotFind.Nothing, find("s23-permissions", s23Height, SettingsSpots.microphone, home = false))
    }

    /** 那一行在树里、不在这一页看得到的范围里:提示往下滑,不替用户滑。 */
    @Test fun aRowBelowTheFoldAsksToScrollDown() {
        val found = find("honor-app-info", honorHeight, SettingsSpots.microphone, viewBottom = 900)
        assertTrue("应提示往下滑,实际 $found", found is SpotFind.Scroll && found.down && found.row.text == "权限")
    }

    // —— 宁可不画,也不画错 ——

    /**
     * 只在跳过去的那一页按位置认(只有一个开关、页首总开关)、按「共有的字」认:用户自己点进的别的页上
     * 「闹钟和提醒」的框不会落到「允许通知」上(以前两个字「允许」就认了)。
     */
    @Test fun otherPagesAreNotGuessedFrom() {
        assertEquals(SpotFind.Nothing, find("s23-app-notifications", s23Height, SettingsSpots.exactAlarm("闲晃0738"), home = false))
        assertEquals(SpotFind.Nothing, find("honor-app-info", honorHeight, SettingsSpots.exactAlarm("闲晃0738"), home = false))
        assertEquals(SpotFind.Nothing, find("s23-exact-alarm", s23Height, SettingsSpots.exactAlarm("闲晃0738"), home = false))
    }

    /** 空着的那一行只在「这一页本该只有一个开关、树里一个开关都没有、恰好空着一行」时才认。 */
    @Test fun aGapIsOnlyTrustedForASingleSwitchPage() {
        assertEquals(SpotFind.Nothing, find("s23-exact-alarm", s23Height, SettingsSpots.channel(HeadsUpSwitch.Samsung, IMPORTANCE_DEFAULT)))
        assertEquals(SpotFind.Nothing, find("honor-exact-alarm", honorHeight, SettingsSpots.usbDebugging))
    }

    @Test fun nothingIsDrawnWhenTheRowIsNotThere() {
        val spot = SettingsSpots.exactAlarm("闲晃")
        // 只是包含那几个字的说明文字、标题不算
        assertEquals(SpotFind.Nothing, SpotMatch.find(SpotPage(listOf(SpotRow("允许设置闹钟和提醒后，应用可以准时提醒你", 0, 400, 1080, 550, true))), spot, 0, 2400, home = false))
        assertEquals(SpotFind.Nothing, SpotMatch.find(SpotPage(emptyList()), SettingsSpots.usbDebugging, 0, 2400, home = true))
    }

    // —— 换页、滚动时的框(N1:进权限页后旧框留在原处) ——

    private val row = SpotRow("权限", 0, 1007, 1200, 1163, true)
    private val framed = SpotFind.Frame(row, "via")

    @Test fun aFrameIsDrawnOnlyAfterTwoMatchingReads() {
        val t = SpotTracker()
        t.read(1, SpotFind.Frame(row.copy(left = 580, right = 1780), "via")) // 页面滑进来时的位置
        assertNull(t.shown)
        t.read(1, framed)
        assertNull(t.shown)
        t.read(1, framed)
        assertEquals(SpotShown(1, framed), t.shown)
    }

    @Test fun anotherPageTakesTheOldFrameDownAtOnce() {
        val t = SpotTracker()
        t.read(1, framed); t.read(1, framed)
        t.read(2, SpotFind.Nothing)
        assertNull(t.shown)
        // 新页上认出来的也要再读一次才画,不会马上把上一页的位置画到新页上
        t.read(1, framed); t.read(1, framed)
        t.read(2, framed)
        assertNull(t.shown)
    }

    @Test fun scrollingOrLeavingTakesTheFrameDown() {
        val t = SpotTracker()
        t.read(1, framed); t.read(1, framed)
        t.moved(scrolled = true)
        assertNull(t.shown)
        t.read(1, framed)
        assertNull(t.shown) // 滚过以后要重新核对
        t.read(1, framed)
        assertEquals(SpotShown(1, framed), t.shown)
        t.away()
        assertNull(t.shown)
        // 页面自己发的窗口事件(没真的动):先撤,读到一样的马上画回来;还没核对的也不打断
        val u = SpotTracker()
        u.read(1, framed)
        u.moved(scrolled = false)
        u.read(1, framed)
        assertEquals(SpotShown(1, framed), u.shown)
        u.moved(scrolled = false)
        assertNull(u.shown)
        u.read(1, framed)
        assertEquals(SpotShown(1, framed), u.shown)
    }

    /**
     * 三星授权页打开半秒左右就整页不让读(之前还发一次窗口事件,框先撤了):还是那一页就画回核对过的框;
     * 授权给了就收;滚动过、换成别的读不到的页就不画。
     */
    @Test fun anUnreadablePageKeepsOnlyAConfirmedFrame() {
        val t = SpotTracker()
        t.read(1, framed); t.read(1, framed)
        t.moved(scrolled = false)
        t.unreadable(1, granted = false)
        assertEquals(SpotShown(1, framed), t.shown)
        t.unreadable(1, granted = true)
        assertNull(t.shown)

        val s = SpotTracker()
        s.read(1, framed); s.read(1, framed)
        s.moved(scrolled = true)
        s.unreadable(1, granted = false)
        assertNull(s.shown)

        val u = SpotTracker()
        u.read(1, framed) // 还没核对过
        u.unreadable(1, granted = false)
        assertNull(u.shown)

        val v = SpotTracker()
        v.read(1, framed); v.read(1, framed)
        v.unreadable(2, granted = false)
        assertNull(v.shown)
    }

    @Test fun theFirstSettingsWindowIsHome() {
        val t = SpotTracker()
        assertTrue(t.isHome(7))
        assertTrue(!t.isHome(8))
        assertTrue(t.isHome(7))
    }

    // —— 每一步去哪一页、找哪一项 ——

    @Test fun eachHeadsUpStepPointsAtItsOwnSwitch() {
        assertNull(SettingsSpots.headsUp(HeadsUpStep.RequestPermission, HeadsUpSwitch.Xiaomi, IMPORTANCE_HIGH, "闲晃"))
        val app = SettingsSpots.headsUp(HeadsUpStep.OpenAppNotifications, HeadsUpSwitch.Xiaomi, IMPORTANCE_HIGH, "闲晃")!!
        assertEquals("允许通知", app.labels.first())
        assertEquals("block", app.key)
        assertEquals(SpotGrant.Notifications, app.grant)
        val alarm = SettingsSpots.headsUp(HeadsUpStep.OpenExactAlarm, HeadsUpSwitch.Xiaomi, IMPORTANCE_HIGH, "闲晃")!!
        assertEquals("允许设置闹钟和提醒", alarm.labels.first())
        assertEquals(SpotPageShape.Single, alarm.shape)
        assertEquals(SpotGrant.ExactAlarm, alarm.grant)
        // 频道被关:点频道开关;调低了:点本机品牌叫法的会弹出开关
        assertEquals("允许通知", SettingsSpots.headsUp(HeadsUpStep.OpenChannel, HeadsUpSwitch.Xiaomi, IMPORTANCE_NONE, "闲晃")!!.labels.first())
        val low = SettingsSpots.headsUp(HeadsUpStep.OpenChannel, HeadsUpSwitch.Xiaomi, IMPORTANCE_LOW, "闲晃")!!
        assertEquals("悬浮通知", low.labels.first())
        assertEquals("high_importance", low.key)
        assertEquals("横幅通知", SettingsSpots.headsUp(HeadsUpStep.OpenBrandSwitch, HeadsUpSwitch.HuaweiHonor, IMPORTANCE_HIGH, "闲晃")!!.labels.first())
        assertEquals("显示为弹出窗口", SettingsSpots.headsUp(HeadsUpStep.OpenChannel, HeadsUpSwitch.Samsung, IMPORTANCE_LOW, "闲晃")!!.labels.first())
        assertEquals("在屏幕上弹出", SettingsSpots.headsUp(HeadsUpStep.OpenChannel, HeadsUpSwitch.Other, IMPORTANCE_LOW, "闲晃")!!.labels.first())
    }

    private fun rows(vararg r: SpotRow) = SpotPage(r.toList())
    private fun r(text: String, top: Int, checked: Boolean? = null) = SpotRow(text, 0, top, 1080, top + 150, true, checked)
    private fun pick(page: SpotPage, spot: SettingsSpot, home: Boolean = false) =
        (SpotMatch.find(page, spot, 0, 2400, home) as? SpotFind.Frame)?.row

    /** 空白、引号、书名号不影响认:「USB调试」「所有「闲晃」通知」。同名几行取最上面的。 */
    @Test fun labelsMatchAcrossSpacingAndQuotes() {
        assertEquals(300, pick(rows(r("USB调试", 300, false)), SettingsSpots.usbDebugging)!!.top)
        assertEquals(200, pick(rows(r("所有「闲晃」通知", 200, false)), SettingsSpots.appNotifications("闲晃"))!!.top)
        assertEquals(200, pick(rows(r("All 闲晃 notifications", 200, false)), SettingsSpots.appNotifications("闲晃"))!!.top)
        assertEquals(400, pick(rows(r("悬浮通知", 900, false), r("悬浮通知", 400, false)), SettingsSpots.brandSwitch(HeadsUpSwitch.Xiaomi))!!.top)
    }

    /** 小米:我的设备 → 全部参数与信息 → OS版本;原生:关于手机里直接是版本号。不是开关,只认整句。 */
    @Test fun aboutPhoneLeadsStepByStep() {
        val about = SettingsSpots.aboutPhone
        assertEquals("全部参数与信息", pick(rows(r("我的设备", 100), r("全部参数与信息", 900)), about)!!.text)
        assertEquals("OS版本", pick(rows(r("型号", 300), r("OS版本", 600)), about)!!.text)
        assertEquals("版本号", pick(rows(r("Android 版本", 300), r("版本号", 900)), about)!!.text)
    }

    /** 不是开关的(无线调试那一行开着也还要点进去配对)不按开关处理:开着也照样指。 */
    @Test fun wirelessDebuggingRowIsPointedAtEvenWhenOn() {
        assertEquals("无线调试", pick(rows(r("无线调试", 700, true)), SettingsSpots.wirelessDebugging)!!.text)
    }

    // —— 整页读不到节点树:截图认字(小米 HyperOS,回归 N9) ——

    private fun ocr(name: String): List<SpotLine> {
        val stream = requireNotNull(javaClass.classLoader!!.getResourceAsStream("settings-spot/$name.txt")) { name }
        return stream.bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
            val (text, box) = line.split('\t')
            val b = box.split(',').map(String::toInt)
            SpotLine(text, b[0], b[1], b[2], b[3])
        }
    }

    private fun ocrFrame(name: String, spot: SettingsSpot) = frame(SpotOcr.find(ocr(name), spot, 0, 1080))

    /** 「闹钟和提醒」页:认成了「允许设置闹钟和提」(少一个字)也认得出;框住开关那一整行,不框页头「闹钟和提醒」、不框下面的说明。 */
    @Test fun ocrFramesTheAlarmRowDespiteMisreadChars() {
        val f = ocrFrame("mi-exact-alarm-ocr", SettingsSpots.exactAlarm("闲晃0738"))
        assertEquals("ocr", f.how)
        assertEquals("允许设置闹钟和提醒", f.row.text)
        // uiautomator 读到的那一行是 [33,443][1047,598]
        assertTrue(f.bounds().toString(), f.row.top in 430..455 && f.row.bottom in 585..610)
        assertEquals(0, f.row.left)
        assertEquals(1080, f.row.right)
    }

    /** 应用通知页:「允许逼知」(错一个字)就是总开关那一行;页头的应用名、焦点通知、锁屏通知都不算。 */
    @Test fun ocrFramesTheMainNotificationSwitch() {
        val f = ocrFrame("mi-app-notifications-ocr", SettingsSpots.appNotifications("闲晃0738"))
        assertEquals("允许通知", f.row.text)
        assertTrue(f.bounds().toString(), f.row.top in 430..455 && f.row.bottom in 585..610)
    }

    /** 「去看看」:悬浮通知那一行连同下面的说明一起框,上下不压到桌面角标、锁屏通知。 */
    @Test fun ocrFramesTheBrandSwitchWithItsSummary() {
        val lines = ocr("mi-app-notifications-ocr")
        val f = ocrFrame("mi-app-notifications-ocr", SettingsSpots.brandSwitch(HeadsUpSwitch.Xiaomi))
        assertEquals("悬浮通知", f.row.text)
        val summary = lines.single { it.text == "允许在屏幕上方弹出通知" }
        val above = lines.single { it.text == "允许在桌面应用图标上增加数字红点标识" }
        val below = lines.single { it.text == "|锁屏通知" }
        assertTrue(f.bounds().toString(), f.row.bottom > summary.bottom && f.row.top > above.bottom && f.row.bottom < below.top)
    }

    /** 页头写着应用名(三星、荣耀的授权页;小米应用通知页的大字页头):不认,宁可不画。 */
    @Test fun ocrNeverFramesTheHeader() {
        // 三星「闹钟和提醒」页:开关那一行叫「允许权限」,页头是应用名和版本(字和各行标题差不多大)
        val s23 = listOf(
            SpotLine("闹钟和提醒", 180, 160, 480, 240), SpotLine("闲晃0738", 216, 345, 432, 410),
            SpotLine("版本0.7.3.8", 216, 420, 600, 468), SpotLine("允许权限", 84, 560, 330, 620),
            SpotLine("选择可以设置闹钟和预定操作的应用程序。", 84, 740, 996, 790),
        )
        assertEquals(SpotFind.Nothing, SpotOcr.find(s23, SettingsSpots.exactAlarm("闲晃0738"), 0, 1080))
        // 小米应用通知页的大字页头「闲晃0738」
        assertEquals(SpotFind.Nothing, SpotOcr.find(ocr("mi-app-notifications-ocr"), SettingsSpot(listOf("闲晃0738"), kind = SpotKind.Row), 0, 1080))
    }

    /** 每四个字容一个错;两三个字的叫法一字不差;错得一样少的不止一行就不认。 */
    @Test fun ocrToleranceStaysNarrow() {
        assertEquals(1, SpotOcr.distance(SpotOcr.clean("|允许逼知"), SpotOcr.clean("允许通知")))
        val brand = SettingsSpots.brandSwitch(HeadsUpSwitch.Xiaomi)
        // 「锁屏通知」「焦点通知」和「悬浮通知」差两个字:不认
        assertEquals(SpotFind.Nothing, SpotOcr.find(listOf(SpotLine("锁屏通知", 80, 500, 260, 545), SpotLine("焦点通知", 80, 700, 260, 745)), brand, 0, 1080))
        // 两个字的叫法错一个字不认
        assertEquals(SpotFind.Nothing, SpotOcr.find(listOf(SpotLine("发生", 80, 500, 160, 545)), SettingsSpot(listOf("发声")), 0, 1080))
        // 两行都错一个字:分不出是哪一行,不认
        assertEquals(SpotFind.Nothing, SpotOcr.find(listOf(SpotLine("悬浮逼知", 80, 500, 260, 545), SpotLine("悬淳通知", 80, 900, 260, 945)), brand, 0, 1080))
        // 两套识别模型把同一行各认一遍(上下重叠):算一行
        assertTrue(SpotOcr.find(listOf(SpotLine("悬浮逼知", 80, 500, 260, 545), SpotLine("悬浮逼知", 82, 502, 262, 546)), brand, 0, 1080) is SpotFind.Frame)
    }

    /** 应用列表页上本应用那一行(带开关)照旧认得出;截图认字不认应用名(看不到开关)。 */
    @Test fun appRowOnlyCountsWithItsSwitch() {
        val alarm = SettingsSpots.exactAlarm("闲晃")
        assertEquals(500, pick(rows(r("其他应用", 200, false), r("闲晃", 500, false)), alarm)!!.top)
        assertEquals(SpotFind.Nothing, SpotOcr.find(listOf(SpotLine("闲晃", 80, 500, 200, 545)), alarm, 0, 1080))
    }

    /** 读得到时核对过的框,这一页读不到了还作数;滚动、换页后不作数。 */
    @Test fun trackerKeepsOnlyAConfirmedFrameOnTheSameWindow() {
        val framed = SpotFind.Frame(r("允许权限", 500, false), "hidden")
        val t = SpotTracker()
        t.read(1, framed)
        assertTrue(!t.keeps(1))
        t.read(1, framed)
        assertTrue(t.keeps(1))
        assertTrue(!t.keeps(2))
        t.moved(scrolled = false)
        assertTrue(t.keeps(1))
        t.moved(scrolled = true)
        assertTrue(!t.keeps(1))
    }

    /** 画面变没变:框住的那一行自己变了(原版高亮淡出、开关拨动)不算;那一行外面也变了(滚动)才算。 */
    @Test fun screenChangeIgnoresTheFramedRowItself() {
        val columns = 24
        val w = 1080
        val h = 2460
        val before = IntArray(columns * 48) { 247 }
        val row = SpotRow("允许设置闹钟和提醒", 0, 442, 1080, 596, true)
        // 那一行的灰底淡出:整行的格子都亮了一截
        val faded = before.copyOf().also { a -> for (cy in 9..11) for (cx in 0 until columns) a[cy * columns + cx] = 200 }
        assertTrue(SpotOcr.sameScreen(before, faded, columns, w, h, row))
        assertTrue(!SpotOcr.sameScreen(before, faded, columns, w, h, null))
        // 往上滑了一点:页头和说明那几行也变了
        val scrolled = faded.copyOf().also { a -> for (cy in listOf(3, 4, 13, 14)) for (cx in 0 until columns) a[cy * columns + cx] = 120 }
        assertTrue(!SpotOcr.sameScreen(before, scrolled, columns, w, h, row))
        // 滚动条淡出这种一小块:不算
        val bar = before.copyOf().also { a -> for (cy in 0 until 10) a[cy * columns + columns - 1] = 230 }
        assertTrue(SpotOcr.sameScreen(before, bar, columns, w, h, null))
    }

    /**
     * 截图认字的页上看开关开没开:开着是彩色的(13r 上悬浮通知、允许通知开着时那一截里彩色的点约占 16%、20%),
     * 关着、不能点是灰的(0)。占比按 13r 截图量的。
     */
    @Test fun switchColourTellsOnFromOff() {
        fun strip(colored: Int, colour: Int, rest: Int) = IntArray(1000) { if (it < colored) colour else rest }
        val blue = 0xFF3482FF.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertTrue(SpotOcr.looksOn(strip(160, blue, white)))
        // 关着:浅灰的轨道、白的圆钮、黑字
        assertTrue(!SpotOcr.looksOn(strip(300, 0xFFE6E6E6.toInt(), white)))
        assertTrue(!SpotOcr.looksOn(strip(100, 0xFF222222.toInt(), 0xFFF7F7F7.toInt())))
        // 一点点彩色(一条细边)不算开着
        assertTrue(!SpotOcr.looksOn(strip(20, 0xFFFF7A1A.toInt(), white)))
        assertTrue(!SpotOcr.looksOn(IntArray(0)))
    }
}
