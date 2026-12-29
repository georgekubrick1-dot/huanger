package ai.xianhuang.agent.settings

import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_LOW
import android.app.NotificationManager.IMPORTANCE_NONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.7.3.8 回归第十二节(13r,HyperOS 3):频道卡「让日程提醒弹出来 › 去开启」直接进「日程提醒」频道页,
 * 应用级「悬浮通知」关着时小米这一页根本没有「悬浮通知」那一行,框画不出来,卡上让用户找的那一行也找不到。
 * 改成:频道里的弹出开关受应用级总开关管的机型先去应用通知页,应用级的没开就框它,开着就框那个频道,点进去再框频道里的那一项。
 *
 * 另测「画不了框时说一句要找哪一项」(精简商店包没有无障碍、不带认字模型;整页读不到又认不了字的页)。
 */
class ChannelGateSpotTest {
    private fun ocr(name: String): List<SpotLine> {
        val stream = requireNotNull(javaClass.classLoader!!.getResourceAsStream("settings-spot/$name.txt")) { name }
        return stream.bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
            val (text, box) = line.split('\t')
            val b = box.split(',').map(String::toInt)
            SpotLine(text, b[0], b[1], b[2], b[3])
        }
    }

    private fun r(text: String, top: Int, checked: Boolean? = null) = SpotRow(text, 0, top, 1080, top + 150, true, checked)

    // —— 原问题:直接去频道页,应用级关着时页上没有那一行 ——

    /** 改前的走法:频道页上(应用级悬浮通知关着)只有锁屏、声音这些开关,找不到「悬浮通知」,什么都不画。 */
    @Test fun channelPageWithoutTheRowDrawsNothing() {
        val channelPage = SpotPage(listOf(r("允许通知", 200, true), r("锁屏通知", 500, true), r("发声", 700, true)))
        val spot = SettingsSpots.channel(HeadsUpSwitch.Xiaomi, IMPORTANCE_LOW)
        assertEquals(SpotFind.Nothing, SpotMatch.find(channelPage, spot, 0, 2460, home = true))
    }

    @Test fun xiaomiChannelStepGoesThroughTheAppNotificationPage() {
        val route = SettingsSpots.channelRoute(HeadsUpSwitch.Xiaomi, IMPORTANCE_LOW, "日程提醒")
        assertTrue(route.viaAppPage)
        assertEquals("悬浮通知", route.spot.labels.first())
        assertEquals(listOf("日程提醒"), route.spot.via)
        assertTrue(route.spot.thenVia)
        assertTrue(SettingsSpots.channelRoute(HeadsUpSwitch.Xiaomi, IMPORTANCE_DEFAULT, "日程提醒").viaAppPage)
    }

    /** 反例:别的机型照旧直接去频道页(荣耀的横幅通知就在频道里、回归里框对了);频道整个被关掉的点频道页首的开关。 */
    @Test fun otherBrandsAndBlockedChannelsStillOpenTheChannelPage() {
        for (s in listOf(HeadsUpSwitch.HuaweiHonor, HeadsUpSwitch.Samsung, HeadsUpSwitch.Oppo, HeadsUpSwitch.Vivo, HeadsUpSwitch.Other)) {
            val route = SettingsSpots.channelRoute(s, IMPORTANCE_LOW, "日程提醒")
            assertFalse(s.name, route.viaAppPage)
            assertEquals(s.name, SettingsSpots.channel(s, IMPORTANCE_LOW), route.spot)
        }
        val blocked = SettingsSpots.channelRoute(HeadsUpSwitch.Xiaomi, IMPORTANCE_NONE, "日程提醒")
        assertFalse(blocked.viaAppPage)
        assertEquals(SpotPageShape.Main, blocked.spot.shape)
    }

    // —— 小米应用通知页整页读不到,截图认字(13r 固件) ——

    /** 应用级悬浮通知关着:框它(连同说明那一行)。 */
    @Test fun appLevelSwitchOffIsFramedFirst() {
        val spot = SettingsSpots.channelRoute(HeadsUpSwitch.Xiaomi, IMPORTANCE_LOW, "日程提醒").spot
        val f = SpotOcr.pick(ocr("mi-app-notifications-ocr"), spot, 0, 1080, home = true) { false } as SpotFind.Frame
        assertEquals("ocr", f.how)
        assertEquals("悬浮通知", f.row.text)
    }

    /** 应用级的已经开着(开关是彩色的):不停在「已经开着」,接着框「日程提醒」那个频道。 */
    @Test fun appLevelSwitchOnPointsAtTheChannel() {
        val spot = SettingsSpots.channelRoute(HeadsUpSwitch.Xiaomi, IMPORTANCE_LOW, "日程提醒").spot
        val f = SpotOcr.pick(ocr("mi-app-notifications-ocr"), spot, 0, 1080, home = true) { it.text == "悬浮通知" } as SpotFind.Frame
        assertEquals("ocr-via", f.how)
        assertEquals("日程提醒", f.row.text)
        // 用户自己点进的别的页上(不是跳过去的那一页)开着就是开着,不往下指
        assertEquals(SpotFind.AlreadyOn, SpotOcr.pick(ocr("mi-app-notifications-ocr"), spot, 0, 1080, home = false) { it.text == "悬浮通知" })
    }

    /** 反例:「去看看」品牌开关那一项(不是总开关)开着照旧不画,不往别处指。 */
    @Test fun brandSwitchOnStillDrawsNothing() {
        val spot = SettingsSpots.brandSwitch(HeadsUpSwitch.Xiaomi)
        assertEquals(SpotFind.AlreadyOn, SpotOcr.pick(ocr("mi-app-notifications-ocr"), spot, 0, 1080, home = true) { it.text == "悬浮通知" })
        assertEquals("悬浮通知", (SpotOcr.pick(ocr("mi-app-notifications-ocr"), spot, 0, 1080, home = true) { false } as SpotFind.Frame).row.text)
    }

    // —— 读得到节点树时同样的走法 ——

    @Test fun readableAppPageFollowsTheSameSteps() {
        val spot = SettingsSpots.channelRoute(HeadsUpSwitch.Xiaomi, IMPORTANCE_LOW, "日程提醒").spot
        fun page(on: Boolean) = SpotPage(listOf(r("允许通知", 200, true), r("悬浮通知", 600, on), r("日程提醒", 1500)))
        assertEquals("悬浮通知", (SpotMatch.find(page(false), spot, 0, 2460, home = true) as SpotFind.Frame).row.text)
        val via = SpotMatch.find(page(true), spot, 0, 2460, home = true) as SpotFind.Frame
        assertEquals("via", via.how)
        assertEquals("日程提醒", via.row.text)
        // 频道页(点进去的,不是跳过去的那一页):框频道里的悬浮通知;开着就不画
        val channel = SpotPage(listOf(r("允许通知", 200, true), r("悬浮通知", 600, false)))
        assertEquals("悬浮通知", (SpotMatch.find(channel, spot, 0, 2460, home = false) as SpotFind.Frame).row.text)
        assertEquals(SpotFind.AlreadyOn, SpotMatch.find(SpotPage(listOf(r("悬浮通知", 600, true))), spot, 0, 2460, home = false))
        // 总开关开着、页上又找不到那个频道:如实不画
        assertEquals(SpotFind.AlreadyOn, SpotMatch.find(SpotPage(listOf(r("悬浮通知", 600, true))), spot, 0, 2460, home = true))
    }

    /** 两个入口(说明卡、版本更新浮层)都按这条路线开页。 */
    @Test fun bothEntriesUseTheRoute() {
        val main = File("src/main/java/ai/xianhuang/agent/ui/MainActivity.kt").readText()
        assertTrue(main.contains("SettingsSpots.channelRoute("))
        assertTrue(main.contains("if (route.viaAppPage && openFirst(listOf(appNotificationSettings()), route.spot)) return"))
        val sheet = File("src/main/java/ai/xianhuang/agent/ui/ReleaseUpdateSheet.kt").readText()
        assertTrue(sheet.contains("SettingsSpots.channelRoute("))
    }

    // —— 没实机核对过的机型:在频道页上现认(0.7.3.11) ——

    /**
     * vivo 也叫「悬浮通知」,应用级的管不管频道页那一行没实机核对,不填 appGate。直接去频道页:
     * 页读得到、有别的开关、偏偏没有那一行,以前什么都不画也什么都不说(和小米改之前一样)。现在认得出这种页。
     */
    @Test fun readableChannelPageWithoutTheRowIsRecognized() {
        val spot = SettingsSpots.channelRoute(HeadsUpSwitch.Vivo, IMPORTANCE_LOW, "日程提醒").spot
        val page = SpotPage(listOf(r("允许通知", 200, true), r("锁屏通知", 500, true), r("发声", 700, true)))
        val found = SpotMatch.find(page, spot, 0, 2460, home = true)
        assertEquals(SpotFind.Nothing, found)
        assertTrue(SpotHint.rowMissing(page, spot, found, home = true))
    }

    /** 反例:那一行在(没开、开着、要滑一下才到)、页上有没交给无障碍的空行(三星)、页还没读出开关、不是跳过去的那一页,都不算没有。 */
    @Test fun rowMissingOnlyWhenThePageWasReadAndTheRowIsNotThere() {
        val spot = SettingsSpots.channel(HeadsUpSwitch.Vivo, IMPORTANCE_LOW)
        fun missing(page: SpotPage, home: Boolean = true) = SpotHint.rowMissing(page, spot, SpotMatch.find(page, spot, 0, 2460, home), home)
        assertFalse("没开:照常画框", missing(SpotPage(listOf(r("允许通知", 200, true), r("悬浮通知", 600, false)))))
        assertFalse("已经开着", missing(SpotPage(listOf(r("允许通知", 200, true), r("悬浮通知", 600, true)))))
        assertFalse("在屏幕下面,要滑一下", missing(SpotPage(listOf(r("允许通知", 200, true), r("悬浮通知", 3000, false)))))
        val others = listOf(r("允许通知", 200, true), r("锁屏通知", 500, true))
        assertFalse("有空行:开关没交出来,不是没有", missing(SpotPage(others, hidden = listOf(SpotRect(0, 700, 1080, 850)))))
        assertFalse("一个开关都没读到", missing(SpotPage(listOf(r("声音", 200), r("振动", 400)))))
        assertFalse("用户自己点进去的页", missing(SpotPage(others), home = false))
        // 不会整行不显示的项(闹钟和提醒、应用通知总开关、三星和原生的频道页)不认
        for (other in listOf(SettingsSpots.exactAlarm("闲晃"), SettingsSpots.appNotifications("闲晃"), SettingsSpots.brandSwitch(HeadsUpSwitch.Vivo),
            SettingsSpots.channel(HeadsUpSwitch.Samsung, IMPORTANCE_LOW), SettingsSpots.channel(HeadsUpSwitch.Other, IMPORTANCE_LOW),
            SettingsSpots.channel(HeadsUpSwitch.Vivo, IMPORTANCE_NONE)))
            assertFalse(other.toString(), other.mayHide)
        for (brand in listOf(HeadsUpSwitch.Xiaomi, HeadsUpSwitch.Vivo, HeadsUpSwitch.Oppo, HeadsUpSwitch.HuaweiHonor))
            assertTrue(brand.name, SettingsSpots.channel(brand, IMPORTANCE_LOW).mayHide)
    }

    // —— 看全了这一页才说没有(0.7.3.11 真机回归:vivo 上那一项开着、滑出屏幕后被说成没有,3/3) ——

    private val vivoSpot = SettingsSpots.channel(HeadsUpSwitch.Vivo, IMPORTANCE_LOW)
    private val withoutRow = listOf(r("允许通知", 200, true), r("锁屏通知", 500, true), r("发声", 700, true))
    private fun find(page: SpotPage) = SpotMatch.find(page, vivoSpot, 0, 2460, home = true)
    private fun MissingRow.reads(page: SpotPage, times: Int = 3) = (1..times).map { read(page, vivoSpot, find(page), home = true) }.last()

    /** 真的没有:页不能滚、没见过那一行、没滑过,连着三次读到才下结论(前两次不算)。 */
    @Test fun trulyMissingRowIsConcludedAfterSeveralReads() {
        val page = SpotPage(withoutRow)
        val watch = MissingRow(3)
        assertFalse(watch.read(page, vivoSpot, find(page), home = true))
        assertFalse(watch.read(page, vivoSpot, find(page), home = true))
        assertTrue(watch.read(page, vivoSpot, find(page), home = true))
    }

    /** 页面还能滚:有没露出来的部分,那一行可能在下面(或被滑到上面去了),不下结论。 */
    @Test fun scrollablePageIsNeverCalledMissing() {
        val page = SpotPage(withoutRow, scrollable = true)
        assertEquals(SpotFind.Nothing, find(page))
        assertFalse(SpotHint.rowMissing(page, vivoSpot, find(page), home = true))
        assertFalse(MissingRow(3).reads(page, times = 6))
        // 页面还能不能滚从节点树里读:列表自己说还能滚就算
        fun tree(canScroll: Boolean) = SpotNode(cls = "android.widget.FrameLayout", bounds = SpotRect(0, 0, 1080, 2460), children = listOf(
            SpotNode(cls = "androidx.recyclerview.widget.RecyclerView", bounds = SpotRect(0, 100, 1080, 2460), scrollable = canScroll)))
        assertTrue(SpotRows.page(tree(true), 2460).scrollable)
        assertFalse(SpotRows.page(tree(false), 2460).scrollable)
    }

    /** 复现回归:那一项开着(读到 already on),用户往下滑、它从节点树里没了。之前见过,就不是没有。 */
    @Test fun rowSeenEarlierThenScrolledAwayIsNotMissing() {
        val shown = SpotPage(withoutRow + r("悬浮通知", 900, true))
        val gone = SpotPage(withoutRow + r("振动", 900, true))
        val watch = MissingRow(3)
        assertEquals(SpotFind.AlreadyOn, find(shown))
        assertFalse(watch.read(shown, vivoSpot, find(shown), home = true))
        // 改前:滑走后这一页单看就是「没有」(有的系统不报还能不能滚),连着三次就说了错话
        assertTrue(SpotHint.rowMissing(gone, vivoSpot, find(gone), home = true))
        assertFalse(watch.reads(gone, times = 6))
        // 没开、画过框的,滑走后也一样
        val off = SpotPage(withoutRow + r("悬浮通知", 900, false))
        val framed = MissingRow(3)
        assertTrue(find(off) is SpotFind.Frame)
        framed.read(off, vivoSpot, find(off), home = true)
        assertFalse(framed.reads(gone, times = 6))
    }

    /** 用户滑过页面(系统没报还能不能滚、那一行也没来得及读到):这一趟不再下结论;滑之前读到的次数不算数。 */
    @Test fun scrolledPageIsNotConcluded() {
        val page = SpotPage(withoutRow)
        val watch = MissingRow(3)
        watch.read(page, vivoSpot, find(page), home = true)
        watch.read(page, vivoSpot, find(page), home = true)
        watch.scrolled()
        assertFalse(watch.reads(page, times = 6))
    }

    /** 中间有一次读到的不是「没有」(页面还在刷、有空行):重新数。 */
    @Test fun missingReadsMustBeConsecutive() {
        val page = SpotPage(withoutRow)
        val loading = SpotPage(withoutRow, hidden = listOf(SpotRect(0, 700, 1080, 850)))
        val watch = MissingRow(3)
        watch.read(page, vivoSpot, find(page), home = true)
        watch.read(page, vivoSpot, find(page), home = true)
        assertFalse(watch.read(loading, vivoSpot, find(loading), home = true))
        assertFalse(watch.read(page, vivoSpot, find(page), home = true))
        assertFalse(watch.read(page, vivoSpot, find(page), home = true))
        assertTrue(watch.read(page, vivoSpot, find(page), home = true))
    }

    /** 这台手机上见过频道页没有那一行:下次照小米的走法先去应用通知页(应用级没开框它,开着接着指频道);频道被关掉的照旧去频道页。 */
    @Test fun seenGateRoutesThroughTheAppPageNextTime() {
        assertFalse(SettingsSpots.channelRoute(HeadsUpSwitch.Vivo, IMPORTANCE_LOW, "日程提醒").viaAppPage)
        val route = SettingsSpots.channelRoute(HeadsUpSwitch.Vivo, IMPORTANCE_LOW, "日程提醒", gateSeen = true)
        assertTrue(route.viaAppPage)
        assertEquals(SettingsSpots.channelRoute(HeadsUpSwitch.Xiaomi, IMPORTANCE_LOW, "日程提醒").spot.copy(labels = route.spot.labels), route.spot)
        assertEquals("悬浮通知", route.spot.labels.first())
        fun page(on: Boolean) = SpotPage(listOf(r("允许通知", 200, true), r("悬浮通知", 600, on), r("日程提醒", 1500)))
        assertEquals("悬浮通知", (SpotMatch.find(page(false), route.spot, 0, 2460, home = true) as SpotFind.Frame).row.text)
        assertEquals("日程提醒", (SpotMatch.find(page(true), route.spot, 0, 2460, home = true) as SpotFind.Frame).row.text)
        assertFalse(SettingsSpots.channelRoute(HeadsUpSwitch.Vivo, IMPORTANCE_NONE, "日程提醒", gateSeen = true).viaAppPage)
    }

    /** 回到闲晃:刚记下要换路的,还是频道这一步也再弹一次说明(让用户再点「去开启」);平时同一步没做成不追着问。 */
    @Test fun cardComesBackOnceAfterTheRouteChanged() {
        val ledger = HeadsUpLedger(count = 1)
        assertFalse(ledger.returned(HeadsUpStep.OpenChannel, HeadsUpStep.OpenChannel, suppressed = false).pending)
        assertTrue(ledger.returned(HeadsUpStep.OpenChannel, HeadsUpStep.OpenChannel, suppressed = false, rerouted = true).pending)
        // dev 包不弹;都开好了不弹;别的步骤不受影响
        assertFalse(ledger.returned(HeadsUpStep.OpenChannel, HeadsUpStep.OpenChannel, suppressed = true, rerouted = true).pending)
        assertFalse(ledger.returned(HeadsUpStep.OpenChannel, null, suppressed = false, rerouted = true).pending)
        assertFalse(ledger.returned(HeadsUpStep.OpenExactAlarm, HeadsUpStep.OpenExactAlarm, suppressed = false, rerouted = true).pending)
    }

    /** 接线:连着几次读到才说、记下换路;两个入口开页时都带上记下的结果;十种语言都有这句话。 */
    @Test fun missingRowIsWiredAndWorded() {
        val spotlight = File("src/main/java/ai/xianhuang/agent/settings/SettingsSpotlight.kt").readText()
        assertTrue(spotlight.contains("val missing = MissingRow(ROW_MISSING_READS)"))
        assertTrue(spotlight.contains("if (didScroll) missing.scrolled()"))
        assertTrue(spotlight.contains("if (missing.read(parsed, spot, found, onHome) && !hinted)"))
        assertTrue(spotlight.contains("scrollable = n.isScrollable ||"))
        assertTrue(spotlight.contains("AgendaHeadsUp.noteGate(app)"))
        assertTrue(spotlight.contains("hint(app, spot, R.string.settings_spot_missing)"))
        for (f in listOf("ui/MainActivity.kt", "ui/ReleaseUpdateSheet.kt"))
            assertTrue(f, File("src/main/java/ai/xianhuang/agent/$f").readText().contains("AgendaHeadsUp.gateSeen("))
        val dirs = File("src/main/res").listFiles { d -> File(d, "strings_agenda_headsup.xml").let { it.isFile && "settings_spot_find" in it.readText() } }!!
        assertTrue(dirs.size >= 10)
        for (d in dirs) assertTrue(d.name, File(d, "strings_agenda_headsup.xml").readText().contains("name=\"settings_spot_missing\">") )
    }

    // —— 画不了框时说一句 ——

    /** 原问题:精简商店包(没有无障碍、不带认字)和整页读不到又认不了字的页,什么都不画也什么都不说。 */
    @Test fun hintWhenNothingCanBeDrawn() {
        assertTrue("没有无障碍(精简商店包)", SpotHint.needed(accessibilityOn = false, unreadablePage = false, textReading = false))
        assertTrue("整页读不到、认不了字", SpotHint.needed(accessibilityOn = true, unreadablePage = true, textReading = false))
        assertFalse("读得到节点树照常画框", SpotHint.needed(accessibilityOn = true, unreadablePage = false, textReading = false))
        assertFalse("认得了字照常画框", SpotHint.needed(accessibilityOn = true, unreadablePage = true, textReading = true))
    }

    @Test fun hintNamesTheRowInTheSettingsLanguage() {
        assertEquals("允许设置闹钟和提醒", SpotHint.label(SettingsSpots.exactAlarm("闲晃"), chinese = true))
        assertEquals("Allow setting alarms and reminders", SpotHint.label(SettingsSpots.exactAlarm("闲晃"), chinese = false))
        // 本机品牌的叫法排前面
        assertEquals("悬浮通知", SpotHint.label(SettingsSpots.brandSwitch(HeadsUpSwitch.Xiaomi), chinese = true))
        assertEquals("横幅通知", SpotHint.label(SettingsSpots.brandSwitch(HeadsUpSwitch.HuaweiHonor), chinese = true))
        assertNull(SpotHint.label(SettingsSpot(listOf("Wi-Fi")), chinese = true))
    }

    /** 接线:无障碍没开时、认不了字的读不到页上(只说一次)都说;精简商店包仍不带认字库。 */
    @Test fun hintIsWiredWhereTheFrameCannotBeDrawn() {
        val spotlight = File("src/main/java/ai/xianhuang/agent/settings/SettingsSpotlight.kt").readText()
        val noService = spotlight.substringAfter("val service = ScreenAccessibility.instance.value ?: run {").substringBefore("\n        }")
        assertTrue(noService.contains("hint(app, spot)"))
        assertTrue(noService.contains("return"))
        assertTrue(spotlight.contains("SpotHint.needed(accessibilityOn = true, unreadablePage = true, textReading = TextReader.usable)"))
        assertTrue(spotlight.contains("if (!hinted && tracker.shown == null && tracker.home == page.window"))
        assertTrue(File("build.gradle.kts").readText().contains("storeExcluded(libs.mlkit.text.recognition)"))
    }
}
