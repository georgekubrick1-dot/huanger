package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.ui.AskFirstChoiceCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AskFirstStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val zh = ChineseTexts()

    private var clock = 1_000L
    private fun store(name: String = "ask-first.json") = AskFirstStore(tmp.root.resolve(name), now = { clock })

    @Test
    fun grantPersistsAndRevokeAsksAgain() {
        val s = store()
        assertFalse(s.granted("permission:location"))
        s.grant("permission:location")
        assertTrue(store().granted("permission:location"))
        clock = 2_000
        s.revoke("permission:location")
        assertFalse(store().granted("permission:location"))
        // 撤销留墓碑(给云同步用),列表里不显示
        assertEquals(emptyList<AskFirstStore.Entry>(), s.grantedList())
        assertEquals(false, s.entries.value["permission:location"]?.granted)
    }

    @Test
    fun categoriesAreSeparate() {
        val s = store()
        s.grant(AskFirst.DELETE_REMINDER)
        assertTrue(s.granted(AskFirst.DELETE_REMINDER))
        assertFalse(s.granted("toggle:location"))
        assertFalse(s.granted("permission:location"))
    }

    @Test
    fun revokeAll() {
        val s = store()
        s.grant("toggle:bluetooth"); s.grant("permission:camera")
        clock = 5_000
        s.revokeAll()
        assertTrue(s.grantedList().isEmpty())
    }

    @Test
    fun mergeNewestWinsAndRevokeSyncs() {
        val s = store()
        s.grant("toggle:wifi")                                   // at 1000
        // 另一台手机后来撤销了:合并后这台也不再放行
        assertTrue(s.merge(listOf(AskFirstStore.Entry("toggle:wifi", false, 1_500))))
        assertFalse(s.granted("toggle:wifi"))
        // 云端旧的允许不会把本机后来的撤销盖回去
        assertFalse(s.merge(listOf(AskFirstStore.Entry("toggle:wifi", true, 1_200))))
        assertFalse(s.granted("toggle:wifi"))
        // 云端新的允许合进来
        s.merge(listOf(AskFirstStore.Entry("permission:location", true, 900)))
        assertTrue(s.granted("permission:location"))
        // 同一时刻两边不一样取「没允许」
        assertEquals(false, AskFirstStore.merged(mapOf("a" to AskFirstStore.Entry("a", true, 7)), listOf(AskFirstStore.Entry("a", false, 7)))["a"]?.granted)
    }

    @Test
    fun encodeDecodeRoundTripAndBadFileAsksEveryTime() {
        val list = listOf(AskFirstStore.Entry("toggle:nfc", true, 3), AskFirstStore.Entry(AskFirst.DELETE_REMINDER, false, 4))
        assertEquals(list.sortedBy { it.category }, AskFirstStore.decode(AskFirstStore.encode(list)).sortedBy { it.category })
        tmp.root.resolve("bad.json").writeText("{not json")
        assertFalse(store("bad.json").granted("toggle:nfc"))
    }

    /** 0.7.3.8 回归 N3:时钟里有别人的计时在跑,点那一页先问;卡上写哪个 App、还剩多久、点了可能清掉。只有「允许这一次」。 */
    @Test
    fun runningTimerCardSaysWhichTimerAndThatItCannotComeBack() {
        val card = AskFirstCard { if (it == "com.hihonor.deskclock") "时钟" else it }
        val hit = AskFirst.Hit(AskFirst.Kind.RunningTimer, AskFirst.RUNNING_TIMER + "com.hihonor.deskclock", "在跑的计时(还剩 00:29:13)",
            app = "com.hihonor.deskclock", items = listOf("00:29:13"))
        assertEquals("要动时钟里正在跑的计时吗？", card.title(hit))
        assertTrue(card.detail(hit), card.detail(hit).contains("还剩 00:29:13") && card.detail(hit).contains("不是这次任务设的") &&
            card.detail(hit).contains("找不回来"))
        assertEquals(card.once, card.always(hit))
    }

    @Test
    fun cardNamesTheCategory() {
        val card = AskFirstCard()
        val perm = AskFirst.Hit(AskFirst.Kind.Permission, "permission:location", "location", app = "百度地图")
        assertEquals("允许晃儿智能授权", card.always(perm))
        assertTrue(card.title(perm), card.title(perm).contains("百度地图") && card.title(perm).contains("定位"))
        // 0.7.0.2 任务组回归 1:卡上写高德、系统弹窗写「闲晃 Dev」。dev 包叫「闲晃 Dev」、正式包叫「闲晃」是预期,
        // 两个框也不是同一个(一个是高德自己的,一个是闲晃自己要位置时弹的):卡片要说清授权对象是谁、不是闲晃本身
        assertEquals("要让晃儿替你允许百度地图使用定位吗？", card.title(perm))
        assertTrue(card.detail(perm), card.detail(perm).contains("授权对象是百度地图，不是闲晃本身") && card.detail(perm).contains("另外弹出写着「闲晃」的授权框"))
        val del = AskFirst.Hit(AskFirst.Kind.DeleteReminder, AskFirst.DELETE_REMINDER, AskFirst.DELETE_REMINDER, items = listOf("明早 8:00 吃药", "周五 交房租"))
        assertEquals("以后都允许晃儿删提醒", card.always(del))
        assertTrue(card.detail(del).contains("明早 8:00 吃药") && card.detail(del).contains("周五 交房租"))
        val tog = AskFirst.Hit(AskFirst.Kind.Toggle, "toggle:bluetooth", "蓝牙", app = "com.android.systemui")
        assertEquals("以后都允许晃儿拨蓝牙开关", card.always(tog))
        assertTrue(card.detail(tog).contains("快捷设置"))
        assertEquals("允许这一次", card.once)
        assertEquals("不允许", card.deny)
        assertEquals("删提醒、闹钟和安排", AskFirstCard.categoryName(AskFirst.DELETE_REMINDER))
        assertEquals("替我点相机权限", AskFirstCard.categoryName("permission:camera"))
        assertEquals("拨WLAN开关", AskFirstCard.categoryName("toggle:wifi"))
        assertEquals("拨省电模式开关", AskFirstCard.categoryName("toggle:label:省电模式"))
    }

    @Test
    fun decisionCopyMarksRecommendedAndAnswersOriginal() {
        val options = listOf("允许这一次", "以后都允许晃儿删提醒", "不允许")
        val shown = AskFirstChoiceCopy.shown(options) { "$it（推荐）" }
        assertEquals("允许这一次（推荐）", shown[0])
        assertEquals("允许这一次", AskFirstChoiceCopy.answer(options, shown, shown[0]))
        assertEquals("不允许", AskFirstChoiceCopy.answer(options, shown, "不允许"))
        assertEquals(null, AskFirstChoiceCopy.answer(options, shown, "别的"))
        assertEquals("要删掉这些提醒吗？" to "要删的：\n· a", AskFirstChoiceCopy.split("要删掉这些提醒吗？\n要删的：\n· a"))
    }

    /** 0.7.3.20:只有两项的卡(清数据、停用、卸载 App 这些每次都问的)不替用户挑,两项都不标推荐;选了照样按原来的字作答。 */
    @Test
    fun askEveryTimeCardsHaveNoRecommendedOption() {
        val card = AskFirstCard { "百度地图" }
        for (command in listOf("pm clear com.baidu.BaiduMap", "pm disable-user --user 0 com.baidu.BaiduMap", "pm uninstall com.baidu.BaiduMap")) {
            val hit = AskFirst.shell(command)!!
            assertEquals(command, card.once, card.always(hit))
            val options = listOf(card.once, card.deny)
            val shown = AskFirstChoiceCopy.shown(options) { "$it（推荐）" }
            assertEquals(listOf("允许这一次", "不允许"), shown)
            assertEquals("允许这一次", AskFirstChoiceCopy.answer(options, shown, "允许这一次"))
        }
    }

    /** 0.7.1.2 应用权限:同一应用同一权限只留最新一条,新的在前,重开还在,不进云同步那份。 */
    @Test
    fun systemGrantsKeepLatestPerAppAndPermission() {
        val s = store()
        s.recordSystemGrant("百度地图", "location", AskFirst.GrantScope.Once, "once")
        clock = 2_000
        s.recordSystemGrant("微信", "camera", AskFirst.GrantScope.Always, "always")
        clock = 3_000
        s.recordSystemGrant("百度地图", "location", AskFirst.GrantScope.WhileUsing, "always")
        val got = store().systemGrants.value
        assertEquals(listOf("百度地图|location|WhileUsing", "微信|camera|Always"), got.map { "${it.key}|${it.scope}" })
        assertEquals(3_000L, got.first().at)
        assertTrue(store().entries.value.isEmpty())
    }

    /** 0.7.2.2「允许晃儿智能授权」:默认开,关掉重开还是关;只存本机文件,不进云同步那份;关着时以后允许智能授权的为空。 */
    @Test
    fun smartGrantDefaultsOnAndPersists() {
        val s = store()
        assertTrue(s.smartGrant())
        assertEquals(setOf("location"), s.smartFor("高德地图"))
        assertEquals(emptySet<String>(), s.smartFor("微信"))
        s.setSmartGrant(false)
        assertFalse(store().smartGrant())
        assertEquals(emptySet<String>(), store().smartFor("高德地图"))
        store().setSmartGrant(true)
        assertTrue(store().smartGrant())
        assertTrue(store().entries.value.isEmpty())
    }

    /** 旧版「以后都允许晃儿替我点相机权限」:原样保留(兼容、可撤销),并入智能授权——开着时对所有应用算「以后允许智能授权的」。 */
    @Test
    fun oldPermissionGrantsMergeIntoSmart() {
        val s = store()
        s.grant("permission:camera")
        s.grant(AskFirst.DELETE_REMINDER)
        assertTrue(store().granted("permission:camera"))
        assertEquals(setOf("camera"), s.grantedPermissions())
        assertEquals(setOf("location", "camera"), s.smartFor("高德地图"))
        s.setSmartGrant(false)
        assertEquals(emptySet<String>(), s.smartFor("高德地图"))
    }

    /** 智能授权的文件读坏了按关(多问一次,不多放行)。 */
    @Test
    fun brokenSmartFileMeansOff() {
        tmp.root.resolve("ask-first-smart").writeText("garbage")
        assertFalse(store().smartGrant())
    }
}
